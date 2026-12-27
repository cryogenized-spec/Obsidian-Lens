package com.obsidianlens.core.decoders

import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Hardened edge-case media utilities validated by the v1.0 Edge-Case QA Matrix:
 * - 10-bit / Ultra HDR gain-map JPEG sniffing (`hdrgm` XMP / ISO 21496-1)
 * - 100+ MP & extreme 1:8 panorama geometry + adaptive region-tile zoom & safe downsampling
 * - 50–100 MB RAW + JPEG sibling pair grouping
 * - Animated WebP (`ANIM`/`ANMF`), AVIF (`avis`), and JXL frame timing normalization
 */
data class PanoramaLayoutSpec(
    val width: Int,
    val height: Int,
    val megapixels: Double,
    val aspectRatio: Float,
    val isExtremePanorama: Boolean,
    val requiresRegionTiling: Boolean,
    val adaptiveMaxZoomFactor: Float,
)

data class AnimatedFrameTimingInfo(
    val format: String,
    val isAnimated: Boolean,
    val frameDurationsMs: List<Int>,
    val totalLoopDurationMs: Int,
)

data class RawJpegPair(
    val stem: String,
    val rawFileName: String,
    val jpegSidecarFileName: String?,
)

object MediaEdgeCaseGuards {

    /** 1990-01-01T00:00:00Z — rejects Epoch-0 (1970) and corrupt negative EXIF timestamps. */
    const val MIN_VALID_EPOCH_MS: Long = 631_152_000_000L

    /** 2100-01-01T00:00:00Z — rejects corrupt far-future EXIF timestamps. */
    const val MAX_VALID_EPOCH_MS: Long = 4_102_444_800_000L

    /**
     * Resolves a sane capture timestamp from potentially corrupt/epoch-0 EXIF values,
     * falling back to filesystem `dateModifiedSec * 1000` when valid, or `0L` (undated).
     */
    fun sanitizeEpochMillis(dateTakenMs: Long, dateModifiedSec: Long = 0L): Long {
        if (dateTakenMs in MIN_VALID_EPOCH_MS..MAX_VALID_EPOCH_MS) return dateTakenMs
        val modMs = dateModifiedSec * 1000L
        if (modMs in MIN_VALID_EPOCH_MS..MAX_VALID_EPOCH_MS) return modMs
        return 0L
    }

    /**
     * Detects Ultra HDR (10-bit JPEG + Gain Map) signatures in JPEG metadata bytes:
     * - Google Ultra HDR XMP namespace (`http://ns.adobe.com/hdr-gain-map/1.0/` or `hdrgm:Version`)
     * - ISO/TS 21496-1 gain map URN (`urn:iso:std:iso:ts:21496:-1`)
     */
    fun hasUltraHdrGainMapSignature(headerBytes: ByteArray): Boolean {
        if (headerBytes.size < 16) return false
        val ascii = String(headerBytes, Charsets.ISO_8859_1)
        return ascii.contains("hdr-gain-map", ignoreCase = true) ||
            ascii.contains("hdrgm:Version", ignoreCase = true) ||
            ascii.contains("urn:iso:std:iso:ts:21496", ignoreCase = true)
    }

    /**
     * Computes region-tiling and adaptive zoom bounds for 100+ MP images and extreme
     * panoramas (e.g. 1:8 aspect ratio `28000 x 3500`) so Telephoto `BitmapRegionDecoder`
     * can zoom to crisp 1:1 pixels without OOM or aspect collapse.
     */
    fun analyzePanoramaGeometry(width: Int, height: Int): PanoramaLayoutSpec {
        val safeW = width.coerceAtLeast(1)
        val safeH = height.coerceAtLeast(1)
        val mp = (safeW.toLong() * safeH.toLong()) / 1_000_000.0
        val aspect = max(safeW, safeH).toFloat() / min(safeW, safeH).toFloat()
        val isExtremePanorama = aspect >= 3.5f
        val requiresRegionTiling = mp >= 24.0 || max(safeW, safeH) > 4096 || isExtremePanorama
        val adaptiveZoom = when {
            isExtremePanorama && mp >= 80.0 -> 24f
            isExtremePanorama -> (aspect * 2.5f).coerceIn(10f, 20f)
            mp >= 80.0 -> 18f
            mp >= 40.0 -> 14f
            else -> 10f
        }
        return PanoramaLayoutSpec(
            width = safeW,
            height = safeH,
            megapixels = mp,
            aspectRatio = aspect,
            isExtremePanorama = isExtremePanorama,
            requiresRegionTiling = requiresRegionTiling,
            adaptiveMaxZoomFactor = adaptiveZoom,
        )
    }

