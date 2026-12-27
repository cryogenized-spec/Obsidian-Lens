package com.obsidianlens.core.decoders

import java.util.Locale

enum class MediaFormatKind(
    val isRawCamera: Boolean = false,
    val isNonStandardVideoContainer: Boolean = false,
    val displayBadge: String = "",
) {
    AVIF(displayBadge = "AVIF"),
    JXL(displayBadge = "JXL"),
    RAW_DNG(isRawCamera = true, displayBadge = "DNG RAW"),
    RAW_CR2(isRawCamera = true, displayBadge = "CR2 RAW"),
    RAW_CR3(isRawCamera = true, displayBadge = "CR3 RAW"),
    RAW_NEF(isRawCamera = true, displayBadge = "NEF RAW"),
    RAW_ARW(isRawCamera = true, displayBadge = "ARW RAW"),
    RAW_RAF(isRawCamera = true, displayBadge = "RAF RAW"),
    VIDEO_MKV(isNonStandardVideoContainer = true, displayBadge = "MKV"),
    VIDEO_AVI(isNonStandardVideoContainer = true, displayBadge = "AVI"),
    STANDARD_IMAGE(displayBadge = "IMG"),
    STANDARD_VIDEO(displayBadge = "VID"),
    UNKNOWN(displayBadge = ""),
}

/**
 * Pure-Kotlin magic-byte & container sniffer for pluggable decoder dispatch.
 * Inspects the first <= 64 bytes with zero JNI calls so the Coil 3 pipeline and
 * Media3 player can route AVIF, JPEG XL, Camera RAW (DNG/CR2/CR3/NEF/ARW/RAF),
 * and MKV/AVI streams deterministically.
 */
object FormatMagicDetector {

    val RAW_EXTENSIONS: Set<String> = setOf("dng", "cr2", "cr3", "nef", "arw", "raf")
    val NON_STANDARD_VIDEO_EXTENSIONS: Set<String> = setOf("mkv", "avi", "mka", "ts", "m2ts")

    fun detect(
        headerBytes: ByteArray? = null,
        fileName: String? = null,
        mimeType: String? = null,
    ): MediaFormatKind {
        if (headerBytes != null && headerBytes.isNotEmpty()) {
            detectFromBytes(headerBytes, fileName, mimeType)?.let { return it }
        }
        return detectFromMetadata(fileName, mimeType)
    }

