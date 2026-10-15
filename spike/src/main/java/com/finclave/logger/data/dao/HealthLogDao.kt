package com.finclave.logger.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.finclave.logger.data.entity.HealthLogEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface HealthLogDao {
    @Insert
    suspend fun insert(log: HealthLogEntity): Long

    @Query("SELECT * FROM health_logs ORDER BY timestamp DESC LIMIT 100")
    fun getRecentHealthLogs(): Flow<List<HealthLogEntity>>

    @Query("SELECT * FROM health_logs ORDER BY timestamp DESC LIMIT 500")
    suspend fun getAllHealthLogsSnapshot(): List<HealthLogEntity>

    @Query("DELETE FROM health_logs")
    suspend fun clearAll()
}
