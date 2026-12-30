package com.obsidianlens.core.cryptovault

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import androidx.annotation.DrawableRes
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer

data class SanitizedShareResult(
    val shareUri: Uri?,
    val mimeType: String,
    val strippedMetadata: Boolean,
    val strippedTagCount: Int,
    val summaryMessage: String,
)

/**
 * One-tap EXIF / GPS / container metadata privacy sanitizer for sharing photos and videos offline.
 *
 * - Photos (`stripExif = true`): creates a clean copy strictly inside `cacheDir/sanitized_shares/`,
 *   strips all GPS coordinates, camera make/model/serial, lens metadata, software tags, timestamps,
 *   MakerNote, UserComment, and XMP packets via AndroidX [ExifInterface] (or pixel re-encode),
 *   and returns a read-only [FileProvider] URI.
 * - Videos (`stripExif = true`): stream-remuxes video & audio tracks via Android [MediaExtractor] +
 *   [MediaMuxer] into a fresh `.mp4` inside `cacheDir/sanitized_shares/` omitting container GPS
 *   location and vendor metadata atoms without re-encoding. If remuxing fails for an unsupported
 *   container, explicitly refuses to claim metadata was stripped (`strippedMetadata = false`).
 * - Vault items (`obsidian-vault://`): decrypts via [VaultMediaStore] only while unlocked and
 *   sanitizes before sharing, pruning temp files automatically.
 */
object PrivacyShareSanitizer {

    const val SANITIZED_SHARE_DIR = "sanitized_shares"
    private const val STALE_CACHE_TTL_MS = 15L * 60L * 1000L // 15 minutes
    private const val MUXER_BUFFER_BYTES = 1024 * 1024 // 1 MB sample buffer

    /** Comprehensive list of privacy-sensitive EXIF / GPS / device-identifying tags stripped on share. */
    val SENSITIVE_EXIF_TAGS: List<String> = listOf(
        ExifInterface.TAG_GPS_LATITUDE,
        ExifInterface.TAG_GPS_LATITUDE_REF,
        ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_LONGITUDE_REF,
        ExifInterface.TAG_GPS_ALTITUDE,
        ExifInterface.TAG_GPS_ALTITUDE_REF,
        ExifInterface.TAG_GPS_TIMESTAMP,
        ExifInterface.TAG_GPS_DATESTAMP,
        ExifInterface.TAG_GPS_PROCESSING_METHOD,
        ExifInterface.TAG_GPS_AREA_INFORMATION,
        ExifInterface.TAG_GPS_SPEED,
        ExifInterface.TAG_GPS_SPEED_REF,
        ExifInterface.TAG_GPS_IMG_DIRECTION,
        ExifInterface.TAG_GPS_IMG_DIRECTION_REF,
        ExifInterface.TAG_MAKE,
        ExifInterface.TAG_MODEL,
        ExifInterface.TAG_SOFTWARE,
        ExifInterface.TAG_ARTIST,
        ExifInterface.TAG_COPYRIGHT,
        ExifInterface.TAG_DATETIME,
        ExifInterface.TAG_DATETIME_ORIGINAL,
        ExifInterface.TAG_DATETIME_DIGITIZED,
        ExifInterface.TAG_OFFSET_TIME,
        ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
        ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
        ExifInterface.TAG_SUBSEC_TIME,
        ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
        ExifInterface.TAG_SUBSEC_TIME_DIGITIZED,
        ExifInterface.TAG_BODY_SERIAL_NUMBER,
        ExifInterface.TAG_CAMERA_OWNER_NAME,
        ExifInterface.TAG_LENS_MAKE,
        ExifInterface.TAG_LENS_MODEL,
        ExifInterface.TAG_LENS_SERIAL_NUMBER,
        ExifInterface.TAG_MAKER_NOTE,
        ExifInterface.TAG_USER_COMMENT,
        ExifInterface.TAG_IMAGE_UNIQUE_ID,
        ExifInterface.TAG_IMAGE_DESCRIPTION,
        ExifInterface.TAG_XMP,
    )

