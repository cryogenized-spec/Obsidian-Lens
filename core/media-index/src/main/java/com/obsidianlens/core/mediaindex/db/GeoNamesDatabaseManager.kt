package com.obsidianlens.core.mediaindex.db

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

data class GeoNamesStatus(
    val cityCount: Int = OfflineGeoNamesIndex.activeCityCount,
    val isCities1000Installed: Boolean = OfflineGeoNamesIndex.isCities1000Loaded,
    val isBusy: Boolean = false,
    val databaseSizeBytes: Long = 0L,
    val hasNetworkPermission: Boolean = false,
    val statusMessage: String = "Built-in offline anchors active • 0 network calls",
)

/**
 * Manages on-demand, explicit opt-in loading of the compact GeoNames `cities1000`
 * database (~170,000 towns) for offline reverse geocoding of photo GPS tags.
 *
 * Zero network calls are ever made automatically:
 * - On app start, only checks local `filesDir/geonames/cities1000_compact.tsv`.
 * - On explicit opt-in download, verifies `INTERNET` permission first so strictly
 *   offline `libre` builds cleanly offer local `cities1000.zip` / `.txt` SAF import.
 */
object GeoNamesDatabaseManager {

    const val GEONAMES_CITIES1000_URL = "https://download.geonames.org/export/dump/cities1000.zip"
    private const val DIR_NAME = "geonames"
    private const val COMPACT_FILE_NAME = "cities1000_compact.tsv"

    private val _status = MutableStateFlow(GeoNamesStatus())
    val status: StateFlow<GeoNamesStatus> = _status.asStateFlow()

