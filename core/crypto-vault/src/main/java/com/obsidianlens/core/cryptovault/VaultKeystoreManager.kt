package com.obsidianlens.core.cryptovault

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

enum class KeystoreSecurityLevel(val label: String) {
    STRONGBOX_BIOMETRIC_GATED("StrongBox • Biometric/PIN Gated"),
    TEE_BIOMETRIC_GATED("TEE Keystore • Biometric/PIN Gated"),
    TEE_KEYSTORE("TEE Keystore • Non-Exportable"),
    SOFTWARE_FALLBACK("Keystore • Software Fallback"),
}

data class KeystoreHardwareStatus(
    val securityLevel: KeystoreSecurityLevel,
    val isHardwareBacked: Boolean,
    val isStrongBoxBacked: Boolean,
    val isUserAuthGated: Boolean,
    val authParametersSummary: String,
    val settingsKeyAlias: String = VaultKeystoreManager.SETTINGS_KEY_ALIAS,
    val biometricKeyAlias: String = VaultKeystoreManager.BIOMETRIC_VAULT_KEY_ALIAS,
)

/** Injectable key provider seam so unit tests can exercise AES-GCM without AndroidKeyStore HAL. */
interface VaultKeyProvider {
    fun getOrCreateSettingsKey(): SecretKey
    fun getOrCreateBiometricVaultKey(): SecretKey
    fun getKeyForAlias(alias: String): SecretKey = when (alias) {
        VaultKeystoreManager.BIOMETRIC_VAULT_KEY_ALIAS -> getOrCreateBiometricVaultKey()
        else -> getOrCreateSettingsKey()
    }
    fun inspectHardwareStatus(): KeystoreHardwareStatus
}

/**
 * Modern Android Keystore key lifecycle manager (zero dependency on deprecated
 * `androidx.security:security-crypto`).
 *
 * Manages two non-exportable AES-256-GCM keys:
 * 1. [SETTINGS_KEY_ALIAS]: hardware-backed key for encrypted Jetpack DataStore settings & metadata.
 * 2. [BIOMETRIC_VAULT_KEY_ALIAS]: hardware-backed key gated with biometric/PIN auth via
 *    `setUserAuthenticationParameters(timeout, AUTH_BIOMETRIC_STRONG | AUTH_DEVICE_CREDENTIAL)`
 *    on Android 11+ (API 30+), falling back to `setUserAuthenticationValidityDurationSeconds`
 *    on API 24–29.
 */
object VaultKeystoreManager : VaultKeyProvider {

    const val ANDROID_KEYSTORE_PROVIDER = "AndroidKeyStore"
    const val SETTINGS_KEY_ALIAS = "obsidian_lens_settings_kdk_v1"
    const val BIOMETRIC_VAULT_KEY_ALIAS = "obsidian_lens_vault_biometric_v1"
    const val BIOMETRIC_AUTH_TIMEOUT_SECONDS = 60

    const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
    const val GCM_IV_LENGTH_BYTES = 12
    const val GCM_TAG_LENGTH_BITS = 128

    private val secureRandom = SecureRandom()

    override fun getOrCreateSettingsKey(): SecretKey {
        loadExistingKey(SETTINGS_KEY_ALIAS)?.let { return it }
        return generateKeystoreAes256Key(
            alias = SETTINGS_KEY_ALIAS,
            requireUserAuthentication = false,
            preferStrongBox = true,
        )
    }

    override fun getOrCreateBiometricVaultKey(): SecretKey {
        loadExistingKey(BIOMETRIC_VAULT_KEY_ALIAS)?.let { return it }
        return runCatching {
            generateKeystoreAes256Key(
                alias = BIOMETRIC_VAULT_KEY_ALIAS,
                requireUserAuthentication = true,
                preferStrongBox = true,
            )
        }.getOrElse {
            // Device/emulator has no enrolled lock screen or biometric credential yet:
            // fall back cleanly to a non-exportable hardware-backed key without crashing.
            generateKeystoreAes256Key(
                alias = BIOMETRIC_VAULT_KEY_ALIAS,
                requireUserAuthentication = false,
                preferStrongBox = true,
            )
        }
    }

