package com.finclave.app.capture

import android.content.Context
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.finclave.app.MainActivity
import com.finclave.app.R
import com.finclave.app.container
import com.finclave.app.security.Prefs
import java.util.concurrent.TimeUnit

/** Everything that decides whether automatic capture is working, in one place for the screen and the daily check. */
data class CaptureStatus(
    val accessGranted: Boolean,
    val notificationsAllowed: Boolean,
    val batteryUnrestricted: Boolean,
    val listenerConnectedAt: Long,
    val smsAppSeenAt: Long,
    val bankCaptureAt: Long,
    val upiAppCaptureAt: Long,
    val testPassedAt: Long,
) {
    /** Set up once: from then on, losing access is a problem worth a warning. */
    val everWorked: Boolean get() = listenerConnectedAt > 0 || bankCaptureAt > 0
}

object CaptureHealth {

    private const val DAY = 24L * 60 * 60 * 1000
    /** Most phones get some SMS (OTPs, offers) every few days; silence longer than this means something is wrong. */
    private const val QUIET_DAYS = 3

    fun status(context: Context, prefs: Prefs): CaptureStatus = CaptureStatus(
        accessGranted = context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context),
        notificationsAllowed = NotificationManagerCompat.from(context).areNotificationsEnabled(),
        batteryUnrestricted = context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName),
        listenerConnectedAt = prefs.listenerConnectedAt,
        smsAppSeenAt = prefs.smsAppSeenAt,
        bankCaptureAt = prefs.bankCaptureAt,
        upiAppCaptureAt = prefs.upiAppCaptureAt,
        testPassedAt = prefs.selfTestPassedAt,
    )

    /** A problem to tell the user about, or null when capture looks healthy (or was never set up). */
    fun problem(status: CaptureStatus, now: Long = System.currentTimeMillis()): String? = when {
        !status.accessGranted && status.everWorked ->
            "Automatic capture is off: FinClave's notification access was turned off. New transactions aren't being recorded."
        status.accessGranted && status.smsAppSeenAt > 0 && now - status.smsAppSeenAt > QUIET_DAYS * DAY ->
            "FinClave hasn't seen any SMS for $QUIET_DAYS days. Your phone may be stopping it in the background."
        else -> null
    }
}

/** Once a day: warn if capture has stopped, at most one warning per day. */
class CaptureHealthWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val context = applicationContext
        val prefs = context.container.prefs
        val now = System.currentTimeMillis()
        val problem = CaptureHealth.problem(CaptureHealth.status(context, prefs), now) ?: return Result.success()
        if (now - prefs.healthWarnedAt < 20L * 60 * 60 * 1000) return Result.success()
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return Result.success()
        CaptureChannels.ensure(context)
        val notification = NotificationCompat.Builder(context, CaptureChannels.HEALTH)
            .setSmallIcon(R.drawable.ic_tile_cash)
            .setContentTitle("Automatic capture needs attention")
            .setContentText(problem)
            .setStyle(NotificationCompat.BigTextStyle().bigText(problem))
            .setContentIntent(MainActivity.openCaptureSetupIntent(context))
            .setAutoCancel(true)
            .build()
        try {
            manager.notify(HEALTH_NOTIFICATION_ID, notification)
            prefs.healthWarnedAt = now
        } catch (e: SecurityException) {
            // Notifications not allowed after all.
        }
        return Result.success()
    }

    companion object {
        private const val HEALTH_NOTIFICATION_ID = 9_001
        private const val WORK_NAME = "capture-health"

        fun schedule(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<CaptureHealthWorker>(1, TimeUnit.DAYS).build(),
            )
        }
    }
}
