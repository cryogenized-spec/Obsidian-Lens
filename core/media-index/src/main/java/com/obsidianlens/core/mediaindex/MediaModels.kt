package com.obsidianlens.core.mediaindex

import androidx.annotation.DrawableRes

enum class MediaFormatBadge(val label: String) {
    NONE(""),
    RAW("RAW"),
    HDR("HDR"),
    MOTION("MOTION"),
    JXL("JXL"),
    VIDEO_4K("4K 0:42"),
    VIDEO_HD("HD 1:18"),
    SCREENSHOT("PNG"),
}

enum class ColorTag(val displayName: String, val colorHex: Long) {
    SAPPHIRE("Sapphire Blue", 0xFF3B82F6),
    AMETHYST("Amethyst", 0xFFA855F7),
    EMERALD("Emerald", 0xFF10B981),
    AMBER("Amber", 0xFFF59E0B),
    CRIMSON("Crimson", 0xFFEF4444),
}

enum class QuickFilter(val label: String) {
    RAW("RAW"),
    LARGE_VIDEOS("Videos > 100 MB"),
    ULTRA_HDR("Ultra HDR"),
    ANIMATED("Animated"),
    NO_TAG("No Tag"),
}

data class EditAdjustments(
    val rotationDegrees: Int = 0,
    val straightenDegrees: Float = 0f,
    val aspectLabel: String = "FREE",
    val exposure: Float = 0f,
    val contrast: Float = 1f,
    val saturation: Float = 1f,
    val warmth: Float = 0f,
)

data class MediaItem(
    val id: String,
    val title: String,
    val fileName: String,
    val folderPath: String,
    val albumName: String,
    val sectionKey: String,
    val sectionSubtitle: String,
    val timestampLabel: String,
    val formatSummary: String,
    val fileSizeLabel: String,
    val sizeBytesMb: Float,
    val dimensions: String,
    val cameraDevice: String,
    val aperture: String,
    val shutterSpeed: String,
    val iso: String,
    val focalLength: String,
    val locationName: String,
    val coordinates: String,
    val badge: MediaFormatBadge = MediaFormatBadge.NONE,
    val isVideo: Boolean = false,
    val videoDurationSeconds: Int = 0,
    val isHdr: Boolean = false,
    val isRaw: Boolean = false,
    val isAnimated: Boolean = false,
    val isScreenshot: Boolean = false,
    val isFavorite: Boolean = false,
    val isTrashed: Boolean = false,
    val isInVault: Boolean = false,
    val isDuplicateGroupMember: Boolean = false,
    val duplicateGroupId: String? = null,
    val tags: List<String> = emptyList(),
    val dominantColor: ColorTag = ColorTag.SAPPHIRE,
    val remoteUrl: String? = null,
    val contentUri: String? = null,
    @param:DrawableRes val fallbackRes: Int,
    val preferLocalRes: Boolean = true,
    val editAdjustments: EditAdjustments = EditAdjustments(),
    val bucketId: Long = 0L,
    val mimeType: String = "",
    val dHash: Long? = null,
    val pHash: Long? = null,
    val cropHash: Long? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
) {
    /**
     * Resolves numeric (latitude, longitude) either from explicit fields or by parsing
     * formatted DMS/decimal strings like `"29.3282° S, 31.2940° E"` or `"-29.3282,31.2940"`.
     */
    fun resolvedLatLon(): Pair<Double, Double>? {
        if (latitude != null && longitude != null) {
            if (latitude == 0.0 && longitude == 0.0) return null
            return latitude to longitude
        }
        return parseCoordinatesString(coordinates)
    }

    companion object {
        private val HEMISPHERE_REGEX = Regex("""^\s*([+-]?\d+(?:\.\d+)?)\s*°?\s*([NnSsEeWw])?\s*$""")

        fun parseCoordinatesString(raw: String): Pair<Double, Double>? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.equals("Not tagged", ignoreCase = true) ||
                trimmed.equals("Redacted", ignoreCase = true) ||
                trimmed.equals("On-device only", ignoreCase = true)
            ) {
                return null
            }
            val parts = trimmed.split(',')
            if (parts.size != 2) return null
            val latMatch = HEMISPHERE_REGEX.matchEntire(parts[0]) ?: return null
            val lonMatch = HEMISPHERE_REGEX.matchEntire(parts[1]) ?: return null
            var lat = latMatch.groupValues[1].toDoubleOrNull() ?: return null
            var lon = lonMatch.groupValues[1].toDoubleOrNull() ?: return null
            if (latMatch.groupValues[2].equals("S", ignoreCase = true)) lat = -kotlin.math.abs(lat)
            if (lonMatch.groupValues[2].equals("W", ignoreCase = true)) lon = -kotlin.math.abs(lon)
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
            if (lat == 0.0 && lon == 0.0) return null
            return lat to lon
        }
    }
}

data class StorageBreakdownStats(
    val photosBytes: Long = 8_804_682_956L,
    val videosBytes: Long = 5_476_083_302L,
    val rawBytes: Long = 3_435_973_836L,
    val screenshotsBytes: Long = 2_040_109_465L,
    val duplicateCount: Int = 12,
    val duplicateReclaimableBytes: Long = 438_304_768L,
    val isLiveFromDevice: Boolean = false,
) {
    val totalBytes: Long
        get() = (photosBytes + videosBytes + rawBytes + screenshotsBytes).coerceAtLeast(1L)
}

data class AlbumSummary(
    val id: String,
    val title: String,
    val filterKey: String,
    val badge: MediaFormatBadge = MediaFormatBadge.NONE,
    val displayCountOverride: String? = null,
    val coverItem: MediaItem,
)

data class MemoryCardData(
    val id: String,
    val title: String,
    val metricLabel: String,
    val accentHex: Long,
    val targetAlbumKey: String,
    val isCleanupTarget: Boolean = false,
    val remoteUrl: String? = null,
    @param:DrawableRes val fallbackRes: Int,
    val preferLocalRes: Boolean = true,
)

data class BundledMediaDrawables(
    @param:DrawableRes val coastalCliff: Int,
    @param:DrawableRes val surfAction: Int,
    @param:DrawableRes val neonStreet: Int,
    @param:DrawableRes val mountainMist: Int,
)