    override fun getKeyForAlias(alias: String): SecretKey = when (alias) {
        BIOMETRIC_VAULT_KEY_ALIAS -> getOrCreateBiometricVaultKey()
        else -> getOrCreateSettingsKey()
    }

    override fun inspectHardwareStatus(): KeystoreHardwareStatus {
        val vaultKey = runCatching { getOrCreateBiometricVaultKey() }.getOrNull()
        if (vaultKey == null) {
            return KeystoreHardwareStatus(
                securityLevel = KeystoreSecurityLevel.SOFTWARE_FALLBACK,
                isHardwareBacked = false,
                isStrongBoxBacked = false,
                isUserAuthGated = false,
                authParametersSummary = "Keystore unavailable",
            )
        }

        val keyInfo = runCatching {
            val factory = SecretKeyFactory.getInstance(vaultKey.algorithm, ANDROID_KEYSTORE_PROVIDER)
            factory.getKeySpec(vaultKey, KeyInfo::class.java) as KeyInfo
        }.getOrNull()

        if (keyInfo == null) {
            return KeystoreHardwareStatus(
                securityLevel = KeystoreSecurityLevel.SOFTWARE_FALLBACK,
                isHardwareBacked = false,
                isStrongBoxBacked = false,
                isUserAuthGated = false,
                authParametersSummary = "Local key fallback",
            )
        }

        val isStrongBox = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            keyInfo.securityLevel == KeyProperties.SECURITY_LEVEL_STRONGBOX
        } else {
            false
        }
        val isHardware = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            keyInfo.securityLevel == KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT ||
                keyInfo.securityLevel == KeyProperties.SECURITY_LEVEL_STRONGBOX
        } else {
            @Suppress("DEPRECATION")
            keyInfo.isInsideSecureHardware
        }
        val userAuthRequired = keyInfo.isUserAuthenticationRequired
        val level = when {
            isStrongBox && userAuthRequired -> KeystoreSecurityLevel.STRONGBOX_BIOMETRIC_GATED
            isHardware && userAuthRequired -> KeystoreSecurityLevel.TEE_BIOMETRIC_GATED
            isHardware -> KeystoreSecurityLevel.TEE_KEYSTORE
            else -> KeystoreSecurityLevel.SOFTWARE_FALLBACK
        }
        val authSummary = when {
            userAuthRequired && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ->
                "API 30+ setUserAuthenticationParameters(${BIOMETRIC_AUTH_TIMEOUT_SECONDS}s, BIOMETRIC_STRONG|DEVICE_CREDENTIAL)"
            userAuthRequired ->
                "API 24–29 user-auth gated (${BIOMETRIC_AUTH_TIMEOUT_SECONDS}s)"
            else ->
                "Hardware Keystore (enroll device lock screen for OS biometric gating)"
        }

        return KeystoreHardwareStatus(
            securityLevel = level,
            isHardwareBacked = isHardware,
            isStrongBoxBacked = isStrongBox,
            isUserAuthGated = userAuthRequired,
            authParametersSummary = authSummary,
        )
    }

    /** Generates a fresh random 256-bit Data Encryption Key (DEK) for chunked file AEAD. */
    fun generateRandomDek(): SecretKey {
        val generator = KeyGenerator.getInstance("AES")
        generator.init(256, secureRandom)
        return generator.generateKey()
    }

    /**
     * Explicit `AES/GCM/NoPadding` encryption with a fresh random 12-byte IV per entry
     * and optional AAD binding.
     *
     * Envelope wire format: `[version:1B = 0x01][iv:12B][ciphertext + 16B GCM tag]`.
     */
    fun encryptEnvelope(
        plaintext: ByteArray,
        secretKey: SecretKey,
        aad: ByteArray? = null,
    ): ByteArray {
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        // AndroidKeyStore with randomizedEncryptionRequired generates its own secure random IV
        // on ENCRYPT_MODE; for non-Keystore SecretKeys we explicitly supply a fresh 12-byte IV.
        val isAndroidKeystoreKey = secretKey.encoded == null
        val iv: ByteArray
        if (isAndroidKeystoreKey) {
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            iv = cipher.iv
        } else {
            iv = ByteArray(GCM_IV_LENGTH_BYTES).also(secureRandom::nextBytes)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        }
        require(iv.size == GCM_IV_LENGTH_BYTES) { "Expected 12-byte GCM IV, got ${iv.size}" }
        if (aad != null && aad.isNotEmpty()) {
            cipher.updateAAD(aad)
        }
        val ciphertext = cipher.doFinal(plaintext)
        return ByteArray(1 + GCM_IV_LENGTH_BYTES + ciphertext.size).apply {
            this[0] = ENVELOPE_VERSION
            System.arraycopy(iv, 0, this, 1, GCM_IV_LENGTH_BYTES)
            System.arraycopy(ciphertext, 0, this, 1 + GCM_IV_LENGTH_BYTES, ciphertext.size)
        }
    }

    /**
     * Explicit `AES/GCM/NoPadding` decryption verifying the 128-bit authentication tag and AAD.
     * Throws `AEADBadTagException` if ciphertext, IV, version, or AAD was tampered with.
     */
    fun decryptEnvelope(
        envelope: ByteArray,
        secretKey: SecretKey,
        aad: ByteArray? = null,
    ): ByteArray {
        val minSize = 1 + GCM_IV_LENGTH_BYTES + (GCM_TAG_LENGTH_BITS / 8)
        require(envelope.size >= minSize) { "Corrupt AES-GCM envelope (too short)" }
        require(envelope[0] == ENVELOPE_VERSION) { "Unsupported envelope version: ${envelope[0]}" }

        val iv = envelope.copyOfRange(1, 1 + GCM_IV_LENGTH_BYTES)
        val ciphertextOffset = 1 + GCM_IV_LENGTH_BYTES
        val ciphertextLength = envelope.size - ciphertextOffset

        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        if (aad != null && aad.isNotEmpty()) {
            cipher.updateAAD(aad)
        }
        return cipher.doFinal(envelope, ciphertextOffset, ciphertextLength)
    }

    private fun loadExistingKey(alias: String): SecretKey? = runCatching {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE_PROVIDER).apply { load(null) }
        val entry = keyStore.getEntry(alias, null) as? KeyStore.SecretKeyEntry
        entry?.secretKey
    }.getOrNull()

    private fun generateKeystoreAes256Key(
        alias: String,
        requireUserAuthentication: Boolean,
        preferStrongBox: Boolean,
    ): SecretKey {
        if (preferStrongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                return generateWithSpec(
                    alias = alias,
                    requireUserAuthentication = requireUserAuthentication,
                    useStrongBox = true,
                )
            } catch (_: StrongBoxUnavailableException) {
                // Fall back to TEE hardware Keystore
            } catch (_: Throwable) {
                // Some devices throw ProviderException instead of StrongBoxUnavailableException
            }
        }
        return generateWithSpec(
            alias = alias,
            requireUserAuthentication = requireUserAuthentication,
            useStrongBox = false,
        )
    }

    private fun generateWithSpec(
        alias: String,
        requireUserAuthentication: Boolean,
        useStrongBox: Boolean,
    ): SecretKey {
        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE_PROVIDER,
        )
        val builder = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)

        if (useStrongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            builder.setIsStrongBoxBacked(true)
        }

        if (requireUserAuthentication) {
            builder.setUserAuthenticationRequired(true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                builder.setUserAuthenticationParameters(
                    BIOMETRIC_AUTH_TIMEOUT_SECONDS,
                    KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL,
                )
            } else {
                @Suppress("DEPRECATION")
                builder.setUserAuthenticationValidityDurationSeconds(BIOMETRIC_AUTH_TIMEOUT_SECONDS)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                builder.setInvalidatedByBiometricEnrollment(false)
            }
        }

        keyGenerator.init(builder.build())
        return keyGenerator.generateKey()
    }

    private const val ENVELOPE_VERSION: Byte = 0x01
}
