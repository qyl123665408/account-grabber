package com.qyl.accountgrabber.data.db

/** V1.014：成功账号不再等待，清理旧版本可能保存过的非零成功延迟。 */
internal object Migration5To6Sql {
    const val RESET_SUCCESS_DELAY_SEC =
        "UPDATE configs SET success_delay_sec = 0 WHERE success_delay_sec <> 0"
}