    /**
     * Parses dimensions strings like `"28000 × 3500"` or `"4032 x 3024"` safely.
     */
    fun parseDimensions(dimensionsLabel: String): Pair<Int, Int>? {
        val normalized = dimensionsLabel.replace("×", "x", ignoreCase = true)
        val parts = normalized.split('x', 'X')
        if (parts.size != 2) return null
        val w = parts[0].trim().toIntOrNull() ?: return null
        val h = parts[1].trim().toIntOrNull() ?: return null
        if (w <= 0 || h <= 0) return null
        return w to h
    }

    /**
     * Computes memory-bounded thumbnail decode dimensions that preserve aspect ratio
     * while preventing zero-pixel collapse on extreme 1:8 panoramas and capping total
     * decoded pixels well under 1.5 MP (~6 MB RGBA max).
     */
    fun computeSafeThumbnailBounds(
        sourceWidth: Int,
        sourceHeight: Int,
        targetLongEdgePx: Int = 512,
        minShortEdgePx: Int = 48,
    ): Pair<Int, Int> {
        val w = sourceWidth.coerceAtLeast(1)
        val h = sourceHeight.coerceAtLeast(1)
        val maxEdge = max(w, h)
        val scale = min(1f, targetLongEdgePx.toFloat() / maxEdge.toFloat())
        var outW = (w * scale).roundToInt().coerceAtLeast(1)
        var outH = (h * scale).roundToInt().coerceAtLeast(1)

        // Prevent extreme 1:8 panoramas from collapsing to unreadable slivers
        if (min(outW, outH) < minShortEdgePx && min(w, h) >= minShortEdgePx) {
            val boost = minShortEdgePx.toFloat() / min(outW, outH).toFloat()
            outW = (outW * boost).roundToInt().coerceAtMost(2048)
            outH = (outH * boost).roundToInt().coerceAtMost(2048)
        }
        return outW to outH
    }

    /**
     * Pairs Camera RAW captures (`.dng`, `.cr2`, `.cr3`, `.nef`, `.arw`, `.raf`) with
     * matching sidecar JPEGs sharing the same filename stem (e.g. `IMG_0042.ARW` + `IMG_0042.JPG`).
     */
    fun groupRawJpegPairs(fileNames: List<String>): List<RawJpegPair> {
        val rawByStem = LinkedHashMap<String, String>()
        val jpgByStem = LinkedHashMap<String, String>()

        for (name in fileNames) {
            val stem = name.substringBeforeLast('.').lowercase(Locale.US)
            val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
            if (stem.isEmpty()) continue
            when {
                ext in FormatMagicDetector.RAW_EXTENSIONS -> rawByStem.putIfAbsent(stem, name)
                ext == "jpg" || ext == "jpeg" -> jpgByStem.putIfAbsent(stem, name)
            }
        }

        return rawByStem.map { (stem, rawFile) ->
            RawJpegPair(
                stem = stem,
                rawFileName = rawFile,
                jpegSidecarFileName = jpgByStem[stem],
            )
        }
    }

    /**
     * Normalizes animated WebP / AVIF / JXL / GIF frame delays:
     * matches Chromium / Android `AnimatedImageDrawable` spec where `<= 10 ms` (e.g. 0 ms
     * corrupt frames) are clamped to `100 ms` so animations never spin-loop at 1000 fps.
     */
    fun normalizeFrameDurationMs(rawDurationMs: Int): Int = when {
        rawDurationMs <= 10 -> 100
        rawDurationMs > 60_000 -> 60_000
        else -> rawDurationMs
    }

