package com.echovault.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.core.app.ActivityCompat
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.media3.common.util.UnstableApi
import com.echovault.app.crypto.LocalKeyManager
import com.echovault.app.crypto.SessionCrypto
import com.echovault.app.capture.CaptureService
import com.echovault.app.capture.CapturePlatformPolicy
import com.echovault.app.capture.CaptureSnapshot
import com.echovault.app.capture.CaptureState
import com.echovault.app.capture.CaptureStatusStore
import com.echovault.app.capture.CaptureConfig
import com.echovault.app.library.LibraryScreen
import com.echovault.app.security.AppLockManager
import com.echovault.app.security.OnboardingPreferences

class MainActivity : FragmentActivity() {
    private val keyManager by lazy {
        LocalKeyManager(java.io.File(filesDir, "keys/recording-keyset.json"))
    }
    private val appLockManager by lazy { AppLockManager(this) }
    private val onboardingPreferences by lazy { OnboardingPreferences(this) }
    private var appLocked by mutableStateOf(false)
    private var pendingCapturePermissionRequest = false

    @UnstableApi
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        appLocked = appLockManager.isEnabled
        setContent {
            EchoVaultTheme {
                val snapshot by CaptureStatusStore.snapshot.collectAsState()
                val context = LocalContext.current
                val initialCrypto = remember {
                    try {
                        keyManager.unlockWithDeviceKey()
                    } catch (exception: Exception) {
                        recordAppDiagnostic(
                            this@MainActivity,
                            DiagnosticComponent.STORAGE,
                            DiagnosticEvent.RECOVERY_KEY_UNLOCK_FAILED,
                            failure = exception,
                        )
                        null
                    }
                }
                var activeCrypto by remember { mutableStateOf<SessionCrypto?>(initialCrypto) }
                var keysetExists by remember { mutableStateOf(keyManager.hasKeyset()) }
                var keyReady by remember { mutableStateOf(initialCrypto != null) }
                var consentAccepted by remember { mutableStateOf(onboardingPreferences.hasAcceptedConsent) }
                var lockEnabled by remember { mutableStateOf(appLockManager.isEnabled) }
                var pinSetupError by remember { mutableStateOf<String?>(null) }
                var lockError by remember { mutableStateOf<String?>(null) }
                var recoveryPassphrase by remember { mutableStateOf("") }
                var recoveryPassphraseConfirmation by remember { mutableStateOf("") }
                var keyError by remember { mutableStateOf<String?>(null) }
                val deviceAuthenticationAvailable = remember {
                    BiometricManager.from(this).canAuthenticate(
                        BiometricManager.Authenticators.BIOMETRIC_STRONG or
                            BiometricManager.Authenticators.DEVICE_CREDENTIAL,
                    ) == BiometricManager.BIOMETRIC_SUCCESS
                }
                when {
                    !consentAccepted -> ConsentScreen(
                        onAccept = {
                            onboardingPreferences.acceptConsent()
                            consentAccepted = true
                        },
                    )
                    appLocked -> AppLockScreen(
                        error = lockError,
                        canUseDeviceAuthentication = deviceAuthenticationAvailable,
                        onUnlockWithPin = { pin ->
                            try {
                                if (appLockManager.verifyPin(pin)) {
                                    appLocked = false
                                    lockError = null
                                } else {
                                    lockError = "Incorrect app PIN."
                                }
                            } catch (exception: Exception) {
                                lockError = exception.message ?: "App lock could not be verified."
                            }
                        },
                        onDeviceAuthentication = {
                            authenticateDevice(
                                onSuccess = {
                                    appLocked = false
                                    lockError = null
                                },
                                onError = { message -> lockError = message },
                            )
                        },
                    )
                    else -> EchoVaultNavigation(
                        snapshot = snapshot,
                        crypto = activeCrypto,
                        keysetExists = keysetExists,
                        keyReady = keyReady,
                        recoveryPassphrase = recoveryPassphrase,
                        recoveryPassphraseConfirmation = recoveryPassphraseConfirmation,
                        keyError = keyError,
                        pinSetupError = pinSetupError,
                        appLockEnabled = lockEnabled,
                        pinExists = appLockManager.hasPin,
                        onStart = {
                            if (!keyReady) {
                                CaptureStatusStore.publish(
                                    CaptureSnapshot(detail = "Create or unlock the recovery key before recording."),
                                )
                            } else if (hasRequiredPermissions()) {
                                startCaptureService()
                            } else {
                                requestCapturePermissions()
                            }
                        },
                        onPause = { sendServiceAction(context, CaptureService.ACTION_PAUSE) },
                        onResume = { sendServiceAction(context, CaptureService.ACTION_RESUME) },
                        onStop = { sendServiceAction(context, CaptureService.ACTION_STOP) },
                        onPassphraseChanged = { recoveryPassphrase = it },
                        onPassphraseConfirmationChanged = { recoveryPassphraseConfirmation = it },
                        onKeyAction = {
                            val phrase = recoveryPassphrase.toCharArray()
                            try {
                                val unlocked = if (keysetExists) {
                                    keyManager.unlockWithPassphrase(phrase)
                                } else {
                                    if (recoveryPassphrase != recoveryPassphraseConfirmation) {
                                        throw IllegalArgumentException("Recovery passphrases do not match.")
                                    }
                                    keyManager.create(phrase)
                                }
                                activeCrypto = unlocked
                                keysetExists = true
                                keyReady = true
                                keyError = null
                                recoveryPassphrase = ""
                                recoveryPassphraseConfirmation = ""
                            } catch (exception: Exception) {
                                keyError = exception.message ?: "Recovery key could not be unlocked."
                            } finally {
                                phrase.fill('\u0000')
                            }
                        },
                        onSavePin = { pin, confirmation ->
                            try {
                                appLockManager.configurePin(pin, confirmation)
                                lockEnabled = true
                                pinSetupError = null
                                appLocked = false
                                true
                            } catch (exception: Exception) {
                                pinSetupError = exception.message ?: "App PIN could not be saved."
                                false
                            }
                        },
                        onClearPinError = { pinSetupError = null },
                        onDisableLock = {
                            appLockManager.disable()
                            lockEnabled = false
                        },
                        onLibraryBlocked = {
                            CaptureStatusStore.publish(
                                CaptureSnapshot(detail = "Unlock or create the recovery key before opening the library."),
                            )
                        },
                    )
                }
            }
        }
    }

    override fun onStop() {
        if (appLockManager.isEnabled) appLocked = true
        super.onStop()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != CAPTURE_PERMISSION_REQUEST_CODE || !pendingCapturePermissionRequest) return
        pendingCapturePermissionRequest = false
        if (hasRequiredPermissions()) {
            startCaptureService()
        } else {
            recordAppDiagnostic(
                this,
                DiagnosticComponent.CAPTURE,
                DiagnosticEvent.CAPTURE_PERMISSION_DENIED,
                DiagnosticSeverity.WARNING,
            )
            CaptureStatusStore.publish(
                CaptureSnapshot(
                    detail = "Capture did not start. Grant microphone and notification access to continue.",
                ),
            )
        }
    }

    private fun requestCapturePermissions() {
        pendingCapturePermissionRequest = true
        try {
            ActivityCompat.requestPermissions(
                this,
                requiredPermissions(),
                CAPTURE_PERMISSION_REQUEST_CODE,
            )
        } catch (exception: SecurityException) {
            pendingCapturePermissionRequest = false
            recordAppDiagnostic(
                this,
                DiagnosticComponent.CAPTURE,
                DiagnosticEvent.CAPTURE_PERMISSION_REQUEST_FAILED,
                failure = exception,
            )
            CaptureStatusStore.publish(
                CaptureSnapshot(
                    detail = "Android did not allow the permission prompt: " +
                        (exception.message ?: "permission request unavailable"),
                ),
            )
        } catch (exception: IllegalArgumentException) {
            pendingCapturePermissionRequest = false
            recordAppDiagnostic(
                this,
                DiagnosticComponent.CAPTURE,
                DiagnosticEvent.CAPTURE_PERMISSION_REQUEST_FAILED,
                failure = exception,
            )
            CaptureStatusStore.publish(
                CaptureSnapshot(
                    detail = "Android could not open the permission prompt: " +
                        (exception.message ?: "invalid permission request"),
                ),
            )
        }
    }

    private fun authenticateDevice(onSuccess: () -> Unit, onError: (String) -> Unit) {
        val prompt = BiometricPrompt(
            this,
            ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    onError(errString.toString())
                }
            },
        )
        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Unlock EchoVault")
            .setSubtitle("Authenticate with your device")
            .setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL,
            )
            .build()
        prompt.authenticate(promptInfo)
    }

    private fun requiredPermissions(): Array<String> =
        CapturePlatformPolicy.requiredPermissions(Build.VERSION.SDK_INT)

    private fun hasRequiredPermissions(): Boolean =
        requiredPermissions().all { permission ->
            ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
        }

    private fun startCaptureService() {
        try {
            val intent = Intent(this, CaptureService::class.java)
                .setAction(CaptureService.ACTION_START)
            ContextCompat.startForegroundService(this, intent)
        } catch (exception: SecurityException) {
            recordAppDiagnostic(
                this,
                DiagnosticComponent.CAPTURE,
                DiagnosticEvent.CAPTURE_SERVICE_START_FAILED,
                failure = exception,
            )
            CaptureStatusStore.publish(
                CaptureSnapshot(
                    state = CaptureState.FAILED,
                    detail = "Android denied microphone foreground access: ${exception.message ?: "permission required"}.",
                ),
            )
        } catch (exception: IllegalStateException) {
            recordAppDiagnostic(
                this,
                DiagnosticComponent.CAPTURE,
                DiagnosticEvent.CAPTURE_SERVICE_START_FAILED,
                failure = exception,
            )
            CaptureStatusStore.publish(
                CaptureSnapshot(
                    state = CaptureState.FAILED,
                    detail = "Android could not start the foreground recorder: ${exception.message ?: "service unavailable"}.",
                ),
            )
        }
    }

    private fun sendServiceAction(context: android.content.Context, action: String) {
        try {
            context.startService(Intent(context, CaptureService::class.java).setAction(action))
        } catch (exception: SecurityException) {
            recordAppDiagnostic(
                context,
                DiagnosticComponent.CAPTURE,
                DiagnosticEvent.CAPTURE_COMMAND_FAILED,
                failure = exception,
            )
            CaptureStatusStore.publish(
                CaptureSnapshot(
                    state = CaptureState.FAILED,
                    detail = "Android denied the recorder command: ${exception.message ?: "permission required"}.",
                ),
            )
        } catch (exception: IllegalStateException) {
            recordAppDiagnostic(
                context,
                DiagnosticComponent.CAPTURE,
                DiagnosticEvent.CAPTURE_COMMAND_FAILED,
                failure = exception,
            )
            CaptureStatusStore.publish(
                CaptureSnapshot(
                    state = CaptureState.FAILED,
                    detail = "The recorder is no longer available. Reopen EchoVault before starting again.",
                ),
            )
        }
    }

    private companion object {
        const val CAPTURE_PERMISSION_REQUEST_CODE = 0x4E41
    }
}