    fun detectFromBytes(
        bytes: ByteArray,
        fileName: String? = null,
        mimeType: String? = null,
    ): MediaFormatKind? {
        if (bytes.size >= 2) {
            // JPEG XL raw codestream: 0xFF 0x0A
            if (bytes[0] == 0xFF.toByte() && bytes[1] == 0x0A.toByte()) {
                return MediaFormatKind.JXL
            }
        }

        // JPEG XL ISOBMFF container signature: 00 00 00 0C 4A 58 4C 20 0D 0A 87 0A
        if (bytes.size >= 12 &&
            bytes[0] == 0x00.toByte() &&
            bytes[1] == 0x00.toByte() &&
            bytes[2] == 0x00.toByte() &&
            bytes[3] == 0x0C.toByte() &&
            bytes[4] == 0x4A.toByte() &&
            bytes[5] == 0x58.toByte() &&
            bytes[6] == 0x4C.toByte() &&
            bytes[7] == 0x20.toByte() &&
            bytes[8] == 0x0D.toByte() &&
            bytes[9] == 0x0A.toByte() &&
            bytes[10] == 0x87.toByte() &&
            bytes[11] == 0x0A.toByte()
        ) {
            return MediaFormatKind.JXL
        }

        // Fujifilm RAF: ASCII "FUJIFILMCCD-RAW "
        if (bytes.size >= 15 && asciiEquals(bytes, 0, "FUJIFILMCCD-RAW")) {
            return MediaFormatKind.RAW_RAF
        }

        // Matroska / MKV (EBML header 1A 45 DF A3)
        if (bytes.size >= 4 &&
            bytes[0] == 0x1A.toByte() &&
            bytes[1] == 0x45.toByte() &&
            bytes[2] == 0xDF.toByte() &&
            bytes[3] == 0xA3.toByte()
        ) {
            return MediaFormatKind.VIDEO_MKV
        }

        // AVI container: "RIFF" .... "AVI "
        if (bytes.size >= 12 &&
            asciiEquals(bytes, 0, "RIFF") &&
            asciiEquals(bytes, 8, "AVI ")
        ) {
            return MediaFormatKind.VIDEO_AVI
        }

        // ISOBMFF ftyp box (AVIF, Canon CR3)
        if (bytes.size >= 12 && asciiEquals(bytes, 4, "ftyp")) {
            val majorBrand = String(bytes, 8, 4, Charsets.US_ASCII)
            if (majorBrand == "avif" || majorBrand == "avis") {
                return MediaFormatKind.AVIF
            }
            if (majorBrand == "crx ") {
                return MediaFormatKind.RAW_CR3
            }
            // Check compatible brands inside the ftyp box up to min(bytes.size, 64)
            val boxLimit = minOf(bytes.size, 64)
            var pos = 16
            while (pos + 4 <= boxLimit) {
                val brand = String(bytes, pos, 4, Charsets.US_ASCII)
                if (brand == "avif" || brand == "avis") return MediaFormatKind.AVIF
                if (brand == "crx ") return MediaFormatKind.RAW_CR3
                pos += 4
            }
        }

        // Canon CR2: TIFF little-endian + "CR" marker at bytes 8..9
        if (bytes.size >= 10 &&
            bytes[0] == 0x49.toByte() &&
            bytes[1] == 0x49.toByte() &&
            bytes[2] == 0x2A.toByte() &&
            bytes[3] == 0x00.toByte() &&
            bytes[8] == 'C'.code.toByte() &&
            bytes[9] == 'R'.code.toByte()
        ) {
            return MediaFormatKind.RAW_CR2
        }

        // Generic TIFF header (II 42 or MM 42): disambiguate DNG / NEF / ARW by extension or MIME
        val isTiffLe = bytes.size >= 4 &&
            bytes[0] == 0x49.toByte() && bytes[1] == 0x49.toByte() &&
            bytes[2] == 0x2A.toByte() && bytes[3] == 0x00.toByte()
        val isTiffBe = bytes.size >= 4 &&
            bytes[0] == 0x4D.toByte() && bytes[1] == 0x4D.toByte() &&
            bytes[2] == 0x00.toByte() && bytes[3] == 0x2A.toByte()
        if (isTiffLe || isTiffBe) {
            val metaKind = detectFromMetadata(fileName, mimeType)
            if (metaKind.isRawCamera) return metaKind
        }

        return null
    }

    fun detectFromMetadata(
        fileName: String?,
        mimeType: String?,
    ): MediaFormatKind {
        val ext = fileName
            ?.substringAfterLast('.', missingDelimiterValue = "")
            ?.lowercase(Locale.US)
            .orEmpty()
        val mime = mimeType?.lowercase(Locale.US).orEmpty()

        return when {
            ext == "avif" || ext == "avis" || mime == "image/avif" -> MediaFormatKind.AVIF
            ext == "jxl" || mime == "image/jxl" -> MediaFormatKind.JXL
            ext == "dng" || mime == "image/x-adobe-dng" -> MediaFormatKind.RAW_DNG
            ext == "cr2" || mime == "image/x-canon-cr2" -> MediaFormatKind.RAW_CR2
            ext == "cr3" || mime == "image/x-canon-cr3" -> MediaFormatKind.RAW_CR3
            ext == "nef" || mime == "image/x-nikon-nef" -> MediaFormatKind.RAW_NEF
            ext == "arw" || mime == "image/x-sony-arw" -> MediaFormatKind.RAW_ARW
            ext == "raf" || mime == "image/x-fuji-raf" -> MediaFormatKind.RAW_RAF
            ext == "mkv" || ext == "mka" || mime == "video/x-matroska" -> MediaFormatKind.VIDEO_MKV
            ext == "avi" || mime == "video/x-msvideo" || mime == "video/avi" -> MediaFormatKind.VIDEO_AVI
            mime.startsWith("video/") -> MediaFormatKind.STANDARD_VIDEO
            mime.startsWith("image/") -> MediaFormatKind.STANDARD_IMAGE
            else -> MediaFormatKind.UNKNOWN
        }
    }

    fun isRawExtensionOrMime(fileName: String?, mimeType: String?): Boolean =
        detectFromMetadata(fileName, mimeType).isRawCamera

    private fun asciiEquals(bytes: ByteArray, offset: Int, expected: String): Boolean {
        if (offset + expected.length > bytes.size) return false
        for (i in expected.indices) {
            if (bytes[offset + i].toInt().toChar() != expected[i]) return false
        }
        return true
    }
}
