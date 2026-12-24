package com.qyl.accountgrabber.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.qyl.accountgrabber.App
import com.qyl.accountgrabber.config.AppConfigValidator
import com.qyl.accountgrabber.data.export.Exporter
import com.qyl.accountgrabber.model.AccountInfo
import com.qyl.accountgrabber.model.AccountStatus
import com.qyl.accountgrabber.model.AppConfig
import com.qyl.accountgrabber.model.AutomationModes
import com.qyl.accountgrabber.model.DailyConfig
import com.qyl.accountgrabber.model.ExportFormat
import com.qyl.accountgrabber.model.GroupInfo
import com.qyl.accountgrabber.model.LogEntry
import com.qyl.accountgrabber.model.ManualAddAccountResult
import com.qyl.accountgrabber.model.SchedulerState
import com.qyl.accountgrabber.model.SystemTimeSource
import com.qyl.accountgrabber.model.UpdateMeta
import com.qyl.accountgrabber.service.AutomationService
import com.qyl.accountgrabber.update.DownloadResult
import com.qyl.accountgrabber.update.HttpFetcher
import com.qyl.accountgrabber.update.UpdateCheckResult
import com.qyl.accountgrabber.update.UpdateManifest
import com.qyl.accountgrabber.update.UpdateThrottle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import java.io.File

/** 账号页：单个分组的成功账号分页状态（V1.012） */
data class GroupAccountsState(
    val items: List<AccountInfo> = emptyList(),
    val total: Int = 0,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
) {
    val hasMore: Boolean get() = items.size < total
}

data class UpdateUiState(
    val checking: Boolean = false,
    val result: UpdateCheckResult? = null,
    val banner: UpdateManifest? = null,
    val downloading: Boolean = false,
    val progress: Int = 0,
    val message: String? = null,
    /** 运行中确认"停止服务后更新"的待确认版本 */
    val pendingConfirmStop: UpdateManifest? = null,
    /** 已下载并校验通过、等待"安装未知应用"授权返回后继续安装的包路径 */
    val pendingInstallFile: String? = null,
    val lastCheckedAt: Long? = null,
)

class AppViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as App
    val container = app.container
    private val scope = viewModelScope

    val snapshot = container.scheduler.snapshot
    val dailySnapshot = container.dailyScheduler.snapshot
    val serverStatus = container.serverStatus

    val groups = MutableStateFlow<List<GroupInfo>>(emptyList())
    /** 账号页：按分组展开状态与各分组已加载的成功账号（只查 SUCCESS） */
    val expandedGroups = MutableStateFlow<Set<Long>>(emptySet())
    val groupAccounts = MutableStateFlow<Map<Long, GroupAccountsState>>(emptyMap())
    val logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val config = MutableStateFlow(AppConfig())
    val rulesText = MutableStateFlow("")
    val message = MutableStateFlow<String?>(null)
    val update = MutableStateFlow(UpdateUiState())
    val updateMeta = MutableStateFlow(UpdateMeta())
    val mockSummary = MutableStateFlow("")
    val evidenceLog = MutableStateFlow<LogEntry?>(null)
    val dailyLogs = MutableStateFlow<List<LogEntry>>(emptyList())

    private val ACCOUNT_PAGE_SIZE = 50
    private val ACCOUNT_MAX_PAGE = 500

    private var lastAccountSignature: String? = null

    init {
        scope.launch {
            container.rulesStore.ensureExists()
            rulesText.value = container.rulesStore.loadRaw()
            config.value = container.configRepo.load()
            updateMeta.value = container.configRepo.loadUpdateMeta()
            update.value = update.value.copy(lastCheckedAt = updateMeta.value.lastCheckAt)
            refreshGroups()
            refreshAccounts()
            refreshLogs()
            // v1.1.0：先恢复每日批次（中断标记/清每日槽位 Profile），再按 lastAutomationMode 决定是否自动恢复领取
            container.dailyScheduler.recoverOnLaunch()
            // 每日快照变化时刷新每日日志（运行列表/步骤更新频繁，日志跟随步骤落库）
            scope.launch {
                dailySnapshot.collect { refreshDailyLogs() }
            }
            // V1.012：领取成功/分组完成等调度事件变化后自动刷新分组成功数与已展开分组的账号列表
            scope.launch {
                snapshot.collect { s ->
                    val sig = buildString {
                        append(s.state.name).append('|')
                        s.currentGroup?.let { append(it.id).append(':').append(it.claimed).append('/').append(it.sizeLimit) }
                        append('|')
                        s.tasks.forEach { t ->
                            append(t.taskId).append(':').append(t.slot).append(':').append(t.state).append(':').append(t.lastResult).append(',')
                        }
                    }
                    if (lastAccountSignature != null && sig != lastAccountSignature) {
                        refreshGroups()
                        refreshExpandedGroupAccounts()
                    }
                    lastAccountSignature = sig
                }
            }
            // 启动恢复：autoResumeOnLaunch 且有进行中分组时自动进入运行/停滞
            val hasActive = runCatching { container.groupRepo.activeGroup() != null }.getOrDefault(false)
            if (hasActive && config.value.autoResumeOnLaunch && config.value.lastAutomationMode != AutomationModes.DAILY) {
                // 先起本机 HTTP，避免 Mock 回环站点在首轮领取时连接被拒
                container.ensureHttpServer()
            }
            val restored = container.scheduler.restoreIfNeeded()
            if (restored.ok) {
                AutomationService.start(app)
                toast("已自动恢复上次进行中的分组")
            }
            maybeAutoCheckUpdate()
        }
    }

    // ---------------- 通用 ----------------

    fun toast(msg: String) {
        message.value = msg
    }

    fun clearMessage() {
        message.value = null
    }

    suspend fun refreshGroups() {
        groups.value = runCatching { container.groupRepo.listGroups() }.getOrDefault(emptyList())
    }

    /** 刷新分组成功数 + 已展开分组的成功账号（只查 SUCCESS） */
    suspend fun refreshAccounts() {
        refreshGroups()
        refreshExpandedGroupAccounts()
    }

    private fun updateGroupAccountState(groupId: Long, state: GroupAccountsState) {
        groupAccounts.value = groupAccounts.value + (groupId to state)
    }

    private suspend fun refreshExpandedGroupAccounts() {
        val expanded = expandedGroups.value
        if (expanded.isEmpty()) return
        for (gid in expanded) {
            if (groups.value.none { it.id == gid }) continue
            val existing = groupAccounts.value[gid] ?: GroupAccountsState()
            val limit = existing.items.size.coerceAtLeast(ACCOUNT_PAGE_SIZE).coerceAtMost(ACCOUNT_MAX_PAGE)
            loadGroupAccounts(gid, limit = limit, offset = 0, append = false)
        }
    }

    private suspend fun loadGroupAccounts(groupId: Long, limit: Int, offset: Int, append: Boolean) {
        val existing = groupAccounts.value[groupId] ?: GroupAccountsState()
        if (append && existing.loadingMore) return
        if (!append && existing.loading) return
        updateGroupAccountState(
            groupId,
            existing.copy(
                loading = !append,
                loadingMore = append,
                error = null,
            ),
        )
        try {
            val items = container.accountRepo.listAccounts(groupId, AccountStatus.SUCCESS, null, limit, offset)
            val total = container.accountRepo.countAccounts(groupId, AccountStatus.SUCCESS)
            val current = groupAccounts.value[groupId] ?: existing
            val merged = if (append) (current.items + items).distinctBy { it.id } else items
            updateGroupAccountState(
                groupId,
                current.copy(items = merged, total = total, loading = false, loadingMore = false, error = null),
            )
        } catch (t: Throwable) {
            val current = groupAccounts.value[groupId] ?: existing
            updateGroupAccountState(
                groupId,
                current.copy(loading = false, loadingMore = false, error = t.message ?: t.javaClass.simpleName),
            )
        }
    }

    fun toggleGroup(groupId: Long) {
        val cur = expandedGroups.value
        if (groupId in cur) {
            expandedGroups.value = cur - groupId
            return
        }
        expandedGroups.value = cur + groupId
        // 展开时总是按第一页刷新（新成功账号 ID 最大，排在最前）
        scope.launch {
            loadGroupAccounts(groupId, limit = ACCOUNT_PAGE_SIZE, offset = 0, append = false)
        }
    }

    fun loadMoreGroup(groupId: Long) {
        val st = groupAccounts.value[groupId] ?: return
        if (st.loadingMore || !st.hasMore) return
        scope.launch {
            loadGroupAccounts(groupId, limit = ACCOUNT_PAGE_SIZE, offset = st.items.size, append = true)
        }
    }

    suspend fun refreshLogs() {
        logs.value = runCatching { container.logRepo.listRecent(200) }.getOrDefault(emptyList())
        refreshDailyLogs()
    }

    suspend fun refreshDailyLogs() {
        val all = runCatching { container.logRepo.listRecent(200) }.getOrDefault(emptyList())
        dailyLogs.value = all.filter { it.dailyRunId != null || it.step.startsWith("DAILY") }
    }

    // ---------------- 每日任务（v1.1.0） ----------------

    fun saveDailyConfig(dc: DailyConfig) = scope.launch {
        val err = dc.validationError()
        if (err != null) {
            toast("每日配置校验失败：$err")
            return@launch
        }
        val cur = container.configRepo.load()
        container.configRepo.save(cur.copy(dailyConfig = dc))
        config.value = container.configRepo.load()
        container.refreshServerCaches()
        toast("每日配置已保存（运行中修改仅影响后续批次或次日）")
    }

    fun startDaily() = scope.launch {
        if (container.dailyScheduler.isRunning()) {
            toast("每日任务正在运行")
            return@launch
        }
        container.ensureHttpServer()
        val r = container.dailyScheduler.start()
        toast(if (r.ok) "每日任务已开始：串行执行，每个账号完成后立即下一个" else "开始失败：${r.message}")
        refreshDailyLogs()
    }

    fun stopDaily() = scope.launch {
        val r = container.dailyScheduler.stop()
        toast(if (r.ok) "每日任务已停止：已清理每日槽位 Profile" else r.message)
        refreshDailyLogs()
    }

    fun retryDailyFailed() = scope.launch {
        container.ensureHttpServer()
        val r = container.dailyScheduler.retryFailed()
        toast(if (r.ok) "已开始重试失败账号（仅失败/部分成功账号）" else "重试失败：${r.message}")
        refreshDailyLogs()
    }

    fun refreshAll() = scope.launch {
        config.value = runCatching { container.configRepo.load() }.getOrDefault(config.value)
        refreshGroups()
        refreshAccounts()
        refreshLogs()
    }

    // ---------------- 调度控制 ----------------

    fun start() = scope.launch {
        // 先起本机 HTTP，避免 Mock 回环站点在首轮领取时连接被拒
        container.ensureHttpServer()
        val r = container.scheduler.start()
        if (r.ok) {
            container.refreshServerCaches()
            AutomationService.start(app)
            toast("已开始：${if (snapshot.value.mode.name == "PARALLEL") "无痕并行" else "串行"}（${snapshot.value.concurrency} 槽位）")
        } else {
            container.stopHttpServer()
            toast("开始失败：${r.message}")
        }
        refreshGroups()
    }

    fun pause() = scope.launch {
        val r = container.scheduler.pause()
        if (!r.ok) toast(r.message) else toast("已暂停（保留各任务剩余时间）")
    }

    fun resume() = scope.launch {
        val r = container.scheduler.resume()
        if (!r.ok) toast(r.message) else toast("已继续")
    }

    fun runNow() = scope.launch {
        val r = container.scheduler.runImmediately()
        toast(if (r.ok) "已设置立即执行一次" else r.message)
    }

    fun stop() = scope.launch {
        val r = container.scheduler.stop()
        AutomationService.stopService(app)
        container.stopHttpServer()
        toast(if (r.ok) "已停止服务：槽位会话已清理，Worker 已结束" else r.message)
        refreshAll()
    }

    fun continueNextGroup() = scope.launch {
        val r = container.scheduler.continueNextGroup()
        toast(if (r.ok) "已创建下一组并开始" else r.message)
        refreshAll()
    }

    // ---------------- 分组 ----------------

    fun createGroup(name: String) = scope.launch {
        val cfg = config.value
        if (cfg.defaultGroupPassword.isBlank()) {
            toast("请先在设置中填写默认小组密码")
            return@launch
        }
        if (snapshot.value.state == SchedulerState.RUNNING) {
            toast("运行中请先暂停或停止再新建分组")
            return@launch
        }
        val gid = container.groupRepo.createGroup(name.ifBlank { "分组 ${groups.value.size + 1}" }, cfg.defaultGroupPassword, cfg.groupSize)
        toast("已新建分组「${name.ifBlank { "分组 ${groups.value.size + 1}" }}」（N=${cfg.groupSize}）")
        refreshGroups()
    }

    fun renameGroup(id: Long, name: String) = scope.launch {
        if (name.isBlank()) { toast("名称不能为空"); return@launch }
        container.groupRepo.renameGroup(id, name.trim())
        toast("已改名")
        refreshGroups()
    }

    fun deleteGroup(id: Long) = scope.launch {
        val cur = snapshot.value.currentGroup
        if (cur?.id == id && snapshot.value.state != SchedulerState.IDLE && snapshot.value.state != SchedulerState.STOPPED) {
            toast("当前正在使用/暂停/停滞中的分组不能删除，请先停止服务")
            return@launch
        }
        container.groupRepo.deleteGroup(id)
        toast("已删除分组及其账号记录")
        refreshAll()
    }

    fun updateGroupPassword(id: Long, pwd: String) = scope.launch {
        if (pwd.isBlank()) { toast("组密码不能为空"); return@launch }
        container.groupRepo.updateGroupPassword(id, pwd)
        toast("已更新该组密码（仅影响之后领取的账号）")
        refreshGroups()
    }

    // ---------------- 账号与导出 ----------------

    /** V1.014：手动添加本地账号；成功后展开所选分组并刷新成功数与列表。回调 null=成功，非 null=失败原因。 */
    fun addManualAccount(
        groupId: Long,
        username: String,
        password: String,
        onResult: (String?) -> Unit = {},
    ) = scope.launch {
        try {
            when (val r = container.accountRepo.insertManualAccount(groupId, username, password, SystemTimeSource.now())) {
                is ManualAddAccountResult.Success -> {
                    expandedGroups.value = expandedGroups.value + groupId
                    refreshAccounts()
                    toast("已添加账号：${r.username}")
                    onResult(null)
                }
                is ManualAddAccountResult.Rejected -> {
                    toast(r.reason)
                    onResult(r.reason)
                }
            }
        } catch (t: Throwable) {
            val msg = "添加失败：${t.message ?: t.javaClass.simpleName}"
            toast(msg)
            onResult(msg)
        }
    }

    /** V1.014：删除本地账号；完成后刷新分组成功数与已展开列表。回调 null=成功，非 null=失败原因。 */
    fun deleteAccount(accountId: Long, username: String, onResult: (String?) -> Unit = {}) = scope.launch {
        try {
            val ok = container.accountRepo.deleteAccount(accountId)
            if (ok) {
                refreshAccounts()
                toast("已删除账号：$username")
                onResult(null)
            } else {
                val msg = "删除失败：账号不存在或已删除"
                toast(msg)
                onResult(msg)
            }
        } catch (t: Throwable) {
            val msg = "删除失败：${t.message ?: t.javaClass.simpleName}"
            toast(msg)
            onResult(msg)
        }
    }

    fun export(format: ExportFormat, groupId: Long?, includeInitPassword: Boolean) = scope.launch {
        try {
            // V1.012：只导出成功账号（仓库层固定过滤 SUCCESS）
            val list = container.accountRepo.listForExport(groupId?.let { listOf(it) })
            val content = when (format) {
                ExportFormat.CSV -> Exporter.buildCsv(list, includeInitPassword = includeInitPassword, withBom = true)
                ExportFormat.TXT -> Exporter.buildTxt(list, includeGroupAndTime = false, includeInitPassword = includeInitPassword)
                ExportFormat.JSON -> Exporter.buildJson(list, pretty = true, includeInitPassword = includeInitPassword)
            }
            val gname = groupId?.let { id -> groups.value.firstOrNull { it.id == id }?.name }
            val fileName = Exporter.buildFileName(gname, format, System.currentTimeMillis())
            val uri: Uri? = Exporter.writeToDownloads(app, fileName, format, content)
            if (uri != null) {
                toast("已导出 ${list.size} 条到 Download/AccountGrabber/$fileName")
            } else {
                val f: File? = Exporter.writeToAppDownloads(app, fileName, content)
                toast(if (f != null) "已导出 ${list.size} 条到 ${f.absolutePath}" else "导出失败")
            }
        } catch (t: Throwable) {
            toast("导出失败：${t.message ?: t.javaClass.simpleName}")
        }
    }

    fun openEvidence(logId: Long?) = scope.launch {
        if (logId == null) { toast("该记录没有证据日志"); return@launch }
        evidenceLog.value = container.logRepo.get(logId)
    }

    fun closeEvidence() {
        evidenceLog.value = null
    }

    fun showLog(entry: LogEntry) {
        evidenceLog.value = entry
    }

    // ---------------- 设置与规则 ----------------

    fun saveConfig(newConfig: AppConfig) = scope.launch {
        // V1.014：正常成功不再等待，成功延迟固定 0（旧字段仅为兼容保留）
        val normalized = newConfig.copy(successDelaySec = 0)
        val errors = AppConfigValidator.validate(normalized)
        if (errors.isNotEmpty()) {
            toast("配置校验失败：${errors.joinToString("；")}")
            return@launch
        }
        container.configRepo.save(normalized)
        config.value = container.configRepo.load()
        container.refreshServerCaches()
        toast("设置已保存")
    }

    fun resetConfig() = scope.launch {
        container.configRepo.save(AppConfig())
        config.value = container.configRepo.load()
        container.refreshServerCaches()
        toast("已恢复默认设置")
    }

    fun saveRules(text: String) {
        val r = container.rulesStore.saveRaw(text)
        if (r.ok) {
            rulesText.value = text
            toast("规则已保存并热加载（下一次识别生效）")
        } else {
            toast("规则校验失败：${r.errors.joinToString("；")}")
        }
    }

    fun resetRules() {
        container.rulesStore.resetToDefault()
        rulesText.value = container.rulesStore.loadRaw()
        toast("已恢复默认规则")
    }

    fun reloadRules() {
        rulesText.value = container.rulesStore.loadRaw()
        toast("已重新加载规则文件")
    }

    // ---------------- Mock 测试面板 ----------------

    fun mockControl(query: String) = scope.launch {
        val base = container.localBaseUrl()
        if (base.isEmpty()) {
            val ok = container.ensureHttpServer()
            if (!ok) { toast(container.serverStatus.value); return@launch }
        }
        val b = container.localBaseUrl()
        val text = HttpFetcher.getText("$b/mock/control?$query", 4000)
        if (text != null) {
            mockSummary.value = text
            toast("Mock 状态已更新")
        } else {
            toast("Mock 控制请求失败（HTTP 服务未启动或端口不可达）")
        }
    }

    fun refreshMockSummary() = scope.launch {
        val b = container.localBaseUrl()
        if (b.isEmpty()) return@launch
        HttpFetcher.getText("$b/mock/control", 4000)?.let { mockSummary.value = it }
    }

    // ---------------- 版本与更新（无梯子） ----------------

    private suspend fun maybeAutoCheckUpdate() {
        if (!container.updateManager.shouldAutoCheck()) return
        val r = container.updateManager.check(manual = false)
        updateMeta.value = container.configRepo.loadUpdateMeta()
        update.value = update.value.copy(lastCheckedAt = updateMeta.value.lastCheckAt)
        if (r is UpdateCheckResult.UpdateAvailable) {
            val meta = updateMeta.value
            if (UpdateThrottle.shouldShowBanner(r.manifest, container.updateManager.localVersionCode, meta)) {
                update.value = update.value.copy(result = r, banner = r.manifest)
            }
        }
        // 自动检查失败静默，不打扰
    }

    fun checkUpdate(manual: Boolean = true) = scope.launch {
        if (update.value.checking) return@launch
        update.value = update.value.copy(checking = true, message = if (manual) "正在检查更新…" else null)
        val r = container.updateManager.check(manual)
        updateMeta.value = container.configRepo.loadUpdateMeta()
        val cur = update.value
        update.value = when (r) {
            is UpdateCheckResult.UpdateAvailable -> cur.copy(
                checking = false,
                result = r,
                banner = r.manifest,
                lastCheckedAt = updateMeta.value.lastCheckAt,
                message = if (manual) "发现新版本 v${r.manifest.versionName}（versionCode ${r.manifest.versionCode}）" else cur.message,
            )
            is UpdateCheckResult.UpToDate -> cur.copy(
                checking = false,
                result = r,
                banner = null,
                lastCheckedAt = updateMeta.value.lastCheckAt,
                message = if (manual) "已是最新版本（${r.latestVersionName}，versionCode ${r.latestVersionCode}）" else cur.message,
            )
            is UpdateCheckResult.Failed -> cur.copy(
                checking = false,
                result = r,
                lastCheckedAt = updateMeta.value.lastCheckAt,
                message = if (manual) "检查更新失败：${r.reason}" else cur.message,
            )
        }
    }

    fun skipVersion(versionCode: Int) = scope.launch {
        container.configRepo.setSkippedVersionCode(versionCode)
        updateMeta.value = container.configRepo.loadUpdateMeta()
        update.value = update.value.copy(banner = null, message = "已跳过 v$versionCode（仅抑制自动提醒，手动检查仍会提示）")
    }

    fun dismissBanner() {
        update.value = update.value.copy(banner = null)
    }

    /** 用户点"立即更新"：空闲直接下载；运行/暂停/停滞 → 弹确认"先停止服务再更新" */
    fun requestUpdate(manifest: UpdateManifest) {
        if (container.dailyScheduler.isRunning()) {
            toast("每日任务运行中，请先停止每日任务再更新")
            return
        }
        val st = snapshot.value.state
        if (st == SchedulerState.RUNNING || st == SchedulerState.PAUSED || st == SchedulerState.STAGNATED) {
            update.value = update.value.copy(pendingConfirmStop = manifest)
        } else {
            startDownloadAndInstall(manifest)
        }
    }

    fun cancelPendingUpdate() {
        update.value = update.value.copy(pendingConfirmStop = null)
    }

    fun confirmStopAndUpdate() = scope.launch {
        val manifest = update.value.pendingConfirmStop ?: return@launch
        update.value = update.value.copy(pendingConfirmStop = null)
        container.scheduler.stop()
        AutomationService.stopService(app)
        container.stopHttpServer()
        startDownloadAndInstall(manifest)
    }

    private fun startDownloadAndInstall(manifest: UpdateManifest) {
        scope.launch {
            update.value = update.value.copy(downloading = true, progress = 0, message = "开始下载 v${manifest.versionName}…")
            // 已下载未安装的包可复用（重新做 SHA-256/大小校验）
            val file: File = container.updateManager.reusablePackage(manifest) ?: run {
                val r = container.updateManager.download(manifest) { p ->
                    update.value = update.value.copy(progress = p)
                }
                when (r) {
                    is DownloadResult.Success -> File(r.filePath)
                    is DownloadResult.Failed -> {
                        update.value = update.value.copy(downloading = false, message = "下载失败：${r.reason}")
                        return@launch
                    }
                }
            }
            update.value = update.value.copy(progress = 100)
            val v = container.updateManager.verify(file, manifest)
            if (!v.ok) {
                update.value = update.value.copy(downloading = false, message = "安装前校验失败（${v.stage}）：${v.reason}；更新包已删除")
                return@launch
            }
            update.value = update.value.copy(downloading = false, message = "四项校验通过（SHA-256/包名/版本号/签名），正在调起系统安装器…")
            launchInstall(file)
        }
    }

    private fun launchInstall(file: File) {
        if (!container.updateManager.canRequestPackageInstalls()) {
            update.value = update.value.copy(
                pendingInstallFile = file.absolutePath,
                message = "请允许本应用安装未知应用；授权后返回 App 会自动继续安装",
            )
            try {
                app.startActivity(container.updateManager.unknownSourcesSettingsIntent())
            } catch (t: Throwable) {
                toast("无法打开授权页面：${t.message}")
            }
            return
        }
        try {
            app.startActivity(container.updateManager.installIntent(file))
        } catch (t: Throwable) {
            toast("无法调起系统安装器：${t.message}")
        }
    }

    /** 从"安装未知应用"授权页返回后调用 */
    fun onResumeCheckPendingInstall() {
        val path = update.value.pendingInstallFile ?: return
        if (container.updateManager.canRequestPackageInstalls()) {
            update.value = update.value.copy(pendingInstallFile = null)
            launchInstall(File(path))
        }
    }

    fun consumeUpdateMessage() {
        update.value = update.value.copy(message = null)
    }
}