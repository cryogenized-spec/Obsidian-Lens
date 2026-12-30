package com.obsidianlens.core.mediaindex.db

import com.obsidianlens.core.mediaindex.BundledMediaDrawables
import com.obsidianlens.core.mediaindex.ColorTag
import com.obsidianlens.core.mediaindex.EditAdjustments
import com.obsidianlens.core.mediaindex.MediaFormatBadge
import com.obsidianlens.core.mediaindex.MediaItem
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * Bidirectional mapper between compact SQLite WAL rows ([MediaIndexEntity])
 * and rich UI domain models ([MediaItem]).
 */
object MediaEntityMapper {

    const val MEDIASTORE_ID_PREFIX = "ms_"

    fun entityIdFromDomainId(domainId: String): Long? {
        if (!domainId.startsWith(MEDIASTORE_ID_PREFIX)) return null
        return domainId.removePrefix(MEDIASTORE_ID_PREFIX).toLongOrNull()
    }

    fun domainIdFromEntityId(entityId: Long): String = "$MEDIASTORE_ID_PREFIX$entityId"

    fun parseTags(raw: String): List<String> =
        raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    fun encodeTags(tags: List<String>): String =
        tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(",")

    fun encodeExifJson(
        cameraDevice: String = "Local Device",
        aperture: String = "—",
        shutterSpeed: String = "—",
        iso: String = "—",
        focalLength: String = "—",
        locationName: String = "Local Storage",
        isHdr: Boolean = false,
        dominantColor: ColorTag = ColorTag.SAPPHIRE,
        adjustments: EditAdjustments = EditAdjustments(),
    ): String {
        val json = JSONObject()
        json.put("cam", cameraDevice)
        json.put("f", aperture)
        json.put("ss", shutterSpeed)
        json.put("iso", iso)
        json.put("fl", focalLength)
        json.put("loc", locationName)
        json.put("hdr", isHdr)
        json.put("clr", dominantColor.name)
        json.put("rot", adjustments.rotationDegrees)
        json.put("str", adjustments.straightenDegrees.toDouble())
        json.put("asp", adjustments.aspectLabel)
        json.put("exp", adjustments.exposure.toDouble())
        json.put("con", adjustments.contrast.toDouble())
        json.put("sat", adjustments.saturation.toDouble())
        json.put("wrm", adjustments.warmth.toDouble())
        return json.toString()
    }

    fun updateExifAdjustments(existingExifJson: String, adjustments: EditAdjustments): String {
        val json = runCatching { JSONObject(existingExifJson) }.getOrDefault(JSONObject())
        json.put("rot", adjustments.rotationDegrees)
        json.put("str", adjustments.straightenDegrees.toDouble())
        json.put("asp", adjustments.aspectLabel)
        json.put("exp", adjustments.exposure.toDouble())
        json.put("con", adjustments.contrast.toDouble())
        json.put("sat", adjustments.saturation.toDouble())
        json.put("wrm", adjustments.warmth.toDouble())
        return json.toString()
    }

    fun updateLocalIntelligence(
        existingExifJson: String,
        dHash: Long,
        pHash: Long,
        cropHash: Long,
        dominantColor: ColorTag,
    ): String {
        val json = runCatching { JSONObject(existingExifJson) }.getOrDefault(JSONObject())
        json.put("dhash", dHash.toString())
        json.put("phash", pHash.toString())
        json.put("chash", cropHash.toString())
        json.put("clr", dominantColor.name)
        return json.toString()
    }

    fun hasLocalIntelligence(existingExifJson: String): Boolean {
        val json = runCatching { JSONObject(existingExifJson) }.getOrNull() ?: return false
        return json.has("dhash") && json.has("phash")
    }

