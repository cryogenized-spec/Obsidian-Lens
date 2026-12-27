package com.obsidianlens.core.cryptovault

import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.math.min

data class ChunkedAeadHeader(
    val version: Short,
    val chunkSizeBytes: Int,
    val noncePrefix: ByteArray,
    val totalPlaintextLength: Long,
) {
    val chunkCount: Long
        get() = if (totalPlaintextLength == 0L) 1L else (totalPlaintextLength + chunkSizeBytes - 1L) / chunkSizeBytes

    val encryptedChunkStrideBytes: Long
        get() = chunkSizeBytes.toLong() + ChunkedAeadStreamCipher.GCM_TAG_BYTES
}

/**
 * Streaming Chunked AES-256-GCM AEAD engine (`4 KB–64 KB` segments, default **64 KB**)
 * supporting constant-RAM encryption, decryption, and **O(1)-RAM random-access seeking**
 * for 4K locked video playback without ever loading the whole decrypted file into memory.
 *
 * Binary format (`OBSV` v1):
 * - Header (32 bytes):
 *   `[magic:"OBSV"(4B)][version:1(2B)][chunkSize(4B)][noncePrefix(7B)][totalPlaintextLen(8B)][reserved(7B)]`
 * - Chunks `i = 0..N-1`:
 *   - Unique 12-byte GCM nonce: `noncePrefix[7B] || chunkIndex[4B BE] || isLastFlag[1B]`
 *   - Per-chunk AAD: `magic[4B] || version[2B] || chunkIndex[4B] || isLastFlag[1B] || totalPlaintextLen[8B]`
 *   - Output segment: `AES/GCM/NoPadding(plaintext_chunk)` + 16-byte authentication tag.
 */
object ChunkedAeadStreamCipher {

    val MAGIC: ByteArray = "OBSV".toByteArray(Charsets.US_ASCII)
    const val FORMAT_VERSION: Short = 1
    const val HEADER_SIZE_BYTES: Int = 32
    const val NONCE_PREFIX_BYTES: Int = 7
    const val GCM_TAG_BYTES: Int = 16
    const val GCM_TAG_BITS: Int = 128

    /** Allowed AEAD segment size window: 4 KB .. 64 KB. */
    const val MIN_CHUNK_SIZE_BYTES: Int = 4 * 1024
    const val DEFAULT_CHUNK_SIZE_BYTES: Int = 64 * 1024
    const val MAX_CHUNK_SIZE_BYTES: Int = 64 * 1024

    private val secureRandom = SecureRandom()

    /**
     * Encrypts [input] into [output] in bounded [chunkSizeBytes] (`4 KB..64 KB`) AEAD segments.
     * Peak heap usage stays strictly `O(chunkSizeBytes)` regardless of file size.
     */
    fun encryptStream(
        input: InputStream,
        output: OutputStream,
        dek: SecretKey,
        totalPlaintextLength: Long,
        chunkSizeBytes: Int = DEFAULT_CHUNK_SIZE_BYTES,
    ): ChunkedAeadHeader {
        require(chunkSizeBytes in MIN_CHUNK_SIZE_BYTES..MAX_CHUNK_SIZE_BYTES) {
            "Chunk size must be between $MIN_CHUNK_SIZE_BYTES and $MAX_CHUNK_SIZE_BYTES bytes"
        }
        require(totalPlaintextLength >= 0L) { "Plaintext length must be >= 0" }

        val noncePrefix = ByteArray(NONCE_PREFIX_BYTES).also(secureRandom::nextBytes)
        val header = ChunkedAeadHeader(
            version = FORMAT_VERSION,
            chunkSizeBytes = chunkSizeBytes,
            noncePrefix = noncePrefix,
            totalPlaintextLength = totalPlaintextLength,
        )
        output.write(encodeHeader(header))

        val buffer = ByteArray(chunkSizeBytes)
        val cipher = Cipher.getInstance(VaultKeystoreManager.AES_GCM_TRANSFORMATION)
        var remaining = totalPlaintextLength
        var chunkIndex = 0

        if (totalPlaintextLength == 0L) {
            val nonce = deriveChunkNonce(noncePrefix, chunkIndex = 0, isLastChunk = true)
            val aad = buildChunkAad(header, chunkIndex = 0, isLastChunk = true)
            cipher.init(Cipher.ENCRYPT_MODE, dek, GCMParameterSpec(GCM_TAG_BITS, nonce))
            cipher.updateAAD(aad)
            output.write(cipher.doFinal(ByteArray(0)))
            output.flush()
            return header
        }

        while (remaining > 0L) {
            val expectedLen = min(chunkSizeBytes.toLong(), remaining).toInt()
            readFully(input, buffer, expectedLen)
            remaining -= expectedLen
            val isLast = remaining == 0L

            val nonce = deriveChunkNonce(noncePrefix, chunkIndex, isLast)
            val aad = buildChunkAad(header, chunkIndex, isLast)
            cipher.init(Cipher.ENCRYPT_MODE, dek, GCMParameterSpec(GCM_TAG_BITS, nonce))
            cipher.updateAAD(aad)
            val encryptedChunk = cipher.doFinal(buffer, 0, expectedLen)
            output.write(encryptedChunk)
            chunkIndex++
        }

        output.flush()
        return header
    }

