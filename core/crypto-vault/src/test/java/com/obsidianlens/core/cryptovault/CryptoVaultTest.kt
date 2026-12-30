package com.obsidianlens.core.cryptovault

import android.graphics.Bitmap
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.exifinterface.media.ExifInterface
import androidx.media3.datasource.DataSpec
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class CryptoVaultTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class InMemoryTestKeyProvider : VaultKeyProvider {
        private val settingsKey: SecretKey = VaultKeystoreManager.generateRandomDek()
        private val vaultKey: SecretKey = VaultKeystoreManager.generateRandomDek()

        override fun getOrCreateSettingsKey(): SecretKey = settingsKey
        override fun getOrCreateBiometricVaultKey(): SecretKey = vaultKey
        override fun inspectHardwareStatus(): KeystoreHardwareStatus = KeystoreHardwareStatus(
            securityLevel = KeystoreSecurityLevel.STRONGBOX_BIOMETRIC_GATED,
            isHardwareBacked = true,
            isStrongBoxBacked = true,
            isUserAuthGated = true,
            authParametersSummary = "Test StrongBox provider",
        )
    }

    @Test
    fun aesGcmEnvelope_usesFreshRandomIvAndRejectsTamperingOrWrongAad() {
        val key = VaultKeystoreManager.generateRandomDek()
        val plaintext = "ObsidianLens-Secret-Payload".toByteArray(Charsets.UTF_8)
        val aad = "enc_strip_exif_on_share".toByteArray(Charsets.UTF_8)

        val env1 = VaultKeystoreManager.encryptEnvelope(plaintext, key, aad)
        val env2 = VaultKeystoreManager.encryptEnvelope(plaintext, key, aad)

        // Fresh 12-byte random IV per encryption
        val iv1 = env1.copyOfRange(1, 13)
        val iv2 = env2.copyOfRange(1, 13)
        assertFalse(iv1.contentEquals(iv2))
        assertFalse(env1.contentEquals(env2))

        assertArrayEquals(plaintext, VaultKeystoreManager.decryptEnvelope(env1, key, aad))

        // Wrong AAD must fail authentication
        try {
            VaultKeystoreManager.decryptEnvelope(env1, key, "wrong_key".toByteArray())
            fail("Expected AEADBadTagException on mismatched AAD")
        } catch (_: AEADBadTagException) {
            // expected
        }

        // Flip 1 bit in ciphertext
        val tampered = env1.copyOf()
        tampered[tampered.size - 1] = (tampered[tampered.size - 1].toInt() xor 0x01).toByte()
        try {
            VaultKeystoreManager.decryptEnvelope(tampered, key, aad)
            fail("Expected AEADBadTagException on tampered ciphertext")
        } catch (_: GeneralSecurityException) {
            // expected
        }
    }

    @Test
    fun encryptedVaultDataStore_encryptsEntriesWithRandomIvAndVerifiesPbkdf2Pin() = runTest {
        val testScope = TestScope(UnconfinedTestDispatcher(testScheduler))
        val dsFile = File(tempFolder.newFolder("ds"), "obsidian_test.preferences_pb")
        val prefsDataStore = PreferenceDataStoreFactory.create(
            scope = testScope.backgroundScope,
            produceFile = { dsFile },
        )
        val store = EncryptedVaultDataStore(prefsDataStore, InMemoryTestKeyProvider())

        store.ensureZeroTelemetryDefault()
        store.setStripExifOnShare(true)
        val rawFirst = store.readRawCiphertextBase64(EncryptedVaultDataStore.KEY_STRIP_EXIF.name)
        assertNotNull(rawFirst)
        assertFalse(rawFirst!!.contains("true"))

        // Re-writing the exact same value produces a brand-new random IV + ciphertext
        store.setStripExifOnShare(true)
        val rawSecond = store.readRawCiphertextBase64(EncryptedVaultDataStore.KEY_STRIP_EXIF.name)
        assertNotEquals(rawFirst, rawSecond)

        // PBKDF2 PIN storage & verification
        assertFalse(store.hasConfiguredPin())
        store.configureVaultPin("7391")
        assertTrue(store.hasConfiguredPin())
        assertTrue(store.verifyVaultPin("7391"))
        assertFalse(store.verifyVaultPin("1234"))

        val rawPin = store.readRawCiphertextBase64(EncryptedVaultDataStore.KEY_PIN_VERIFIER.name)
        assertNotNull(rawPin)
        assertFalse(rawPin!!.contains("7391"))

        val settings = store.settingsFlow.first()
        assertTrue(settings.stripExifOnShare)
        assertTrue(settings.zeroTelemetryEnforced)
        assertTrue(settings.hasConfiguredPin)
    }

    @Test
    fun chunkedAeadStream_roundTripsSeeksInSingleChunkAndDetectsChunkTampering() {
        val dek = VaultKeystoreManager.generateRandomDek()
        // 300 KB synthetic 4K video payload -> 5 chunks at 64 KB
        val totalLen = 300 * 1024
        val plaintext = ByteArray(totalLen).also { SecureRandom().nextBytes(it) }
        val encFile = File(tempFolder.root, "locked_4k_clip.obsv")

        FileOutputStream(encFile).use { out ->
            val header = ChunkedAeadStreamCipher.encryptStream(
                input = ByteArrayInputStream(plaintext),
                output = out,
                dek = dek,
                totalPlaintextLength = plaintext.size.toLong(),
                chunkSizeBytes = ChunkedAeadStreamCipher.DEFAULT_CHUNK_SIZE_BYTES,
            )
            assertEquals(5L, header.chunkCount)
            assertEquals(65_536, header.chunkSizeBytes)
        }

        // Full sequential stream decryption
        val fullDecrypted = ByteArrayOutputStream()
        encFile.inputStream().use { input ->
            ChunkedAeadStreamCipher.decryptStream(input, fullDecrypted, dek)
        }
        assertArrayEquals(plaintext, fullDecrypted.toByteArray())

        // Random-access seek straight to offset 200,000 (chunk #3) — must decrypt strictly 1 chunk!
        ChunkedAeadRandomAccessReader(encFile, dek).use { reader ->
            val seekOffset = 200_000L
            val readLen = 1024
            reader.seek(seekOffset)
            val slice = ByteArray(readLen)
            val actual = reader.read(slice, 0, readLen)
            assertEquals(readLen, actual)
            assertEquals(1, reader.decryptedChunkReadsCount)
            assertArrayEquals(
                plaintext.copyOfRange(seekOffset.toInt(), seekOffset.toInt() + readLen),
                slice,
            )
        }

        // Tamper 1 byte in chunk #2 -> must fail AEAD authentication
        val corrupted = encFile.readBytes()
        val chunk2ByteOffset = ChunkedAeadStreamCipher.HEADER_SIZE_BYTES +
            2 * (ChunkedAeadStreamCipher.DEFAULT_CHUNK_SIZE_BYTES + ChunkedAeadStreamCipher.GCM_TAG_BYTES) + 128
        corrupted[chunk2ByteOffset] = (corrupted[chunk2ByteOffset].toInt() xor 0xFF).toByte()
        try {
            ChunkedAeadStreamCipher.decryptStream(
                ByteArrayInputStream(corrupted),
                ByteArrayOutputStream(),
                dek,
            )
            fail("Expected AEADBadTagException on tampered chunk")
        } catch (_: GeneralSecurityException) {
            // expected
        }
    }

    @Test
    fun vaultEncryptedMediaDataSource_streamsWhileUnlockedAndBlocksWhenLocked() = runTest {
        val testScope = TestScope(UnconfinedTestDispatcher(testScheduler))
        val dsFile = File(tempFolder.newFolder("ds2"), "vault_media_test.preferences_pb")
        val prefsDataStore = PreferenceDataStoreFactory.create(
            scope = testScope.backgroundScope,
            produceFile = { dsFile },
        )
        val keyProvider = InMemoryTestKeyProvider()
        val dataStore = EncryptedVaultDataStore(prefsDataStore, keyProvider)
        val vaultDir = tempFolder.newFolder("obsidian_vault")
        val mediaStore = VaultMediaStore(vaultDir, dataStore, keyProvider)

        val payload = ByteArray(140 * 1024).also { SecureRandom().nextBytes(it) }
        mediaStore.encryptBytesIntoVault(
            mediaId = "vid_4k_01",
            fileName = "private_4k.mp4",
            mimeType = "video/mp4",
            plaintext = payload,
            chunkSizeBytes = 32 * 1024, // 32 KB AEAD segments
        )
        mediaStore.refreshUnlockedManifest(isUnlocked = true)

        val uri = VaultEncryptedMediaDataSource.buildUri("vid_4k_01")
        val ds = VaultEncryptedMediaDataSource(mediaStore)
        val startOffset = 70_000L
        val length = 4096L
        val openedLen = ds.open(DataSpec(uri, startOffset, length))
        assertEquals(length, openedLen)

        val buf = ByteArray(length.toInt())
        var total = 0
        while (total < buf.size) {
            val n = ds.read(buf, total, buf.size - total)
            if (n <= 0) break
            total += n
        }
        ds.close()
        assertEquals(length.toInt(), total)
        assertArrayEquals(payload.copyOfRange(70_000, 74_096), buf)

        // A data source opened before locking must also be revoked.
        ds.open(DataSpec(uri))
        mediaStore.lockAndClearInMemoryState()
        try {
            ds.read(ByteArray(32), 0, 32)
            fail("Expected existing reader to be revoked")
        } catch (_: IOException) { }
        ds.close()
        // Lock vault -> Media3 DataSource must immediately refuse access
        try {
            ds.open(DataSpec(uri))
            fail("Expected IOException when vault is locked")
        } catch (_: IOException) {
            // expected
        }
    }

    @Test
    fun privacyShareSanitizer_stripsGpsAndSensitiveExifTagsInPlace() {
        val jpegFile = File(tempFolder.root, "sample_with_gps.jpg")
        val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        FileOutputStream(jpegFile).use { fos ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 92, fos)
        }
        bitmap.recycle()

        val exifBefore = ExifInterface(jpegFile)
        exifBefore.setLatLong(37.7749, -122.4194)
        exifBefore.setAttribute(ExifInterface.TAG_MAKE, "Leica")
        exifBefore.setAttribute(ExifInterface.TAG_MODEL, "M11 Monochrom")
        exifBefore.setAttribute(ExifInterface.TAG_ARTIST, "Private Photographer")
        exifBefore.setAttribute(ExifInterface.TAG_BODY_SERIAL_NUMBER, "SN-99887766")
        exifBefore.saveAttributes()

        val strippedCount = PrivacyShareSanitizer.stripExifTagsInPlace(jpegFile)
        assertTrue("Expected at least 5 sensitive EXIF/GPS tags stripped", strippedCount >= 5)

        val exifAfter = ExifInterface(jpegFile)
        assertNull(exifAfter.latLong)
        assertNull(exifAfter.getAttribute(ExifInterface.TAG_GPS_LATITUDE))
        assertNull(exifAfter.getAttribute(ExifInterface.TAG_GPS_LONGITUDE))
        assertNull(exifAfter.getAttribute(ExifInterface.TAG_MAKE))
        assertNull(exifAfter.getAttribute(ExifInterface.TAG_MODEL))
        assertNull(exifAfter.getAttribute(ExifInterface.TAG_ARTIST))
        assertNull(exifAfter.getAttribute(ExifInterface.TAG_BODY_SERIAL_NUMBER))
    }

    @Test
    fun vaultRestoreBeforeDelete_preservesEncryptedFileWhenLockedAndRestoresExactBytesWhenUnlocked() = runTest {
        val testScope = TestScope(UnconfinedTestDispatcher(testScheduler))
        val dsFile = File(tempFolder.newFolder("ds3"), "vault_restore_test.preferences_pb")
        val prefsDataStore = PreferenceDataStoreFactory.create(
            scope = testScope.backgroundScope,
            produceFile = { dsFile },
        )
        val keyProvider = InMemoryTestKeyProvider()
        val dataStore = EncryptedVaultDataStore(prefsDataStore, keyProvider)
        val vaultDir = tempFolder.newFolder("obsidian_vault_restore")
        val mediaStore = VaultMediaStore(vaultDir, dataStore, keyProvider)

        // Biometric-unlocked session wraps DEKs with BIOMETRIC_VAULT_KEY_ALIAS
        mediaStore.refreshUnlockedManifest(isUnlocked = true, unlockedWithBiometric = true)
        val originalBytes = ByteArray(96 * 1024).also { SecureRandom().nextBytes(it) }
        val record = mediaStore.encryptBytesIntoVault(
            mediaId = "photo_bio_01",
            fileName = "secret_portrait.jpg",
            mimeType = "image/jpeg",
            plaintext = originalBytes,
        )
        assertEquals(VaultKeystoreManager.BIOMETRIC_VAULT_KEY_ALIAS, record.wrappedKeyAlias)
        val encryptedFile = File(vaultDir, record.encryptedFileName)
        val previousBytes = encryptedFile.readBytes()
        val repeatedImport = runCatching {
            mediaStore.encryptBytesIntoVault("photo_bio_01", "another.jpg", "image/jpeg", byteArrayOf(1, 2, 3))
        }
        assertTrue(repeatedImport.isFailure)
        assertArrayEquals(previousBytes, encryptedFile.readBytes())
        assertEquals(record, dataStore.readVaultManifest().single())

        // When locked, restore must fail AND leave the encrypted .obsv file intact
        mediaStore.lockAndClearInMemoryState()
        val restoreTarget = File(tempFolder.root, "restored_portrait.jpg")
        assertNull(mediaStore.restoreVaultFileToFile("photo_bio_01", restoreTarget))
        assertFalse(restoreTarget.exists())
        assertTrue(File(vaultDir, record.encryptedFileName).exists())

        // PIN unlock cannot open a biometric-wrapped item even when a fake test key is usable.
        mediaStore.refreshUnlockedManifest(isUnlocked = true, unlockedWithBiometric = false)
        assertNull(mediaStore.openRandomAccessReader("photo_bio_01"))
        assertNull(mediaStore.restoreVaultFileToFile("photo_bio_01", restoreTarget))

        // Unlock -> restore exports exact plaintext bytes BEFORE deleting encrypted .obsv copy
        mediaStore.refreshUnlockedManifest(isUnlocked = true, unlockedWithBiometric = true)
        val restoredLen = mediaStore.restoreVaultFileToFile("photo_bio_01", restoreTarget)
        assertEquals(originalBytes.size.toLong(), restoredLen)
        assertArrayEquals(originalBytes, restoreTarget.readBytes())
        assertFalse(File(vaultDir, record.encryptedFileName).exists())
        assertTrue(dataStore.readVaultManifest().isEmpty())
    }

    @Test
    fun vaultDeleteFailureRetainsManifest() = runTest {
        val testScope = TestScope(UnconfinedTestDispatcher(testScheduler))
        val dsFile = File(tempFolder.newFolder("ds_delete"), "vault_delete.preferences_pb")
        val prefs = PreferenceDataStoreFactory.create(
            scope = testScope.backgroundScope,
            produceFile = { dsFile },
        )
        val keys = InMemoryTestKeyProvider()
        val dataStore = EncryptedVaultDataStore(prefs, keys)
        val dir = tempFolder.newFolder("vault_delete")
        val store = VaultMediaStore(dir, dataStore, keys)
        store.refreshUnlockedManifest(true)
        val record = store.encryptBytesIntoVault("delete_test", "test.jpg", "image/jpeg", byteArrayOf(1, 2, 3))
        // Deterministically make filesystem deletion fail without touching real user media.
        val file = File(dir, record.encryptedFileName)
        assertTrue(file.delete())
        assertTrue(file.mkdir())
        File(file, "nonempty").writeText("test")
        assertFalse(store.removeVaultFile(record.mediaId))
        assertEquals(record, dataStore.readVaultManifest().single())
        assertEquals(record, store.getActiveRecord(record.mediaId))
    }

    @Test
    fun vaultSessionManager_enforcesPinLockoutAfterRepeatedFailedAttempts() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val testScope = TestScope(dispatcher)
        val dsFile = File(tempFolder.newFolder("ds4"), "vault_pin_lockout.preferences_pb")
        val prefsDataStore = PreferenceDataStoreFactory.create(
            scope = testScope.backgroundScope,
            produceFile = { dsFile },
        )
        val keyProvider = InMemoryTestKeyProvider()
        val dataStore = EncryptedVaultDataStore(prefsDataStore, keyProvider)
        dataStore.configureVaultPin("4829")

        var fakeNow = 1_000_000L
        val session = VaultSessionManager(
            encryptedDataStore = dataStore,
            vaultMediaStore = null,
            keyProvider = keyProvider,
            scope = testScope,
            nowMsProvider = { fakeNow },
        )

        // Enter 5 wrong PINs -> triggers 30s lockout
        repeat(5) {
            "0000".forEach { session.appendDigit(it.toString()) }
        }
        assertFalse(session.state.value.isUnlocked)
        assertEquals(5, session.state.value.failedPinAttempts)
        assertTrue(session.state.value.lockoutUntilEpochMs >= fakeNow + 30_000L)

        // Even the correct PIN is blocked during the lockout window
        "4829".forEach { session.appendDigit(it.toString()) }
        assertFalse(session.state.value.isUnlocked)

        // After cooldown expires, correct PIN succeeds and resets failure counter
        fakeNow += 31_000L
        "4829".forEach { session.appendDigit(it.toString()) }
        assertTrue(session.state.value.isUnlocked)
        assertEquals(0, session.state.value.failedPinAttempts)
    }
}
