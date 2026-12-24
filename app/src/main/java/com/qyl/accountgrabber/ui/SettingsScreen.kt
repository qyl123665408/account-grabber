package com.qyl.accountgrabber.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.qyl.accountgrabber.BuildConfig
import com.qyl.accountgrabber.model.AppConfig
import com.qyl.accountgrabber.model.ClaimFlowModes
import com.qyl.accountgrabber.model.IsolationBackend
import com.qyl.accountgrabber.model.OcrMode
import com.qyl.accountgrabber.update.UpdateCheckResult
import android.content.Intent
import android.provider.Settings

@Composable
fun SettingsScreen(vm: AppViewModel) {
    val saved by vm.config.collectAsState()
    val rules by vm.rulesText.collectAsState()
    val updateState by vm.update.collectAsState()
    val updateMeta by vm.updateMeta.collectAsState()
    val snap by vm.snapshot.collectAsState()
    val serverStatus by vm.serverStatus.collectAsState()
    val mockSummary by vm.mockSummary.collectAsState()
    val context = LocalContext.current

    var draft by remember(saved) { mutableStateOf(saved) }
    var showUpdateDialog by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // ---------------- 版本与更新 ----------------
        SectionCard("版本与更新（检查更新不用梯子）") {
            Text("当前版本：${BuildConfig.VERSION_NAME}（versionCode ${BuildConfig.VERSION_CODE}）", fontWeight = FontWeight.Medium)
            Text(
                "更新源：自有 CDN（设置后第一顺位）→ jsDelivr 三节点 → raw.githubusercontent 兜底，静态清单并发拉取取最高版本；不访问 GitHub 页面/API。" +
                    "下载按线路自动换线，安装前校验 SHA-256、包名、版本号、签名证书。",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                "上次检查：${fmtTime(updateMeta.lastCheckAt)}" + (updateMeta.skippedVersionCode?.let { "　已跳过版本：$it" } ?: ""),
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(enabled = !updateState.checking, onClick = { vm.checkUpdate(true) }) {
                    Text(if (updateState.checking) "检查中…" else "检查更新")
                }
                val avail = (updateState.result as? UpdateCheckResult.UpdateAvailable)?.manifest ?: updateState.banner
                if (avail != null) {
                    TextButton(onClick = { showUpdateDialog = true }) { Text("查看新版本 v${avail.versionName}") }
                }
            }
            if (updateState.downloading) {
                LinearProgressIndicator(progress = { updateState.progress / 100f }, modifier = Modifier.fillMaxWidth())
                Text("下载中 ${updateState.progress}%…", style = MaterialTheme.typography.bodySmall)
            }
            updateState.message?.let {
                Text(it, style = MaterialTheme.typography.bodySmall)
            }
            SwitchRow("自动检查更新（启动时按间隔节流）", draft.updateCheckEnabled) { draft = draft.copy(updateCheckEnabled = it) }
            IntField("检查间隔（小时）", draft.updateCheckIntervalHours) { draft = draft.copy(updateCheckIntervalHours = it) }
            OutlinedTextField(
                value = draft.updateCdnBaseUrl,
                onValueChange = { draft = draft.copy(updateCdnBaseUrl = it) },
                label = { Text("自有 CDN 基址（第一顺位，可留空）") },
                placeholder = { Text("https://cdn.example.com/account-grabber") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = draft.updateManifestUrl,
                onValueChange = { draft = draft.copy(updateManifestUrl = it) },
                label = { Text("覆盖清单地址（仅 debug 构建生效）") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        // ---------------- 基本设置 ----------------
        SectionCard("基本设置") {
            OutlinedTextField(
                value = draft.baseUrl,
                onValueChange = { draft = draft.copy(baseUrl = it) },
                label = { Text("目标站点 baseUrl（https；回环 http 仅调试）") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = draft.defaultGroupPassword,
                onValueChange = { draft = draft.copy(defaultGroupPassword = it) },
                label = { Text("默认小组密码（目标站点要求的固定组密码）") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            IntField("每组领取数量 N", draft.groupSize) { draft = draft.copy(groupSize = it) }
            IntField("并发槽位数（上限 6）", draft.concurrency) { draft = draft.copy(concurrency = it) }
            IntField("异常/未分发退避初始值（秒，默认 210）", draft.intervalInitSec) { draft = draft.copy(intervalInitSec = it) }
            IntField("未分发时每次减少（秒，默认 30）", draft.intervalStepSec) { draft = draft.copy(intervalStepSec = it) }
            IntField("异常/未分发最短等待（秒，默认 60）", draft.intervalMinSec) { draft = draft.copy(intervalMinSec = it) }
            IntField("单任务失败重试次数", draft.retryCount) { draft = draft.copy(retryCount = it) }
            LongField("页面加载超时（ms）", draft.pageLoadTimeoutMs) { draft = draft.copy(pageLoadTimeoutMs = it) }
            LongField("加载后等待分发窗口（ms）", draft.waitAfterLoadMs) { draft = draft.copy(waitAfterLoadMs = it) }
            LongField("单步超时（ms）", draft.stepTimeoutMs) { draft = draft.copy(stepTimeoutMs = it) }
            LongField("DOM 静默稳定窗口（ms）", draft.settleQuietMs) { draft = draft.copy(settleQuietMs = it) }
            Text("隔离后端", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IsolationBackend.values().forEach { b ->
                    FilterChip(
                        selected = draft.isolationBackend == b,
                        onClick = { draft = draft.copy(isolationBackend = b) },
                        label = {
                            Text(
                                when (b) {
                                    IsolationBackend.AUTO -> "自动"
                                    IsolationBackend.PROFILE -> "多 Profile"
                                    IsolationBackend.SERIAL -> "串行单实例"
                                }
                            )
                        },
                    )
                }
            }
            Text("识别模式", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OcrMode.values().forEach { m ->
                    FilterChip(selected = draft.ocrMode == m, onClick = { draft = draft.copy(ocrMode = m) }, label = { Text(m.name) })
                }
            }
            SwitchRow("无痕模式（不落盘 Cookie/Cache）", draft.incognito) { draft = draft.copy(incognito = it) }
            SwitchRow("HTTP 接口绑定局域网（0.0.0.0）", draft.httpBindLan) { draft = draft.copy(httpBindLan = it) }
            IntField("HTTP 端口", draft.httpPort) { draft = draft.copy(httpPort = it) }
            OutlinedTextField(
                value = draft.apiToken,
                onValueChange = { draft = draft.copy(apiToken = it) },
                label = { Text("HTTP 接口令牌 X-Api-Token（写接口必填，留空则仅 GET 可用）") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            SwitchRow("运行时保持唤醒（PARTIAL_WAKE_LOCK）", draft.keepAwake) { draft = draft.copy(keepAwake = it) }
            SwitchRow("启动时自动恢复上次进行中的分组", draft.autoResumeOnLaunch) { draft = draft.copy(autoResumeOnLaunch = it) }
            SwitchRow("其他流程失败也按步长减少等待（默认关：只有未分发才递减）", draft.backoffOnFlowFailure) { draft = draft.copy(backoffOnFlowFailure = it) }
            SwitchRow("新任务首轮立即执行", draft.firstRunImmediately) { draft = draft.copy(firstRunImmediately = it) }
            SwitchRow("保留改密前初始密码", draft.keepInitPassword) { draft = draft.copy(keepInitPassword = it) }
            SwitchRow("任务结束后清理槽位会话", draft.clearSlotOnTaskEnd) { draft = draft.copy(clearSlotOnTaskEnd = it) }
            IntField("失败证据保留天数", draft.evidenceRetentionDays) { draft = draft.copy(evidenceRetentionDays = it) }
            SwitchRow("启用 Mock 测试站点 /mock/", draft.mockEnabled) { draft = draft.copy(mockEnabled = it) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.saveConfig(draft) }) { Text("保存设置") }
                OutlinedButton(onClick = { vm.resetConfig() }) { Text("恢复默认") }
            }
        }

        // ---------------- 领取流程（V1.014 成功后立即下一轮、账号手动管理） ----------------
        SectionCard("领取流程（V1.014 成功后立即下一轮，无等待）") {
            Text(
                "自动登录弹窗（默认）：到点打开网站后，在当前落地页完整等待注册成功弹窗（只认真实账号+初始密码值，无账号公告框不算分发；等待窗口内不点「我的」、不跳转、不重载）" +
                    " → 出现弹窗则提取账密 → 点右上角图标小叉关闭（OCR 兜底）→ 回到漫画首页后点底部「我的」→ 在我的页等待稳定并核对登录态（只认「退出登录」强标志） → 系统设置 → 密码修改 → 只填两个密码框（小组密码）→ 确认修改 → 捕获「修改成功」后立即保存成功账号 → 我的页定位退出登录按钮并滚动到视口内（兼容内层滚动容器）→ 退出登录 → 退出成功后清理 localStorage.isGuest 与 sessionStorage.announcement:home（清理失败只记清理告警，由调度器清槽位会话兜底，账号仍成功）" +
                    " → 关闭当前页面后立即新建页面进入下一轮（正常成功不等待、无倒计时）；仅在异常/未分发时按独立退避兜底（初始 3 分钟、每次减少 30 秒、最低 1 分钟，不属于正常成功流程）。",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ClaimFlowModes.all.forEach { mode ->
                    FilterChip(
                        selected = draft.claimFlowMode == mode,
                        onClick = { draft = draft.copy(claimFlowMode = mode) },
                        label = {
                            Text(
                                when (mode) {
                                    ClaimFlowModes.AUTO_LOGIN_POPUP -> "自动登录弹窗（默认）"
                                    ClaimFlowModes.FORM_LOGIN -> "旧版登录表单（兼容）"
                                    else -> mode
                                }
                            )
                        },
                    )
                }
            }
            LongField("弹窗等待超时（ms）", draft.claimPopupTimeoutMs) { draft = draft.copy(claimPopupTimeoutMs = it) }
            LongField("点击小叉后等待弹窗消失（ms）", draft.claimPopupCloseTimeoutMs) { draft = draft.copy(claimPopupCloseTimeoutMs = it) }
            SwitchRow("关闭图标 OCR 坐标兜底", draft.claimPopupCloseOcrFallback) { draft = draft.copy(claimPopupCloseOcrFallback = it) }
            SwitchRow("关弹窗后未识别到登录态时回退旧版登录表单", draft.claimAllowLoginFormFallback) { draft = draft.copy(claimAllowLoginFormFallback = it) }
            SwitchRow("退出前把子页历史回退归一化到「我的」页", draft.claimNormalizeBeforeLogout) { draft = draft.copy(claimNormalizeBeforeLogout = it) }
                    }

        // ---------------- 规则 ----------------
        SectionCard("规则配置（rules.json · 保存即热加载）") {
            OutlinedTextField(
                value = rules,
                onValueChange = { vm.rulesText.value = it },
                label = { Text("规则 JSON（关键词/正则/选择器均在此维护）") },
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth().height(220.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.saveRules(rules) }) { Text("保存规则") }
                OutlinedButton(onClick = { vm.resetRules() }) { Text("恢复默认") }
                OutlinedButton(onClick = { vm.reloadRules() }) { Text("重新加载") }
            }
        }

        // ---------------- Mock 测试面板 ----------------
        SectionCard("Mock 测试面板（/mock/ 全流程演练）") {
            Text("先将 baseUrl 设为 Mock 站点（如 http://127.0.0.1:端口/mock/），再用 Mock 登录/改密/退出页面演练全流程。", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { vm.refreshMockSummary() }) { Text("刷新状态") }
                OutlinedButton(onClick = { vm.mockControl("reset=1") }) { Text("重置") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { vm.mockControl("deny=1") }) { Text("拒绝1次分发") }
                OutlinedButton(onClick = { vm.mockControl("clear=1") }) { Text("清空会话") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { vm.mockControl("reset=1&variant=popup&popup=show&popupClose=icon") }) { Text("弹窗变体·图标小叉") }
                OutlinedButton(onClick = { vm.mockControl("reset=1&variant=popup&popup=delay&popupClose=aria&popupDelayMs=650&successToastMs=200") }) { Text("弹窗变体·延迟/瞬时提示") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { vm.mockControl("reset=1&variant=popup&popup=show&popupClose=none&successToastMs=1000") }) { Text("弹窗变体·无 DOM 小叉（OCR）") }
                OutlinedButton(onClick = { vm.mockControl("reset=1&variant=uni") }) { Text("切回旧版 uni 变体") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { vm.mockControl("reset=1&variant=popup&popup=show&popupClose=icon&popupDom=real") }) { Text("弹窗变体·真实 DOM 顺序") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { vm.mockControl("updateVersionCode=2&updateVersionName=2.0.0&updateForce=0") }) { Text("模拟有新版本 2.0.0") }
            }
            if (mockSummary.isNotBlank()) {
                Text(mockSummary, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            }
        }

        // ---------------- 诊断 ----------------
        SectionCard("诊断与能力") {
            Text("调度状态：${stateLabel(snap.state)}｜模式 ${snap.mode}｜后端 ${snap.isolationBackend}｜有效并发 ${snap.effectiveConcurrency}", style = MaterialTheme.typography.bodySmall)
            Text("HTTP 服务：$serverStatus", style = MaterialTheme.typography.bodySmall)
            Text("本机回环：${vm.container.localBaseUrl().ifEmpty { "未启动" }}", style = MaterialTheme.typography.bodySmall)
            // 注意：主进程严禁触碰 WebView/WebSettings（否则会抢占 WebView data dir 锁，导致 :web Worker 进程创建 WebView 失败），
            // 这里只展示 :web 进程上报的能力信息。
            val caps = vm.container.scheduler.currentCapabilities()
            Text(
                "WebView：${caps?.webViewVersion?.ifBlank { "未知" } ?: "未上报（开始领取后由 :web Worker 进程上报）"}" +
                    "｜Worker pid：${caps?.pid ?: "—"}｜多 Profile：${caps?.profileSupported ?: "—"}｜后端：${caps?.backend ?: snap.isolationBackend}",
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedButton(onClick = {
                try {
                    context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: Throwable) {
                    vm.toast("无法打开电池优化设置")
                }
            }) { Text("打开电池优化设置（建议不限制本应用）") }
            OutlinedButton(onClick = {
                try {
                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: Throwable) {
                }
            }) { Text("打开应用系统设置（通知权限等）") }
        }

        Spacer(Modifier.height(16.dp))
    }

    if (showUpdateDialog) {
        val m = (updateState.result as? UpdateCheckResult.UpdateAvailable)?.manifest ?: updateState.banner
        if (m != null) {
            UpdateDialog(m, updateState, vm) { showUpdateDialog = false }
        } else {
            showUpdateDialog = false
        }
    }
}

@Composable
private fun SectionCard(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun IntField(label: String, initial: Int, onChange: (Int) -> Unit) {
    var text by remember(initial) { mutableStateOf(initial.toString()) }
    OutlinedTextField(
        value = text,
        onValueChange = {
            text = it
            it.trim().toIntOrNull()?.let(onChange)
        },
        label = { Text(label) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun LongField(label: String, initial: Long, onChange: (Long) -> Unit) {
    var text by remember(initial) { mutableStateOf(initial.toString()) }
    OutlinedTextField(
        value = text,
        onValueChange = {
            text = it
            it.trim().toLongOrNull()?.let(onChange)
        },
        label = { Text(label) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
}