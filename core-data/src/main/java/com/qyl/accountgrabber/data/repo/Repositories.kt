package com.qyl.accountgrabber.data.repo

import androidx.room.withTransaction
import com.qyl.accountgrabber.data.crypto.FieldCipher
import com.qyl.accountgrabber.data.db.AccountEntity
import com.qyl.accountgrabber.data.db.AccountRow
import com.qyl.accountgrabber.data.db.AppDatabase
import com.qyl.accountgrabber.data.db.ConfigEntity
import com.qyl.accountgrabber.data.db.DailyBatchEntity
import com.qyl.accountgrabber.data.db.DailyRunEntity
import com.qyl.accountgrabber.data.db.GroupEntity
import com.qyl.accountgrabber.data.db.LogEntity
import com.qyl.accountgrabber.data.db.TaskEntity
import com.qyl.accountgrabber.model.AccountInfo
import com.qyl.accountgrabber.model.AccountRepository
import com.qyl.accountgrabber.model.AccountStatus
import com.qyl.accountgrabber.model.AppConfig
import com.qyl.accountgrabber.model.AutomationModes
import com.qyl.accountgrabber.model.ConfigRepository
import com.qyl.accountgrabber.model.DailyBatchInfo
import com.qyl.accountgrabber.model.DailyBatchStatus
import com.qyl.accountgrabber.model.DailyConfig
import com.qyl.accountgrabber.model.DailyRepository
import com.qyl.accountgrabber.model.DailyRunInfo
import com.qyl.accountgrabber.model.DailyRunStatus
import com.qyl.accountgrabber.model.DailyScope
import com.qyl.accountgrabber.model.GroupInfo
import com.qyl.accountgrabber.model.GroupRepository
import com.qyl.accountgrabber.model.GroupStatus
import com.qyl.accountgrabber.model.IsolationBackend
import com.qyl.accountgrabber.model.LogEntry
import com.qyl.accountgrabber.model.LogLevel
import com.qyl.accountgrabber.model.LogRepository
import com.qyl.accountgrabber.model.ManualAccountRules
import com.qyl.accountgrabber.model.ManualAddAccountResult
import com.qyl.accountgrabber.model.OcrMode
import com.qyl.accountgrabber.model.RunMode
import com.qyl.accountgrabber.model.SaveSuccessResult
import com.qyl.accountgrabber.model.SystemTimeSource
import com.qyl.accountgrabber.model.TaskRecord
import com.qyl.accountgrabber.model.TaskRepository
import com.qyl.accountgrabber.model.TaskState
import com.qyl.accountgrabber.model.TimeSource
import com.qyl.accountgrabber.model.UpdateMeta

import kotlinx.serialization.json.Json

class GroupRepositoryImpl(
    private val db: AppDatabase,
    private val cipher: FieldCipher,
    private val time: TimeSource = SystemTimeSource,
) : GroupRepository {

    private suspend fun toInfo(e: GroupEntity): GroupInfo = GroupInfo(
        id = e.id,
        name = e.name,
        groupPassword = cipher.decrypt(e.groupPasswordCipher),
        sizeLimit = e.sizeLimit,
        status = GroupStatus.valueOf(e.status),
        claimed = db.groupDao().countSuccess(e.id),
        createdAt = e.createdAt,
        completedAt = e.completedAt,
    )

    override suspend fun listGroups(): List<GroupInfo> = db.groupDao().listAll().map { toInfo(it) }

    override suspend fun getGroup(id: Long): GroupInfo? = db.groupDao().get(id)?.let { toInfo(it) }

    override suspend fun activeGroup(): GroupInfo? = db.groupDao().active()?.let { toInfo(it) }

    override suspend fun latestCompletedGroup(): GroupInfo? = db.groupDao().latestCompleted()?.let { toInfo(it) }

    override suspend fun createGroup(name: String, groupPassword: String, sizeLimit: Int): Long {
        val id = db.groupDao().insert(
            GroupEntity(
                name = name,
                groupPasswordCipher = cipher.encrypt(groupPassword),
                sizeLimit = sizeLimit,
                status = GroupStatus.ACTIVE.name,
                createdAt = time.now(),
            )
        )
        return id
    }

    override suspend fun renameGroup(id: Long, name: String) = db.groupDao().updateName(id, name)

    override suspend fun deleteGroup(id: Long) {
        db.withTransaction {
            db.accountDao().deleteByGroup(id)
            db.groupDao().delete(id)
        }
    }

    override suspend fun updateGroupPassword(id: Long, password: String) =
        db.groupDao().updatePassword(id, cipher.encrypt(password))

    override suspend fun setGroupStatus(id: Long, status: GroupStatus, completedAt: Long?) =
        db.groupDao().updateStatus(id, status.name, completedAt)

    override suspend fun countSuccess(groupId: Long): Int = db.groupDao().countSuccess(groupId)
}

