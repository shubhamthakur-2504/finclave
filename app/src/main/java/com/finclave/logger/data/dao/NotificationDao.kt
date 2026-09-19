package com.finclave.logger.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.finclave.logger.data.entity.NotificationEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface NotificationDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(notification: NotificationEntity): Long

    @Query("SELECT * FROM captured_notifications ORDER BY post_time DESC")
    fun getAllNotifications(): Flow<List<NotificationEntity>>

    @Query("SELECT * FROM captured_notifications WHERE is_financial = 1 ORDER BY post_time DESC")
    fun getFinancialNotifications(): Flow<List<NotificationEntity>>

    @Query("SELECT COUNT(*) FROM captured_notifications")
    fun getNotificationCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM captured_notifications WHERE is_financial = 1")
    fun getFinancialNotificationCount(): Flow<Int>

    @Query("SELECT * FROM captured_notifications ORDER BY post_time DESC LIMIT 1")
    fun getLatestNotification(): Flow<NotificationEntity?>

    @Query("SELECT * FROM captured_notifications ORDER BY post_time DESC")
    suspend fun getAllNotificationsSnapshot(): List<NotificationEntity>

    @Query("DELETE FROM captured_notifications")
    suspend fun clearAll()
}
