package com.qyl.accountgrabber.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [GroupEntity::class, AccountEntity::class, TaskEntity::class, ConfigEntity::class, LogEntity::class, DailyBatchEntity::class, DailyRunEntity::class],
    version = 7,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun groupDao(): GroupDao
    abstract fun accountDao(): AccountDao
    abstract fun taskDao(): TaskDao
    abstract fun configDao(): ConfigDao
    abstract fun logDao(): LogDao
    abstract fun dailyDao(): DailyDao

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

        /** V1.06：旧配置把等待间隔保存成了调试值 15/10/10 秒，迁移回设计值 3.5 分钟/30 秒/1 分钟 */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "UPDATE configs SET interval_init_sec = 210, interval_step_sec = 30, interval_min_sec = 60, " +
                        "backoff_on_flow_failure = 0 WHERE interval_init_sec = 15 AND interval_step_sec = 10 AND interval_min_sec = 10"
                )
                // 仅未分发（未出现注册成功弹窗）才递减等待时间；旧默认值 true 会连其他失败一起递减
                db.execSQL("UPDATE configs SET backoff_on_flow_failure = 0 WHERE backoff_on_flow_failure = 1")
            }
        }

        /** V1.012（3→4）：旧 failed 但已保存账号密码 → SUCCESS，并重算分组完成状态（SQL 见 Migration3To4.kt） */
        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Migration3To4Sql.statements(System.currentTimeMillis()).forEach { sql ->
                    db.execSQL(sql)
                }
            }
        }

        /** V1.013（4→5）：新增 success_delay_sec（默认 0）；旧 210 字段仅保留给异常/未分发退避 */
        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(Migration4To5Sql.ADD_SUCCESS_DELAY_SEC)
            }
        }

        /** V1.014（5→6）：成功账号不再等待，旧配置中可能存在的非零成功延迟清零 */
        val MIGRATION_5_6: Migration = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(Migration5To6Sql.RESET_SUCCESS_DELAY_SEC)
            }
        }

        /** v1.1.0（6→7）：每日任务表、logs.daily_run_id、每日配置与上次模式列 */
        val MIGRATION_6_7: Migration = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Migration6To7Sql.statements.forEach { db.execSQL(it) }
            }
        }

        fun build(context: Context): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, DB_NAME)
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7)
                .fallbackToDestructiveMigrationOnDowngrade()
                .build()
    }
}