package com.qyl.accountgrabber.data.db

/**
 * V1.012（DB 3→4）账号表迁移 SQL：
 * 1. 旧版本「改密成功但退出失败」的 FAILED 记录只要已保存账号密码（password_cipher 非空）就转为 SUCCESS；
 *    清空 failure_step / last_error，保留账号密码与证据日志 id；同一分组内同一 attemptId 或同一账号名
 *    已有成功记录（或已有另一条可转成功的失败记录）时只保留最早一条，避免重复账号/重复计数；
 * 2. 没有账号密码的旧 FAILED 记录保持原样（审计保留，不参与成功统计、不再显示在账号页）；
 * 3. 重算分组完成状态：成功数达到 size_limit 的组置为 COMPLETED，并补全 completed_at。
 *
 * SQL 单独抽成纯字符串列表，便于在 JVM 上用 SQLite 直接验证迁移效果（Room 迁移本身不依赖测试框架）。
 */
internal object Migration3To4Sql {

    fun statements(now: Long): List<String> = listOf(
        // 1) failed + 已保存账号密码 → SUCCESS（去重：同组同账号名/同 attemptId 只转换最早一条）
        """
        UPDATE accounts
        SET status = 'SUCCESS', failure_step = NULL, last_error = NULL
        WHERE status = 'FAILED'
          AND password_cipher IS NOT NULL
          AND id = (
              SELECT MIN(f.id) FROM accounts f
              WHERE f.status = 'FAILED'
                AND f.password_cipher IS NOT NULL
                AND f.group_id = accounts.group_id
                AND (
                    f.username = accounts.username
                    OR (
                        f.attempt_id IS NOT NULL AND f.attempt_id <> ''
                        AND accounts.attempt_id IS NOT NULL AND accounts.attempt_id <> ''
                        AND f.attempt_id = accounts.attempt_id
                    )
                )
          )
          AND NOT EXISTS (
              SELECT 1 FROM accounts s
              WHERE s.status = 'SUCCESS'
                AND s.group_id = accounts.group_id
                AND (
                    s.username = accounts.username
                    OR (
                        s.attempt_id IS NOT NULL AND s.attempt_id <> ''
                        AND accounts.attempt_id IS NOT NULL AND accounts.attempt_id <> ''
                        AND s.attempt_id = accounts.attempt_id
                    )
                )
          )
        """.trimIndent(),

        // 2) 成功数达到 N 的未完成分组 → COMPLETED；completed_at 优先保留原值，其次取该组最晚成功时间，否则迁移时刻
        """
        UPDATE groups
        SET status = 'COMPLETED',
            completed_at = COALESCE(
                completed_at,
                (SELECT MAX(a.created_at) FROM accounts a WHERE a.group_id = groups.id AND a.status = 'SUCCESS'),
                $now
            )
        WHERE status <> 'COMPLETED'
          AND size_limit > 0
          AND (
              SELECT COUNT(*) FROM accounts a
              WHERE a.group_id = groups.id AND a.status = 'SUCCESS'
          ) >= size_limit
        """.trimIndent(),

        // 3) 已是 COMPLETED 但缺 completed_at 的旧分组补完成时间
        """
        UPDATE groups
        SET completed_at = COALESCE(
            completed_at,
            (SELECT MAX(a.created_at) FROM accounts a WHERE a.group_id = groups.id AND a.status = 'SUCCESS'),
            $now
        )
        WHERE status = 'COMPLETED' AND completed_at IS NULL
        """.trimIndent(),
    )
}