class AccountRepositoryImpl(
    private val db: AppDatabase,
    private val cipher: FieldCipher,
    private val time: TimeSource = SystemTimeSource,
) : AccountRepository {

    override suspend fun saveSuccess(
        groupId: Long,
        username: String,
        password: String,
        initPassword: String?,
        createdAt: Long,
        sourceTaskId: Long?,
        sourceSlot: Int?,
        attemptId: String?,
    ): SaveSuccessResult = db.withTransaction {
        val dao = db.accountDao()
        // V1.012 幂等：重试/崩溃恢复时同一 attemptId 或同一账号名已有 SUCCESS，不再插入重复行/重复计数
        val existing = dao.findSuccessDuplicate(groupId, username, attemptId)
        if (existing != null) {
            val count = dao.countByStatus(groupId, AccountStatus.SUCCESS.name)
            val group = db.groupDao().get(groupId)
            var completed = false
            if (group != null && count >= group.sizeLimit && group.status != GroupStatus.COMPLETED.name) {
                completed = true
                db.groupDao().updateStatus(groupId, GroupStatus.COMPLETED.name, time.now())
            }
            return@withTransaction SaveSuccessResult(accountId = existing.id, groupCompleted = completed, groupSuccessCount = count)
        }
        val accountId = dao.insert(
            AccountEntity(
                groupId = groupId,
                username = username,
                passwordCipher = cipher.encrypt(password),
                initPasswordCipher = initPassword?.let { cipher.encrypt(it) },
                status = AccountStatus.SUCCESS.name,
                createdAt = createdAt,
                sourceTaskId = sourceTaskId,
                sourceSlot = sourceSlot,
                attemptId = attemptId,
            )
        )
        val count = dao.countByStatus(groupId, AccountStatus.SUCCESS.name)
        val group = db.groupDao().get(groupId)
        var completed = false
        if (group != null && count >= group.sizeLimit && group.status != GroupStatus.COMPLETED.name) {
            completed = true
            db.groupDao().updateStatus(groupId, GroupStatus.COMPLETED.name, time.now())
        }
        SaveSuccessResult(accountId = accountId, groupCompleted = completed, groupSuccessCount = count)
    }

    override suspend fun insertManualAccount(
        groupId: Long,
        username: String,
        password: String,
        createdAt: Long,
    ): ManualAddAccountResult = db.withTransaction {
        val dao = db.accountDao()
        val group = db.groupDao().get(groupId)
            ?: return@withTransaction ManualAddAccountResult.Rejected("分组不存在")
        val normalizedUsername = ManualAccountRules.normalizeUsername(username)
        ManualAccountRules.validateInput(normalizedUsername, password)?.let {
            return@withTransaction ManualAddAccountResult.Rejected(it)
        }
        ManualAccountRules.validateDuplicate(
            dao.findSuccessDuplicate(groupId, normalizedUsername, null) != null
        )?.let {
            return@withTransaction ManualAddAccountResult.Rejected(it)
        }
        val countBefore = dao.countByStatus(groupId, AccountStatus.SUCCESS.name)
        ManualAccountRules.validateCapacity(countBefore, group.sizeLimit)?.let {
            return@withTransaction ManualAddAccountResult.Rejected(it)
        }
        val accountId = dao.insert(
            AccountEntity(
                groupId = groupId,
                username = normalizedUsername,
                passwordCipher = cipher.encrypt(password),
                initPasswordCipher = null,
                status = AccountStatus.SUCCESS.name,
                createdAt = createdAt,
                sourceTaskId = null,
                sourceSlot = null,
                attemptId = null,
            )
        )
        val count = dao.countByStatus(groupId, AccountStatus.SUCCESS.name)
        var completed = false
        if (count >= group.sizeLimit && group.status != GroupStatus.COMPLETED.name) {
            completed = true
            db.groupDao().updateStatus(groupId, GroupStatus.COMPLETED.name, time.now())
        }
        ManualAddAccountResult.Success(
            accountId = accountId,
            username = normalizedUsername,
            groupCompleted = completed,
            groupSuccessCount = count,
        )
    }

    override suspend fun deleteAccount(accountId: Long): Boolean = db.withTransaction {
        // V1.014：只删本地 accounts 记录，不改分组状态，不删日志/证据，不访问网站
        db.accountDao().deleteById(accountId) > 0
    }

    override suspend fun saveFailed(
        groupId: Long,
        username: String,
        password: String?,
        initPassword: String?,
        failureStep: String,
        lastError: String?,
        createdAt: Long,
        sourceTaskId: Long?,
        sourceSlot: Int?,
        attemptId: String?,
        evidenceLogId: Long?,
    ): Long = db.accountDao().insert(
        AccountEntity(
            groupId = groupId,
            username = username,
            passwordCipher = password?.let { cipher.encrypt(it) },
            initPasswordCipher = initPassword?.let { cipher.encrypt(it) },
            status = AccountStatus.FAILED.name,
            createdAt = createdAt,
            sourceTaskId = sourceTaskId,
            sourceSlot = sourceSlot,
            attemptId = attemptId,
            failureStep = failureStep,
            lastError = lastError,
            evidenceLogId = evidenceLogId,
        )
    )

    override suspend fun updateFailedEvidence(accountId: Long, evidenceLogId: Long) =
        db.accountDao().updateEvidence(accountId, evidenceLogId)

    private fun toInfo(row: AccountRow): AccountInfo = AccountInfo(
        id = row.account.id,
        groupId = row.account.groupId,
        groupName = row.groupName ?: "",
        username = row.account.username,
        password = row.account.passwordCipher?.let { cipher.decrypt(it) },
        initPassword = row.account.initPasswordCipher?.let { cipher.decrypt(it) },
        status = AccountStatus.valueOf(row.account.status),
        createdAt = row.account.createdAt,
        sourceTaskId = row.account.sourceTaskId,
        sourceSlot = row.account.sourceSlot,
        attemptId = row.account.attemptId,
        failureStep = row.account.failureStep,
        lastError = row.account.lastError,
        evidenceLogId = row.account.evidenceLogId,
    )

    override suspend fun listAccounts(
        groupId: Long?,
        status: AccountStatus?,
        query: String?,
        limit: Int,
        offset: Int,
    ): List<AccountInfo> {
        val q = query?.trim()?.takeIf { it.isNotEmpty() }
        return db.accountDao().list(groupId, status?.name, q, limit.coerceIn(1, 500), offset.coerceAtLeast(0)).map { toInfo(it) }
    }

    override suspend fun countAccounts(groupId: Long?, status: AccountStatus?): Int =
        db.accountDao().count(groupId, status?.name, null)

    override suspend fun listForExport(groupIds: List<Long>?): List<AccountInfo> =
        db.accountDao().listAllWithGroup()
            // V1.012：账号导出只包含成功账号，失败不再属于账号数据
            .filter { it.account.status == AccountStatus.SUCCESS.name }
            .filter { groupIds == null || groupIds.contains(it.account.groupId) }
            .map { toInfo(it) }
}