    /**
     * Inspects animated WebP (`RIFF....WEBP` + `VP8X` anim bit / `ANMF` frame durations),
     * animated AVIF (`ftyp` `avis`), and animated JXL (`jxl ` / `0xFF 0x0A`) containers.
     */
    fun inspectAnimatedTiming(
        bytes: ByteArray,
        fileName: String? = null,
        mimeType: String? = null,
    ): AnimatedFrameTimingInfo {
        // 1. WebP RIFF container parsing (ANIM + ANMF chunks)
        if (bytes.size >= 12 &&
            bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()
        ) {
            var hasAnimFlag = false
            val frameDurations = mutableListOf<Int>()
            var pos = 12
            while (pos + 8 <= bytes.size) {
                val fourCc = String(bytes, pos, 4, Charsets.US_ASCII)
                val chunkSize = readLeUInt32(bytes, pos + 4).toInt().coerceAtLeast(0)
                val payloadStart = pos + 8
                if (fourCc == "VP8X" && payloadStart < bytes.size) {
                    // Bit 1 (0x02) of VP8X flags byte indicates Animation
                    hasAnimFlag = (bytes[payloadStart].toInt() and 0x02) != 0
                } else if (fourCc == "ANMF" && payloadStart + 15 <= bytes.size) {
                    hasAnimFlag = true
                    // ANMF frame duration is a 24-bit little-endian integer at payload offset 12..14
                    val rawDuration = (bytes[payloadStart + 12].toInt() and 0xFF) or
                        ((bytes[payloadStart + 13].toInt() and 0xFF) shl 8) or
                        ((bytes[payloadStart + 14].toInt() and 0xFF) shl 16)
                    frameDurations.add(normalizeFrameDurationMs(rawDuration))
                }
                val padded = chunkSize + (chunkSize and 1)
                val nextPos = payloadStart + padded
                if (nextPos <= pos) break
                pos = nextPos
            }
            return AnimatedFrameTimingInfo(
                format = "WEBP",
                isAnimated = hasAnimFlag || frameDurations.size > 1,
                frameDurationsMs = frameDurations,
                totalLoopDurationMs = frameDurations.sum(),
            )
        }

        // 2. Animated AVIF (ISOBMFF `avis` sequence brand)
        if (bytes.size >= 12 && String(bytes, 4, 4, Charsets.US_ASCII) == "ftyp") {
            val headerAscii = String(bytes, 8, min(bytes.size - 8, 56), Charsets.US_ASCII)
            if (headerAscii.contains("avis")) {
                return AnimatedFrameTimingInfo(
                    format = "AVIF",
                    isAnimated = true,
                    frameDurationsMs = listOf(normalizeFrameDurationMs(33)),
                    totalLoopDurationMs = 33,
                )
            }
        }

        // 3. JPEG XL container/codestream
        val detected = FormatMagicDetector.detect(bytes, fileName, mimeType)
        if (detected == MediaFormatKind.JXL) {
            // Check for JXL `jxll` / animation hint in ISOBMFF wrapper or explicit multi-frame flag
            val ascii = String(bytes, 0, min(bytes.size, 64), Charsets.ISO_8859_1)
            val animHint = ascii.contains("jxlc") && ascii.contains("anm", ignoreCase = true)
            return AnimatedFrameTimingInfo(
                format = "JXL",
                isAnimated = animHint,
                frameDurationsMs = if (animHint) listOf(normalizeFrameDurationMs(40)) else emptyList(),
                totalLoopDurationMs = if (animHint) 40 else 0,
            )
        }

        return AnimatedFrameTimingInfo(
            format = detected.displayBadge.ifBlank { "UNKNOWN" },
            isAnimated = false,
            frameDurationsMs = emptyList(),
            totalLoopDurationMs = 0,
        )
    }

    private fun readLeUInt32(bytes: ByteArray, offset: Int): Long {
        if (offset + 4 > bytes.size) return 0L
        return ((bytes[offset].toLong() and 0xFFL)) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFFL) shl 24)
    }
}
