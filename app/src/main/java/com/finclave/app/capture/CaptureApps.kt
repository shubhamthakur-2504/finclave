package com.finclave.app.capture

import android.app.Notification
import androidx.core.app.NotificationCompat

/** One message inside a notification. */
data class CapturedMessage(val sender: String?, val text: String, val at: Long)

/**
 * Which apps' notifications are read, and how text is taken out of them. Nothing from any
 * other app is looked at.
 */
object CaptureApps {

    /** SMS apps: bank SMS reach FinClave through the notification these post. */
    val SMS_APPS = setOf(
        "com.google.android.apps.messaging", // Google Messages
        "com.samsung.android.messaging",
        "com.android.mms", // Xiaomi, Oppo, Realme, Vivo and stock Android
        "com.android.messaging",
        "com.oneplus.mms",
        "com.microsoft.android.smsorganizer",
        // Not Truecaller: its pop-up rewrites the SMS ("-₹1 UPI transfer from Account 7272") and drops
        // the reference number. The SMS app still posts the original, which is read instead.
    )

    /** UPI apps whose own payment notifications name the payee. */
    val UPI_APPS = setOf(
        "com.phonepe.app",
        "net.one97.paytm",
        "com.google.android.apps.nbu.paisa.user", // Google Pay
        "in.org.npci.upiapp", // BHIM
    )

    fun sourceOf(packageName: String): CaptureSource? = when (packageName) {
        in SMS_APPS -> CaptureSource.SMS
        in UPI_APPS -> CaptureSource.UPI_APP
        else -> null
    }

    /**
     * The messages a notification carries. An SMS app groups a sender's texts into one
     * conversation notification and re-posts it with every new SMS, so all of them are returned
     * and the processor skips the ones it has already seen.
     */
    fun messagesOf(notification: Notification, postedAt: Long, source: CaptureSource): List<CapturedMessage> {
        val extras = notification.extras ?: return emptyList()
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
        if (style != null && style.messages.isNotEmpty()) {
            val conversation = style.conversationTitle?.toString() ?: title
            return style.messages.mapNotNull { message ->
                val text = message.text?.toString()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                CapturedMessage(
                    sender = message.person?.name?.toString() ?: conversation,
                    text = text,
                    at = message.timestamp.takeIf { it > 0 } ?: postedAt,
                )
            }
        }
        val body = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))
            ?.toString()?.takeIf { it.isNotBlank() } ?: return emptyList()
        return when (source) {
            CaptureSource.SMS -> listOf(CapturedMessage(title, body, postedAt))
            // A UPI app often puts the amount in the title ("₹299 paid") and the payee in the text.
            CaptureSource.UPI_APP -> listOf(CapturedMessage(title, listOfNotNull(title, body).joinToString("\n"), postedAt))
        }
    }
}