class TaskRepositoryImpl(private val db: AppDatabase) : TaskRepository {
    private fun toEntity(t: TaskRecord) = TaskEntity(
        id = t.id,
        mode = t.mode.name,
        slotIndex = t.slotIndex,
        state = t.state.name,
        intervalSec = t.intervalSec,
        nextRunAt = t.nextRunAt,
        lastAttemptId = t.lastAttemptId,
        lastResult = t.lastResult,
        lastResultAt = t.lastResultAt,
        lastStep = t.lastStep,
        updatedAt = t.updatedAt,
    )

    private fun toRecord(e: TaskEntity) = TaskRecord(
        id = e.id,
        mode = runCatching { RunMode.valueOf(e.mode) }.getOrDefault(RunMode.SERIAL),
        slotIndex = e.slotIndex,
        state = runCatching { TaskState.valueOf(e.state) }.getOrDefault(TaskState.IDLE),
        intervalSec = e.intervalSec,
        nextRunAt = e.nextRunAt,
        lastAttemptId = e.lastAttemptId,
        lastResult = e.lastResult,
        lastResultAt = e.lastResultAt,
        lastStep = e.lastStep,
        updatedAt = e.updatedAt,
    )

    override suspend fun listTasks(): List<TaskRecord> = db.taskDao().listAll().map { toRecord(it) }

