package com.qyl.accountgrabber.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface GroupDao {
    @Query("SELECT * FROM groups ORDER BY id DESC")
    fun observeAll(): Flow<List<GroupEntity>>

    @Query("SELECT * FROM groups ORDER BY id DESC")
    suspend fun listAll(): List<GroupEntity>

    @Query("SELECT * FROM groups WHERE id = :id")
    suspend fun get(id: Long): GroupEntity?

    @Query("SELECT * FROM groups WHERE status IN ('ACTIVE','PAUSED') ORDER BY id DESC LIMIT 1")
    suspend fun active(): GroupEntity?

    @Query("SELECT * FROM groups WHERE status = 'COMPLETED' ORDER BY completed_at DESC, id DESC LIMIT 1")
    suspend fun latestCompleted(): GroupEntity?

    @Insert
    suspend fun insert(entity: GroupEntity): Long

    @Update
    suspend fun update(entity: GroupEntity)

    @Query("DELETE FROM groups WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("UPDATE groups SET name = :name WHERE id = :id")
    suspend fun updateName(id: Long, name: String)

    @Query("UPDATE groups SET group_password_cipher = :cipher WHERE id = :id")
    suspend fun updatePassword(id: Long, cipher: ByteArray)

    @Query("UPDATE groups SET status = :status, completed_at = :completedAt WHERE id = :id")
    suspend fun updateStatus(id: Long, status: String, completedAt: Long?)

    @Query("SELECT COUNT(*) FROM accounts WHERE group_id = :groupId AND status = 'SUCCESS'")
    suspend fun countSuccess(groupId: Long): Int
}

@Dao
interface AccountDao {
    @Insert
    suspend fun insert(entity: AccountEntity): Long

    @Query("SELECT COUNT(*) FROM accounts WHERE group_id = :groupId AND status = :status")
    suspend fun countByStatus(groupId: Long, status: String): Int

    /** V1.012：成功账号落库幂等——同一分组内同一 attemptId 或同一账号名已有 SUCCESS 时不再重复插入 */
    @Query(
        """
        SELECT * FROM accounts
        WHERE group_id = :groupId AND status = 'SUCCESS'
          AND (username = :username OR (:attemptId IS NOT NULL AND attempt_id = :attemptId))
        ORDER BY id ASC LIMIT 1
        """
    )
    suspend fun findSuccessDuplicate(groupId: Long, username: String, attemptId: String?): AccountEntity?

    @Query("UPDATE accounts SET evidence_log_id = :logId WHERE id = :accountId")
    suspend fun updateEvidence(accountId: Long, logId: Long?)

    @Query(
        """
        SELECT a.*, g.name AS group_name FROM accounts a
        LEFT JOIN groups g ON g.id = a.group_id
        WHERE (:groupId IS NULL OR a.group_id = :groupId)
          AND (:status IS NULL OR a.status = :status)
          AND (:query IS NULL OR a.username LIKE '%' || :query || '%')
        ORDER BY a.id DESC LIMIT :limit OFFSET :offset
        """
    )
    suspend fun list(groupId: Long?, status: String?, query: String?, limit: Int, offset: Int): List<AccountRow>

    @Query(
        """
        SELECT COUNT(*) FROM accounts a
        WHERE (:groupId IS NULL OR a.group_id = :groupId)
          AND (:status IS NULL OR a.status = :status)
          AND (:query IS NULL OR a.username LIKE '%' || :query || '%')
        """
    )
    suspend fun count(groupId: Long?, status: String?, query: String?): Int

    @Query(
        """
        SELECT a.*, g.name AS group_name FROM accounts a
        LEFT JOIN groups g ON g.id = a.group_id
        ORDER BY a.group_id ASC, a.id ASC
        """
    )
    suspend fun listAllWithGroup(): List<AccountRow>

    @Query("DELETE FROM accounts WHERE group_id = :groupId")
    suspend fun deleteByGroup(groupId: Long)

    /** V1.014：按 id 删除单条本地账号记录，返回受影响行数 */
    @Query("DELETE FROM accounts WHERE id = :accountId")
    suspend fun deleteById(accountId: Long): Int
}

@Dao
interface TaskDao {
    @Query("SELECT * FROM tasks ORDER BY slot_index ASC, id ASC")
    suspend fun listAll(): List<TaskEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: TaskEntity): Long

    @Update
    suspend fun update(entity: TaskEntity)

    @Query("DELETE FROM tasks")
    suspend fun deleteAll()
}

@Dao
interface ConfigDao {
    @Query("SELECT * FROM configs WHERE id = 1")
    suspend fun get(): ConfigEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ConfigEntity)
}

@Dao
interface DailyDao {
    @Insert
    suspend fun insertBatch(entity: DailyBatchEntity): Long

    @Update
    suspend fun updateBatch(entity: DailyBatchEntity)

    @Query("SELECT * FROM daily_batches WHERE id = :id")
    suspend fun getBatchById(id: Long): DailyBatchEntity?

    @Query("SELECT * FROM daily_batches WHERE run_date = :runDate LIMIT 1")
    suspend fun getBatchByDate(runDate: String): DailyBatchEntity?

    @Query("SELECT * FROM daily_batches ORDER BY id DESC LIMIT 1")
    suspend fun latestBatch(): DailyBatchEntity?

    @Insert
    suspend fun insertRun(entity: DailyRunEntity): Long

    @Update
    suspend fun updateRun(entity: DailyRunEntity)

    @Query("SELECT * FROM daily_runs WHERE batch_id = :batchId AND account_id = :accountId LIMIT 1")
    suspend fun getRun(batchId: Long, accountId: Long): DailyRunEntity?

    @Query("SELECT * FROM daily_runs WHERE batch_id = :batchId ORDER BY id ASC")
    suspend fun listRuns(batchId: Long): List<DailyRunEntity>
}

@Dao
interface LogDao {
    @Insert
    suspend fun insert(entity: LogEntity): Long

    @Update
    suspend fun update(entity: LogEntity)

    @Query("SELECT * FROM logs WHERE id = :id")
    suspend fun get(id: Long): LogEntity?

    @Query(
        """
        SELECT * FROM logs
        WHERE (:groupId IS NULL OR group_id = :groupId)
          AND (:taskId IS NULL OR task_id = :taskId)
          AND (:level IS NULL OR level = :level)
        ORDER BY time DESC, id DESC LIMIT :limit
        """
    )
    suspend fun listRecent(limit: Int, groupId: Long?, taskId: Long?, level: String?): List<LogEntity>
}