    fun hasInternetPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.INTERNET,
        ) == PackageManager.PERMISSION_GRANTED

    private fun compactCacheFile(context: Context): File {
        val dir = File(context.filesDir, DIR_NAME)
        if (!dir.exists()) dir.mkdirs()
        return File(dir, COMPACT_FILE_NAME)
    }

    /**
     * Purely local startup check: loads a previously opted-in `cities1000` cache from disk
     * without touching the network.
     */
    suspend fun loadCachedIfPresent(context: Context): GeoNamesStatus = withContext(Dispatchers.IO) {
        val netAllowed = hasInternetPermission(context)
        val file = compactCacheFile(context)
        if (file.exists() && file.length() > 0L) {
            val count = runCatching {
                file.bufferedReader(Charsets.UTF_8).use { reader ->
                    OfflineGeoNamesIndex.loadFromTsvReader(reader)
                }
            }.getOrDefault(0)
            if (count > 0) {
                val state = GeoNamesStatus(
                    cityCount = count,
                    isCities1000Installed = true,
                    isBusy = false,
                    databaseSizeBytes = file.length(),
                    hasNetworkPermission = netAllowed,
                    statusMessage = "GeoNames cities1000 ready ($count towns • 100% offline)",
                )
                _status.value = state
                return@withContext state
            }
        }
        val fallback = GeoNamesStatus(
            cityCount = OfflineGeoNamesIndex.activeCityCount,
            isCities1000Installed = false,
            isBusy = false,
            databaseSizeBytes = 0L,
            hasNetworkPermission = netAllowed,
            statusMessage = "Built-in gazetteer (${OfflineGeoNamesIndex.activeCityCount} hubs) • 0 network calls",
        )
        _status.value = fallback
        fallback
    }

    /**
     * Explicit user opt-in download of GeoNames `cities1000.zip` (~170,000 towns).
     * Extracts and compacts `cities1000.txt` into 5-column TSV on device storage and
     * re-indexes FTS5 city labels so all GPS-tagged photos become searchable offline.
     */
    suspend fun optInDownloadCities1000(context: Context): GeoNamesStatus = withContext(Dispatchers.IO) {
        val netAllowed = hasInternetPermission(context)
        if (!netAllowed) {
            val libreState = _status.value.copy(
                isBusy = false,
                hasNetworkPermission = false,
                statusMessage = "Libre offline build has 0 INTERNET permission — import cities1000.zip locally",
            )
            _status.value = libreState
            return@withContext libreState
        }

        _status.value = _status.value.copy(
            isBusy = true,
            statusMessage = "Downloading GeoNames cities1000.zip (~170k towns)…",
        )

        val result = runCatching {
            val conn = (URL(GEONAMES_CITIES1000_URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                requestMethod = "GET"
                setRequestProperty("User-Agent", "ObsidianLens-OfflineGallery/1.0")
            }
            try {
                if (conn.responseCode !in 200..299) {
                    error("HTTP ${conn.responseCode} from GeoNames")
                }
                ingestStreamIntoCompactCache(context, conn.inputStream, isZipHint = true)
            } finally {
                conn.disconnect()
            }
        }

        result.fold(
            onSuccess = { count ->
                rebuildFtsCityLabels(context)
                val cache = compactCacheFile(context)
                val ok = GeoNamesStatus(
                    cityCount = count,
                    isCities1000Installed = true,
                    isBusy = false,
                    databaseSizeBytes = cache.length(),
                    hasNetworkPermission = true,
                    statusMessage = "Installed GeoNames cities1000 ($count towns • now 100% offline)",
                )
                _status.value = ok
                ok
            },
            onFailure = { err ->
                val fail = _status.value.copy(
                    isBusy = false,
                    statusMessage = "Download failed (${err.message ?: "offline"}) — you can import cities1000.zip locally",
                )
                _status.value = fail
                fail
            },
        )
    }

    /**
     * Imports a user-selected `cities1000.zip` or `cities1000.txt` / `.tsv` via SAF
     * completely offline (works in strictly offline `libre` builds with zero INTERNET permission).
     */
    suspend fun importCities1000FromUri(context: Context, uri: Uri): GeoNamesStatus = withContext(Dispatchers.IO) {
        _status.value = _status.value.copy(
            isBusy = true,
            statusMessage = "Indexing local GeoNames cities1000 file…",
        )
        val result = runCatching {
            val isZip = uri.toString().endsWith(".zip", ignoreCase = true)
            context.contentResolver.openInputStream(uri)?.use { stream ->
                ingestStreamIntoCompactCache(context, stream, isZipHint = isZip)
            } ?: error("Unable to open selected GeoNames file")
        }

        result.fold(
            onSuccess = { count ->
                rebuildFtsCityLabels(context)
                val cache = compactCacheFile(context)
                val ok = GeoNamesStatus(
                    cityCount = count,
                    isCities1000Installed = true,
                    isBusy = false,
                    databaseSizeBytes = cache.length(),
                    hasNetworkPermission = hasInternetPermission(context),
                    statusMessage = "Imported $count GeoNames towns • 100% offline",
                )
                _status.value = ok
                ok
            },
            onFailure = { err ->
                val fail = _status.value.copy(
                    isBusy = false,
                    statusMessage = "GeoNames import failed: ${err.message ?: "invalid TSV/ZIP"}",
                )
                _status.value = fail
                fail
            },
        )
    }

    suspend fun clearDownloadedDatabase(context: Context): GeoNamesStatus = withContext(Dispatchers.IO) {
        runCatching { compactCacheFile(context).delete() }
        OfflineGeoNamesIndex.resetToBuiltIn()
        rebuildFtsCityLabels(context)
        val state = GeoNamesStatus(
            cityCount = OfflineGeoNamesIndex.activeCityCount,
            isCities1000Installed = false,
            isBusy = false,
            databaseSizeBytes = 0L,
            hasNetworkPermission = hasInternetPermission(context),
            statusMessage = "Cleared cities1000 cache • built-in anchors active",
        )
        _status.value = state
        state
    }

    private fun ingestStreamIntoCompactCache(
        context: Context,
        rawStream: InputStream,
        isZipHint: Boolean,
    ): Int {
        val buffered = BufferedInputStream(rawStream, 64 * 1024)
        buffered.mark(4)
        val header = ByteArray(4)
        val read = buffered.read(header)
        buffered.reset()
        val isZipMagic = read >= 2 && header[0] == 0x50.toByte() && header[1] == 0x4B.toByte()

        val tempFile = File(context.filesDir, "$DIR_NAME/${COMPACT_FILE_NAME}.tmp")
        tempFile.parentFile?.mkdirs()

        val writtenCount = if (isZipMagic || isZipHint) {
            ZipInputStream(buffered).use { zis ->
                var entry = zis.nextEntry
                var count = 0
                while (entry != null) {
                    if (!entry.isDirectory && (entry.name.endsWith(".txt", true) || entry.name.endsWith(".tsv", true))) {
                        count = compactReaderToFile(BufferedReader(InputStreamReader(zis, Charsets.UTF_8)), tempFile)
                        break
                    }
                    entry = zis.nextEntry
                }
                count
            }
        } else {
            compactReaderToFile(BufferedReader(InputStreamReader(buffered, Charsets.UTF_8)), tempFile)
        }

        if (writtenCount <= 0) {
            tempFile.delete()
            error("No valid GeoNames city records found")
        }

        val target = compactCacheFile(context)
        if (target.exists()) target.delete()
        if (!tempFile.renameTo(target)) {
            tempFile.copyTo(target, overwrite = true)
            tempFile.delete()
        }

        return target.bufferedReader(Charsets.UTF_8).use { reader ->
            OfflineGeoNamesIndex.loadFromTsvReader(reader)
        }
    }

    private fun compactReaderToFile(reader: BufferedReader, outputFile: File): Int {
        var count = 0
        BufferedWriter(OutputStreamWriter(FileOutputStream(outputFile), Charsets.UTF_8), 64 * 1024).use { writer ->
            while (true) {
                val line = reader.readLine() ?: break
                val record = OfflineGeoNamesIndex.parseTsvLine(line) ?: continue
                writer.write(record.name)
                writer.write('\t'.code)
                writer.write(record.countryCode)
                writer.write('\t'.code)
                writer.write(record.lat.toString())
                writer.write('\t'.code)
                writer.write(record.lon.toString())
                writer.write('\t'.code)
                writer.write(record.population.toString())
                writer.newLine()
                count++
            }
        }
        return count
    }

    private suspend fun rebuildFtsCityLabels(context: Context) {
        runCatching {
            val db = MediaIndexDatabase.getInstance(context)
            val all = db.mediaIndexDao().getAllSnapshot()
            if (all.isNotEmpty()) {
                MediaFtsIndex.rebuildAll(db.openHelper.writableDatabase, all)
            }
        }
    }
}
