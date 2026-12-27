package com.obsidianlens.core.cryptovault

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

data class VaultRestoreResult(
    val restoredUri: Uri,
    val bytesRestored: Long,
    val fileName: String,
    val mimeType: String,
)

/**
 * Confined local encrypted storage for Vault media items (`filesDir/obsidian_vault/<id>.obsv`).
 *
 * - Each file receives a unique 256-bit random DEK wrapped via [VaultKeystoreManager]
 *   using explicit `AES/GCM/NoPadding` + random IV + `mediaId` AAD binding.
 * - Uses [VaultKeystoreManager.BIOMETRIC_VAULT_KEY_ALIAS] whenever OS user-authenticated
 *   biometric/device-credential gating is active; records the exact [VaultMediaRecord.wrappedKeyAlias]
 *   so key wrapping and displayed security status always match reality.
 * - Media bytes are encrypted using [ChunkedAeadStreamCipher] (64 KB AEAD segments) so
 *   4K videos stream and scrub via [VaultEncryptedMediaDataSource] in O(1) RAM.
 * - Restoration exports & verifies plaintext bytes to MediaStore BEFORE wiping the encrypted file.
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

    @Volatile
    private var preferBiometricKeyWrapping: Boolean = false

    fun isVaultUnlocked(): Boolean = vaultUnlocked

    fun getActiveRecord(mediaId: String): VaultMediaRecord? =
        if (vaultUnlocked) activeRecords[mediaId] else null

    suspend fun refreshUnlockedManifest(
        isUnlocked: Boolean,
        unlockedWithBiometric: Boolean = false,
    ) = withContext(Dispatchers.IO) {
        vaultUnlocked = isUnlocked
        preferBiometricKeyWrapping = isUnlocked && unlockedWithBiometric
        activeRecords.clear()
        if (isUnlocked) {
            encryptedDataStore.readVaultManifest().forEach { record ->
                activeRecords[record.mediaId] = record
            }
        }
    }

    fun lockAndClearInMemoryState() {
        vaultUnlocked = false
        preferBiometricKeyWrapping = false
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
                afd.length.takeIf { it > 0L }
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
                    originalMediaUri = sourceUri.toString(),
                )
            }
        } else {
            // Fallback for streams that don't expose AssetFileDescriptor length: stage via temp file
            val tempFile = File.createTempFile("vault_stage_", ".tmp", context.cacheDir)
            try {
                val copiedBytes = resolver.openInputStream(sourceUri)?.use { input ->
                    FileOutputStream(tempFile).use { out -> input.copyTo(out) }
                } ?: return@withContext null
                if (copiedBytes <= 0L) return@withContext null
                FileInputStream(tempFile).use { input ->
                    encryptStreamIntoVault(
                        mediaId = mediaId,
                        fileName = fileName,
                        mimeType = mimeType,
                        input = input,
                        totalPlaintextLength = copiedBytes,
                        chunkSizeBytes = chunkSizeBytes,
                        originalMediaUri = sourceUri.toString(),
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
        originalMediaUri: String? = null,
    ): VaultMediaRecord = withContext(Dispatchers.IO) {
        encryptStreamIntoVault(
            mediaId = mediaId,
            fileName = fileName,
            mimeType = mimeType,
            input = ByteArrayInputStream(plaintext),
            totalPlaintextLength = plaintext.size.toLong(),
            chunkSizeBytes = chunkSizeBytes,
            originalMediaUri = originalMediaUri,
        )
    }

    private suspend fun encryptStreamIntoVault(
        mediaId: String,
        fileName: String,
        mimeType: String,
        input: java.io.InputStream,
        totalPlaintextLength: Long,
        chunkSizeBytes: Int,
        originalMediaUri: String?,
    ): VaultMediaRecord {
        require(totalPlaintextLength > 0L) { "Cannot encrypt empty media stream for $mediaId" }
        if (!vaultDir.exists()) vaultDir.mkdirs()
        val safeFileName = sanitizeVaultFileName(mediaId)
        val targetFile = resolveConfinedVaultFile(safeFileName)
        val tempEncryptedFile = resolveConfinedVaultFile("${safeFileName.removeSuffix(".obsv")}.tmp")

        val dek = VaultKeystoreManager.generateRandomDek()
        val (wrappedDek, usedKeyAlias) = wrapDek(dek, mediaId)

        try {
            FileOutputStream(tempEncryptedFile).use { output ->
                ChunkedAeadStreamCipher.encryptStream(
                    input = input,
                    output = output,
                    dek = dek,
                    totalPlaintextLength = totalPlaintextLength,
                    chunkSizeBytes = chunkSizeBytes,
                )
            }
            require(tempEncryptedFile.exists() && tempEncryptedFile.length() > 0L) {
                "Encrypted output file missing for $mediaId"
            }
            if (targetFile.exists()) {
                targetFile.delete()
            }
            if (!tempEncryptedFile.renameTo(targetFile)) {
                tempEncryptedFile.copyTo(targetFile, overwrite = true)
                tempEncryptedFile.delete()
            }
        } catch (t: Throwable) {
            tempEncryptedFile.delete()
            throw t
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
            wrappedKeyAlias = usedKeyAlias,
            originalMediaUri = originalMediaUri,
        )
        encryptedDataStore.upsertVaultRecord(record)
        if (vaultUnlocked) {
            activeRecords[mediaId] = record
        }
        return record
    }

    /**
     * Opens an O(1)-RAM random-access reader for [mediaId] (used by Media3
     * [VaultEncryptedMediaDataSource] for streaming 4K locked video playback and
     * Coil encrypted image/video thumbnail loading).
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

    /**
     * Streams authenticated plaintext bytes of [mediaId] directly into [output] without
     * loading the whole media file into RAM. Returns the exact byte count written.
     */
    suspend fun decryptToOutputStream(mediaId: String, output: OutputStream): Long =
        withContext(Dispatchers.IO) {
            if (!vaultUnlocked) throw SecurityException("Vault is locked")
            val record = activeRecords[mediaId]
                ?: encryptedDataStore.readVaultManifest().find { it.mediaId == mediaId }
                ?: throw IllegalStateException("Vault record not found for $mediaId")
            val file = resolveConfinedVaultFile(record.encryptedFileName)
            if (!file.exists()) throw IllegalStateException("Encrypted file missing for $mediaId")
            val dek = unwrapDek(record)
                ?: throw SecurityException("Unable to unwrap media key — biometric authentication may be required")

            FileInputStream(file).use { input ->
                ChunkedAeadStreamCipher.decryptStream(input, output, dek).totalPlaintextLength
            }
        }

    /**
     * Safely restores an encrypted Vault file back to shared MediaStore storage BEFORE
     * removing the encrypted `.obsv` file and manifest entry.
     *
     * If MediaStore insertion or stream decryption fails, the encrypted file remains
     * completely intact and `null` is returned so zero user data is ever lost.
     */
    suspend fun restoreVaultFileToMediaStore(
        context: Context,
        mediaId: String,
    ): VaultRestoreResult? = withContext(Dispatchers.IO) {
        if (!vaultUnlocked) return@withContext null
        val record = activeRecords[mediaId]
            ?: encryptedDataStore.readVaultManifest().find { it.mediaId == mediaId }
            ?: return@withContext null
        val encryptedFile = runCatching { resolveConfinedVaultFile(record.encryptedFileName) }.getOrNull()
            ?: return@withContext null
        if (!encryptedFile.exists()) return@withContext null
        val dek = unwrapDek(record) ?: return@withContext null

        val isVideo = record.mimeType.startsWith("video/", ignoreCase = true)
        val safeDisplayName = record.fileName
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .ifBlank { if (isVideo) "restored_$mediaId.mp4" else "restored_$mediaId.jpg" }
        val mime = record.mimeType.ifBlank { if (isVideo) "video/mp4" else "image/jpeg" }

        val resolver = context.contentResolver
        val collection = if (isVideo) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            } else {
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            }
        } else {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            } else {
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            }
        }

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, safeDisplayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val relDir = if (isVideo) {
                    "${Environment.DIRECTORY_MOVIES}/ObsidianRestored"
                } else {
                    "${Environment.DIRECTORY_PICTURES}/ObsidianRestored"
                }
                put(MediaStore.MediaColumns.RELATIVE_PATH, relDir)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }

        val insertedUri = runCatching { resolver.insert(collection, values) }.getOrNull()
            ?: return@withContext null

        val bytesWritten = try {
            val count = resolver.openOutputStream(insertedUri)?.use { out ->
                FileInputStream(encryptedFile).use { input ->
                    ChunkedAeadStreamCipher.decryptStream(input, out, dek).totalPlaintextLength
                }
            } ?: -1L

            if (count <= 0L || (record.originalSizeBytes > 0L && count != record.originalSizeBytes)) {
                runCatching { resolver.delete(insertedUri, null, null) }
                return@withContext null
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val commitValues = ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                resolver.update(insertedUri, commitValues, null, null)
            }
            count
        } catch (_: Throwable) {
            runCatching { resolver.delete(insertedUri, null, null) }
            return@withContext null
        }

        // Export verified & committed — NOW safely delete the encrypted .obsv file and manifest entry.
        removeVaultFile(mediaId)

        VaultRestoreResult(
            restoredUri = insertedUri,
            bytesRestored = bytesWritten,
            fileName = safeDisplayName,
            mimeType = mime,
        )
    }

    /**
     * Restores an encrypted Vault file directly to a caller-supplied [destinationFile]
     * and deletes the encrypted copy ONLY if decryption and byte-count verification succeed.
     */
    suspend fun restoreVaultFileToFile(
        mediaId: String,
        destinationFile: File,
    ): Long? = withContext(Dispatchers.IO) {
        if (!vaultUnlocked) return@withContext null
        val record = activeRecords[mediaId]
            ?: encryptedDataStore.readVaultManifest().find { it.mediaId == mediaId }
            ?: return@withContext null
        val encryptedFile = runCatching { resolveConfinedVaultFile(record.encryptedFileName) }.getOrNull()
            ?: return@withContext null
        if (!encryptedFile.exists()) return@withContext null
        val dek = unwrapDek(record) ?: return@withContext null

        val written = try {
            destinationFile.parentFile?.mkdirs()
            FileOutputStream(destinationFile).use { out ->
                FileInputStream(encryptedFile).use { input ->
                    ChunkedAeadStreamCipher.decryptStream(input, out, dek).totalPlaintextLength
                }
            }
        } catch (_: Throwable) {
            destinationFile.delete()
            return@withContext null
        }

        if (written <= 0L || (record.originalSizeBytes > 0L && written != record.originalSizeBytes)) {
            destinationFile.delete()
            return@withContext null
        }

        removeVaultFile(mediaId)
        written
    }

    suspend fun removeVaultFile(mediaId: String): Boolean = withContext(Dispatchers.IO) {
        activeRecords.remove(mediaId)
        val removed = encryptedDataStore.removeVaultRecord(mediaId)
        val fileName = removed?.encryptedFileName ?: sanitizeVaultFileName(mediaId)
        runCatching {
            val file = resolveConfinedVaultFile(fileName)
            if (file.exists()) {
                file.delete()
            } else {
                true
            }
        }.getOrDefault(false)
    }

    fun hasEncryptedFile(mediaId: String): Boolean {
        val record = activeRecords[mediaId] ?: return false
        val file = runCatching { resolveConfinedVaultFile(record.encryptedFileName) }.getOrNull()
            ?: return false
        return file.exists()
    }

    private fun wrapDek(dek: SecretKey, mediaId: String): Pair<ByteArray, String> {
        val aad = "dek:$mediaId".toByteArray(Charsets.UTF_8)
        // Prefer the OS biometric-gated Keystore key whenever biometric authentication is active
        // (or when the biometric key is usable on this device), recording the exact key alias used.
        if (preferBiometricKeyWrapping) {
            val bioAttempt = runCatching {
                val bioKey = keyProvider.getOrCreateBiometricVaultKey()
                VaultKeystoreManager.encryptEnvelope(
                    plaintext = dek.encoded,
                    secretKey = bioKey,
                    aad = aad,
                ) to VaultKeystoreManager.BIOMETRIC_VAULT_KEY_ALIAS
            }.getOrNull()
            if (bioAttempt != null) return bioAttempt
        }

        val settingsKey = keyProvider.getOrCreateSettingsKey()
        val envelope = VaultKeystoreManager.encryptEnvelope(
            plaintext = dek.encoded,
            secretKey = settingsKey,
            aad = aad,
        )
        return envelope to VaultKeystoreManager.SETTINGS_KEY_ALIAS
    }

    private fun unwrapDek(record: VaultMediaRecord): SecretKey? = runCatching {
        val masterKey = keyProvider.getKeyForAlias(record.wrappedKeyAlias)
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

        /** Used by Media3 playback and Coil encrypted image fetcher to read `obsidian-vault://` URIs. */
        fun activeInstanceOrNull(): VaultMediaStore? = sharedInstance
    }
}
