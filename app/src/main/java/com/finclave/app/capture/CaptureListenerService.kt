package com.finclave.app.capture

import android.app.Notification
import android.content.ComponentName
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.finclave.app.container
import kotlinx.coroutines.launch

/**
 * Reads the notifications of SMS apps and UPI apps, and nothing else. Bank SMS are read from
 * the SMS app's notification, so FinClave never needs the SMS permission.
 *
 * Only text extraction happens here; [CaptureProcessor] decides what the text means.
 */
class CaptureListenerService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        container.prefs.listenerConnectedAt = System.currentTimeMillis()
        // Catch up on whatever arrived while the listener wasn't running.
        runCatching { activeNotifications }.getOrNull()?.forEach(::handle)
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        // Ask the system to bring the listener back; it does so when it can.
        requestRebind(ComponentName(this, CaptureListenerService::class.java))
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        handle(sbn)
    }

    private fun handle(sbn: StatusBarNotification) {
        val source = CaptureApps.sourceOf(sbn.packageName) ?: return
        val notification = sbn.notification ?: return
        // A group summary repeats its children ("3 new messages"); the children are read instead.
        if (notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val app = container
        if (source == CaptureSource.SMS) app.prefs.smsAppSeenAt = System.currentTimeMillis()

        val messages = CaptureApps.messagesOf(notification, sbn.postTime, source)
        if (messages.isEmpty()) return
        app.appScope.launch {
            for (message in messages) {
                val token = app.prefs.selfTestToken
                if (token != null && message.text.contains(token, ignoreCase = true)) {
                    app.prefs.selfTestPassedAt = System.currentTimeMillis()
                    app.prefs.selfTestToken = null
                    continue
                }
                try {
                    app.capture.onMessage(source, message.sender, message.text, message.at)
                } catch (e: Exception) {
                    // One bad message must not stop the rest; the text is never logged.
                    Log.w(TAG, "Capture failed for a message from ${sbn.packageName}: ${e.javaClass.simpleName}")
                }
            }
        }
    }

    private companion object {
        const val TAG = "FinClaveCapture"
    }
}
