package com.qyl.accountgrabber.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [GroupEntity::class, AccountEntity::class, TaskEntity::class, ConfigEntity::class, LogEntity::class],
    version = 1,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun groupDao(): GroupDao
    abstract fun accountDao(): AccountDao
    abstract fun taskDao(): TaskDao
    abstract fun configDao(): ConfigDao
    abstract fun logDao(): LogDao

    companion object {
        const val DB_NAME = "account_grabber.db"

        fun build(context: Context): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, DB_NAME)
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                .fallbackToDestructiveMigrationOnDowngrade()
                .build()
    }
}