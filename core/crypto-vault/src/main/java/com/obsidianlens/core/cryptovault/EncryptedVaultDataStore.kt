package com.obsidianlens.core.cryptovault

import android.content.Context
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

private val Context.obsidianEncryptedPrefsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "obsidian_vault_encrypted_settings",
)

data class VaultMediaRecord(
    val mediaId: String,
    val fileName: String,
    val mimeType: String,
    val encryptedFileName: String,
    val originalSizeBytes: Long,
    val chunkSizeBytes: Int,
    val wrappedDekBase64: String,
    val createdAtMs: Long,
    val wrappedKeyAlias: String = VaultKeystoreManager.SETTINGS_KEY_ALIAS,
    val originalMediaUri: String? = null,
)

data class EncryptedAppSettings(
    val stripExifOnShare: Boolean = true,
    val zeroTelemetryEnforced: Boolean = true,
    val useDynamicColor: Boolean = false,
    val gridColumns: Int = 3,
    val hasConfiguredPin: Boolean = false,
)

/**
 * Encrypted Jetpack DataStore for app privacy settings, salted PBKDF2 Vault PIN verifier,
 * and encrypted Vault media metadata.
 *
 * Replaces deprecated `androidx.security:security-crypto` (`EncryptedSharedPreferences`)
 * with explicit `AES/GCM/NoPadding` encryption + a fresh random 12-byte IV stored per entry
 * and preference-key AAD binding to prevent cross-entry ciphertext substitution.
 */
