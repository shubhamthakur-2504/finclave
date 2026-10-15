package com.finclave.logger.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import com.finclave.logger.data.SpikeDatabase
import com.finclave.logger.data.entity.HealthLogEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Drops a marker in health_logs on every boot, so the exported corpus can answer
 * "did the listener survive a reboot, or did it only rebind when I opened the app?".
 * Without this marker a LISTENER_CONNECTED entry is ambiguous.
 */
class BootReceiver : BroadcastReceiver() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tag = "FinClaveBootReceiver"

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null) return
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != QUICKBOOT_POWERON &&
            action != HTC_QUICKBOOT_POWERON
        ) return

        Log.i(tag, "Boot completed: $action")

        val appContext = context.applicationContext
        val listenerEnabled = NotificationManagerCompat.getEnabledListenerPackages(appContext)
            .contains(appContext.packageName)
        val uptimeMs = SystemClock.elapsedRealtime()

        // onReceive returns before the DB write finishes, so hold the broadcast open.
        val pendingResult = goAsync()
        scope.launch {
            try {
                SpikeDatabase.getInstance(appContext).healthLogDao().insert(
                    HealthLogEntity(
                        timestamp = System.currentTimeMillis(),
                        eventType = "DEVICE_BOOTED",
                        details = "action=$action, listenerAccessGranted=$listenerEnabled, " +
                                "uptimeAtBootEventMs=$uptimeMs"
                    )
                )
            } catch (e: Exception) {
                Log.e(tag, "Failed to record boot event", e)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val QUICKBOOT_POWERON = "android.intent.action.QUICKBOOT_POWERON"
        private const val HTC_QUICKBOOT_POWERON = "com.htc.intent.action.QUICKBOOT_POWERON"
    }
}
