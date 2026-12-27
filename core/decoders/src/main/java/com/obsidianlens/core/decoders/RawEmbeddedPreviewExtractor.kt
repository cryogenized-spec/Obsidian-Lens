package com.obsidianlens.core.decoders

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlin.math.min

data class EmbeddedRawPreview(
    val format: MediaFormatKind,
    val jpegBytes: ByteArray,
    val sourceOffset: Int,
    val extractionStrategy: String,
)

/**
 * Fast-path pure-Kotlin embedded JPEG preview extractor for Camera RAW formats:
 * **DNG, CR2, CR3, NEF, ARW, and RAF**.
 *
 * Designed strictly for 120 Hz timeline grid thumbnails and initial full-screen framing
 * with **zero LibRaw JNI overhead**. LibRaw is reserved strictly for full-screen zoom
 * and RAW export via [RawDecoderRouter].
 */
object RawEmbeddedPreviewExtractor {

    /** Cap header/preview scan at 16 MB so 100 MP RAW files never cause heap pressure on the grid. */
    private const val MAX_SCAN_BYTES = 16 * 1024 * 1024
    private const val MIN_VALID_JPEG_BYTES = 16

    fun extractFromBytes(
        rawBytes: ByteArray,
        fileName: String? = null,
        mimeType: String? = null,
    ): EmbeddedRawPreview? {
        if (rawBytes.size < 16) return null
        val detected = FormatMagicDetector.detect(rawBytes, fileName, mimeType)

        // 1. Fujifilm RAF: exact big-endian JPEG offset at bytes 84..87 and length at bytes 88..91
        if (detected == MediaFormatKind.RAW_RAF || isFujifilmRaf(rawBytes)) {
            extractFujifilmRafPreview(rawBytes)?.let { return it }
        }

        // 2. Canon CR3 (ISOBMFF): PRVW / THMB / uuid box traversal
        if (detected == MediaFormatKind.RAW_CR3 || isCanonCr3(rawBytes)) {
            extractCanonCr3Preview(rawBytes)?.let { return it }
        }

        // 3. TIFF-based RAW (DNG, CR2, NEF, ARW): parse IFD0 / SubIFDs for JPEGInterchangeFormat
        if (isTiffHeader(rawBytes)) {
            extractTiffEmbeddedPreview(rawBytes, detected)?.let { return it }
        }

        // 4. Generic bounded SOI (0xFF 0xD8 0xFF) .. EOI (0xFF 0xD9) fallback (largest preview wins)
        return scanLargestEmbeddedJpeg(rawBytes, detected)
    }

    fun extractFromStream(
        stream: InputStream,
        fileName: String? = null,
        mimeType: String? = null,
        maxReadBytes: Int = MAX_SCAN_BYTES,
    ): EmbeddedRawPreview? {
        val bounded = readBounded(stream, maxReadBytes)
        return extractFromBytes(bounded, fileName, mimeType)
    }

