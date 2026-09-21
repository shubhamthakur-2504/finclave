package com.finclave.logger.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.finclave.logger.data.dao.HealthLogDao
import com.finclave.logger.data.dao.NotificationDao
import com.finclave.logger.data.dao.SmsDao
import com.finclave.logger.data.entity.HealthLogEntity
import com.finclave.logger.data.entity.NotificationEntity
import com.finclave.logger.data.entity.SmsEntity

@Database(
    entities = [NotificationEntity::class, SmsEntity::class, HealthLogEntity::class],
    version = 2,
    exportSchema = false
)
abstract class SpikeDatabase : RoomDatabase() {
    abstract fun notificationDao(): NotificationDao
    abstract fun smsDao(): SmsDao
    abstract fun healthLogDao(): HealthLogDao

    companion object {
        @Volatile
        private var INSTANCE: SpikeDatabase? = null

        fun getInstance(context: Context): SpikeDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    SpikeDatabase::class.java,
                    "finclave_spike.db"
                ).fallbackToDestructiveMigration().build()
                INSTANCE = instance
                instance
            }
        }
    }
}