    override suspend fun upsertTask(task: TaskRecord): Long = db.taskDao().upsert(toEntity(task))

    override suspend fun deleteAllTasks() = db.taskDao().deleteAll()

    override suspend fun updateTask(task: TaskRecord) = db.taskDao().update(toEntity(task))
}

class LogRepositoryImpl(private val db: AppDatabase) : LogRepository {
    private fun toEntity(e: LogEntry) = LogEntity(
        id = e.id,
        time = e.time,
        level = e.level.name,
        groupId = e.groupId,
        taskId = e.taskId,
        attemptId = e.attemptId,
        slotIndex = e.slotIndex,
        step = e.step,
        message = e.message,
        screenshotPath = e.screenshotPath,
        pageTextPath = e.pageTextPath,
        detailJson = e.detailJson,
        dailyRunId = e.dailyRunId,
    )

    private fun toEntry(e: LogEntity) = LogEntry(
        id = e.id,
        time = e.time,
        level = runCatching { LogLevel.valueOf(e.level) }.getOrDefault(LogLevel.INFO),
        groupId = e.groupId,
        taskId = e.taskId,
        attemptId = e.attemptId,
        slotIndex = e.slotIndex,
        step = e.step,
        message = e.message,
        screenshotPath = e.screenshotPath,
        pageTextPath = e.pageTextPath,
        detailJson = e.detailJson,
        dailyRunId = e.dailyRunId,
    )

    override suspend fun insert(entry: LogEntry): Long = db.logDao().insert(toEntity(entry))

    override suspend fun update(entry: LogEntry) = db.logDao().update(toEntity(entry))

    override suspend fun listRecent(limit: Int, groupId: Long?, taskId: Long?, level: LogLevel?): List<LogEntry> =
        db.logDao().listRecent(limit.coerceIn(1, 1000), groupId, taskId, level?.name).map { toEntry(it) }

    override suspend fun get(id: Long): LogEntry? = db.logDao().get(id)?.let { toEntry(it) }
}