class EncryptedVaultDataStore(
    private val dataStore: DataStore<Preferences>,
    private val keyProvider: VaultKeyProvider = VaultKeystoreManager,
) {
    constructor(context: Context, keyProvider: VaultKeyProvider = VaultKeystoreManager) : this(
        dataStore = context.applicationContext.obsidianEncryptedPrefsDataStore,
        keyProvider = keyProvider,
    )

    val settingsFlow: Flow<EncryptedAppSettings> = dataStore.data.map { prefs ->
        EncryptedAppSettings(
            stripExifOnShare = decryptString(prefs, KEY_STRIP_EXIF)?.toBooleanStrictOrNull() ?: true,
            zeroTelemetryEnforced = decryptString(prefs, KEY_ZERO_TELEMETRY)?.toBooleanStrictOrNull() ?: true,
            useDynamicColor = decryptString(prefs, KEY_DYNAMIC_COLOR)?.toBooleanStrictOrNull() ?: false,
            gridColumns = decryptString(prefs, KEY_GRID_COLUMNS)?.toIntOrNull()?.coerceIn(2, 5) ?: 3,
            hasConfiguredPin = !decryptString(prefs, KEY_PIN_VERIFIER).isNullOrBlank(),
        )
    }

    val vaultManifestFlow: Flow<List<VaultMediaRecord>> = dataStore.data.map { prefs ->
        parseManifestJson(readManifestString(prefs))
    }

    suspend fun setStripExifOnShare(enabled: Boolean) {
        writeEncryptedEntry(KEY_STRIP_EXIF, enabled.toString())
    }

    suspend fun setUseDynamicColor(enabled: Boolean) {
        writeEncryptedEntry(KEY_DYNAMIC_COLOR, enabled.toString())
    }

    suspend fun setGridColumns(columns: Int) {
        writeEncryptedEntry(KEY_GRID_COLUMNS, columns.coerceIn(2, 5).toString())
    }

    suspend fun ensureZeroTelemetryDefault() {
        val prefs = dataStore.data.first()
        if (prefs[KEY_ZERO_TELEMETRY] == null) {
            writeEncryptedEntry(KEY_ZERO_TELEMETRY, "true")
        }
    }

    suspend fun hasConfiguredPin(): Boolean {
        val prefs = dataStore.data.first()
        return !decryptString(prefs, KEY_PIN_VERIFIER).isNullOrBlank()
    }

    /**
     * Hashes a 4-digit Vault PIN using PBKDF2WithHmacSHA256 (100,000 iterations, random 16-byte salt)
     * and stores the verifier encrypted with AES-256-GCM + fresh random IV in Jetpack DataStore.
     */
    suspend fun configureVaultPin(pin: String) {
        require(pin.length == 4 && pin.all { it.isDigit() }) { "Vault PIN must be 4 digits" }
        val salt = ByteArray(PIN_SALT_BYTES).also { SecureRandom().nextBytes(it) }
        val hash = derivePinHash(pin, salt)
        val payload = "${encodeB64(salt)}:${encodeB64(hash)}"
        writeEncryptedEntry(KEY_PIN_VERIFIER, payload)
    }

    /** Verifies a PIN in constant time against the encrypted PBKDF2 verifier in DataStore. */
    suspend fun verifyVaultPin(pin: String): Boolean {
        val prefs = dataStore.data.first()
        val stored = decryptString(prefs, KEY_PIN_VERIFIER) ?: return false
        val parts = stored.split(':')
        if (parts.size != 2) return false
        val salt = runCatching { decodeB64(parts[0]) }.getOrNull() ?: return false
        val expectedHash = runCatching { decodeB64(parts[1]) }.getOrNull() ?: return false
        val candidateHash = derivePinHash(pin, salt)
        return MessageDigest.isEqual(expectedHash, candidateHash)
    }

    suspend fun readVaultManifest(): List<VaultMediaRecord> {
        val prefs = dataStore.data.first()
        return parseManifestJson(readManifestString(prefs))
    }

    suspend fun upsertVaultRecord(record: VaultMediaRecord) {
        dataStore.edit { prefs ->
            val existing = parseManifestJson(readManifestString(prefs)).filterNot { it.mediaId == record.mediaId }
            prefs[KEY_VAULT_MANIFEST] = encryptString(KEY_VAULT_MANIFEST, serializeManifestJson(listOf(record) + existing))
        }
    }

    suspend fun removeVaultRecord(mediaId: String): VaultMediaRecord? {
        var removed: VaultMediaRecord? = null
        dataStore.edit { prefs ->
            val current = parseManifestJson(readManifestString(prefs))
            removed = current.find { it.mediaId == mediaId }
            if (removed != null) {
                prefs[KEY_VAULT_MANIFEST] = encryptString(KEY_VAULT_MANIFEST, serializeManifestJson(current.filterNot { it.mediaId == mediaId }))
            }
        }
        return removed
    }

    /** Exposed for unit tests to inspect raw encrypted DataStore values and verify random IVs. */
    suspend fun readRawCiphertextBase64(keyName: String): String? {
        val prefs = dataStore.data.first()
        return prefs[stringPreferencesKey(keyName)]
    }

    private suspend fun writeEncryptedEntry(key: Preferences.Key<String>, plaintext: String) {
        val encoded = encryptString(key, plaintext)
        dataStore.edit { prefs -> prefs[key] = encoded }
    }

    private fun readManifestString(prefs: Preferences): String? =
        if (prefs[KEY_VAULT_MANIFEST] == null) null else
            checkNotNull(decryptString(prefs, KEY_VAULT_MANIFEST)) { "Vault manifest unreadable; refusing to overwrite" }

    private fun encryptString(key: Preferences.Key<String>, plaintext: String): String {
        val secretKey = keyProvider.getOrCreateSettingsKey()
        val aad = key.name.toByteArray(Charsets.UTF_8)
        val envelope = VaultKeystoreManager.encryptEnvelope(
            plaintext = plaintext.toByteArray(Charsets.UTF_8),
            secretKey = secretKey,
            aad = aad,
        )
        return encodeB64(envelope)
    }

    private fun decryptString(prefs: Preferences, key: Preferences.Key<String>): String? {
        val encoded = prefs[key] ?: return null
        return runCatching {
            val secretKey = keyProvider.getOrCreateSettingsKey()
            val envelope = decodeB64(encoded)
            val aad = key.name.toByteArray(Charsets.UTF_8)
            String(
                VaultKeystoreManager.decryptEnvelope(envelope, secretKey, aad),
                Charsets.UTF_8,
            )
        }.getOrNull()
    }

    private fun derivePinHash(pin: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, PIN_PBKDF2_ITERATIONS, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun serializeManifestJson(records: List<VaultMediaRecord>): String {
        val array = JSONArray()
        records.forEach { rec ->
            array.put(
                JSONObject().apply {
                    put("mediaId", rec.mediaId)
                    put("fileName", rec.fileName)
                    put("mimeType", rec.mimeType)
                    put("encryptedFileName", rec.encryptedFileName)
                    put("originalSizeBytes", rec.originalSizeBytes)
                    put("chunkSizeBytes", rec.chunkSizeBytes)
                    put("wrappedDekBase64", rec.wrappedDekBase64)
                    put("createdAtMs", rec.createdAtMs)
                    put("wrappedKeyAlias", rec.wrappedKeyAlias)
                    if (!rec.originalMediaUri.isNullOrBlank()) {
                        put("originalMediaUri", rec.originalMediaUri)
                    }
                },
            )
        }
        return array.toString()
    }

    private fun parseManifestJson(json: String?): List<VaultMediaRecord> {
        if (json.isNullOrBlank()) return emptyList()
        return run {
            val array = JSONArray(json)
            buildList(array.length()) {
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    add(
                        VaultMediaRecord(
                            mediaId = obj.getString("mediaId"),
                            fileName = obj.getString("fileName"),
                            mimeType = obj.optString("mimeType", "application/octet-stream"),
                            encryptedFileName = obj.getString("encryptedFileName"),
                            originalSizeBytes = obj.optLong("originalSizeBytes", 0L),
                            chunkSizeBytes = obj.optInt(
                                "chunkSizeBytes",
                                ChunkedAeadStreamCipher.DEFAULT_CHUNK_SIZE_BYTES,
                            ),
                            wrappedDekBase64 = obj.getString("wrappedDekBase64"),
                            createdAtMs = obj.optLong("createdAtMs", 0L),
                            wrappedKeyAlias = obj.optString(
                                "wrappedKeyAlias",
                                VaultKeystoreManager.SETTINGS_KEY_ALIAS,
                            ),
                            originalMediaUri = obj.optString("originalMediaUri", "").takeIf { it.isNotBlank() },
                        ),
                    )
                }
            }
        }
    }

    private fun encodeB64(bytes: ByteArray): String =
        Base64.encodeToString(bytes, Base64.NO_WRAP)

    private fun decodeB64(text: String): ByteArray =
        Base64.decode(text, Base64.NO_WRAP)

    companion object {
        val KEY_STRIP_EXIF = stringPreferencesKey("enc_strip_exif_on_share")
        val KEY_ZERO_TELEMETRY = stringPreferencesKey("enc_zero_telemetry_enforced")
        val KEY_DYNAMIC_COLOR = stringPreferencesKey("enc_use_dynamic_color")
        val KEY_GRID_COLUMNS = stringPreferencesKey("enc_grid_columns")
        val KEY_PIN_VERIFIER = stringPreferencesKey("enc_vault_pin_verifier")
        val KEY_VAULT_MANIFEST = stringPreferencesKey("enc_vault_media_manifest")

        private const val PIN_SALT_BYTES = 16
        private const val PIN_PBKDF2_ITERATIONS = 100_000
    }
}
