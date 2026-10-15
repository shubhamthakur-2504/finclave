package com.finclave.logger.service

import android.app.Notification
import android.content.ComponentName
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.finclave.logger.data.SpikeDatabase
import com.finclave.logger.data.entity.HealthLogEntity
import com.finclave.logger.data.entity.NotificationEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject

class FinClaveNotificationListener : NotificationListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tag = "FinClaveNotifListener"

    override fun onListenerConnected() {
        super.onListenerConnected()
        Log.i(tag, "Notification Listener connected!")
        scope.launch {
            try {
                val db = SpikeDatabase.getInstance(applicationContext)
                db.healthLogDao().insert(
                    HealthLogEntity(
                        timestamp = System.currentTimeMillis(),
                        eventType = "LISTENER_CONNECTED",
                        details = "NotificationListenerService successfully connected to Android notification manager."
                    )
                )
            } catch (e: Exception) {
                Log.e(tag, "Error recording connection event", e)
            }
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        Log.w(tag, "Notification Listener disconnected!")
        scope.launch {
            try {
                val db = SpikeDatabase.getInstance(applicationContext)
                db.healthLogDao().insert(
                    HealthLogEntity(
                        timestamp = System.currentTimeMillis(),
                        eventType = "LISTENER_DISCONNECTED",
                        details = "NotificationListenerService was disconnected by the OS."
                    )
                )
            } catch (e: Exception) {
                Log.e(tag, "Error recording disconnection event", e)
            }
        }
        // Attempt automatic rebind if supported
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            requestRebind(ComponentName(this, FinClaveNotificationListener::class.java))
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return

        val pkg = sbn.packageName ?: return
        // Skip own test notifications if needed, or log with a special label
        val postTime = sbn.postTime
        val notification = sbn.notification ?: return
        val extras = notification.extras

        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        val text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        val bigText = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
        val subText = extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()
        val infoText = extras?.getCharSequence(Notification.EXTRA_INFO_TEXT)?.toString()
        val summaryText = extras?.getCharSequence(Notification.EXTRA_SUMMARY_TEXT)?.toString()

        // Serialize all bundle extras into a JSON structure
        val extrasJsonObj = JSONObject()
        if (extras != null) {
            for (key in extras.keySet()) {
                val value = extras.get(key)
                try {
                    when (value) {
                        null -> extrasJsonObj.put(key, JSONObject.NULL)
                        is CharSequence -> extrasJsonObj.put(key, value.toString())
                        is Number, is Boolean -> extrasJsonObj.put(key, value)
                        is Array<*> -> extrasJsonObj.put(key, value.joinToString(", "))
                        else -> extrasJsonObj.put(key, value.toString())
                    }
                } catch (e: Exception) {
                    extrasJsonObj.put(key, "unserializable: ${e.message}")
                }
            }
        }

        val detectedApp = detectKnownApp(pkg)
        val isFinancial = detectedApp != null || isLikelyFinancialContent(title, text, bigText)

        scope.launch {
            try {
                val db = SpikeDatabase.getInstance(applicationContext)
                val entity = NotificationEntity(
                    packageName = pkg,
                    postTime = postTime,
                    notificationId = sbn.id,
                    notificationTag = sbn.tag,
                    notificationKey = sbn.key,
                    title = title,
                    text = text,
                    bigText = bigText,
                    subText = subText,
                    infoText = infoText,
                    summaryText = summaryText,
                    extrasJson = extrasJsonObj.toString(2),
                    isFinancial = isFinancial,
                    detectedApp = detectedApp
                )
                db.notificationDao().insert(entity)
                Log.d(tag, "Logged notification from $pkg (financial=$isFinancial)")
            } catch (e: Exception) {
                Log.e(tag, "Failed to persist notification", e)
            }
        }
    }

    private fun detectKnownApp(pkg: String): String? {
        val lower = pkg.lowercase()
        return when {
            lower == "com.google.android.apps.nbu.paisa.user" -> "Google Pay"
            lower == "com.phonepe.app" -> "PhonePe"
            lower == "net.one97.paytm" -> "Paytm"
            lower == "in.org.npci.upiapp" -> "BHIM"
            lower == "com.cred.club" -> "CRED"
            lower == "com.amazon.mShop.android.shopping" -> "Amazon Pay"
            lower.contains("hdfc") -> "HDFC Bank / PayZapp"
            lower.contains("icici") -> "ICICI Bank / iMobile"
            lower.contains("sbi") -> "SBI / YONO"
            lower.contains("kotak") -> "Kotak 811"
            lower.contains("axis") -> "Axis Mobile"
            lower.contains("indus") -> "IndusInd Bank"
            lower.contains("paisa") || lower.contains("upi") || lower.contains("wallet") -> "Payment App"
            else -> null
        }
    }

    private fun isLikelyFinancialContent(title: String?, text: String?, bigText: String?): Boolean {
        val combined = "${title ?: ""} ${text ?: ""} ${bigText ?: ""}".lowercase()
        val financialKeywords = listOf(
            "debited", "credited", "paid", "sent", "received", "upi", "rs.", "inr",
            "ref no", "utr", "acct", "a/c", "spent", "balance", "transferred", "auto-debit"
        )
        return financialKeywords.any { combined.contains(it) }
    }
}
