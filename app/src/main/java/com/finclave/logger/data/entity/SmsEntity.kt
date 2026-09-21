package com.finclave.logger.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "captured_sms",
    // Without a unique constraint nothing can conflict, so every re-run of the inbox
    // dump would re-insert the whole inbox. This makes the dump idempotent.
    indices = [Index(value = ["sender", "timestamp", "body"], unique = true)]
)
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