class ConfigRepositoryImpl(
    private val db: AppDatabase,
    private val cipher: FieldCipher,
) : ConfigRepository {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun toConfig(e: ConfigEntity) = AppConfig(
        baseUrl = e.baseUrl,
        successDelaySec = e.successDelaySec,
        intervalInitSec = e.intervalInitSec,
        intervalStepSec = e.intervalStepSec,
        intervalMinSec = e.intervalMinSec,
        groupSize = e.groupSize,
        concurrency = e.concurrency,
        incognito = e.incognito,
        retryCount = e.retryCount,
        httpPort = e.httpPort,
        httpBindLan = e.httpBindLan,
        apiToken = e.apiTokenCipher?.let { cipher.decrypt(it) } ?: "",
        ocrMode = runCatching { OcrMode.valueOf(e.ocrMode) }.getOrDefault(OcrMode.AUTO),
        pageLoadTimeoutMs = e.pageLoadTimeoutMs,
        waitAfterLoadMs = e.waitAfterLoadMs,
        stepTimeoutMs = e.stepTimeoutMs,
        settleQuietMs = e.settleQuietMs,
        keepAwake = e.keepAwake,
        autoResumeOnLaunch = e.autoResumeOnLaunch,
        backoffOnFlowFailure = e.backoffOnFlowFailure,
        firstRunImmediately = e.firstRunImmediately,
        keepInitPassword = e.keepInitPassword,
        clearSlotOnTaskEnd = e.clearSlotOnTaskEnd,
        evidenceRetentionDays = e.evidenceRetentionDays,
        defaultGroupPassword = e.defaultGroupPasswordCipher?.let { cipher.decrypt(it) } ?: "",
        rulesFile = e.rulesFile,
        mockEnabled = e.mockEnabled,
        isolationBackend = runCatching { IsolationBackend.valueOf(e.isolationBackend) }.getOrDefault(IsolationBackend.AUTO),
        claimFlowMode = e.claimFlowMode,
        claimPopupTimeoutMs = e.claimPopupTimeoutMs,
        claimPopupCloseTimeoutMs = e.claimPopupCloseTimeoutMs,
        claimPopupCloseOcrFallback = e.claimPopupCloseOcrFallback,
        claimAllowLoginFormFallback = e.claimAllowLoginFormFallback,
        claimNormalizeBeforeLogout = e.claimNormalizeBeforeLogout,
        claimPersistPopupDraft = e.claimPersistPopupDraft,
        updateCheckEnabled = e.updateCheckEnabled,
        updateCheckIntervalHours = e.updateCheckIntervalHours,
        updateCdnBaseUrl = e.updateCdnBaseUrl,
        updateManifestUrl = e.updateManifestUrl,
        dailyConfig = runCatching { json.decodeFromString(DailyConfig.serializer(), e.dailyConfigJson) }
            .getOrElse { DailyConfig() },
        lastAutomationMode = e.lastAutomationMode.ifBlank { AutomationModes.CLAIM },
    )

    private fun toEntity(c: AppConfig, meta: UpdateMeta) = ConfigEntity(
        id = 1,
        baseUrl = c.baseUrl,
        successDelaySec = c.successDelaySec,
        intervalInitSec = c.intervalInitSec,
        intervalStepSec = c.intervalStepSec,
        intervalMinSec = c.intervalMinSec,
        groupSize = c.groupSize,
        concurrency = c.concurrency,
        incognito = c.incognito,
        retryCount = c.retryCount,
        httpPort = c.httpPort,
        httpBindLan = c.httpBindLan,
        apiTokenCipher = cipher.encrypt(c.apiToken),
        ocrMode = c.ocrMode.name,
        pageLoadTimeoutMs = c.pageLoadTimeoutMs,
        waitAfterLoadMs = c.waitAfterLoadMs,
        stepTimeoutMs = c.stepTimeoutMs,
        settleQuietMs = c.settleQuietMs,
        keepAwake = c.keepAwake,
        autoResumeOnLaunch = c.autoResumeOnLaunch,
        backoffOnFlowFailure = c.backoffOnFlowFailure,
        firstRunImmediately = c.firstRunImmediately,
        keepInitPassword = c.keepInitPassword,
        clearSlotOnTaskEnd = c.clearSlotOnTaskEnd,
        evidenceRetentionDays = c.evidenceRetentionDays,
        defaultGroupPasswordCipher = cipher.encrypt(c.defaultGroupPassword),
        rulesFile = c.rulesFile,
        mockEnabled = c.mockEnabled,
        isolationBackend = c.isolationBackend.name,
        claimFlowMode = c.claimFlowMode,
        claimPopupTimeoutMs = c.claimPopupTimeoutMs,
        claimPopupCloseTimeoutMs = c.claimPopupCloseTimeoutMs,
        claimPopupCloseOcrFallback = c.claimPopupCloseOcrFallback,
        claimAllowLoginFormFallback = c.claimAllowLoginFormFallback,
        claimNormalizeBeforeLogout = c.claimNormalizeBeforeLogout,
        claimPersistPopupDraft = c.claimPersistPopupDraft,
        updateCheckEnabled = c.updateCheckEnabled,
        updateCheckIntervalHours = c.updateCheckIntervalHours,
        updateLastCheckAt = meta.lastCheckAt,
        updateSkippedVersionCode = meta.skippedVersionCode,
        updateCdnBaseUrl = c.updateCdnBaseUrl,
        updateManifestUrl = c.updateManifestUrl,
        dailyConfigJson = json.encodeToString(DailyConfig.serializer(), c.dailyConfig),
        lastAutomationMode = c.lastAutomationMode,
    )

    override suspend fun load(): AppConfig {
        val existing = db.configDao().get()
        if (existing != null) return toConfig(existing)
        val defaults = AppConfig()
        db.configDao().upsert(toEntity(defaults, UpdateMeta()))
        return defaults
    }

    override suspend fun save(config: AppConfig) {
        val meta = loadUpdateMeta()
        db.configDao().upsert(toEntity(config, meta))
    }

    override suspend fun loadUpdateMeta(): UpdateMeta {
        val e = db.configDao().get()
        return UpdateMeta(lastCheckAt = e?.updateLastCheckAt, skippedVersionCode = e?.updateSkippedVersionCode)
    }

    override suspend fun updateLastCheckAt(timestamp: Long) {
        val e = db.configDao().get() ?: return
        db.configDao().upsert(e.copy(updateLastCheckAt = timestamp))
    }

    override suspend fun setSkippedVersionCode(versionCode: Int?) {
        val e = db.configDao().get() ?: return
        db.configDao().upsert(e.copy(updateSkippedVersionCode = versionCode))
    }
}

