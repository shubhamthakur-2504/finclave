package com.finclave.logger.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "captured_sms")
data class SmsEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "sender")
    val sender: String,
    @ColumnInfo(name = "timestamp")
    val timestamp: Long,
    @ColumnInfo(name = "body")
    val body: String,
    @ColumnInfo(name = "is_financial")
    val isFinancial: Boolean,
    @ColumnInfo(name = "source_type")
    val sourceType: String = "LIVE_RECEIVER" // or "INBOX_DUMP"
)
