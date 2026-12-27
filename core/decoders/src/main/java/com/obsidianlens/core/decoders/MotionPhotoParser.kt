package com.obsidianlens.core.decoders

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets

data class MotionPhotoTrailer(
    val videoOffsetBytes: Long,
    val videoLengthBytes: Long,
    val format: String,
)

/**
 * Parses and extracts embedded MP4 video trailers from Google Pixel (MicroVideo V1 / MotionPhoto V2 XMP)
 * and Samsung/OEM Motion Photo containers so Media3 ExoPlayer can play them on press-and-hold.
 */
object MotionPhotoParser {

    private const val HEADER_SCAN_LIMIT = 131_072 // 128 KB XMP header scan window
    private const val CACHE_DIR_NAME = "obsidian_motion_trailers"
    private const val MAX_CACHED_TRAILERS = 12

    private val MICRO_VIDEO_OFFSET_REGEX = Regex("""MicroVideoOffset\s*=\s*"(\d+)"""")
    private val V2_MOTION_LENGTH_REGEX = Regex(
        """Semantic\s*=\s*"MotionPhoto"[^>]*Length\s*=\s*"(\d+)"|Length\s*=\s*"(\d+)"[^>]*Semantic\s*=\s*"MotionPhoto"""",
    )
    private val FTYP_BRANDS = listOf(
        "ftypmp42".toByteArray(StandardCharsets.US_ASCII),
        "ftypisom".toByteArray(StandardCharsets.US_ASCII),
        "ftypmp41".toByteArray(StandardCharsets.US_ASCII),
        "ftypMSNV".toByteArray(StandardCharsets.US_ASCII),
    )

    /**
     * Pure JVM-testable parser inspecting XMP metadata or ISO BMFF `ftyp` header signature.
     */
    fun parseTrailer(
        headerBytes: ByteArray,
        totalFileSize: Long,
        fullBytesForFallback: ByteArray? = null,
    ): MotionPhotoTrailer? {
        if (totalFileSize <= 0L) return null
        val xmpText = String(headerBytes, StandardCharsets.ISO_8859_1)

        // 1. Motion Photo V2 (Container:Directory Semantic="MotionPhoto" Length="...")
        V2_MOTION_LENGTH_REGEX.find(xmpText)?.let { match ->
            val lengthStr = match.groupValues[1].ifEmpty { match.groupValues[2] }
            val length = lengthStr.toLongOrNull()
            if (length != null && length in 1L until totalFileSize) {
                return MotionPhotoTrailer(
                    videoOffsetBytes = totalFileSize - length,
                    videoLengthBytes = length,
                    format = "MotionPhoto V2 (XMP)",
                )
            }
        }

        // 2. Motion Photo V1 (GCamera:MicroVideoOffset="...")
        MICRO_VIDEO_OFFSET_REGEX.find(xmpText)?.let { match ->
            val offsetFromEnd = match.groupValues[1].toLongOrNull()
            if (offsetFromEnd != null && offsetFromEnd in 1L until totalFileSize) {
                return MotionPhotoTrailer(
                    videoOffsetBytes = totalFileSize - offsetFromEnd,
                    videoLengthBytes = offsetFromEnd,
                    format = "MicroVideo V1 (XMP)",
                )
            }
        }

        // 3. Fallback: scan bytes for embedded MP4 `....ftyp` box boundary
        val scanBuffer = fullBytesForFallback ?: headerBytes
        for (brand in FTYP_BRANDS) {
            val idx = indexOfBytes(scanBuffer, brand)
            if (idx >= 4) {
                val boxStart = (idx - 4).toLong()
                val length = totalFileSize - boxStart
                if (length > 16L) {
                    return MotionPhotoTrailer(
                        videoOffsetBytes = boxStart,
                        videoLengthBytes = length,
                        format = "Embedded MP4 (ftyp)",
                    )
                }
            }
        }
        return null
    }

    /**
     * Extracts the embedded MP4 trailer from a local content URI into a bounded temp cache file
     * for instant playback in AndroidX Media3 ExoPlayer. Returns null for standard stills.
     */
    suspend fun extractTrailerToCacheFile(
        context: Context,
        sourceUri: Uri,
    ): File? = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val fileSize = runCatching {
            resolver.openAssetFileDescriptor(sourceUri, "r")?.use { it.length } ?: -1L
        }.getOrDefault(-1L)
        if (fileSize <= 0L) return@withContext null

        val headerBytes = runCatching {
            resolver.openInputStream(sourceUri)?.use { stream ->
                val toRead = minOf(fileSize, HEADER_SCAN_LIMIT.toLong()).toInt()
                val buf = ByteArray(toRead)
                var read = 0
                while (read < toRead) {
                    val count = stream.read(buf, read, toRead - read)
                    if (count <= 0) break
                    read += count
                }
                if (read == buf.size) buf else buf.copyOf(read)
            }
        }.getOrNull() ?: return@withContext null

        val trailer = parseTrailer(headerBytes, fileSize) ?: return@withContext null

        val cacheDir = File(context.cacheDir, CACHE_DIR_NAME).apply { mkdirs() }
        pruneCacheDir(cacheDir)

        val key = "${sourceUri.toString().hashCode()}_${trailer.videoOffsetBytes}_${trailer.videoLengthBytes}"
        val outFile = File(cacheDir, "motion_$key.mp4")
        if (outFile.exists() && outFile.length() == trailer.videoLengthBytes) {
            return@withContext outFile
        }

        val extracted = runCatching {
            resolver.openInputStream(sourceUri)?.use { input ->
                var remainingSkip = trailer.videoOffsetBytes
                while (remainingSkip > 0L) {
                    val skipped = input.skip(remainingSkip)
                    if (skipped <= 0L) {
                        if (input.read() < 0) break
                        remainingSkip--
                    } else {
                        remainingSkip -= skipped
                    }
                }
                FileOutputStream(outFile).use { output ->
                    val buffer = ByteArray(16_384)
                    var remainingCopy = trailer.videoLengthBytes
                    while (remainingCopy > 0L) {
                        val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remainingCopy).toInt())
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        remainingCopy -= read
                    }
                }
                outFile.length() > 0L
            } ?: false
        }.getOrDefault(false)

        if (extracted) outFile else {
            outFile.delete()
            null
        }
    }

    private fun pruneCacheDir(cacheDir: File) {
        val files = cacheDir.listFiles()?.sortedByDescending { it.lastModified() } ?: return
        if (files.size > MAX_CACHED_TRAILERS) {
            files.drop(MAX_CACHED_TRAILERS).forEach { it.delete() }
        }
    }

    private fun indexOfBytes(haystack: ByteArray, needle: ByteArray): Int {
        if (needle.isEmpty() || haystack.size < needle.size) return -1
        outer@ for (i in 0..(haystack.size - needle.size)) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }
}
