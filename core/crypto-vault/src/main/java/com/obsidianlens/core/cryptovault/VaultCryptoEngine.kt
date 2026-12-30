package com.obsidianlens.core.cryptovault

import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job

data class VaultCipherSpec(
    val algorithm: String = "AES-256-GCM",
    val keystoreProvider: String = VaultKeystoreManager.ANDROID_KEYSTORE_PROVIDER,
    val keyAlias: String = VaultKeystoreManager.SETTINGS_KEY_ALIAS,
    val chunkSizeKb: Int = ChunkedAeadStreamCipher.DEFAULT_CHUNK_SIZE_BYTES / 1024,
    val usesDeprecatedSecurityCrypto: Boolean = false,
)

enum class VaultPinMode {
    VERIFY,
    CREATE_NEW,
    CONFIRM_NEW,
}

enum class VaultUnlockMethod {
    NONE,
    APP_PIN,
    BIOMETRIC_OS,
}

data class VaultLockState(
    val isUnlocked: Boolean = false,
    val unlockMethod: VaultUnlockMethod = VaultUnlockMethod.NONE,
    val enteredPin: String = "",
    val hasPinError: Boolean = false,
    val showPinHint: Boolean = false,
    val failedPinAttempts: Int = 0,
    val lockoutUntilEpochMs: Long = 0L,
    val pinMode: VaultPinMode = VaultPinMode.CREATE_NEW,
    val statusMessage: String = "Create a 4-digit Vault PIN or use Biometrics",
    val hardwareStatus: KeystoreHardwareStatus = KeystoreHardwareStatus(
        securityLevel = KeystoreSecurityLevel.TEE_KEYSTORE,
        isHardwareBacked = true,
        isStrongBoxBacked = false,
        isUserAuthGated = false,
        authParametersSummary = "Hardware Keystore • Unlock with Biometrics for OS key gating",
    ),
    val encryptedVaultFileCount: Int = 0,
    val cipherSpec: VaultCipherSpec = VaultCipherSpec(),
)

/**
 * Biometric & device-credential authenticator backed by Jetpack [BiometricPrompt]
 * (`BIOMETRIC_STRONG or DEVICE_CREDENTIAL`), gating the Android Keystore biometric key.
 */
object VaultBiometricAuthenticator {

    const val ALLOWED_AUTHENTICATORS: Int =
        BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL

    fun canAuthenticate(context: Context): Boolean {
        val status = BiometricManager.from(context).canAuthenticate(ALLOWED_AUTHENTICATORS)
        return status == BiometricManager.BIOMETRIC_SUCCESS
    }

    fun authenticate(
        activity: FragmentActivity,
        onSuccess: () -> Unit,
        onUnavailable: (String) -> Unit,
        onError: (String) -> Unit,
    ) {
        val manager = BiometricManager.from(activity)
        when (manager.canAuthenticate(ALLOWED_AUTHENTICATORS)) {
            BiometricManager.BIOMETRIC_SUCCESS -> {
                val executor = ContextCompat.getMainExecutor(activity)
                val prompt = BiometricPrompt(
                    activity,
                    executor,
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                            onSuccess()
                        }

                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                            if (errorCode != BiometricPrompt.ERROR_USER_CANCELED &&
                                errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON
                            ) {
                                onError(errString.toString())
                            }
                        }

                        override fun onAuthenticationFailed() {
                            onError("Biometric not recognized — try again")
                        }
                    },
                )

                val promptInfo = BiometricPrompt.PromptInfo.Builder()
                    .setTitle("Unlock Hardware-Backed Vault")
                    .setSubtitle("Authenticates non-exportable Android Keystore key (60s window)")
                    .setAllowedAuthenticators(ALLOWED_AUTHENTICATORS)
                    .build()

                prompt.authenticate(promptInfo)
            }
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> {
                onUnavailable("No device biometric or screen lock enrolled — use your Vault PIN")
            }
            else -> {
                onUnavailable("Biometric hardware unavailable — use your Vault PIN")
            }
        }
    }
}

/**
 * Hardware-backed encrypted Vault session controller backed by [EncryptedVaultDataStore]
 * (PBKDF2-HMAC-SHA256 salted PIN verifier stored with AES-256-GCM + random IV per entry),
 * [VaultKeystoreManager] hardware attestation inspection, and brute-force PIN lockout backoff.
 *
 * Contains zero hardcoded PINs and zero dependency on deprecated `androidx.security:security-crypto`.
 */
