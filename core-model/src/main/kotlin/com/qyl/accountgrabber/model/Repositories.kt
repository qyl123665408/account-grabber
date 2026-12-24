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

    suspend fun listForExport(groupIds: List<Long>? = null): List<AccountInfo>

    /** V1.014：手动添加本地成功账号（同组去重、组满拒绝；不访问网站、不修改网站账号）。 */
    suspend fun insertManualAccount(
        groupId: Long,
        username: String,
        password: String,
        createdAt: Long,
    ): ManualAddAccountResult

    /** V1.014：按 id 删除本地账号记录；返回是否确实删除了一条记录。 */
    suspend fun deleteAccount(accountId: Long): Boolean
}

data class SaveSuccessResult(
    val accountId: Long,
    val groupCompleted: Boolean,
    val groupSuccessCount: Int,
)

/** V1.014 手动添加账号结果 */
sealed interface ManualAddAccountResult {
    data class Success(
        val accountId: Long,
        val username: String,
        val groupCompleted: Boolean,
        val groupSuccessCount: Int,
    ) : ManualAddAccountResult

    data class Rejected(val reason: String) : ManualAddAccountResult
}

/** V1.014 手动添加账号的校验规则（纯逻辑，便于 JVM 单测）。 */
object ManualAccountRules {
    fun normalizeUsername(raw: String): String = raw.trim()

    /** 账号去首尾空白后非空；密码检查去首尾空白后非空，但保存时保留原值。 */
    fun validateInput(username: String, password: String): String? {
        if (username.trim().isEmpty()) return "账号不能为空"
        if (password.trim().isEmpty()) return "密码不能为空"
        return null
    }

    fun validateDuplicate(exists: Boolean): String? =
        if (exists) "该账号已存在" else null

    fun validateCapacity(successCount: Int, sizeLimit: Int): String? =
        if (successCount >= sizeLimit) "该组已满，请选择其他分组或新建分组" else null
}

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

/** v1.1.0：每日任务批次/账号结果仓库（独立于 accounts/groups，不建外键） */
interface DailyRepository {
    suspend fun getBatchById(id: Long): DailyBatchInfo?
    suspend fun getBatchByDate(runDate: String): DailyBatchInfo?
    suspend fun latestBatch(): DailyBatchInfo?
    suspend fun createBatch(batch: DailyBatchInfo): Long
    suspend fun updateBatch(batch: DailyBatchInfo)
    suspend fun getRun(batchId: Long, accountId: Long): DailyRunInfo?
    suspend fun listRuns(batchId: Long): List<DailyRunInfo>
    suspend fun insertRun(run: DailyRunInfo): Long
    suspend fun updateRun(run: DailyRunInfo)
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