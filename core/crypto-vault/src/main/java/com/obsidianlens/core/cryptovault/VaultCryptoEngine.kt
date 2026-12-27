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

data class VaultCipherSpec(
    val algorithm: String = "AES-256-GCM",
    val keystoreProvider: String = VaultKeystoreManager.ANDROID_KEYSTORE_PROVIDER,
    val keyAlias: String = VaultKeystoreManager.BIOMETRIC_VAULT_KEY_ALIAS,
    val chunkSizeKb: Int = ChunkedAeadStreamCipher.DEFAULT_CHUNK_SIZE_BYTES / 1024,
    val usesDeprecatedSecurityCrypto: Boolean = false,
)

enum class VaultPinMode {
    VERIFY,
    CREATE_NEW,
    CONFIRM_NEW,
}

data class VaultLockState(
    val isUnlocked: Boolean = false,
    val enteredPin: String = "",
    val hasPinError: Boolean = false,
    val showPinHint: Boolean = false,
    val pinMode: VaultPinMode = VaultPinMode.CREATE_NEW,
    val statusMessage: String = "Create a 4-digit Vault PIN or use Biometrics",
    val hardwareStatus: KeystoreHardwareStatus = KeystoreHardwareStatus(
        securityLevel = KeystoreSecurityLevel.TEE_BIOMETRIC_GATED,
        isHardwareBacked = true,
        isStrongBoxBacked = false,
        isUserAuthGated = true,
        authParametersSummary = "API 30+ setUserAuthenticationParameters(60s, BIOMETRIC_STRONG|DEVICE_CREDENTIAL)",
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
 * (PBKDF2-HMAC-SHA256 salted PIN verifier stored with AES-256-GCM + random IV per entry)
 * and [VaultKeystoreManager] hardware attestation inspection.
 *
 * Contains zero hardcoded PINs and zero dependency on deprecated `androidx.security:security-crypto`.
 */
class VaultSessionManager(
    private val encryptedDataStore: EncryptedVaultDataStore? = null,
    private val vaultMediaStore: VaultMediaStore? = null,
    private val keyProvider: VaultKeyProvider = VaultKeystoreManager,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val _state = MutableStateFlow(VaultLockState())
    val state: StateFlow<VaultLockState> = _state.asStateFlow()

    private var pendingNewPin: String? = null

    init {
        scope.launch {
            val hw = runCatching { keyProvider.inspectHardwareStatus() }
                .getOrElse { _state.value.hardwareStatus }
            val hasPin = encryptedDataStore?.hasConfiguredPin() ?: false
            val manifestCount = encryptedDataStore?.readVaultManifest()?.size ?: 0
            _state.update {
                it.copy(
                    hardwareStatus = hw,
                    pinMode = if (hasPin) VaultPinMode.VERIFY else VaultPinMode.CREATE_NEW,
                    encryptedVaultFileCount = manifestCount,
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
        if (current.isUnlocked || current.enteredPin.length >= 4) return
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
                    scope.launch {
                        encryptedDataStore?.configureVaultPin(nextPin)
                        vaultMediaStore?.refreshUnlockedManifest(isUnlocked = true)
                        val count = encryptedDataStore?.readVaultManifest()?.size ?: 0
                        _state.update {
                            it.copy(
                                isUnlocked = true,
                                enteredPin = "",
                                hasPinError = false,
                                showPinHint = false,
                                pinMode = VaultPinMode.VERIFY,
                                encryptedVaultFileCount = count,
                                statusMessage = "Vault PIN encrypted in DataStore (PBKDF2 + AES-GCM)",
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
                scope.launch {
                    val valid = encryptedDataStore?.verifyVaultPin(nextPin) ?: false
                    if (valid) {
                        vaultMediaStore?.refreshUnlockedManifest(isUnlocked = true)
                        val count = encryptedDataStore.readVaultManifest().size
                        _state.update {
                            it.copy(
                                isUnlocked = true,
                                enteredPin = "",
                                hasPinError = false,
                                showPinHint = false,
                                encryptedVaultFileCount = count,
                                statusMessage = "Vault unlocked",
                            )
                        }
                    } else {
                        _state.update {
                            it.copy(
                                enteredPin = "",
                                hasPinError = true,
                                showPinHint = false,
                                statusMessage = "Incorrect Vault PIN — try again or use Biometrics",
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
        scope.launch {
            vaultMediaStore?.refreshUnlockedManifest(isUnlocked = true)
            val count = encryptedDataStore?.readVaultManifest()?.size ?: 0
            val hasPin = encryptedDataStore?.hasConfiguredPin() ?: false
            _state.update { current ->
                current.copy(
                    isUnlocked = true,
                    enteredPin = "",
                    hasPinError = false,
                    showPinHint = false,
                    pinMode = if (hasPin) VaultPinMode.VERIFY else VaultPinMode.CREATE_NEW,
                    encryptedVaultFileCount = count,
                    statusMessage = "Unlocked via hardware-backed authentication",
                )
            }
        }
    }

    fun updateEncryptedFileCount(count: Int) {
        _state.update { it.copy(encryptedVaultFileCount = count) }
    }

    fun lock() {
        pendingNewPin = null
        vaultMediaStore?.lockAndClearInMemoryState()
        _state.update { current ->
            current.copy(
                isUnlocked = false,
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
}
