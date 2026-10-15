package com.finclave.logger.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.util.Log
import com.finclave.logger.data.SpikeDatabase
import com.finclave.logger.data.entity.HealthLogEntity
import com.finclave.logger.data.entity.SmsEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class SmsBroadcastReceiver : BroadcastReceiver() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tag = "FinClaveSmsReceiver"

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent?.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return

        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        if (messages.isNullOrEmpty()) return

        // Group parts by originating address in case of multi-part SMS
        val sender = messages[0].originatingAddress ?: "Unknown"
        val timestamp = messages[0].timestampMillis
        val fullBody = messages.joinToString(separator = "") { it.messageBody ?: "" }

        val isFinancial = isFinancialSms(sender, fullBody)

        Log.i(tag, "Received SMS from $sender (financial=$isFinancial, len=${fullBody.length})")

        val appContext = context.applicationContext
        // onReceive returns before the DB write finishes; without this the process can be
        // killed mid-write and the SMS is silently lost from the corpus.
        val pendingResult = goAsync()
        scope.launch {
            try {
                val db = SpikeDatabase.getInstance(appContext)
                val entity = SmsEntity(
                    sender = sender,
                    timestamp = timestamp,
                    body = fullBody,
                    isFinancial = isFinancial,
                    sourceType = "LIVE_RECEIVER"
                )
                db.smsDao().insert(entity)

                db.healthLogDao().insert(
                    HealthLogEntity(
                        timestamp = System.currentTimeMillis(),
                        eventType = "SMS_RECEIVED",
                        details = "From: $sender, length: ${fullBody.length}, financial: $isFinancial"
                    )
                )
            } catch (e: Exception) {
                Log.e(tag, "Failed to save incoming SMS", e)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private val BANK_HEADER_REGEX = Regex("^[A-Za-z]{2}-[A-Za-z0-9\\-]{3,}$", RegexOption.IGNORE_CASE)

        fun isFinancialSms(sender: String, body: String): Boolean {
            // 1. Alphanumeric Indian Bank / DLT sender pattern (e.g. VK-HDFCBK, AD-SBIINB, ad-centbk-t)
            val matchesHeader = BANK_HEADER_REGEX.matches(sender) ||
                    sender.contains("HDFC", ignoreCase = true) ||
                    sender.contains("SBI", ignoreCase = true) ||
                    sender.contains("ICICI", ignoreCase = true) ||
                    sender.contains("KOTAK", ignoreCase = true) ||
                    sender.contains("AXIS", ignoreCase = true) ||
                    sender.contains("PNB", ignoreCase = true) ||
                    sender.contains("BOB", ignoreCase = true) ||
                    sender.contains("UNION", ignoreCase = true) ||
                    sender.contains("CANARA", ignoreCase = true) ||
                    sender.contains("CENTBK", ignoreCase = true) ||
                    sender.contains("PAYTM", ignoreCase = true)

            // 2. Financial keywords in text
            val lower = body.lowercase()
            val hasKeywords = lower.contains("debited") ||
                    lower.contains("credited") ||
                    lower.contains("spent") ||
                    lower.contains("vpa") ||
                    lower.contains("upi") ||
                    lower.contains("ref no") ||
                    lower.contains("utr") ||
                    lower.contains("avl bal") ||
                    lower.contains("acct") ||
                    lower.contains("a/c") ||
                    (lower.contains("inr") && lower.contains("bal")) ||
                    (lower.contains("rs.") && lower.contains("bal"))

            return matchesHeader || hasKeywords
        }
    }
}
