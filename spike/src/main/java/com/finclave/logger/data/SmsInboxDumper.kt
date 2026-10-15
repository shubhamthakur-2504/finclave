package com.finclave.logger.data

import android.content.Context
import android.net.Uri
import android.provider.Telephony
import android.util.Log
import com.finclave.logger.data.entity.HealthLogEntity
import com.finclave.logger.data.entity.SmsEntity
import com.finclave.logger.service.SmsBroadcastReceiver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class SmsInboxDumper(private val context: Context) {

    private val tag = "SmsInboxDumper"

    suspend fun dumpBankSms(limit: Int = 1000): Result<Int> = withContext(Dispatchers.IO) {
        try {
            val db = SpikeDatabase.getInstance(context)
            val uri: Uri = Telephony.Sms.Inbox.CONTENT_URI
            val projection = arrayOf(
                Telephony.Sms._ID,
                Telephony.Sms.ADDRESS,
                Telephony.Sms.DATE,
                Telephony.Sms.BODY
            )

            val cursor = context.contentResolver.query(
                uri,
                projection,
                null,
                null,
                "${Telephony.Sms.DATE} DESC"
            )

            if (cursor == null) {
                return@withContext Result.failure(Exception("SMS cursor is null. Ensure READ_SMS permission is granted."))
            }

            val smsList = mutableListOf<SmsEntity>()
            cursor.use {
                val addressIdx = it.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
                val dateIdx = it.getColumnIndexOrThrow(Telephony.Sms.DATE)
                val bodyIdx = it.getColumnIndexOrThrow(Telephony.Sms.BODY)

                var count = 0
                while (it.moveToNext() && count < limit) {
                    val address = it.getString(addressIdx) ?: ""
                    val date = it.getLong(dateIdx)
                    val body = it.getString(bodyIdx) ?: ""

                    val isFinancial = SmsBroadcastReceiver.isFinancialSms(address, body)
                    if (isFinancial) {
                        smsList.add(
                            SmsEntity(
                                sender = address,
                                timestamp = date,
                                body = body,
                                isFinancial = true,
                                sourceType = "INBOX_DUMP"
                            )
                        )
                    }
                    count++
                }
            }

            val insertedIds = db.smsDao().insertAll(smsList)
            val successCount = insertedIds.count { it > 0 }

            db.healthLogDao().insert(
                HealthLogEntity(
                    timestamp = System.currentTimeMillis(),
                    eventType = "INBOX_DUMP_COMPLETED",
                    details = "Scanned inbox, found ${smsList.size} financial SMS, inserted $successCount new records."
                )
            )

            Log.i(tag, "Dump completed: found ${smsList.size}, inserted $successCount")
            Result.success(smsList.size)
        } catch (e: Exception) {
            Log.e(tag, "Failed to dump SMS inbox", e)
            Result.failure(e)
        }
    }
}
