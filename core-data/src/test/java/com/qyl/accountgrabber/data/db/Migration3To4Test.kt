package com.qyl.accountgrabber.data.db

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.sql.Connection
import java.sql.DriverManager

/**
 * V1.012（DB 3→4）迁移 SQL 实测：用真实 SQLite 执行 [Migration3To4Sql] 的语句，验证：
 * - FAILED + 已保存账号密码 → SUCCESS（清 failure_step/last_error，保留密码/证据 id）
 * - 无密码 FAILED 保留但不计入成功数
 * - 同账号/同 attemptId 已有成功记录或重复失败记录时不产生重复成功、不重复计数
 * - 分组完成状态与 completed_at 重算正确
 */
class Migration3To4Test {

    private lateinit var conn: Connection

    @Before
    fun setUp() {
        Class.forName("org.sqlite.JDBC")
        conn = DriverManager.getConnection("jdbc:sqlite::memory:")
        conn.createStatement().use { st ->
            st.executeUpdate(
                """
                CREATE TABLE groups (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    name TEXT NOT NULL,
                    group_password_cipher BLOB NOT NULL,
                    size_limit INTEGER NOT NULL,
                    status TEXT NOT NULL,
                    created_at INTEGER NOT NULL,
                    completed_at INTEGER
                )
                """.trimIndent()
            )
            st.executeUpdate(
                """
                CREATE TABLE accounts (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    group_id INTEGER NOT NULL,
                    username TEXT NOT NULL,
                    password_cipher BLOB,
                    init_password_cipher BLOB,
                    status TEXT NOT NULL,
                    created_at INTEGER NOT NULL,
                    source_task_id INTEGER,
                    source_slot INTEGER,
                    attempt_id TEXT,
                    failure_step TEXT,
                    last_error TEXT,
                    evidence_log_id INTEGER
                )
                """.trimIndent()
            )
        }
    }

    @After
    fun tearDown() {
        conn.close()
    }

    private fun addGroup(id: Long, name: String, sizeLimit: Int, status: String, completedAt: Long? = null) {
        conn.prepareStatement(
            "INSERT INTO groups(id, name, group_password_cipher, size_limit, status, created_at, completed_at) VALUES (?,?,?,?,?,?,?)"
        ).use { ps ->
            ps.setLong(1, id)
            ps.setString(2, name)
            ps.setBytes(3, byteArrayOf(9))
            ps.setInt(4, sizeLimit)
            ps.setString(5, status)
            ps.setLong(6, 1L)
            if (completedAt == null) ps.setNull(7, java.sql.Types.INTEGER) else ps.setLong(7, completedAt)
            ps.executeUpdate()
        }
    }

    private fun addAccount(
        groupId: Long,
        username: String,
        status: String,
        password: ByteArray? = null,
        attemptId: String? = null,
        createdAt: Long = 100L,
        failureStep: String? = null,
        lastError: String? = null,
        evidenceLogId: Long? = null,
    ): Long {
        conn.prepareStatement(
            "INSERT INTO accounts(group_id, username, password_cipher, status, created_at, attempt_id, failure_step, last_error, evidence_log_id) VALUES (?,?,?,?,?,?,?,?,?)",
            java.sql.Statement.RETURN_GENERATED_KEYS,
        ).use { ps ->
            ps.setLong(1, groupId)
            ps.setString(2, username)
            if (password == null) ps.setNull(3, java.sql.Types.BLOB) else ps.setBytes(3, password)
            ps.setString(4, status)
            ps.setLong(5, createdAt)
            if (attemptId == null) ps.setNull(6, java.sql.Types.VARCHAR) else ps.setString(6, attemptId)
            if (failureStep == null) ps.setNull(7, java.sql.Types.VARCHAR) else ps.setString(7, failureStep)
            if (lastError == null) ps.setNull(8, java.sql.Types.VARCHAR) else ps.setString(8, lastError)
            if (evidenceLogId == null) ps.setNull(9, java.sql.Types.INTEGER) else ps.setLong(9, evidenceLogId)
            ps.executeUpdate()
            ps.generatedKeys.use { rs ->
                rs.next()
                return rs.getLong(1)
            }
        }
    }

    private fun status(id: Long): String =
        conn.createStatement().use { st ->
            st.executeQuery("SELECT status FROM accounts WHERE id = $id").use { rs -> rs.next(); rs.getString(1) }
        }

    private fun groupStatus(id: Long): String =
        conn.createStatement().use { st ->
            st.executeQuery("SELECT status FROM groups WHERE id = $id").use { rs -> rs.next(); rs.getString(1) }
        }

    private fun completedAt(id: Long): Long? =
        conn.createStatement().use { st ->
            st.executeQuery("SELECT completed_at FROM groups WHERE id = $id").use { rs ->
                rs.next()
                val v = rs.getLong(1)
                if (rs.wasNull()) null else v
            }
        }

    private fun successCount(groupId: Long): Int =
        conn.createStatement().use { st ->
            st.executeQuery("SELECT COUNT(*) FROM accounts WHERE group_id = $groupId AND status = 'SUCCESS'").use { rs ->
                rs.next(); rs.getInt(1)
            }
        }

    private fun migrate(now: Long = 9999L) {
        conn.createStatement().use { st ->
            Migration3To4Sql.statements(now).forEach { st.executeUpdate(it) }
        }
    }