    /**
     * Decrypts a full `OBSV` stream sequentially in bounded `O(chunkSizeBytes)` RAM, verifying
     * every chunk's 128-bit GCM authentication tag, index, ordering, and final-chunk flag.
     */
    fun decryptStream(
        input: InputStream,
        output: OutputStream,
        dek: SecretKey,
    ): ChunkedAeadHeader {
        val headerBytes = ByteArray(HEADER_SIZE_BYTES)
        readFully(input, headerBytes, HEADER_SIZE_BYTES)
        val header = decodeHeader(headerBytes)

        val cipher = Cipher.getInstance(VaultKeystoreManager.AES_GCM_TRANSFORMATION)
        var remaining = header.totalPlaintextLength
        var chunkIndex = 0

        if (header.totalPlaintextLength == 0L) {
            val encTagOnly = ByteArray(GCM_TAG_BYTES)
            readFully(input, encTagOnly, GCM_TAG_BYTES)
            val nonce = deriveChunkNonce(header.noncePrefix, 0, isLastChunk = true)
            val aad = buildChunkAad(header, 0, isLastChunk = true)
            cipher.init(Cipher.DECRYPT_MODE, dek, GCMParameterSpec(GCM_TAG_BITS, nonce))
            cipher.updateAAD(aad)
            cipher.doFinal(encTagOnly)
            output.flush()
            return header
        }

        val encBuf = ByteArray(header.chunkSizeBytes + GCM_TAG_BYTES)
        while (remaining > 0L) {
            val plainLen = min(header.chunkSizeBytes.toLong(), remaining).toInt()
            val encLen = plainLen + GCM_TAG_BYTES
            readFully(input, encBuf, encLen)
            remaining -= plainLen
            val isLast = remaining == 0L

            val nonce = deriveChunkNonce(header.noncePrefix, chunkIndex, isLast)
            val aad = buildChunkAad(header, chunkIndex, isLast)
            cipher.init(Cipher.DECRYPT_MODE, dek, GCMParameterSpec(GCM_TAG_BITS, nonce))
            cipher.updateAAD(aad)
            val plain = cipher.doFinal(encBuf, 0, encLen)
            output.write(plain)
            chunkIndex++
        }

        output.flush()
        return header
    }

    internal fun encodeHeader(header: ChunkedAeadHeader): ByteArray {
        val buf = ByteBuffer.allocate(HEADER_SIZE_BYTES).order(ByteOrder.BIG_ENDIAN)
        buf.put(MAGIC) // 4B
        buf.putShort(header.version) // 2B
        buf.putInt(header.chunkSizeBytes) // 4B
        buf.put(header.noncePrefix) // 7B
        buf.putLong(header.totalPlaintextLength) // 8B
        buf.put(ByteArray(7)) // 7B reserved
        return buf.array()
    }

    internal fun decodeHeader(bytes: ByteArray): ChunkedAeadHeader {
        require(bytes.size == HEADER_SIZE_BYTES) { "Invalid OBSV header length" }
        for (i in MAGIC.indices) {
            require(bytes[i] == MAGIC[i]) { "Invalid OBSV magic header" }
        }
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        buf.position(4)
        val version = buf.short
        require(version == FORMAT_VERSION) { "Unsupported OBSV version: $version" }
        val chunkSize = buf.int
        require(chunkSize in MIN_CHUNK_SIZE_BYTES..MAX_CHUNK_SIZE_BYTES) {
            "Invalid OBSV chunk size: $chunkSize"
        }
        val noncePrefix = ByteArray(NONCE_PREFIX_BYTES)
        buf.get(noncePrefix)
        val totalLen = buf.long
        require(totalLen >= 0L) { "Negative plaintext length in OBSV header" }
        return ChunkedAeadHeader(
            version = version,
            chunkSizeBytes = chunkSize,
            noncePrefix = noncePrefix,
            totalPlaintextLength = totalLen,
        )
    }

    internal fun deriveChunkNonce(
        noncePrefix: ByteArray,
        chunkIndex: Int,
        isLastChunk: Boolean,
    ): ByteArray {
        require(noncePrefix.size == NONCE_PREFIX_BYTES)
        return ByteBuffer.allocate(12).order(ByteOrder.BIG_ENDIAN).apply {
            put(noncePrefix)
            putInt(chunkIndex)
            put(if (isLastChunk) 0x01.toByte() else 0x00.toByte())
        }.array()
    }

    internal fun buildChunkAad(
        header: ChunkedAeadHeader,
        chunkIndex: Int,
        isLastChunk: Boolean,
    ): ByteArray = ByteBuffer.allocate(4 + 2 + 4 + 1 + 8).order(ByteOrder.BIG_ENDIAN).apply {
        put(MAGIC)
        putShort(header.version)
        putInt(chunkIndex)
        put(if (isLastChunk) 0x01.toByte() else 0x00.toByte())
        putLong(header.totalPlaintextLength)
    }.array()

