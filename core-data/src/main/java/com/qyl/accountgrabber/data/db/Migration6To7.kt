package com.qyl.accountgrabber.data.db

/** v1.1.0（6→7）：新增每日任务表与日志关联列，configs 增加每日配置/上次模式列 */
internal object Migration6To7Sql {
    val statements: List<String> = listOf(
        "CREATE TABLE IF NOT EXISTS `daily_batches` (" +
            "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
            "`run_date` TEXT NOT NULL, " +
            "`status` TEXT NOT NULL, " +
            "`scope` TEXT NOT NULL, " +
            "`group_ids_json` TEXT NOT NULL, " +
            "`targets_json` TEXT NOT NULL, " +
            "`config_snapshot_json` TEXT NOT NULL, " +
            "`created_at` INTEGER NOT NULL, " +
            "`started_at` INTEGER NOT NULL, " +
            "`finished_at` INTEGER)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_daily_batches_run_date` ON `daily_batches` (`run_date`)",
        "CREATE TABLE IF NOT EXISTS `daily_runs` (" +
            "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
            "`batch_id` INTEGER NOT NULL, " +
            "`account_id` INTEGER NOT NULL, " +
            "`username` TEXT NOT NULL, " +
            "`group_id` INTEGER NOT NULL, " +
            "`status` TEXT NOT NULL, " +
            "`shelf_count` INTEGER NOT NULL, " +
            "`like_count` INTEGER NOT NULL, " +
            "`read_count` INTEGER NOT NULL, " +
            "`sign_in_done` INTEGER NOT NULL, " +
            "`claim_done` INTEGER NOT NULL, " +
            "`cleanup_done` INTEGER NOT NULL, " +
            "`logout_done` INTEGER NOT NULL, " +
            "`attempt_count` INTEGER NOT NULL, " +
            "`last_step` TEXT NOT NULL, " +
            "`last_error` TEXT, " +
            "`source_slot` INTEGER NOT NULL, " +
            "`evidence_log_id` INTEGER, " +
            "`started_at` INTEGER, " +
            "`finished_at` INTEGER, " +
            "`created_at` INTEGER NOT NULL, " +
            "`updated_at` INTEGER NOT NULL)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_daily_runs_batch_id_account_id` ON `daily_runs` (`batch_id`, `account_id`)",
        "CREATE INDEX IF NOT EXISTS `index_daily_runs_account_id` ON `daily_runs` (`account_id`)",
        "ALTER TABLE `logs` ADD COLUMN `daily_run_id` INTEGER",
        "ALTER TABLE `configs` ADD COLUMN `daily_config_json` TEXT NOT NULL DEFAULT ''",
        "ALTER TABLE `configs` ADD COLUMN `last_automation_mode` TEXT NOT NULL DEFAULT 'claim'",
    )
}