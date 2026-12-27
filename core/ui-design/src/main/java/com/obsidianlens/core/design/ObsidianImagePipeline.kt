package com.obsidianlens.core.design

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri as AndroidUri
import android.os.Build
import coil3.ImageLoader
import coil3.Uri as CoilUri
import coil3.asImage
import coil3.decode.DataSource
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.memory.MemoryCache
import coil3.request.Options
import coil3.request.crossfade
import coil3.size.Precision
import coil3.size.pxOrElse
import coil3.svg.SvgDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Centralized Coil 3 thumbnail pipeline tuned for 120 Hz local gallery scrolling:
 * - Automatic view-size downsampling via [Precision.INEXACT] (~0.5 MB vs ~48 MB un-sampled)
 * - 25% heap [MemoryCache]
 * - Bounded 384 MB LRU [DiskCache] (within 250–500 MB budget)
 * - Lightweight [VideoFrameThumbnailFetcher] backed by [MediaMetadataRetriever]
 * - Cooperative coroutine cancellation for off-screen tiles during rapid flings
 */
object ObsidianImagePipeline {

    const val MEMORY_CACHE_HEAP_FRACTION: Double = 0.25
    const val DISK_CACHE_MAX_BYTES: Long = 384L * 1024L * 1024L // 384 MB LRU disk cache
    const val DISK_CACHE_DIR_NAME: String = "obsidian_coil3_thumbnails"

    fun createImageLoader(
        context: Context,
        extraComponents: coil3.ComponentRegistry.Builder.() -> Unit = {},
    ): ImageLoader {
        val appContext = context.applicationContext
        val cacheDir = File(appContext.cacheDir, DISK_CACHE_DIR_NAME)
        return ImageLoader.Builder(appContext)
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(appContext, MEMORY_CACHE_HEAP_FRACTION)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir)
                    .maxSizeBytes(DISK_CACHE_MAX_BYTES)
                    .build()
            }
            .components {
                extraComponents()
                add(PluggableFormatCoilDecoder.Factory())
                add(SvgDecoder.Factory())
                add(VideoFrameThumbnailFetcher.Factory(appContext))
            }
            .precision(Precision.INEXACT)
            .crossfade(false)
            .build()
    }
}

/**
 * Lightweight, dependency-free Coil 3 [Fetcher] that extracts scaled keyframes for local
 * video URIs using Android's [MediaMetadataRetriever]. Respects structured concurrency
 * cancellation when tiles scroll off-screen.
 */
class VideoFrameThumbnailFetcher(
    private val appContext: Context,
    private val videoUri: AndroidUri,
    private val options: Options,
) : Fetcher {

    override suspend fun fetch(): FetchResult = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()

        val dstWidth = options.size.width.pxOrElse { DEFAULT_THUMB_PX }.coerceIn(64, MAX_THUMB_PX)
        val dstHeight = options.size.height.pxOrElse { DEFAULT_THUMB_PX }.coerceIn(64, MAX_THUMB_PX)

        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(appContext, videoUri)
            currentCoroutineContext().ensureActive()

            val frame = extractScaledFrame(retriever, dstWidth, dstHeight)
                ?: throw IllegalStateException("Unable to extract video keyframe for $videoUri")

            currentCoroutineContext().ensureActive()
            ImageFetchResult(
                image = frame.asImage(),
                isSampled = true,
                dataSource = DataSource.DISK,
            )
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

    private fun extractScaledFrame(
        retriever: MediaMetadataRetriever,
        dstWidth: Int,
        dstHeight: Int,
    ): Bitmap? {
        val targetTimesUs = longArrayOf(PRIMARY_FRAME_TIME_US, 0L)
        for (timeUs in targetTimesUs) {
            val bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(
                    timeUs,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    dstWidth,
                    dstHeight,
                )
            } else {
                retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { raw ->
                    scaleDownIfNeeded(raw, dstWidth, dstHeight)
                }
            }
            if (bitmap != null) return bitmap
        }
        return null
    }

    private fun scaleDownIfNeeded(source: Bitmap, maxW: Int, maxH: Int): Bitmap {
        if (source.width <= maxW && source.height <= maxH) return source
        val scale = minOf(maxW.toFloat() / source.width, maxH.toFloat() / source.height)
        val targetW = (source.width * scale).toInt().coerceAtLeast(1)
        val targetH = (source.height * scale).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(source, targetW, targetH, true)
        if (scaled !== source) {
            source.recycle()
        }
        return scaled
    }

    class Factory(private val appContext: Context) : Fetcher.Factory<CoilUri> {

        override fun create(
            data: CoilUri,
            options: Options,
            imageLoader: ImageLoader,
        ): Fetcher? {
            val scheme = data.scheme?.lowercase(Locale.US)
            if (scheme != "content" && scheme != "file") return null

            val raw = data.toString()
            val androidUri = AndroidUri.parse(raw)
            if (!isVideoUri(appContext, androidUri, raw)) return null

            return VideoFrameThumbnailFetcher(appContext, androidUri, options)
        }
    }

    companion object {
        private const val PRIMARY_FRAME_TIME_US = 1_000_000L // 1 second into clip
        private const val DEFAULT_THUMB_PX = 360
        private const val MAX_THUMB_PX = 720

        private val VIDEO_EXTENSIONS = setOf(
            ".mp4", ".mkv", ".webm", ".mov", ".m4v", ".3gp", ".avi", ".ts",
        )

        internal fun isVideoUri(context: Context, uri: AndroidUri, raw: String): Boolean {
            val lower = raw.lowercase(Locale.US)
            if (lower.contains("/video/media/")) return true
            if (VIDEO_EXTENSIONS.any { lower.endsWith(it) }) return true
            val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
            return mime?.startsWith("video/", ignoreCase = true) == true
        }
    }
}
