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

    /** The user's own name as their bank statements print it; money "from" it is their own money. */
    val ownerNames: Set<String>
        get() = prefs.getStringSet(KEY_OWNER_NAMES, emptySet()).orEmpty()

    fun addOwnerNames(names: Collection<String>) {
        val cleaned = names.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleaned.isEmpty()) return
        prefs.edit().putStringSet(KEY_OWNER_NAMES, ownerNames + cleaned).apply()
    }

    // ---- automatic capture: what was last seen, for the health check (times only, never content)

    var listenerConnectedAt: Long
        get() = prefs.getLong(KEY_LISTENER_CONNECTED, 0)
        set(value) = prefs.edit().putLong(KEY_LISTENER_CONNECTED, value).apply()

    /** Any notification from the SMS app: proves the pipe works even on days with no bank SMS. */
    var smsAppSeenAt: Long
        get() = prefs.getLong(KEY_SMS_APP_SEEN, 0)
        set(value) = prefs.edit().putLong(KEY_SMS_APP_SEEN, value).apply()

    var bankCaptureAt: Long
        get() = prefs.getLong(KEY_BANK_CAPTURE, 0)
        set(value) = prefs.edit().putLong(KEY_BANK_CAPTURE, value).apply()

    var upiAppCaptureAt: Long
        get() = prefs.getLong(KEY_UPI_CAPTURE, 0)
        set(value) = prefs.edit().putLong(KEY_UPI_CAPTURE, value).apply()

    /** Post a "₹299 → MyJio ✓ / Change" notification after each capture. */
    var notifyOnCapture: Boolean
        get() = prefs.getBoolean(KEY_NOTIFY_CAPTURE, true)
        set(value) = prefs.edit().putBoolean(KEY_NOTIFY_CAPTURE, value).apply()

    /** When the listener last saw FinClave's own test notification. */
    var selfTestPassedAt: Long
        get() = prefs.getLong(KEY_TEST_PASSED, 0)
        set(value) = prefs.edit().putLong(KEY_TEST_PASSED, value).apply()

    /** The first-launch "record payments automatically?" question has been asked. */
    var captureIntroShown: Boolean
        get() = prefs.getBoolean(KEY_INTRO_SHOWN, false)
        set(value) = prefs.edit().putBoolean(KEY_INTRO_SHOWN, value).apply()

    /** "Not now" on the home screen's set-up banner. */
    var captureBannerSnoozedAt: Long
        get() = prefs.getLong(KEY_BANNER_SNOOZED, 0)
        set(value) = prefs.edit().putLong(KEY_BANNER_SNOOZED, value).apply()

    /** The last time the health check warned, so it warns at most once a day. */
    var healthWarnedAt: Long
        get() = prefs.getLong(KEY_HEALTH_WARNED, 0)
        set(value) = prefs.edit().putLong(KEY_HEALTH_WARNED, value).apply()

    // ---- insights

    /** The Sunday "week in review" notification. */
    var weeklyDigest: Boolean
        get() = prefs.getBoolean(KEY_WEEKLY_DIGEST, true)
        set(value) = prefs.edit().putBoolean(KEY_WEEKLY_DIGEST, value).apply()

    /** Notifications at 80% and 100% of a category's budget. */
    var budgetAlerts: Boolean
        get() = prefs.getBoolean(KEY_BUDGET_ALERTS, true)
        set(value) = prefs.edit().putBoolean(KEY_BUDGET_ALERTS, value).apply()

    /** The Monday (epoch day) of the last week a digest was sent for. */
    var digestSentForWeek: Long
        get() = prefs.getLong(KEY_DIGEST_SENT, 0)
        set(value) = prefs.edit().putLong(KEY_DIGEST_SENT, value).apply()

    /** Budget levels already told about in [month], as "categoryId:level". */
    fun budgetToldIn(month: java.time.YearMonth): Set<String> {
        val prefix = "$month|"
        return prefs.getStringSet(KEY_BUDGET_TOLD, emptySet()).orEmpty().filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }.toSet()
    }

    /** Older months are dropped: a new month starts every budget afresh. */
    fun addBudgetTold(month: java.time.YearMonth, keys: Collection<String>) {
        val kept = budgetToldIn(month) + keys
        prefs.edit().putStringSet(KEY_BUDGET_TOLD, kept.map { "$month|$it" }.toSet()).apply()
    }

    private companion object {
        const val KEY_WEEKLY_DIGEST = "insights_weekly_digest"
        const val KEY_BUDGET_ALERTS = "insights_budget_alerts"
        const val KEY_DIGEST_SENT = "insights_digest_sent_week"
        const val KEY_BUDGET_TOLD = "insights_budget_told"
        const val KEY_APP_LOCK = "app_lock_enabled"
        const val KEY_OWNER_NAMES = "owner_names"
        const val KEY_LISTENER_CONNECTED = "capture_listener_connected_at"
        const val KEY_SMS_APP_SEEN = "capture_sms_app_seen_at"
        const val KEY_BANK_CAPTURE = "capture_bank_at"
        const val KEY_UPI_CAPTURE = "capture_upi_app_at"
        const val KEY_NOTIFY_CAPTURE = "capture_notify"
        const val KEY_INTRO_SHOWN = "capture_intro_shown"
        const val KEY_BANNER_SNOOZED = "capture_banner_snoozed_at"
        const val KEY_TEST_PASSED = "capture_test_passed_at"
        const val KEY_HEALTH_WARNED = "capture_health_warned_at"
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
