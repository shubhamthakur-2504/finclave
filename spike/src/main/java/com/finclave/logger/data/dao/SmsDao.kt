package com.finclave.logger.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.finclave.logger.data.entity.SmsEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface SmsDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(sms: SmsEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(smsList: List<SmsEntity>): List<Long>

    @Query("SELECT * FROM captured_sms ORDER BY timestamp DESC")
    fun getAllSms(): Flow<List<SmsEntity>>

    @Query("SELECT COUNT(*) FROM captured_sms")
    fun getSmsCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM captured_sms WHERE is_financial = 1")
    fun getFinancialSmsCount(): Flow<Int>

    @Query("SELECT * FROM captured_sms ORDER BY timestamp DESC")
    suspend fun getAllSmsSnapshot(): List<SmsEntity>

    @Query("DELETE FROM captured_sms")
    suspend fun clearAll()
}