class VaultSessionManager(
    private val encryptedDataStore: EncryptedVaultDataStore? = null,
    private val vaultMediaStore: VaultMediaStore? = null,
    private val keyProvider: VaultKeyProvider = VaultKeystoreManager,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val nowMsProvider: () -> Long = { System.currentTimeMillis() },
) {
    private val _state = MutableStateFlow(VaultLockState())
    val state: StateFlow<VaultLockState> = _state.asStateFlow()

    private var pendingNewPin: String? = null
    private var authJob: Job? = null

    init {
        scope.launch {
            val hw = runCatching { keyProvider.inspectHardwareStatus() }
                .getOrElse { _state.value.hardwareStatus }
            val hasPin = encryptedDataStore?.hasConfiguredPin() ?: false
            val manifest = encryptedDataStore?.readVaultManifest().orEmpty()
            val allBiometricWrapped = manifest.isNotEmpty() &&
                manifest.all { it.wrappedKeyAlias == VaultKeystoreManager.BIOMETRIC_VAULT_KEY_ALIAS }
            val activeAlias = if (allBiometricWrapped || (manifest.isEmpty() && hw.isUserAuthGated)) {
                VaultKeystoreManager.BIOMETRIC_VAULT_KEY_ALIAS
            } else {
                VaultKeystoreManager.SETTINGS_KEY_ALIAS
            }
            _state.update {
                it.copy(
                    hardwareStatus = hw,
                    pinMode = if (hasPin) VaultPinMode.VERIFY else VaultPinMode.CREATE_NEW,
                    encryptedVaultFileCount = manifest.size,
                    cipherSpec = it.cipherSpec.copy(keyAlias = activeAlias),
                    statusMessage = if (hasPin) {
                        "Touch sensor or enter your 4-digit Vault PIN"
                    } else {
                        "First-time setup: create a 4-digit Vault PIN"
                    },
                )
            }
        }
    }

    fun appendDigit(digit: String) {
        val current = _state.value
        if (current.isUnlocked || current.enteredPin.length >= 4 || authJob?.isActive == true) return

        val now = nowMsProvider()
        if (current.pinMode == VaultPinMode.VERIFY && now < current.lockoutUntilEpochMs) {
            val remainingSec = ((current.lockoutUntilEpochMs - now + 999L) / 1000L).coerceAtLeast(1L)
            _state.update {
                it.copy(
                    enteredPin = "",
                    hasPinError = true,
                    statusMessage = "Too many failed attempts — retry in ${remainingSec}s or use Biometrics",
                )
            }
            return
        }

        val nextPin = current.enteredPin + digit
        if (nextPin.length < 4) {
            _state.update { it.copy(enteredPin = nextPin, hasPinError = false) }
            return
        }

        when (current.pinMode) {
            VaultPinMode.CREATE_NEW -> {
                pendingNewPin = nextPin
                _state.update {
                    it.copy(
                        enteredPin = "",
                        hasPinError = false,
                        pinMode = VaultPinMode.CONFIRM_NEW,
                        statusMessage = "Confirm your 4-digit Vault PIN",
                    )
                }
            }
            VaultPinMode.CONFIRM_NEW -> {
                val first = pendingNewPin
                if (first != null && first == nextPin) {
                    pendingNewPin = null
                    authJob = scope.launch {
                        encryptedDataStore?.configureVaultPin(nextPin)
                        vaultMediaStore?.refreshUnlockedManifest(
                            isUnlocked = true,
                            unlockedWithBiometric = false,
                        )
                        val count = encryptedDataStore?.readVaultManifest()?.size ?: 0
                        _state.update {
                            it.copy(
                                isUnlocked = true,
                                unlockMethod = VaultUnlockMethod.APP_PIN,
                                enteredPin = "",
                                hasPinError = false,
                                failedPinAttempts = 0,
                                lockoutUntilEpochMs = 0L,
                                showPinHint = false,
                                pinMode = VaultPinMode.VERIFY,
                                encryptedVaultFileCount = count,
                                cipherSpec = it.cipherSpec.copy(
                                    keyAlias = VaultKeystoreManager.SETTINGS_KEY_ALIAS,
                                ),
                                statusMessage = "Vault unlocked via App PIN (Hardware Keystore AES-GCM)",
                            )
                        }
                    }
                } else {
                    pendingNewPin = null
                    _state.update {
                        it.copy(
                            enteredPin = "",
                            hasPinError = true,
                            pinMode = VaultPinMode.CREATE_NEW,
                            statusMessage = "PINs did not match — enter a new 4-digit PIN",
                        )
                    }
                }
            }
            VaultPinMode.VERIFY -> {
                authJob = scope.launch {
                    val valid = encryptedDataStore?.verifyVaultPin(nextPin) ?: false
                    if (valid) {
                        vaultMediaStore?.refreshUnlockedManifest(
                            isUnlocked = true,
                            unlockedWithBiometric = false,
                        )
                        val manifest = encryptedDataStore.readVaultManifest()
                        val hasBioWrappedItems = manifest.any {
                            it.wrappedKeyAlias == VaultKeystoreManager.BIOMETRIC_VAULT_KEY_ALIAS
                        }
                        _state.update {
                            it.copy(
                                isUnlocked = true,
                                unlockMethod = VaultUnlockMethod.APP_PIN,
                                enteredPin = "",
                                hasPinError = false,
                                failedPinAttempts = 0,
                                lockoutUntilEpochMs = 0L,
                                showPinHint = false,
                                encryptedVaultFileCount = manifest.size,
                                cipherSpec = it.cipherSpec.copy(
                                    keyAlias = VaultKeystoreManager.SETTINGS_KEY_ALIAS,
                                ),
                                statusMessage = if (hasBioWrappedItems) {
                                    "Vault unlocked via App PIN — biometric-wrapped files require Biometric unlock"
                                } else {
                                    "Vault unlocked via App PIN (Hardware Keystore)"
                                },
                            )
                        }
                    } else {
                        val failures = current.failedPinAttempts + 1
                        val lockoutMs = computeLockoutDurationMs(failures)
                        val lockoutUntil = if (lockoutMs > 0L) nowMsProvider() + lockoutMs else 0L
                        val msg = if (lockoutMs > 0L) {
                            "Too many failed attempts — locked for ${lockoutMs / 1000L}s (or use Biometrics)"
                        } else {
                            val remaining = MAX_FREE_PIN_ATTEMPTS - failures
                            "Incorrect Vault PIN ($remaining attempt${if (remaining == 1) "" else "s"} left)"
                        }
                        _state.update {
                            it.copy(
                                enteredPin = "",
                                hasPinError = true,
                                failedPinAttempts = failures,
                                lockoutUntilEpochMs = lockoutUntil,
                                showPinHint = false,
                                statusMessage = msg,
                            )
                        }
                    }
                }
            }
        }
    }

    fun deleteDigit() {
        _state.update { current ->
            current.copy(
                enteredPin = current.enteredPin.dropLast(1),
                hasPinError = false,
            )
        }
    }

    fun unlockWithBiometric() {
        authJob?.cancel()
        authJob = scope.launch {
            val hw = runCatching { keyProvider.inspectHardwareStatus() }
                .getOrElse { _state.value.hardwareStatus }
            val bioGated = hw.isUserAuthGated
            vaultMediaStore?.refreshUnlockedManifest(
                isUnlocked = true,
                unlockedWithBiometric = bioGated,
            )
            val count = encryptedDataStore?.readVaultManifest()?.size ?: 0
            val hasPin = encryptedDataStore?.hasConfiguredPin() ?: false
            _state.update { current ->
                current.copy(
                    isUnlocked = true,
                    unlockMethod = VaultUnlockMethod.BIOMETRIC_OS,
                    enteredPin = "",
                    hasPinError = false,
                    failedPinAttempts = 0,
                    lockoutUntilEpochMs = 0L,
                    showPinHint = false,
                    hardwareStatus = hw,
                    pinMode = if (hasPin) VaultPinMode.VERIFY else VaultPinMode.CREATE_NEW,
                    encryptedVaultFileCount = count,
                    cipherSpec = current.cipherSpec.copy(
                        keyAlias = if (bioGated) {
                            VaultKeystoreManager.BIOMETRIC_VAULT_KEY_ALIAS
                        } else {
                            VaultKeystoreManager.SETTINGS_KEY_ALIAS
                        },
                    ),
                    statusMessage = if (bioGated) {
                        "Unlocked with OS Biometric-Gated Keystore key"
                    } else {
                        "Unlocked via Biometric prompt (Hardware Keystore)"
                    },
                )
            }
        }
    }

    fun updateEncryptedFileCount(count: Int) {
        _state.update { it.copy(encryptedVaultFileCount = count) }
    }

    fun lock() {
        authJob?.cancel()
        pendingNewPin = null
        vaultMediaStore?.lockAndClearInMemoryState()
        _state.update { current ->
            current.copy(
                isUnlocked = false,
                unlockMethod = VaultUnlockMethod.NONE,
                pinMode = if (current.pinMode == VaultPinMode.CONFIRM_NEW) VaultPinMode.CREATE_NEW else current.pinMode,
                enteredPin = "",
                hasPinError = false,
                statusMessage = if (current.pinMode == VaultPinMode.VERIFY) {
                    "Touch sensor or enter your 4-digit Vault PIN"
                } else {
                    "First-time setup: create a 4-digit Vault PIN"
                },
            )
        }
    }

    companion object {
        const val MAX_FREE_PIN_ATTEMPTS = 5
        const val BASE_LOCKOUT_MS = 30_000L
        const val MAX_LOCKOUT_MS = 300_000L

        internal fun computeLockoutDurationMs(failedAttempts: Int): Long {
            if (failedAttempts < MAX_FREE_PIN_ATTEMPTS) return 0L
            val exponent = (failedAttempts - MAX_FREE_PIN_ATTEMPTS).coerceAtMost(4)
            return (BASE_LOCKOUT_MS shl exponent).coerceAtMost(MAX_LOCKOUT_MS)
        }
    }
}
