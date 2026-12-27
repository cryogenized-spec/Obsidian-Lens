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
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CancellationException
import java.security.MessageDigest
import java.security.DigestOutputStream
import java.security.DigestInputStream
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

    private val mutations = Mutex()
    private val sessionMonitor = Any()
    private val readers = mutableSetOf<ChunkedAeadRandomAccessReader>()
    private var sessionGeneration = 0L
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
    ) {
        val generation = synchronized(sessionMonitor) { sessionGeneration }
        val manifest = if (isUnlocked) withContext(Dispatchers.IO) {
            encryptedDataStore.readVaultManifest()
        } else emptyList()
        synchronized(sessionMonitor) {
            if (generation != sessionGeneration) return
            activeRecords.clear()
            manifest.forEach { activeRecords[it.mediaId] = it }
            preferBiometricKeyWrapping = isUnlocked && unlockedWithBiometric
            vaultUnlocked = isUnlocked
        }
    }

    fun lockAndClearInMemoryState() {
        val toClose = synchronized(sessionMonitor) {
            sessionGeneration++
            vaultUnlocked = false
            preferBiometricKeyWrapping = false
            activeRecords.clear()
            readers.toList().also { readers.clear() }
        }
        toClose.forEach { runCatching { it.close() } }
    }

    suspend fun encryptUriIntoVault(
        context: Context,
        mediaId: String,
        sourceUri: Uri,
        fileName: String,
        mimeType: String,
        chunkSizeBytes: Int = ChunkedAeadStreamCipher.DEFAULT_CHUNK_SIZE_BYTES,
    ): VaultMediaRecord? = withContext(Dispatchers.IO) {
        if (!vaultUnlocked) return@withContext null
        val biometricWrapping = preferBiometricKeyWrapping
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
                    biometricWrapping = biometricWrapping,
                )
            }
        } else {
            // Count without creating a plaintext cache file; reopen and verify input length.
            val copiedBytes = resolver.openInputStream(sourceUri)?.use { input ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                try {
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                    }
                    total
                } finally { buffer.fill(0) }
            } ?: return@withContext null
            if (copiedBytes <= 0L) return@withContext null
            resolver.openInputStream(sourceUri)?.use { input ->
                encryptStreamIntoVault(
                    mediaId = mediaId,
                    fileName = fileName,
                    mimeType = mimeType,
                    input = input,
                    totalPlaintextLength = copiedBytes,
                    chunkSizeBytes = chunkSizeBytes,
                    originalMediaUri = sourceUri.toString(),
                    biometricWrapping = biometricWrapping,
                )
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
        biometricWrapping: Boolean = preferBiometricKeyWrapping,
    ): VaultMediaRecord = mutations.withLock {
        require(totalPlaintextLength > 0L) { "Cannot encrypt empty media stream for $mediaId" }
        if (!vaultDir.exists()) vaultDir.mkdirs()
        val safeFileName = sanitizeVaultFileName(mediaId)
        val targetFile = resolveConfinedVaultFile(safeFileName)
        require(!targetFile.exists() && encryptedDataStore.readVaultManifest().none { it.mediaId == mediaId }) {
            "Vault item already exists; refusing to overwrite it"
        }
        val tempEncryptedFile = resolveConfinedVaultFile("${safeFileName.removeSuffix(".obsv")}.tmp")

        val dek = VaultKeystoreManager.generateRandomDek()
        val (wrappedDek, usedKeyAlias) = wrapDek(dek, mediaId, biometricWrapping)

        try {
            val sourceDigest = MessageDigest.getInstance("SHA-256")
            val checkedInput = DigestInputStream(input, sourceDigest)
            FileOutputStream(tempEncryptedFile).use { output ->
                ChunkedAeadStreamCipher.encryptStream(
                    input = checkedInput,
                    output = output,
                    dek = dek,
                    totalPlaintextLength = totalPlaintextLength,
                    chunkSizeBytes = chunkSizeBytes,
                )
                check(checkedInput.read() == -1) { "Source length changed during import" }
                output.fd.sync()
            }
            val verifyDigest = MessageDigest.getInstance("SHA-256")
            val sink = object : OutputStream() {
                override fun write(value: Int) { verifyDigest.update(value.toByte()) }
                override fun write(bytes: ByteArray, offset: Int, length: Int) { verifyDigest.update(bytes, offset, length) }
            }
            FileInputStream(tempEncryptedFile).use { encrypted ->
                val verified = ChunkedAeadStreamCipher.decryptStream(encrypted, sink, dek)
                check(verified.totalPlaintextLength == totalPlaintextLength &&
                    MessageDigest.isEqual(sourceDigest.digest(), verifyDigest.digest())) { "Encrypted import verification failed" }
            }
            require(tempEncryptedFile.exists() && tempEncryptedFile.length() > 0L) {
                "Encrypted output file missing for $mediaId"
            }
            check(tempEncryptedFile.renameTo(targetFile)) { "Could not commit encrypted media" }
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
        synchronized(sessionMonitor) {
            if (vaultUnlocked) activeRecords[mediaId] = record
        }
        record
    }

    /**
     * Opens an O(1)-RAM random-access reader for [mediaId] (used by Media3
     * [VaultEncryptedMediaDataSource] for streaming 4K locked video playback and
     * Coil encrypted image/video thumbnail loading).
     */
    fun openRandomAccessReader(mediaId: String): ChunkedAeadRandomAccessReader? = synchronized(sessionMonitor) {
        if (!vaultUnlocked) return@synchronized null
        val record = activeRecords[mediaId] ?: return@synchronized null
        val file = runCatching { resolveConfinedVaultFile(record.encryptedFileName) }.getOrNull()
            ?: return@synchronized null
        if (!file.exists()) return@synchronized null
        val dek = unwrapDek(record) ?: return@synchronized null
        runCatching {
            ChunkedAeadRandomAccessReader(file, dek, onClosed = { reader ->
                synchronized(sessionMonitor) { readers.remove(reader) }
            }).also { readers.add(it) }
        }.getOrNull()
    }

    suspend fun decryptSmallMediaBytes(mediaId: String): ByteArray? = withContext(Dispatchers.IO) {
        val reader = openRandomAccessReader(mediaId) ?: return@withContext null
        reader.use {
            // Keep a compressed image bounded; videos use the streaming data source.
            val length = it.totalPlaintextLength
            if (length <= 0L || length > 64L * 1024L * 1024L) return@withContext null
            val bytes = ByteArray(length.toInt())
            var offset = 0
            try {
                while (offset < bytes.size) {
                    val count = it.read(bytes, offset, bytes.size - offset)
                    check(count > 0) { "Truncated Vault media" }
                    offset += count
                }
                if (!vaultUnlocked) {
                    bytes.fill(0)
                    null
                } else bytes
            } catch (e: Exception) {
                bytes.fill(0)
                throw e
            }
        }
    }

    /** Streams plaintext through a revocable reader, without keeping an entire video in memory. */
    suspend fun decryptToOutputStream(mediaId: String, output: OutputStream): Long =
        withContext(Dispatchers.IO) {
            val reader = openRandomAccessReader(mediaId) ?: throw SecurityException("Vault locked or media unavailable")
            reader.use {
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                try {
                    while (true) {
                        val n = it.read(buffer, 0, buffer.size)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        total += n
                    }
                    check(vaultUnlocked && total == it.totalPlaintextLength)
                    total
                } finally {
                    buffer.fill(0)
                }
            }
        }

    /**
     * Exports and verifies media in shared MediaStore storage. Caller must commit the gallery
     * index before calling removeVaultFile; this method never removes the source.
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
            val digest = MessageDigest.getInstance("SHA-256")
            val count = resolver.openOutputStream(insertedUri)?.use { out ->
                FileInputStream(encryptedFile).use { input ->
                    ChunkedAeadStreamCipher.decryptStream(input, DigestOutputStream(out, digest), dek).totalPlaintextLength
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
                check(resolver.update(insertedUri, commitValues, null, null) == 1) { "MediaStore publication failed" }
            }
            val expectedDigest = digest.digest()
            val readbackDigest = MessageDigest.getInstance("SHA-256")
            val readbackLength = resolver.openInputStream(insertedUri)?.use { input ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    readbackDigest.update(buffer, 0, n)
                    total += n
                }
                total
            }
            check(readbackLength == count && MessageDigest.isEqual(expectedDigest, readbackDigest.digest())) {
                "Restored media read-back verification failed"
            }
            count
        } catch (e: Exception) {
            runCatching { resolver.delete(insertedUri, null, null) }
            if (e is CancellationException) throw e
            return@withContext null
        }

        // Caller commits the gallery index before removing the encrypted source.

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

        if (destinationFile.exists()) return@withContext null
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

        if (!removeVaultFile(mediaId)) return@withContext null
        written
    }

    suspend fun removeVaultFile(mediaId: String): Boolean = withContext(Dispatchers.IO) {
        mutations.withLock {
            val record = encryptedDataStore.readVaultManifest().find { it.mediaId == mediaId }
                ?: return@withLock false
            val file = resolveConfinedVaultFile(record.encryptedFileName)
            if (file.exists() && !file.delete()) return@withLock false
            encryptedDataStore.removeVaultRecord(mediaId)
            activeRecords.remove(mediaId)
            true
        }
    }

    fun hasEncryptedFile(mediaId: String): Boolean {
        val record = activeRecords[mediaId] ?: return false
        val file = runCatching { resolveConfinedVaultFile(record.encryptedFileName) }.getOrNull()
            ?: return false
        return file.exists()
    }

    private fun wrapDek(dek: SecretKey, mediaId: String, biometricWrapping: Boolean): Pair<ByteArray, String> {
        val aad = "dek:$mediaId".toByteArray(Charsets.UTF_8)
        // Prefer the OS biometric-gated Keystore key whenever biometric authentication is active
        // (or when the biometric key is usable on this device), recording the exact key alias used.
        if (biometricWrapping) {
            val bioKey = keyProvider.getOrCreateBiometricVaultKey()
            return VaultKeystoreManager.encryptEnvelope(
                plaintext = dek.encoded,
                secretKey = bioKey,
                aad = aad,
            ) to VaultKeystoreManager.BIOMETRIC_VAULT_KEY_ALIAS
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
        check(vaultUnlocked)
        check(record.wrappedKeyAlias != VaultKeystoreManager.BIOMETRIC_VAULT_KEY_ALIAS ||
            preferBiometricKeyWrapping) { "Biometric unlock required" }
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