    /**
     * Strips all privacy-sensitive EXIF, GPS, device serial, and XMP tags from a JPEG/PNG/WebP
     * file in-place using [ExifInterface], returning the exact number of sensitive tags removed.
     */
    fun stripExifTagsInPlace(file: File): Int {
        val exif = ExifInterface(file)
        var removedCount = 0
        for (tag in SENSITIVE_EXIF_TAGS) {
            if (exif.getAttribute(tag) != null) {
                exif.setAttribute(tag, null)
                removedCount++
            }
        }
        // Clear any residual lat/long attributes unconditionally
        exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE, null)
        exif.setAttribute(ExifInterface.TAG_GPS_LONGITUDE, null)
        exif.saveAttributes()
        return removedCount
    }

    /**
     * Remuxes a video stream from [sourceUri] into [outputFile] using Android's [MediaExtractor]
     * and [MediaMuxer], copying only elementary video/audio tracks while omitting container-level
     * GPS location, device metadata, and custom atoms. Preserves orientation hint if present.
     */
    fun stripVideoMetadataByRemux(
        context: Context,
        sourceUri: Uri,
        outputFile: File,
    ): Boolean {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var complete = false
        return try {
            extractor.setDataSource(context, sourceUri, null)

            val trackCount = extractor.trackCount
            if (trackCount <= 0) return false

            val rotationDegrees = extractVideoRotationDegrees(context, sourceUri)
            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            if (rotationDegrees != 0) {
                muxer.setOrientationHint(rotationDegrees)
            }
            // Deliberately do NOT call muxer.setLocation(...) so GPS atoms are absent.

            val trackMap = HashMap<Int, Int>()
            var maxBufferSize = MUXER_BUFFER_BYTES
            for (i in 0 until trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                    val dstIndex = muxer.addTrack(format)
                    trackMap[i] = dstIndex
                    extractor.selectTrack(i)
                    if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                        val size = format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
                        if (size > maxBufferSize) {
                            maxBufferSize = size.coerceAtMost(8 * 1024 * 1024)
                        }
                    }
                }
            }

            if (trackMap.isEmpty()) return false

            muxer.start()
            muxerStarted = true

            val buffer = ByteBuffer.allocate(maxBufferSize)
            val bufferInfo = MediaCodec.BufferInfo()
            while (true) {
                buffer.clear()
                val sampleSize = extractor.readSampleData(buffer, 0)
                if (sampleSize < 0) break
                check(sampleSize <= buffer.capacity()) { "Video sample exceeds supported buffer size" }
                val srcTrack = extractor.sampleTrackIndex
                val dstTrack = trackMap[srcTrack]
                if (dstTrack != null) {
                    bufferInfo.offset = 0
                    bufferInfo.size = sampleSize
                    bufferInfo.presentationTimeUs = extractor.sampleTime
                    bufferInfo.flags = extractor.sampleFlags
                    muxer.writeSampleData(dstTrack, buffer, bufferInfo)
                }
                extractor.advance()
            }

            muxer.stop()
            muxerStarted = false
            muxer.release()
            muxer = null
            complete = outputFile.exists() && outputFile.length() > 0L
            complete
        } catch (_: Exception) {
            false
        } finally {
            runCatching { extractor.release() }
            muxer?.let { remaining ->
                if (muxerStarted) runCatching { remaining.stop() }
                runCatching { remaining.release() }
            }
            if (!complete) outputFile.delete()
        }
    }

    suspend fun prepareShareFile(
        context: Context,
        sourceUri: Uri?,
        @DrawableRes fallbackRes: Int,
        fileName: String,
        mimeType: String,
        isVideo: Boolean,
        stripExif: Boolean,
    ): SanitizedShareResult = withContext(Dispatchers.IO) {
        val shareDir = File(context.cacheDir, SANITIZED_SHARE_DIR).apply { mkdirs() }
        pruneStaleShares(shareDir)

        val authority = "${context.packageName}.obsidian.shareprovider"
        val safeBase = fileName
            .substringBeforeLast('.')
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .take(40)
            .ifBlank { "obsidian_share" }

        // If sharing from an unlocked Vault URI, stage decrypted bytes privately in shareDir first
        var stagedVaultFile: File? = null
        val effectiveUri: Uri? = if (VaultEncryptedMediaDataSource.isVaultUri(sourceUri?.toString())) {
            val mediaId = sourceUri?.host?.takeIf { it.isNotBlank() }
                ?: sourceUri?.pathSegments?.firstOrNull()
            val store = VaultMediaStore.activeInstanceOrNull()
            if (mediaId == null || store == null || !store.isVaultUnlocked()) {
                return@withContext SanitizedShareResult(
                    shareUri = null,
                    mimeType = "text/plain",
                    strippedMetadata = stripExif,
                    strippedTagCount = 0,
                    summaryMessage = "Unlock Vault before sharing encrypted media",
                )
            }
            val ext = if (isVideo) "mp4" else "jpg"
            val tempStage = File(shareDir, "${safeBase}_vault_stage_${System.currentTimeMillis()}.$ext")
            val decryptedBytes = runCatching {
                FileOutputStream(tempStage).use { out ->
                    store.decryptToOutputStream(mediaId, out)
                }
            }.getOrDefault(-1L)
            if (decryptedBytes <= 0L) {
                tempStage.delete()
                return@withContext SanitizedShareResult(
                    shareUri = null,
                    mimeType = "text/plain",
                    strippedMetadata = stripExif,
                    strippedTagCount = 0,
                    summaryMessage = "Unable to decrypt Vault item for sharing",
                )
            }
            stagedVaultFile = tempStage
            Uri.fromFile(tempStage)
        } else {
            sourceUri
        }

        try {
            // If user opted NOT to strip metadata and we have a direct content:// URI, share directly
            if (!stripExif && effectiveUri != null && effectiveUri.scheme == "content") {
                return@withContext SanitizedShareResult(
                    shareUri = effectiveUri,
                    mimeType = mimeType.ifBlank { if (isVideo) "video/*" else "image/*" },
                    strippedMetadata = false,
                    strippedTagCount = 0,
                    summaryMessage = "Sharing original file with metadata preserved",
                )
            }

            if (!stripExif && stagedVaultFile != null) {
                val providerUri = FileProvider.getUriForFile(context, authority, stagedVaultFile)
                stagedVaultFile = null
                return@withContext SanitizedShareResult(
                    providerUri, mimeType.ifBlank { "application/octet-stream" }, false, 0,
                    "Sharing original media with metadata preserved",
                )
            }

            // Video share path: strip container GPS/metadata via MediaExtractor + MediaMuxer remux
            if (isVideo) {
                if (effectiveUri == null) {
                    return@withContext SanitizedShareResult(
                        shareUri = null,
                        mimeType = "text/plain",
                        strippedMetadata = false,
                        strippedTagCount = 0,
                        summaryMessage = "No local video file available to share",
                    )
                }
                val outVideo = File(shareDir, "${safeBase}_clean_${System.currentTimeMillis()}.mp4")
                val remuxed = stripVideoMetadataByRemux(context, effectiveUri, outVideo)
                if (remuxed) {
                    val providerUri = runCatching {
                        FileProvider.getUriForFile(context, authority, outVideo)
                    }.getOrNull()
                    if (providerUri != null) {
                        return@withContext SanitizedShareResult(
                            shareUri = providerUri,
                            mimeType = "video/mp4",
                            strippedMetadata = true,
                            strippedTagCount = 1,
                            summaryMessage = "Stripped video container GPS & metadata via remux",
                        )
                    }
                }
                outVideo.delete()
                // Fail closed when user requested metadata stripping but container couldn't be remuxed
                return@withContext SanitizedShareResult(
                    shareUri = null,
                    mimeType = "text/plain",
                    strippedMetadata = false,
                    strippedTagCount = 0,
                    summaryMessage = "Blocked share: could not strip metadata from this video format (turn off Strip Metadata to share original)",
                )
            }

            val bitmap = decodeShareBitmap(context, effectiveUri, fallbackRes, mimeType)
                ?: return@withContext SanitizedShareResult(
                    null, "text/plain", false, 0,
                    "Cannot safely prepare image (unsupported, animated, or unreadable file)",
                )
            val preserveAlpha = bitmap.hasAlpha()
            val format = if (preserveAlpha) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
            val extension = if (preserveAlpha) "png" else "jpg"
            val outputMime = if (preserveAlpha) "image/png" else "image/jpeg"
            val outFile = File.createTempFile("${safeBase}_clean_", ".$extension", shareDir)
            var ready = false
            try {
                val encoded = FileOutputStream(outFile).use { bitmap.compress(format, 94, it) }
                if (!encoded || outFile.length() == 0L) {
                    return@withContext SanitizedShareResult(null, "text/plain", false, 0, "Image encoding failed")
                }
                val providerUri = FileProvider.getUriForFile(context, authority, outFile)
                ready = true
                SanitizedShareResult(
                    shareUri = providerUri,
                    mimeType = outputMime,
                    strippedMetadata = stripExif,
                    strippedTagCount = 0, // pixel re-encode, not individual tag removal
                    summaryMessage = "Shared clean $extension copy (up to 4096 px); original unchanged",
                )
            } catch (_: Exception) {
                SanitizedShareResult(null, "text/plain", false, 0, "Unable to prepare share file")
            } finally {
                bitmap.recycle()
                if (!ready) outFile.delete()
            }
        } finally {
            stagedVaultFile?.delete()
        }
    }

    private fun extractVideoRotationDegrees(context: Context, uri: Uri): Int {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull()
                ?.takeIf { it == 0 || it == 90 || it == 180 || it == 270 }
                ?: 0
        } catch (_: Throwable) {
            0
        } finally {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    retriever.close()
                } else {
                    retriever.release()
                }
            }
        }
    }

    private fun openUriInputStream(context: Context, uri: Uri): java.io.InputStream? =
        if (uri.scheme == "file") {
            uri.path?.let { File(it).takeIf { f -> f.exists() }?.inputStream() }
        } else {
            context.contentResolver.openInputStream(uri)
        }

    private fun decodeShareBitmap(
        context: Context,
        sourceUri: Uri?,
        @DrawableRes fallbackRes: Int,
        mimeType: String,
    ): Bitmap? {
        return runCatching {
        if (sourceUri == null) return BitmapFactory.decodeResource(context.resources, fallbackRes)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val source = if (sourceUri.scheme == "file") {
                ImageDecoder.createSource(File(requireNotNull(sourceUri.path)))
            } else {
                ImageDecoder.createSource(context.contentResolver, sourceUri)
            }
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                check(!info.isAnimated) { "Animated image sanitization is unsupported" }
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val longest = maxOf(info.size.width, info.size.height)
                if (longest > 4096) {
                    val scale = 4096.0 / longest
                    decoder.setTargetSize(
                        (info.size.width * scale).toInt().coerceAtLeast(1),
                        (info.size.height * scale).toInt().coerceAtLeast(1),
                    )
                }
            }
        } else {
            // On API 24–27 only JPEG is handled here, to avoid silently flattening animation.
            if (mimeType !in listOf("image/jpeg", "image/jpg")) return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            openUriInputStream(context, sourceUri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val orientation = openUriInputStream(context, sourceUri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } ?: return null
            var sample = 1
            while (bounds.outWidth / sample > 4096 || bounds.outHeight / sample > 4096) sample *= 2
            val decoded = openUriInputStream(context, sourceUri)?.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
            } ?: return null
            val matrix = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.setRotate(90f); matrix.postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
                ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.setRotate(-90f); matrix.postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(270f)
            }
            if (matrix.isIdentity) decoded else try {
                Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            } finally { decoded.recycle() }
        }
        }.getOrNull()
    }

    private fun pruneStaleShares(shareDir: File) {
        val cutoff = System.currentTimeMillis() - STALE_CACHE_TTL_MS
        shareDir.listFiles()?.forEach { file ->
            if (file.lastModified() < cutoff) {
                file.delete()
            }
        }
    }
}
