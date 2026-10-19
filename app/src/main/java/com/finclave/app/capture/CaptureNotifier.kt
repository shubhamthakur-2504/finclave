package com.finclave.app.capture

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.finclave.app.MainActivity
import com.finclave.app.R
import com.finclave.app.container
import com.finclave.app.data.db.FinClaveDatabase
import com.finclave.app.data.db.TxnKind
import com.finclave.app.security.Prefs
import com.finclave.app.ui.common.inr
import com.finclave.app.ui.common.label
import com.finclave.app.ui.common.title
import com.finclave.parsers.Direction
import kotlinx.coroutines.launch

/** Notification channels for automatic capture. */
object CaptureChannels {
    const val CAPTURES = "captures"
    const val HEALTH = "capture_health"

    fun ensure(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CAPTURES, "New transactions", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "A transaction FinClave captured, to confirm or change in one tap."
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(HEALTH, "Capture problems", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "When automatic capture has stopped working."
            },
        )
    }
}

/**
 * After each capture: "₹299 to MyJio · 📱 Recharge" with "Looks right" and "Change", so most
 * transactions are dealt with from the notification shade without opening the app.
 */
class CaptureNotifier(
    private val context: Context,
    private val db: FinClaveDatabase,
    private val prefs: Prefs,
) : CaptureListener {

    override suspend fun onCaptured(transactionId: Long, isNew: Boolean) {
        if (!prefs.notifyOnCapture) return
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        val row = db.transactionDao().getRows(listOf(transactionId)).firstOrNull() ?: return
        if (row.txn.reviewed) return
        CaptureChannels.ensure(context)

        val txn = row.txn
        val credit = txn.direction == Direction.CREDIT
        val title = if (credit) "+${inr(txn.amountPaise)} from ${row.title()}" else "${inr(txn.amountPaise)} to ${row.title()}"
        val meaning = when {
            row.categoryName != null -> "${row.categoryIcon} ${row.categoryName}"
            txn.kind != TxnKind.SPEND && txn.kind != TxnKind.INCOME -> txn.kind.label
            else -> null
        }
        val text = listOfNotNull(meaning ?: "Tap to say what it was", row.accountName).joinToString(" · ")

        val builder = NotificationCompat.Builder(context, CaptureChannels.CAPTURES)
            .setSmallIcon(R.drawable.ic_tile_cash)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(MainActivity.openTransactionIntent(context, transactionId))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
        if (meaning != null) {
            builder.addAction(0, "Looks right", CaptureActionReceiver.confirmIntent(context, transactionId))
        }
        builder.addAction(0, if (meaning != null) "Change" else "Choose", MainActivity.openTransactionIntent(context, transactionId))
        try {
            manager.notify(notificationId(transactionId), builder.build())
        } catch (e: SecurityException) {
            // Notification permission withdrawn between the check and the post.
        }
    }

    companion object {
        fun notificationId(transactionId: Long): Int = (NOTIFICATION_BASE + transactionId % 1_000_000).toInt()
        private const val NOTIFICATION_BASE = 10_000L
    }
}

/** "Looks right" on a capture notification: the transaction is confirmed as it is. */
class CaptureActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_CONFIRM) return
        val id = intent.getLongExtra(EXTRA_TRANSACTION_ID, -1)
        if (id < 0) return
        NotificationManagerCompat.from(context).cancel(CaptureNotifier.notificationId(id))
        val pending = goAsync()
        val app = context.container
        app.appScope.launch {
            try {
                app.database.transactionDao().markReviewed(listOf(id), System.currentTimeMillis())
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val ACTION_CONFIRM = "com.finclave.app.capture.CONFIRM"
        private const val EXTRA_TRANSACTION_ID = "transaction_id"

        fun confirmIntent(context: Context, transactionId: Long): PendingIntent = PendingIntent.getBroadcast(
            context,
            transactionId.toInt(),
            Intent(context, CaptureActionReceiver::class.java).setAction(ACTION_CONFIRM).putExtra(EXTRA_TRANSACTION_ID, transactionId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}

/**
 * Proves the listener is receiving notifications, without needing an SMS (which a single-SIM
 * phone can't send itself in a way that notifies): FinClave posts a notification of its own,
 * and the listener, on seeing it, records the time and removes it.
 */
object CaptureSelfTest {
    const val TAG = "finclave-capture-test"
    private const val ID = 9_002

    /** False when FinClave isn't allowed to post notifications, so the test can't run. */
    fun start(context: Context): Boolean {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return false
        CaptureChannels.ensure(context)
        val notification = NotificationCompat.Builder(context, CaptureChannels.HEALTH)
            .setSmallIcon(R.drawable.ic_tile_cash)
            .setContentTitle("Checking automatic capture…")
            .setContentText("This disappears as soon as FinClave sees it.")
            .setTimeoutAfter(60_000)
            .build()
        return try {
            manager.notify(TAG, ID, notification)
            true
        } catch (e: SecurityException) {
            false
        }
    }
}