    @Test
    fun failedWithSavedPasswordBecomesSuccessAndCompletesGroup() {
        addGroup(1, "已完成组", sizeLimit = 2, status = "ACTIVE")
        addAccount(1, "SUC001", "SUCCESS", byteArrayOf(7), "att-1", createdAt = 100)
        val failedId = addAccount(
            1, "ACC002", "FAILED", byteArrayOf(1, 2, 3), "att-2", createdAt = 200,
            failureStep = "LOGOUT", lastError = "LOGOUT_FAILED", evidenceLogId = 55,
        )

        migrate()

        assertEquals("已保存账号密码的 failed 应转为 SUCCESS", "SUCCESS", status(failedId))
        conn.createStatement().use { st ->
            st.executeQuery("SELECT password_cipher, failure_step, last_error, evidence_log_id FROM accounts WHERE id = $failedId").use { rs ->
                rs.next()
                assertArrayEquals(byteArrayOf(1, 2, 3), rs.getBytes(1))
                assertNull("迁移后应清空 failure_step", rs.getString(2))
                assertNull("迁移后应清空 last_error", rs.getString(3))
                assertEquals("证据日志 id 保留供审计", 55L, rs.getLong(4))
            }
        }
        assertEquals(2, successCount(1))
        assertEquals("成功数达到 N 应标记 COMPLETED", "COMPLETED", groupStatus(1))
        assertEquals("completed_at 取该组最晚成功时间", 200L, completedAt(1))
    }

    @Test
    fun failedWithoutPasswordStaysFailedAndIsNotCounted() {
        addGroup(2, "无密码失败组", sizeLimit = 2, status = "ACTIVE")
        val failedId = addAccount(2, "NOPWD01", "FAILED", password = null, attemptId = "att-3", failureStep = "OPEN_SETTINGS")

        migrate()

        assertEquals("无密码 failed 保留原样供审计", "FAILED", status(failedId))
        assertEquals(0, successCount(2))
        assertEquals("未满一组保持 ACTIVE", "ACTIVE", groupStatus(2))
        assertNull(completedAt(2))
    }

    @Test
    fun duplicateFailedWithSavedPasswordOnlyConvertsOneAndCountsOnce() {
        addGroup(3, "重复失败组", sizeLimit = 5, status = "ACTIVE")
        val first = addAccount(3, "DUP001", "FAILED", byteArrayOf(1), "att-4", createdAt = 100)
        val second = addAccount(3, "DUP001", "FAILED", byteArrayOf(1), "att-5", createdAt = 200)

        migrate()

        assertEquals("重复失败记录只转换最早一条", "SUCCESS", status(first))
        assertEquals("其余重复失败记录保留但不计数", "FAILED", status(second))
        assertEquals(1, successCount(3))
        assertEquals("ACTIVE", groupStatus(3))
    }

    @Test
    fun failedWhoseUsernameAlreadyHasSuccessIsNotConvertedAgain() {
        addGroup(4, "已有成功组", sizeLimit = 2, status = "ACTIVE")
        val success = addAccount(4, "SAME001", "SUCCESS", byteArrayOf(8), "att-6", createdAt = 50)
        val dupFailed = addAccount(4, "SAME001", "FAILED", byteArrayOf(8), "att-7", createdAt = 60, failureStep = "LOGOUT")
        // 同一 attemptId 的另一条失败（不同用户名）也不应重复转成功
        val success2 = addAccount(4, "ATTX", "SUCCESS", byteArrayOf(8), "att-8", createdAt = 70)
        val sameAttemptFailed = addAccount(4, "ATTY", "FAILED", byteArrayOf(8), "att-8", createdAt = 80)

        migrate()

        assertEquals("SUCCESS", status(success))
        assertEquals("已有同名 SUCCESS 时该 failed 不重复转成功", "FAILED", status(dupFailed))
        assertEquals("SUCCESS", status(success2))
        assertEquals("同 attemptId 已有 SUCCESS 时不重复转成功", "FAILED", status(sameAttemptFailed))
        assertEquals(2, successCount(4))
        assertEquals("COMPLETED", groupStatus(4))
        assertEquals(70L, completedAt(4))
    }

    @Test
    fun sameAttemptDuplicatesAmongFailedConvertOnlyOne() {
        addGroup(5, "同尝试重复组", sizeLimit = 2, status = "ACTIVE")
        addAccount(5, "EARLIER", "SUCCESS", byteArrayOf(8), "att-old", createdAt = 60)
        val f1 = addAccount(5, "ATT9A", "FAILED", byteArrayOf(1), "att-9", createdAt = 300)
        val f2 = addAccount(5, "ATT9B", "FAILED", byteArrayOf(1), "att-9", createdAt = 310)

        migrate()

        assertEquals("同一 attemptId 的多条 failed 只转换最早一条", "SUCCESS", status(f1))
        assertEquals("FAILED", status(f2))
        assertEquals(2, successCount(5))
        assertEquals("达到 N 完成", "COMPLETED", groupStatus(5))
        assertEquals("completed_at 取最晚成功创建时间", 300L, completedAt(5))
    }

    @Test
    fun completedGroupWithMissingCompletedAtGetsBackfilled() {
        addGroup(6, "旧完成组", sizeLimit = 2, status = "COMPLETED", completedAt = null)
        addAccount(6, "OLDSUC", "SUCCESS", byteArrayOf(8), "att-10", createdAt = 123)
        addAccount(6, "OLDFAIL", "FAILED", byteArrayOf(1), "att-11", createdAt = 456)

        migrate(now = 9999L)

        assertEquals("COMPLETED", groupStatus(6))
        assertEquals("原有 COMPLETED 但缺 completed_at 时补最晚成功时间", 456L, completedAt(6))
        assertEquals(2, successCount(6))
    }
}