package com.qyl.accountgrabber.data.db

/** V1.013：配置表增加成功后下一轮延迟（秒，默认 0），旧 210 序列仅用于异常/未分发退避。 */
internal object Migration4To5Sql {
    const val ADD_SUCCESS_DELAY_SEC =
        "ALTER TABLE configs ADD COLUMN success_delay_sec INTEGER NOT NULL DEFAULT 0"
}