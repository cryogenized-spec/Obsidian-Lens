package com.example

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.os.Build
import coil3.ImageLoader
import coil3.Uri as CoilUri
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.request.Options
import coil3.size.pxOrElse
import com.obsidianlens.core.cryptovault.ChunkedAeadRandomAccessReader
import com.obsidianlens.core.cryptovault.VaultEncryptedMediaDataSource
import com.obsidianlens.core.cryptovault.VaultMediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Coil 3 [Fetcher] for `obsidian-vault://<mediaId>` URIs.
 *
 * Strictly decrypts Vault images and video keyframes directly from chunked `.obsv` AEAD
 * files via [VaultMediaStore] while the Vault is unlocked:
 * - Fails closed when the Vault is locked (never reads an original unencrypted MediaStore URI).
 * - Never writes decrypted plaintext bytes to any disk cache.
 * - Downsamples large decrypted images using `inSampleSize` for low RAM usage.
 * - Extracts video keyframes directly via [MediaDataSource] backed by [ChunkedAeadRandomAccessReader].
 */
class VaultEncryptedCoilFetcher(
    private val mediaId: String,
    private val options: Options,
) : Fetcher {

    override suspend fun fetch(): FetchResult = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()

        val store = VaultMediaStore.activeInstanceOrNull()
            ?: throw IOException("Vault store is not initialized")
        if (!store.isVaultUnlocked()) {
            throw SecurityException("Vault is locked — cannot decrypt $mediaId")
        }

        val record = store.getActiveRecord(mediaId)
            ?: throw IOException("No encrypted vault record found for $mediaId")

        val reqW = options.size.width.pxOrElse { DEFAULT_DECODE_PX }.coerceIn(64, MAX_DECODE_PX)
        val reqH = options.size.height.pxOrElse { DEFAULT_DECODE_PX }.coerceIn(64, MAX_DECODE_PX)

        val bitmap: Bitmap = if (record.mimeType.startsWith("video/", ignoreCase = true)) {
            decodeEncryptedVideoFrame(store, mediaId, reqW, reqH)
        } else {
            decodeEncryptedImageBitmap(store, mediaId, reqW, reqH)
        } ?: throw IOException("Failed to decrypt vault media for $mediaId")

        if (!store.isVaultUnlocked()) {
            bitmap.recycle()
            throw SecurityException("Vault locked during decode")
        }
        currentCoroutineContext().ensureActive()
        ImageFetchResult(
            image = bitmap.asImage(),
            isSampled = true,
            dataSource = DataSource.MEMORY,
        )
    }

    private suspend fun decodeEncryptedImageBitmap(
        store: VaultMediaStore,
        mediaId: String,
        reqW: Int,
        reqH: Int,
    ): Bitmap? {
        val plaintext = store.decryptSmallMediaBytes(mediaId) ?: return null
        return try {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(plaintext, 0, plaintext.size, boundsOpts)
            if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return null
            val sampleSize = computeInSampleSize(boundsOpts.outWidth, boundsOpts.outHeight, reqW, reqH)
            BitmapFactory.decodeByteArray(plaintext, 0, plaintext.size, BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            })
        } finally {
            plaintext.fill(0)
        }
    }

    private fun decodeEncryptedVideoFrame(
        store: VaultMediaStore,
        mediaId: String,
        reqW: Int,
        reqH: Int,
    ): Bitmap? {
        val reader = store.openRandomAccessReader(mediaId) ?: return null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(VaultChunkedMediaDataSource(reader))
            val times = longArrayOf(1_000_000L, 0L)
            var frame: Bitmap? = null
            for (t in times) {
                frame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    retriever.getScaledFrameAtTime(
                        t,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        reqW,
                        reqH,
                    )
                } else {
                    retriever.getFrameAtTime(t, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }
                if (frame != null) break
            }
            frame
        } finally {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    retriever.close()
                } else {
                    retriever.release()
                }
            }
            runCatching { reader.close() }
        }
    }

    private fun computeInSampleSize(srcW: Int, srcH: Int, reqW: Int, reqH: Int): Int {
        var sample = 1
        while ((srcW / (sample * 2)) >= reqW && (srcH / (sample * 2)) >= reqH) {
            sample *= 2
        }
        return sample.coerceAtLeast(1)
    }

    private class VaultChunkedMediaDataSource(
        private val reader: ChunkedAeadRandomAccessReader,
    ) : MediaDataSource() {
        @Synchronized
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (position < 0L || position >= reader.totalPlaintextLength) return -1
            reader.seek(position)
            val available = (reader.totalPlaintextLength - position).coerceAtMost(size.toLong()).toInt()
            if (available <= 0) return -1
            return reader.read(buffer, offset, available)
        }

        override fun getSize(): Long = reader.totalPlaintextLength

        override fun close() {
            reader.close()
        }
    }

    class Factory : Fetcher.Factory<CoilUri> {
        override fun create(
            data: CoilUri,
            options: Options,
            imageLoader: ImageLoader,
        ): Fetcher? {
            if (!data.scheme.equals(VaultEncryptedMediaDataSource.SCHEME, ignoreCase = true)) {
                return null
            }
            val mediaId = data.authority?.takeIf { it.isNotBlank() }
                ?: data.path?.trimStart('/')?.takeIf { it.isNotBlank() }
                ?: return null
            return VaultEncryptedCoilFetcher(mediaId, options)
        }
    }

    companion object {
        private const val DEFAULT_DECODE_PX = 1080
        private const val MAX_DECODE_PX = 3840
    }
}