    fun toDomain(
        entity: MediaIndexEntity,
        drawables: BundledMediaDrawables,
        nowMillis: Long = System.currentTimeMillis(),
    ): MediaItem {
        val exif = runCatching { JSONObject(entity.exifJson) }.getOrDefault(JSONObject())
        val mimeLower = entity.mimeType.lowercase(Locale.US)
        val nameLower = entity.displayName.lowercase(Locale.US)
        val pathLower = entity.relativePath.lowercase(Locale.US)

        val isVideo = mimeLower.startsWith("video/")
        val isRaw = mimeLower.contains("dng") || mimeLower.contains("raw") ||
            nameLower.endsWith(".dng") || nameLower.endsWith(".cr2") ||
            nameLower.endsWith(".nef") || nameLower.endsWith(".arw")
        val isJxl = mimeLower.contains("jxl") || nameLower.endsWith(".jxl")
        val isAnimated = mimeLower.contains("gif") ||
            nameLower.startsWith("mvimg_")
        val isScreenshot = pathLower.contains("screenshot") || nameLower.contains("screenshot")
        val isHdr = exif.optBoolean("hdr", false)

        val durationSeconds = (entity.duration / 1000L).toInt().coerceAtLeast(0)
        val badge = when {
            isVideo && maxOf(entity.width, entity.height) >= 3840 && minOf(entity.width, entity.height) >= 2160 -> MediaFormatBadge.VIDEO_4K
            isVideo -> MediaFormatBadge.VIDEO_HD
            isRaw -> MediaFormatBadge.RAW
            isJxl -> MediaFormatBadge.JXL
            isAnimated -> MediaFormatBadge.MOTION
            isHdr -> MediaFormatBadge.HDR
            isScreenshot -> MediaFormatBadge.SCREENSHOT
            else -> MediaFormatBadge.NONE
        }

        val isVault = entity.isInVault || entity.uri.startsWith("obsidian-vault://", ignoreCase = true)
        val (sectionKey, sectionSubtitle) = when {
            isVault -> "Encrypted Vault" to "AES-256-GCM"
            entity.isTrashed -> "Recycle Bin" to "DELETED MEDIA"
            else -> computeDateSection(entity.dateTaken, nowMillis, entity.dateModified)
        }

        val sizeMb = entity.sizeBytes / (1024f * 1024f)
        val fileSizeLabel = formatSize(entity.sizeBytes)
        val dimensions = if (entity.width > 0 && entity.height > 0) {
            "${entity.width} × ${entity.height}"
        } else {
            "—"
        }

        val extLabel = entity.displayName.substringAfterLast('.', "").uppercase(Locale.US)
            .ifBlank { mimeLower.substringAfter('/').uppercase(Locale.US).ifBlank { "MEDIA" } }
        val mpLabel = if (entity.width > 0 && entity.height > 0) {
            val mp = (entity.width.toLong() * entity.height.toLong()) / 1_000_000.0
            String.format(Locale.US, "%.1f MP", mp)
        } else {
            null
        }
        val formatSummary = buildList {
            add(extLabel)
            if (isVideo && durationSeconds > 0) {
                add(formatDuration(durationSeconds))
            } else if (mpLabel != null) {
                add(mpLabel)
            }
            if (isRaw) add("RAW") else if (isHdr) add("Ultra HDR")
        }.joinToString(" • ")

        val coordinates = formatLatLon(entity.latLon)
        val fallbackRes = when ((abs(entity.id) % 4L).toInt()) {
            0 -> drawables.coastalCliff
            1 -> drawables.surfAction
            2 -> drawables.neonStreet
            else -> drawables.mountainMist
        }

        val colorTag = runCatching {
            ColorTag.valueOf(exif.optString("clr", ColorTag.SAPPHIRE.name))
        }.getOrDefault(ColorTag.SAPPHIRE)

        val adjustments = EditAdjustments(
            rotationDegrees = exif.optInt("rot", 0),
            straightenDegrees = exif.optDouble("str", 0.0).toFloat(),
            aspectLabel = exif.optString("asp", "FREE"),
            exposure = exif.optDouble("exp", 0.0).toFloat(),
            contrast = exif.optDouble("con", 1.0).toFloat(),
            saturation = exif.optDouble("sat", 1.0).toFloat(),
            warmth = exif.optDouble("wrm", 0.0).toFloat(),
        )

        val normalizedFolder = entity.relativePath
            .trim()
            .ifBlank { "/${entity.bucketName}/" }
            .let { path ->
                val prefixed = if (path.startsWith("/")) path else "/$path"
                if (prefixed.endsWith("/")) prefixed else "$prefixed/"
            }

        val resolvedCity = OfflineGeoNamesIndex.resolveCity(entity.latLon)
            ?: if (parseRawLatLon(entity.latLon) != null) "GPS location" else "Not tagged"

        val parsedLatLon = parseRawLatLon(entity.latLon)
        val dHash = exif.optString("dhash", "").toLongOrNull()
        val pHash = exif.optString("phash", "").toLongOrNull()
        val cropHash = exif.optString("chash", "").toLongOrNull()

        return MediaItem(
            id = domainIdFromEntityId(entity.id),
            title = entity.displayName.substringBeforeLast('.').ifBlank { entity.displayName },
            fileName = entity.displayName,
            folderPath = normalizedFolder,
            albumName = entity.bucketName.ifBlank { "Camera" },
            sectionKey = sectionKey,
            sectionSubtitle = sectionSubtitle,
            timestampLabel = formatTimestamp(entity.dateTaken, entity.dateModified),
            formatSummary = formatSummary,
            fileSizeLabel = fileSizeLabel,
            sizeBytesMb = sizeMb,
            dimensions = dimensions,
            cameraDevice = exif.optString("cam", "").takeUnless { it.isBlank() || it == "Local Device" } ?: "Unknown",
            aperture = exif.optString("f", "—").ifBlank { "—" },
            shutterSpeed = exif.optString("ss", "—").ifBlank { "—" },
            iso = exif.optString("iso", "—").ifBlank { "—" },
            focalLength = exif.optString("fl", "—").ifBlank { "—" },
            locationName = resolvedCity,
            coordinates = coordinates,
            badge = badge,
            isVideo = isVideo,
            videoDurationSeconds = durationSeconds,
            isHdr = isHdr,
            isRaw = isRaw,
            isAnimated = isAnimated,
            isScreenshot = isScreenshot,
            isFavorite = entity.isFavorite,
            isTrashed = entity.isTrashed && !isVault,
            isInVault = isVault,
            tags = parseTags(entity.tags),
            dominantColor = colorTag,
            contentUri = entity.uri,
            fallbackRes = fallbackRes,
            preferLocalRes = false,
            editAdjustments = adjustments,
            bucketId = entity.bucketId,
            mimeType = entity.mimeType,
            dHash = dHash,
            pHash = pHash,
            cropHash = cropHash,
            latitude = parsedLatLon?.first,
            longitude = parsedLatLon?.second,
        )
    }