/** v1.1.0：每日批次/账号结果仓库实现 */
class DailyRepositoryImpl(private val db: AppDatabase) : DailyRepository {
    private fun toBatch(e: DailyBatchEntity) = DailyBatchInfo(
        id = e.id,
        runDate = e.runDate,
        status = runCatching { DailyBatchStatus.valueOf(e.status) }.getOrDefault(DailyBatchStatus.RUNNING),
        scope = runCatching { DailyScope.valueOf(e.scope) }.getOrDefault(DailyScope.ALL),
        groupIdsJson = e.groupIdsJson,
        targetsJson = e.targetsJson,
        configSnapshotJson = e.configSnapshotJson,
        createdAt = e.createdAt,
        startedAt = e.startedAt,
        finishedAt = e.finishedAt,
    )

    private fun toBatchEntity(b: DailyBatchInfo) = DailyBatchEntity(
        id = b.id,
        runDate = b.runDate,
        status = b.status.name,
        scope = b.scope.name,
        groupIdsJson = b.groupIdsJson,
        targetsJson = b.targetsJson,
        configSnapshotJson = b.configSnapshotJson,
        createdAt = b.createdAt,
        startedAt = b.startedAt,
        finishedAt = b.finishedAt,
    )

    private fun toRun(e: DailyRunEntity) = DailyRunInfo(
        id = e.id,
        batchId = e.batchId,
        accountId = e.accountId,
        username = e.username,
        groupId = e.groupId,
        status = runCatching { DailyRunStatus.valueOf(e.status) }.getOrDefault(DailyRunStatus.PENDING),
        shelfCount = e.shelfCount,
        likeCount = e.likeCount,
        readCount = e.readCount,
        signInDone = e.signInDone,
        claimDone = e.claimDone,
        cleanupDone = e.cleanupDone,
        logoutDone = e.logoutDone,
        attemptCount = e.attemptCount,
        lastStep = e.lastStep,
        lastError = e.lastError,
        sourceSlot = e.sourceSlot,
        evidenceLogId = e.evidenceLogId,
        startedAt = e.startedAt,
        finishedAt = e.finishedAt,
        createdAt = e.createdAt,
        updatedAt = e.updatedAt,
    )

    private fun toRunEntity(r: DailyRunInfo) = DailyRunEntity(
        id = r.id,
        batchId = r.batchId,
        accountId = r.accountId,
        username = r.username,
        groupId = r.groupId,
        status = r.status.name,
        shelfCount = r.shelfCount,
        likeCount = r.likeCount,
        readCount = r.readCount,
        signInDone = r.signInDone,
        claimDone = r.claimDone,
        cleanupDone = r.cleanupDone,
        logoutDone = r.logoutDone,
        attemptCount = r.attemptCount,
        lastStep = r.lastStep,
        lastError = r.lastError,
        sourceSlot = r.sourceSlot,
        evidenceLogId = r.evidenceLogId,
        startedAt = r.startedAt,
        finishedAt = r.finishedAt,
        createdAt = r.createdAt,
        updatedAt = r.updatedAt,
    )

    override suspend fun getBatchById(id: Long): DailyBatchInfo? = db.dailyDao().getBatchById(id)?.let { toBatch(it) }
    override suspend fun getBatchByDate(runDate: String): DailyBatchInfo? = db.dailyDao().getBatchByDate(runDate)?.let { toBatch(it) }
    override suspend fun latestBatch(): DailyBatchInfo? = db.dailyDao().latestBatch()?.let { toBatch(it) }
    override suspend fun createBatch(batch: DailyBatchInfo): Long = db.dailyDao().insertBatch(toBatchEntity(batch))
    override suspend fun updateBatch(batch: DailyBatchInfo) = db.dailyDao().updateBatch(toBatchEntity(batch))
    override suspend fun getRun(batchId: Long, accountId: Long): DailyRunInfo? = db.dailyDao().getRun(batchId, accountId)?.let { toRun(it) }
    override suspend fun listRuns(batchId: Long): List<DailyRunInfo> = db.dailyDao().listRuns(batchId).map { toRun(it) }
    override suspend fun insertRun(run: DailyRunInfo): Long = db.dailyDao().insertRun(toRunEntity(run))
    override suspend fun updateRun(run: DailyRunInfo) = db.dailyDao().updateRun(toRunEntity(run))
}