package com.finclave.app.security

import android.content.Context
import android.os.SystemClock
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class Prefs(context: Context) {
    private val prefs = context.getSharedPreferences("finclave_prefs", Context.MODE_PRIVATE)

    var appLockEnabled: Boolean
        get() = prefs.getBoolean(KEY_APP_LOCK, true)
        set(value) = prefs.edit().putBoolean(KEY_APP_LOCK, value).apply()

    private companion object {
        const val KEY_APP_LOCK = "app_lock_enabled"
    }
}

/**
 * Guards the main UI behind the phone's own fingerprint/face/PIN. The app locks on a cold
 * start and after it has been in the background for longer than [GRACE_MILLIS].
 *
 * Observes the process lifecycle, so brief trips to the file picker or share sheet don't
 * count as leaving. Paths that only add data (share, and later the cash tile) are not locked.
 */
class AppLock(private val context: Context, private val prefs: Prefs) : DefaultLifecycleObserver {

    private val _locked = MutableStateFlow(shouldLock())
    val locked: StateFlow<Boolean> = _locked.asStateFlow()

    private var backgroundedAt = 0L

    /** False when the phone has no screen lock at all; there is then nothing to authenticate with. */
    fun isDeviceSecure(): Boolean =
        BiometricManager.from(context).canAuthenticate(AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS

    val isEnabled: Boolean get() = prefs.appLockEnabled

    fun setEnabled(enabled: Boolean) {
        prefs.appLockEnabled = enabled
        if (!enabled) _locked.value = false
    }

    private fun shouldLock(): Boolean = prefs.appLockEnabled && isDeviceSecure()

    override fun onStop(owner: LifecycleOwner) {
        backgroundedAt = SystemClock.elapsedRealtime()
    }

    override fun onStart(owner: LifecycleOwner) {
        val away = SystemClock.elapsedRealtime() - backgroundedAt
        if (backgroundedAt != 0L && away > GRACE_MILLIS && shouldLock()) _locked.value = true
    }

    fun prompt(activity: FragmentActivity) {
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                _locked.value = false
            }
        }
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Unlock FinClave")
            .setAllowedAuthenticators(AUTHENTICATORS)
            .build()
        BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), callback).authenticate(info)
    }

    private companion object {
        const val AUTHENTICATORS = BIOMETRIC_WEAK or DEVICE_CREDENTIAL
        const val GRACE_MILLIS = 60_000L
    }
}
