package com.obsidianlens.core.cryptovault

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException

/**
 * AndroidX Media3 [BaseDataSource] for streaming 4K locked videos directly from chunked
 * `OBSV` AEAD files (`obsidian-vault://<mediaId>`).
 *
 * Decrypts strictly one `4 KB–64 KB` AES-256-GCM segment at a time on seek/read, ensuring
 * large encrypted videos never load into RAM or touch plaintext disk caches.
 */
@OptIn(UnstableApi::class)
class VaultEncryptedMediaDataSource(
    private val vaultMediaStore: VaultMediaStore,
) : BaseDataSource(/* isNetwork = */ false) {

    private var activeUri: Uri? = null
    private var reader: ChunkedAeadRandomAccessReader? = null
    private var bytesRemaining: Long = 0L
    private var opened: Boolean = false

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val uri = dataSpec.uri
        if (uri.scheme != SCHEME) {
            throw IOException("Unsupported vault URI scheme: ${uri.scheme}")
        }
        val mediaId = uri.host?.takeIf { it.isNotBlank() }
            ?: uri.pathSegments.firstOrNull()
            ?: throw IOException("Missing mediaId in vault URI: $uri")

        val openedReader = vaultMediaStore.openRandomAccessReader(mediaId)
            ?: throw IOException("Encrypted vault media not found or vault locked: $mediaId")

        val totalLength = openedReader.totalPlaintextLength
        if (dataSpec.position > totalLength) {
            openedReader.close()
            throw IOException("Seek position ${dataSpec.position} beyond end of vault stream ($totalLength)")
        }

        openedReader.seek(dataSpec.position)
        val available = totalLength - dataSpec.position
        bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            minOf(dataSpec.length, available)
        } else {
            available
        }

        activeUri = uri
        reader = openedReader
        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        val currentReader = reader ?: return C.RESULT_END_OF_INPUT

        val toRead = minOf(length.toLong(), bytesRemaining).toInt()
        val readCount = currentReader.read(buffer, offset, toRead)
        if (readCount <= 0) return C.RESULT_END_OF_INPUT

        bytesRemaining -= readCount
        bytesTransferred(readCount)
        return readCount
    }

    override fun getUri(): Uri? = activeUri

    override fun close() {
        activeUri = null
        try {
            reader?.close()
        } finally {
            reader = null
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }

    class Factory(
        private val vaultMediaStore: VaultMediaStore,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            VaultEncryptedMediaDataSource(vaultMediaStore)
    }

    companion object {
        const val SCHEME = "obsidian-vault"

        fun buildUri(mediaId: String): Uri = Uri.parse("$SCHEME://$mediaId")
        fun isVaultUri(uriString: String?): Boolean =
            uriString?.startsWith("$SCHEME://", ignoreCase = true) == true
    }
}
