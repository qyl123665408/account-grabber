package com.qyl.accountgrabber.model

/**
 * 仓库与时钟接口（core-model 定义，core-data 用 Room 实现；流程与调度层只依赖接口，便于 JVM 单测与假时钟）。
 */
interface GroupRepository {
    suspend fun listGroups(): List<GroupInfo>
    suspend fun getGroup(id: Long): GroupInfo?
    suspend fun activeGroup(): GroupInfo?
    suspend fun latestCompletedGroup(): GroupInfo?
    suspend fun createGroup(name: String, groupPassword: String, sizeLimit: Int): Long
    suspend fun renameGroup(id: Long, name: String)
    suspend fun deleteGroup(id: Long)
    suspend fun updateGroupPassword(id: Long, password: String)
    suspend fun setGroupStatus(id: Long, status: GroupStatus, completedAt: Long? = null)
    suspend fun countSuccess(groupId: Long): Int
}

interface AccountRepository {
    /** 事务：写入成功账号 + 校验组满（写满时将该组置 COMPLETED 并记录 completedAt）。 */
    suspend fun saveSuccess(
        groupId: Long,
        username: String,
        password: String,
        initPassword: String?,
        createdAt: Long,
        sourceTaskId: Long?,
        sourceSlot: Int?,
        attemptId: String?,
    ): SaveSuccessResult

    /** 写入 failed 账号记录（已拿到账号但后续步骤失败时使用）；改密成功但退出失败时 password 保存已改成的小组密码。 */
    suspend fun saveFailed(
        groupId: Long,
        username: String,
        password: String? = null,
        initPassword: String?,
        failureStep: String,
        lastError: String?,
        createdAt: Long,
        sourceTaskId: Long?,
        sourceSlot: Int?,
        attemptId: String?,
        evidenceLogId: Long? = null,
    ): Long

    suspend fun updateFailedEvidence(accountId: Long, evidenceLogId: Long)

    suspend fun listAccounts(
        groupId: Long? = null,
        status: AccountStatus? = null,
        query: String? = null,
        limit: Int = 200,
        offset: Int = 0,
    ): List<AccountInfo>

    suspend fun countAccounts(groupId: Long? = null, status: AccountStatus? = null): Int

    suspend fun listForExport(groupIds: List<Long>? = null, includeFailed: Boolean = false): List<AccountInfo>
}

data class SaveSuccessResult(
    val accountId: Long,
    val groupCompleted: Boolean,
    val groupSuccessCount: Int,
)

interface TaskRepository {
    suspend fun listTasks(): List<TaskRecord>
    suspend fun upsertTask(task: TaskRecord): Long
    suspend fun deleteAllTasks()
    suspend fun updateTask(task: TaskRecord)
}

interface LogRepository {
    suspend fun insert(entry: LogEntry): Long
    suspend fun update(entry: LogEntry)
    suspend fun listRecent(limit: Int = 200, groupId: Long? = null, taskId: Long? = null, level: LogLevel? = null): List<LogEntry>
    suspend fun get(id: Long): LogEntry?
}

interface ConfigRepository {
    suspend fun load(): AppConfig
    suspend fun save(config: AppConfig)

    /** 检查更新相关状态（不随 AppConfig 表单整体覆盖保存） */
    suspend fun loadUpdateMeta(): UpdateMeta
    suspend fun updateLastCheckAt(timestamp: Long)
    suspend fun setSkippedVersionCode(versionCode: Int?)
}

data class UpdateMeta(
    val lastCheckAt: Long? = null,
    val skippedVersionCode: Int? = null,
)

/** 时钟接口：生产用系统时间，单测用假时钟 */
fun interface TimeSource {
    fun now(): Long
}

object SystemTimeSource : TimeSource {
    override fun now(): Long = System.currentTimeMillis()
}