    private fun readFully(input: InputStream, dest: ByteArray, length: Int) {
        var offset = 0
        while (offset < length) {
            val read = input.read(dest, offset, length - offset)
            if (read < 0) throw EOFException("Unexpected EOF while reading OBSV stream")
            offset += read
        }
    }
}

/**
 * Random-access chunked AEAD reader holding **at most one decrypted segment (`<= 64 KB`)**
 * in RAM at any time. Enables instant ExoPlayer scrubbing on multi-gigabyte 4K locked videos.
 */
class ChunkedAeadRandomAccessReader(
    file: File,
    private val dek: SecretKey,
    private val onClosed: (ChunkedAeadRandomAccessReader) -> Unit = {},
) : Closeable {

    private val raf = RandomAccessFile(file, "r")
    val header: ChunkedAeadHeader

    private var closed = false
    private var cachedChunkIndex: Int = -1
    private var cachedPlaintextChunk: ByteArray = ByteArray(0)
    private var currentPlaintextPos: Long = 0L

    /** Telemetry counter for tests verifying constant-RAM single-chunk decryption. */
    var decryptedChunkReadsCount: Int = 0
        private set

    init {
        val headerBytes = ByteArray(ChunkedAeadStreamCipher.HEADER_SIZE_BYTES)
        raf.seek(0L)
        raf.readFully(headerBytes)
        header = ChunkedAeadStreamCipher.decodeHeader(headerBytes)
    }

    val totalPlaintextLength: Long
        get() = header.totalPlaintextLength

    @Synchronized
    fun seek(plaintextPosition: Long) {
        if (closed) throw java.io.IOException("Vault reader closed")
        require(plaintextPosition in 0L..header.totalPlaintextLength) {
            "Seek position $plaintextPosition out of bounds [0, ${header.totalPlaintextLength}]"
        }
        currentPlaintextPos = plaintextPosition
    }

    @Synchronized
    fun read(dest: ByteArray, offset: Int, length: Int): Int {
        if (closed) throw java.io.IOException("Vault reader closed")
        if (length == 0) return 0
        if (currentPlaintextPos >= header.totalPlaintextLength) return -1

        val chunkSize = header.chunkSizeBytes
        val chunkIndex = (currentPlaintextPos / chunkSize).toInt()
        val offsetInChunk = (currentPlaintextPos % chunkSize).toInt()

        val plainChunk = loadChunk(chunkIndex)
        val availableInChunk = plainChunk.size - offsetInChunk
        if (availableInChunk <= 0) return -1

        val bytesToCopy = min(length, availableInChunk)
        System.arraycopy(plainChunk, offsetInChunk, dest, offset, bytesToCopy)
        currentPlaintextPos += bytesToCopy
        return bytesToCopy
    }

    private fun loadChunk(chunkIndex: Int): ByteArray {
        if (chunkIndex == cachedChunkIndex) return cachedPlaintextChunk

        val totalChunks = header.chunkCount
        require(chunkIndex >= 0 && chunkIndex < totalChunks) {
            "Chunk index $chunkIndex out of bounds (total=$totalChunks)"
        }
        val isLast = chunkIndex.toLong() == totalChunks - 1L
        val plainLen = if (isLast && header.totalPlaintextLength > 0L) {
            val rem = (header.totalPlaintextLength % header.chunkSizeBytes).toInt()
            if (rem == 0) header.chunkSizeBytes else rem
        } else if (header.totalPlaintextLength == 0L) {
            0
        } else {
            header.chunkSizeBytes
        }

        val encLen = plainLen + ChunkedAeadStreamCipher.GCM_TAG_BYTES
        val fileOffset = ChunkedAeadStreamCipher.HEADER_SIZE_BYTES.toLong() +
            chunkIndex.toLong() * header.encryptedChunkStrideBytes

        val encryptedBytes = ByteArray(encLen)
        raf.seek(fileOffset)
        raf.readFully(encryptedBytes)

        val nonce = ChunkedAeadStreamCipher.deriveChunkNonce(header.noncePrefix, chunkIndex, isLast)
        val aad = ChunkedAeadStreamCipher.buildChunkAad(header, chunkIndex, isLast)
        val cipher = Cipher.getInstance(VaultKeystoreManager.AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, dek, GCMParameterSpec(ChunkedAeadStreamCipher.GCM_TAG_BITS, nonce))
        cipher.updateAAD(aad)
        val decrypted = cipher.doFinal(encryptedBytes)

        // Zero previous decrypted chunk in RAM before replacing
        cachedPlaintextChunk.fill(0)
        cachedChunkIndex = chunkIndex
        cachedPlaintextChunk = decrypted
        decryptedChunkReadsCount++
        return decrypted
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        cachedPlaintextChunk.fill(0)
        cachedPlaintextChunk = ByteArray(0)
        cachedChunkIndex = -1
        try { raf.close() } finally { onClosed(this) }
    }
}