    fun decodePreviewBitmap(
        context: Context,
        uri: Uri,
        fileName: String? = null,
        mimeType: String? = null,
        maxDimensionPx: Int = 512,
    ): Bitmap? {
        val preview = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                extractFromStream(input, fileName, mimeType)
            }
        }.getOrNull() ?: return null

        return decodeSampledJpeg(preview.jpegBytes, maxDimensionPx)
    }

    fun decodeSampledJpeg(jpegBytes: ByteArray, maxDimensionPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        val target = maxDimensionPx.coerceAtLeast(64)
        while (bounds.outWidth / sample > target * 2 || bounds.outHeight / sample > target * 2) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, opts)
    }

    private fun extractFujifilmRafPreview(bytes: ByteArray): EmbeddedRawPreview? {
        if (bytes.size < 92) return null
        val jpegOffset = readUInt32Be(bytes, 84)
        val jpegLength = readUInt32Be(bytes, 88)
        if (jpegOffset <= 0 || jpegLength < MIN_VALID_JPEG_BYTES) return null
        val end = jpegOffset.toLong() + jpegLength.toLong()
        if (end > bytes.size.toLong()) return null
        if (!startsWithJpegSoi(bytes, jpegOffset)) return null

        return EmbeddedRawPreview(
            format = MediaFormatKind.RAW_RAF,
            jpegBytes = bytes.copyOfRange(jpegOffset, jpegOffset + jpegLength),
            sourceOffset = jpegOffset,
            extractionStrategy = "RAF header offset[84..91]",
        )
    }

    private fun extractCanonCr3Preview(bytes: ByteArray): EmbeddedRawPreview? {
        var bestPreview: EmbeddedRawPreview? = null
        val containerBoxes = setOf("moov", "trak", "mdia", "minf", "stbl", "uuid", "meta")

        fun walkBoxes(start: Int, limit: Int, depth: Int) {
            if (depth > 6) return
            var pos = start
            while (pos + 8 <= limit) {
                val boxSize = readUInt32Be(bytes, pos)
                val boxType = String(bytes, pos + 4, 4, Charsets.US_ASCII)
                val actualSize = if (boxSize == 0) limit - pos else boxSize
                if (actualSize < 8 || pos.toLong() + actualSize.toLong() > limit.toLong()) break

                val payloadStart = pos + 8
                val boxEnd = pos + actualSize

                if (boxType == "PRVW" || boxType == "THMB") {
                    val jpegInBox = findFirstJpegInRange(bytes, payloadStart, boxEnd)
                    if (jpegInBox != null && (bestPreview == null || jpegInBox.size > bestPreview!!.jpegBytes.size)) {
                        bestPreview = EmbeddedRawPreview(
                            format = MediaFormatKind.RAW_CR3,
                            jpegBytes = jpegInBox,
                            sourceOffset = payloadStart,
                            extractionStrategy = "CR3 ISOBMFF $boxType box",
                        )
                    }
                } else if (boxType in containerBoxes) {
                    val childStart = when (boxType) {
                        "uuid" -> (payloadStart + 16).coerceAtMost(boxEnd)
                        "meta" -> (payloadStart + 4).coerceAtMost(boxEnd)
                        else -> payloadStart
                    }
                    // Canon UUID box often contains PRVW/THMB directly or raw JPEG preview
                    if (boxType == "uuid") {
                        walkBoxes(childStart, boxEnd, depth + 1)
                        val directJpeg = findFirstJpegInRange(bytes, childStart, boxEnd)
                        if (directJpeg != null && (bestPreview == null || directJpeg.size > bestPreview!!.jpegBytes.size)) {
                            bestPreview = EmbeddedRawPreview(
                                format = MediaFormatKind.RAW_CR3,
                                jpegBytes = directJpeg,
                                sourceOffset = childStart,
                                extractionStrategy = "CR3 ISOBMFF uuid preview",
                            )
                        }
                    } else {
                        walkBoxes(childStart, boxEnd, depth + 1)
                    }
                }
                pos = boxEnd
            }
        }

        walkBoxes(0, bytes.size, 0)
        return bestPreview
    }

    private fun extractTiffEmbeddedPreview(
        bytes: ByteArray,
        detected: MediaFormatKind,
    ): EmbeddedRawPreview? {
        if (bytes.size < 8) return null
        val littleEndian = bytes[0] == 0x49.toByte() && bytes[1] == 0x49.toByte()
        val firstIfdOffset = readUInt32(bytes, 4, littleEndian)
        if (firstIfdOffset <= 0 || firstIfdOffset >= bytes.size) return null

        var bestOffset = -1
        var bestLength = -1
        var bestTag = ""
        val visited = HashSet<Int>()
        val queue = ArrayDeque<Int>()
        queue.add(firstIfdOffset)

        var safetySteps = 0
        while (queue.isNotEmpty() && safetySteps < 24) {
            safetySteps++
            val ifdOffset = queue.removeFirst()
            if (ifdOffset <= 0 || ifdOffset + 2 > bytes.size || !visited.add(ifdOffset)) continue

            val entryCount = readUInt16(bytes, ifdOffset, littleEndian)
            val entriesStart = ifdOffset + 2
            val entriesEnd = entriesStart + entryCount * 12
            if (entryCount <= 0 || entriesEnd + 4 > bytes.size) continue

            var jpegOffset = -1
            var jpegLength = -1
            var stripOffset = -1
            var stripLength = -1

            for (i in 0 until entryCount) {
                val entryPos = entriesStart + i * 12
                val tag = readUInt16(bytes, entryPos, littleEndian)
                val type = readUInt16(bytes, entryPos + 2, littleEndian)
                val count = readUInt32(bytes, entryPos + 4, littleEndian)
                val valueOrOffset = readUInt32(bytes, entryPos + 8, littleEndian)

                when (tag) {
                    0x0201 -> jpegOffset = valueOrOffset // JPEGInterchangeFormat
                    0x0202 -> jpegLength = valueOrOffset // JPEGInterchangeFormatLength
                    0x0111 -> if (count == 1) stripOffset = valueOrOffset // StripOffsets
                    0x0117 -> if (count == 1) stripLength = valueOrOffset // StripByteCounts
                    0x014A -> { // SubIFDs
                        if (count == 1) {
                            queue.add(valueOrOffset)
                        } else if (count in 2..8 && (type == 4 || type == 13)) {
                            for (subIdx in 0 until count) {
                                val ptr = valueOrOffset + subIdx * 4
                                if (ptr + 4 <= bytes.size) {
                                    queue.add(readUInt32(bytes, ptr, littleEndian))
                                }
                            }
                        }
                    }
                    0x8769 -> queue.add(valueOrOffset) // ExifIFD
                }
            }

            fun considerCandidate(off: Int, len: Int, label: String) {
                if (off <= 0 || len < MIN_VALID_JPEG_BYTES) return
                if (off.toLong() + len.toLong() > bytes.size.toLong()) return
                if (!startsWithJpegSoi(bytes, off)) return
                if (len > bestLength) {
                    bestOffset = off
                    bestLength = len
                    bestTag = label
                }
            }

            considerCandidate(jpegOffset, jpegLength, "TIFF IFD JPEGInterchangeFormat")
            considerCandidate(stripOffset, stripLength, "TIFF IFD StripOffsets JPEG")

            val nextIfd = readUInt32(bytes, entriesEnd, littleEndian)
            if (nextIfd > 0 && nextIfd < bytes.size) {
                queue.add(nextIfd)
            }
        }

        if (bestOffset >= 0 && bestLength >= MIN_VALID_JPEG_BYTES) {
            return EmbeddedRawPreview(
                format = if (detected.isRawCamera) detected else MediaFormatKind.RAW_DNG,
                jpegBytes = bytes.copyOfRange(bestOffset, bestOffset + bestLength),
                sourceOffset = bestOffset,
                extractionStrategy = bestTag,
            )
        }
        return null
    }

    private fun scanLargestEmbeddedJpeg(
        bytes: ByteArray,
        detected: MediaFormatKind,
    ): EmbeddedRawPreview? {
        var bestStart = -1
        var bestEnd = -1
        var pos = 0
        val limit = bytes.size - 3
        while (pos < limit) {
            if (startsWithJpegSoi(bytes, pos)) {
                val eoi = findJpegEoi(bytes, pos + 2, bytes.size)
                if (eoi > pos + MIN_VALID_JPEG_BYTES) {
                    val length = eoi - pos
                    if (length > (bestEnd - bestStart)) {
                        bestStart = pos
                        bestEnd = eoi
                    }
                    pos = eoi
                    continue
                }
            }
            pos++
        }
        if (bestStart >= 0 && bestEnd > bestStart) {
            return EmbeddedRawPreview(
                format = detected,
                jpegBytes = bytes.copyOfRange(bestStart, bestEnd),
                sourceOffset = bestStart,
                extractionStrategy = "Bounded SOI..EOI embedded JPEG scan",
            )
        }
        return null
    }

    private fun findFirstJpegInRange(bytes: ByteArray, start: Int, end: Int): ByteArray? {
        val safeEnd = min(end, bytes.size)
        var pos = start.coerceAtLeast(0)
        while (pos + 3 < safeEnd) {
            if (startsWithJpegSoi(bytes, pos)) {
                val eoi = findJpegEoi(bytes, pos + 2, safeEnd)
                if (eoi > pos + MIN_VALID_JPEG_BYTES) {
                    return bytes.copyOfRange(pos, eoi)
                }
            }
            pos++
        }
        return null
    }

    private fun findJpegEoi(bytes: ByteArray, start: Int, end: Int): Int {
        var i = start
        while (i + 1 < end) {
            if (bytes[i] == 0xFF.toByte() && bytes[i + 1] == 0xD9.toByte()) {
                return i + 2
            }
            i++
        }
        return -1
    }

    private fun startsWithJpegSoi(bytes: ByteArray, offset: Int): Boolean {
        if (offset < 0 || offset + 3 >= bytes.size) return false
        return bytes[offset] == 0xFF.toByte() &&
            bytes[offset + 1] == 0xD8.toByte() &&
            bytes[offset + 2] == 0xFF.toByte()
    }

    private fun isFujifilmRaf(bytes: ByteArray): Boolean {
        if (bytes.size < 15) return false
        val sig = "FUJIFILMCCD-RAW"
        for (i in sig.indices) {
            if (bytes[i].toInt().toChar() != sig[i]) return false
        }
        return true
    }

    private fun isCanonCr3(bytes: ByteArray): Boolean =
        bytes.size >= 12 &&
            bytes[4] == 'f'.code.toByte() &&
            bytes[5] == 't'.code.toByte() &&
            bytes[6] == 'y'.code.toByte() &&
            bytes[7] == 'p'.code.toByte() &&
            bytes[8] == 'c'.code.toByte() &&
            bytes[9] == 'r'.code.toByte() &&
            bytes[10] == 'x'.code.toByte()

    private fun isTiffHeader(bytes: ByteArray): Boolean {
        if (bytes.size < 4) return false
        val le = bytes[0] == 0x49.toByte() && bytes[1] == 0x49.toByte() &&
            bytes[2] == 0x2A.toByte() && bytes[3] == 0x00.toByte()
        val be = bytes[0] == 0x4D.toByte() && bytes[1] == 0x4D.toByte() &&
            bytes[2] == 0x00.toByte() && bytes[3] == 0x2A.toByte()
        return le || be
    }

    private fun readBounded(stream: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream(min(65_536, maxBytes))
        val buffer = ByteArray(16_384)
        var total = 0
        while (total < maxBytes) {
            val toRead = min(buffer.size, maxBytes - total)
            val n = stream.read(buffer, 0, toRead)
            if (n <= 0) break
            out.write(buffer, 0, n)
            total += n
        }
        return out.toByteArray()
    }

    private fun readUInt16(bytes: ByteArray, offset: Int, littleEndian: Boolean): Int {
        val b0 = bytes[offset].toInt() and 0xFF
        val b1 = bytes[offset + 1].toInt() and 0xFF
        return if (littleEndian) (b1 shl 8) or b0 else (b0 shl 8) or b1
    }

    private fun readUInt32(bytes: ByteArray, offset: Int, littleEndian: Boolean): Int {
        val b0 = bytes[offset].toInt() and 0xFF
        val b1 = bytes[offset + 1].toInt() and 0xFF
        val b2 = bytes[offset + 2].toInt() and 0xFF
        val b3 = bytes[offset + 3].toInt() and 0xFF
        return if (littleEndian) {
            (b3 shl 24) or (b2 shl 16) or (b1 shl 8) or b0
        } else {
            (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
        }
    }

    private fun readUInt32Be(bytes: ByteArray, offset: Int): Int =
        readUInt32(bytes, offset, littleEndian = false)
}
