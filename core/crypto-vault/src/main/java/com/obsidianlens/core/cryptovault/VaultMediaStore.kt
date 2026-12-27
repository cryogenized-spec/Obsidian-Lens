package com.obsidianlens.core.cryptovault

import android.content.Context
import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/**
 * Confined local encrypted storage for Vault media items (`filesDir/obsidian_vault/<id>.obsv`).
 *
 * - Each file receives a unique 256-bit random DEK wrapped via [VaultKeystoreManager]
 *   with explicit `AES/GCM/NoPadding` + random IV + `mediaId` AAD binding.
 * - Media bytes are encrypted using [ChunkedAeadStreamCipher] (64 KB AEAD segments) so
 *   4K videos stream and scrub via [VaultEncryptedMediaDataSource] in O(1) RAM.
 * - Strictly validates filenames & canonical paths to prevent path traversal.
 */
class VaultMediaStore(
    private val vaultDir: File,
    private val encryptedDataStore: EncryptedVaultDataStore,
    private val keyProvider: VaultKeyProvider = VaultKeystoreManager,
) {
    constructor(
        context: Context,
        encryptedDataStore: EncryptedVaultDataStore,
        keyProvider: VaultKeyProvider = VaultKeystoreManager,
    ) : this(
        vaultDir = File(context.applicationContext.filesDir, VAULT_DIR_NAME),
        encryptedDataStore = encryptedDataStore,
        keyProvider = keyProvider,
    )

    private val activeRecords = ConcurrentHashMap<String, VaultMediaRecord>()

    @Volatile
    private var vaultUnlocked: Boolean = false

    suspend fun refreshUnlockedManifest(isUnlocked: Boolean) = withContext(Dispatchers.IO) {
        vaultUnlocked = isUnlocked
        activeRecords.clear()
        if (isUnlocked) {
            encryptedDataStore.readVaultManifest().forEach { record ->
                activeRecords[record.mediaId] = record
            }
        }
    }

    fun lockAndClearInMemoryState() {
        vaultUnlocked = false
        activeRecords.clear()
    }

    suspend fun encryptUriIntoVault(
        context: Context,
        mediaId: String,
        sourceUri: Uri,
        fileName: String,
        mimeType: String,
        chunkSizeBytes: Int = ChunkedAeadStreamCipher.DEFAULT_CHUNK_SIZE_BYTES,
    ): VaultMediaRecord? = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val length = runCatching {
            resolver.openAssetFileDescriptor(sourceUri, "r")?.use { afd ->
                afd.length.takeIf { it >= 0L }
            }
        }.getOrNull()

        if (length != null) {
            resolver.openInputStream(sourceUri)?.use { input ->
                encryptStreamIntoVault(
                    mediaId = mediaId,
                    fileName = fileName,
                    mimeType = mimeType,
                    input = input,
                    totalPlaintextLength = length,
                    chunkSizeBytes = chunkSizeBytes,
                )
            }
        } else {
            // Fallback for streams that don't expose AssetFileDescriptor length: stage via temp file
            val tempFile = File.createTempFile("vault_stage_", ".tmp", context.cacheDir)
            try {
                val copiedBytes = resolver.openInputStream(sourceUri)?.use { input ->
                    FileOutputStream(tempFile).use { out -> input.copyTo(out) }
                } ?: return@withContext null
                FileInputStream(tempFile).use { input ->
                    encryptStreamIntoVault(
                        mediaId = mediaId,
                        fileName = fileName,
                        mimeType = mimeType,
                        input = input,
                        totalPlaintextLength = copiedBytes,
                        chunkSizeBytes = chunkSizeBytes,
                    )
                }
            } finally {
                tempFile.delete()
            }
        }
    }

    suspend fun encryptBytesIntoVault(
        mediaId: String,
        fileName: String,
        mimeType: String,
        plaintext: ByteArray,
        chunkSizeBytes: Int = ChunkedAeadStreamCipher.DEFAULT_CHUNK_SIZE_BYTES,
    ): VaultMediaRecord = withContext(Dispatchers.IO) {
        encryptStreamIntoVault(
            mediaId = mediaId,
            fileName = fileName,
            mimeType = mimeType,
            input = ByteArrayInputStream(plaintext),
            totalPlaintextLength = plaintext.size.toLong(),
            chunkSizeBytes = chunkSizeBytes,
        )
    }

    private suspend fun encryptStreamIntoVault(
        mediaId: String,
        fileName: String,
        mimeType: String,
        input: java.io.InputStream,
        totalPlaintextLength: Long,
        chunkSizeBytes: Int,
    ): VaultMediaRecord {
        if (!vaultDir.exists()) vaultDir.mkdirs()
        val safeFileName = sanitizeVaultFileName(mediaId)
        val targetFile = resolveConfinedVaultFile(safeFileName)

        val dek = VaultKeystoreManager.generateRandomDek()
        val wrappedDek = wrapDek(dek, mediaId)

        FileOutputStream(targetFile).use { output ->
            ChunkedAeadStreamCipher.encryptStream(
                input = input,
                output = output,
                dek = dek,
                totalPlaintextLength = totalPlaintextLength,
                chunkSizeBytes = chunkSizeBytes,
            )
        }

        val record = VaultMediaRecord(
            mediaId = mediaId,
            fileName = fileName,
            mimeType = mimeType,
            encryptedFileName = safeFileName,
            originalSizeBytes = totalPlaintextLength,
            chunkSizeBytes = chunkSizeBytes,
            wrappedDekBase64 = Base64.encodeToString(wrappedDek, Base64.NO_WRAP),
            createdAtMs = System.currentTimeMillis(),
        )
        encryptedDataStore.upsertVaultRecord(record)
        if (vaultUnlocked) {
            activeRecords[mediaId] = record
        }
        return record
    }

    /**
     * Opens an O(1)-RAM random-access reader for [mediaId] (used by Media3
     * [VaultEncryptedMediaDataSource] for streaming 4K locked video playback).
     */
    fun openRandomAccessReader(mediaId: String): ChunkedAeadRandomAccessReader? {
        if (!vaultUnlocked) return null
        val record = activeRecords[mediaId] ?: return null
        val file = runCatching { resolveConfinedVaultFile(record.encryptedFileName) }.getOrNull()
            ?: return null
        if (!file.exists()) return null
        val dek = unwrapDek(record) ?: return null
        return runCatching { ChunkedAeadRandomAccessReader(file, dek) }.getOrNull()
    }

    suspend fun decryptSmallMediaBytes(mediaId: String): ByteArray? = withContext(Dispatchers.IO) {
        if (!vaultUnlocked) return@withContext null
        val record = activeRecords[mediaId]
            ?: encryptedDataStore.readVaultManifest().find { it.mediaId == mediaId }
            ?: return@withContext null
        val file = runCatching { resolveConfinedVaultFile(record.encryptedFileName) }.getOrNull()
            ?: return@withContext null
        if (!file.exists()) return@withContext null
        val dek = unwrapDek(record) ?: return@withContext null

        val out = ByteArrayOutputStream(record.originalSizeBytes.coerceAtMost(8L * 1024L * 1024L).toInt())
        FileInputStream(file).use { input ->
            ChunkedAeadStreamCipher.decryptStream(input, out, dek)
        }
        out.toByteArray()
    }

    suspend fun removeVaultFile(mediaId: String) = withContext(Dispatchers.IO) {
        activeRecords.remove(mediaId)
        val removed = encryptedDataStore.removeVaultRecord(mediaId)
        val fileName = removed?.encryptedFileName ?: sanitizeVaultFileName(mediaId)
        runCatching {
            val file = resolveConfinedVaultFile(fileName)
            if (file.exists()) {
                file.delete()
            }
        }
    }

    fun hasEncryptedFile(mediaId: String): Boolean {
        val record = activeRecords[mediaId] ?: return false
        val file = runCatching { resolveConfinedVaultFile(record.encryptedFileName) }.getOrNull()
            ?: return false
        return file.exists()
    }

    private fun wrapDek(dek: SecretKey, mediaId: String): ByteArray {
        val masterKey = keyProvider.getOrCreateSettingsKey()
        return VaultKeystoreManager.encryptEnvelope(
            plaintext = dek.encoded,
            secretKey = masterKey,
            aad = "dek:$mediaId".toByteArray(Charsets.UTF_8),
        )
    }

    private fun unwrapDek(record: VaultMediaRecord): SecretKey? = runCatching {
        val masterKey = keyProvider.getOrCreateSettingsKey()
        val envelope = Base64.decode(record.wrappedDekBase64, Base64.NO_WRAP)
        val rawDek = VaultKeystoreManager.decryptEnvelope(
            envelope = envelope,
            secretKey = masterKey,
            aad = "dek:${record.mediaId}".toByteArray(Charsets.UTF_8),
        )
        SecretKeySpec(rawDek, "AES")
    }.getOrNull()

    private fun sanitizeVaultFileName(mediaId: String): String {
        val safeId = mediaId.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(64).ifBlank { "item" }
        return "$safeId.obsv"
    }

    private fun resolveConfinedVaultFile(fileName: String): File {
        require(SAFE_FILENAME_REGEX.matches(fileName)) { "Unsafe vault filename: $fileName" }
        val baseCanonical = vaultDir.canonicalFile
        val resolved = File(baseCanonical, fileName).canonicalFile
        require(resolved.path.startsWith(baseCanonical.path + File.separator)) {
            "Path traversal attempt blocked for $fileName"
        }
        return resolved
    }

    companion object {
        const val VAULT_DIR_NAME = "obsidian_vault"
        private val SAFE_FILENAME_REGEX = Regex("^[a-zA-Z0-9._-]{1,80}$")

        @Volatile
        private var sharedInstance: VaultMediaStore? = null

        fun getOrCreate(
            context: Context,
            encryptedDataStore: EncryptedVaultDataStore,
        ): VaultMediaStore = sharedInstance ?: synchronized(this) {
            sharedInstance ?: VaultMediaStore(context, encryptedDataStore).also {
                sharedInstance = it
            }
        }

        /** Used by Media3 playback in `:feature:viewer` to stream `obsidian-vault://` URIs. */
        fun activeInstanceOrNull(): VaultMediaStore? = sharedInstance
    }
}