    private fun parseRawLatLon(latLon: String?): Pair<Double, Double>? {
        if (latLon.isNullOrBlank()) return null
        val parts = latLon.split(',')
        if (parts.size != 2) return null
        val lat = parts[0].trim().toDoubleOrNull() ?: return null
        val lon = parts[1].trim().toDoubleOrNull() ?: return null
        if (lat == 0.0 && lon == 0.0) return null
        return lat to lon
    }

    private const val MIN_VALID_EPOCH_MS = 631_152_000_000L // 1990-01-01
    private const val MAX_VALID_EPOCH_MS = 4_102_444_800_000L // 2100-01-01

    internal fun sanitizeTimestampMs(dateTakenMs: Long, dateModifiedSec: Long = 0L): Long {
        if (dateTakenMs in MIN_VALID_EPOCH_MS..MAX_VALID_EPOCH_MS) return dateTakenMs
        val modifiedMs = dateModifiedSec * 1000L
        if (modifiedMs in MIN_VALID_EPOCH_MS..MAX_VALID_EPOCH_MS) return modifiedMs
        return 0L
    }

    internal fun monthYearScrubberLabel(
        dateTakenMs: Long,
        nowMillis: Long = System.currentTimeMillis(),
    ): String {
        val safeMillis = sanitizeTimestampMs(dateTakenMs)
        if (safeMillis == 0L) return "UNDATED"
        return SimpleDateFormat("MMM yyyy", Locale.US).format(Date(safeMillis)).uppercase(Locale.US)
    }

    internal fun computeDateSection(
        dateTakenMs: Long,
        nowMillis: Long,
        dateModifiedSec: Long = 0L,
    ): Pair<String, String> {
        val safeMillis = sanitizeTimestampMs(dateTakenMs, dateModifiedSec)
        if (safeMillis == 0L) return "Undated" to "NO EXIF DATE"

        val calNow = Calendar.getInstance().apply { timeInMillis = nowMillis }
        val calItem = Calendar.getInstance().apply { timeInMillis = safeMillis }

        val sameYear = calNow.get(Calendar.YEAR) == calItem.get(Calendar.YEAR)
        val dayDiff = calNow.get(Calendar.DAY_OF_YEAR) - calItem.get(Calendar.DAY_OF_YEAR)
        val dateObj = Date(safeMillis)

        return when {
            sameYear && dayDiff == 0 -> {
                val sub = SimpleDateFormat("MMM dd", Locale.US).format(dateObj).uppercase(Locale.US)
                "Today" to sub
            }
            sameYear && dayDiff == 1 -> {
                val sub = SimpleDateFormat("MMM dd", Locale.US).format(dateObj).uppercase(Locale.US)
                "Yesterday" to sub
            }
            else -> {
                val monthYear = SimpleDateFormat("MMM yyyy", Locale.US).format(dateObj)
                val sub = SimpleDateFormat("MMM dd", Locale.US).format(dateObj).uppercase(Locale.US)
                monthYear to sub
            }
        }
    }

    private fun formatTimestamp(epochMs: Long, dateModifiedSec: Long = 0L): String {
        val safeMs = sanitizeTimestampMs(epochMs, dateModifiedSec)
        if (safeMs == 0L) return "Unknown date"
        return SimpleDateFormat("MMM dd • HH:mm", Locale.US).format(Date(safeMs))
    }

    private fun formatSize(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        val gb = mb / 1024.0
        return when {
            gb >= 1.0 -> String.format(Locale.US, "%.2f GB", gb)
            mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
            kb >= 1.0 -> String.format(Locale.US, "%.0f KB", kb)
            else -> "$bytes B"
        }
    }

    private fun formatDuration(seconds: Int): String {
        val mins = seconds / 60
        val secs = seconds % 60
        return String.format(Locale.US, "%d:%02d", mins, secs)
    }

    private fun formatLatLon(latLon: String?): String {
        if (latLon.isNullOrBlank()) return "Not tagged"
        val parts = latLon.split(',')
        if (parts.size != 2) return latLon
        val lat = parts[0].trim().toDoubleOrNull() ?: return latLon
        val lon = parts[1].trim().toDoubleOrNull() ?: return latLon
        val latHem = if (lat >= 0) "N" else "S"
        val lonHem = if (lon >= 0) "E" else "W"
        return String.format(Locale.US, "%.4f° %s, %.4f° %s", abs(lat), latHem, abs(lon), lonHem)
    }
}
