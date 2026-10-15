package com.finclave.logger.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "captured_notifications")
data class NotificationEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "package_name")
    val packageName: String,
    @ColumnInfo(name = "post_time")
    val postTime: Long,
    @ColumnInfo(name = "notification_id")
    val notificationId: Int,
    @ColumnInfo(name = "notification_tag")
    val notificationTag: String?,
    @ColumnInfo(name = "notification_key")
    val notificationKey: String?,
    @ColumnInfo(name = "title")
    val title: String?,
    @ColumnInfo(name = "text")
    val text: String?,
    @ColumnInfo(name = "big_text")
    val bigText: String?,
    @ColumnInfo(name = "sub_text")
    val subText: String?,
    @ColumnInfo(name = "info_text")
    val infoText: String?,
    @ColumnInfo(name = "summary_text")
    val summaryText: String?,
    @ColumnInfo(name = "extras_json")
    val extrasJson: String,
    @ColumnInfo(name = "is_financial")
    val isFinancial: Boolean,
    @ColumnInfo(name = "detected_app")
    val detectedApp: String?
)
