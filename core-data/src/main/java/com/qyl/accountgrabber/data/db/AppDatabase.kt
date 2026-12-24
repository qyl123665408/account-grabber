package com.qyl.accountgrabber.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [GroupEntity::class, AccountEntity::class, TaskEntity::class, ConfigEntity::class, LogEntity::class],
    version = 2,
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

        /** V1.02：configs 表增加领取流程模式/弹窗超时等配置列 */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE configs ADD COLUMN claim_flow_mode TEXT NOT NULL DEFAULT 'autoLoginPopup'")
                db.execSQL("ALTER TABLE configs ADD COLUMN claim_popup_timeout_ms INTEGER NOT NULL DEFAULT 20000")
                db.execSQL("ALTER TABLE configs ADD COLUMN claim_popup_close_timeout_ms INTEGER NOT NULL DEFAULT 5000")
                db.execSQL("ALTER TABLE configs ADD COLUMN claim_popup_close_ocr_fallback INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE configs ADD COLUMN claim_allow_login_form_fallback INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE configs ADD COLUMN claim_normalize_before_logout INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE configs ADD COLUMN claim_persist_popup_draft INTEGER NOT NULL DEFAULT 0")
            }
        }

        fun build(context: Context): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, DB_NAME)
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                .addMigrations(MIGRATION_1_2)
                .fallbackToDestructiveMigrationOnDowngrade()
                .build()
    }
}