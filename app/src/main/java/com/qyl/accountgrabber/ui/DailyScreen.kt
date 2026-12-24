package com.qyl.accountgrabber.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.qyl.accountgrabber.model.DailyBatchStatus
import com.qyl.accountgrabber.model.DailyConfig
import com.qyl.accountgrabber.model.DailyRunStatus
import com.qyl.accountgrabber.model.DailyScope
import com.qyl.accountgrabber.model.DailyTargets
import com.qyl.accountgrabber.model.LogEntry
import com.qyl.accountgrabber.model.LogLevel
import com.qyl.accountgrabber.model.SchedulerState

@Composable
fun DailyScreen(vm: AppViewModel) {
    val daily by vm.dailySnapshot.collectAsState()
    val savedCfg by vm.config.collectAsState()
    val groups by vm.groups.collectAsState()
    val claimSnap by vm.snapshot.collectAsState()
    val dailyLogs by vm.dailyLogs.collectAsState()

    var draft by remember(savedCfg.dailyConfig) { mutableStateOf(savedCfg.dailyConfig) }
    val claimActive = claimSnap.state == SchedulerState.RUNNING || claimSnap.state == SchedulerState.PAUSED || claimSnap.state == SchedulerState.STAGNATED
    val targets = daily.targets
    val runs = daily.runs
    val failedCount = runs.count { it.status == DailyRunStatus.FAILED || it.status == DailyRunStatus.PARTIAL }
    val successCount = runs.count { it.status == DailyRunStatus.SUCCESS }

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            DailyCard("每日任务批次") {
                Text(
                    "批次状态：${dailyStatusLabel(daily.status)}" + if (daily.runDate.isNotBlank()) "　日期：${daily.runDate}" else "　尚无批次",
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    "目标摘要：收藏 ${targets.shelf} 本 / 点赞 ${targets.like} 次 / 阅读 ${targets.read} 本（观看 30 分钟任务 1.0 不支持）" +
                        "　范围：${daily.config.scope.let { if (it == DailyScope.ALL) "全部成功账号" else "指定分组 ${daily.config.groupIds.size} 个" }}",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    "账号池：仅成功账号（含手动添加账号，使用账号自身密码）；不改账号状态/密码/分组/领取进度。进度：成功 $successCount 个，失败/部分 $failedCount 个，共 ${runs.size} 个。",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (daily.running) {
                    Text(
                        "正在执行：${daily.currentUsername.ifBlank { "—" }}${if (daily.currentStep.isNotBlank()) " · ${daily.currentStep}" else ""}",
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Medium,
                    )
                } else if (daily.message.isNotBlank()) {
                    Text(daily.message, style = MaterialTheme.typography.bodySmall)
                }
                if (claimActive) {
                    Text(
                        "当前领取模式正在运行/暂停（${stateLabel(claimSnap.state)}）：两种模式互斥，请先到控制台停止领取后再开始每日任务。",
                        color = Color(0xFFEF6C00),
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else if (daily.running) {
                    Text("每日任务运行中：领取模式已互斥锁定，需先停止每日任务才能开始领取。", color = Color(0xFFEF6C00), style = MaterialTheme.typography.bodySmall)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        enabled = !daily.running && !claimActive,
                        onClick = { vm.startDaily() },
                    ) { Text("开始每日任务") }
                    OutlinedButton(
                        enabled = daily.running,
                        onClick = { vm.stopDaily() },
                    ) { Text("停止") }
                    OutlinedButton(
                        enabled = !daily.running && !claimActive && failedCount > 0,
                        onClick = { vm.retryDailyFailed() },
                    ) { Text("重试失败") }
                }
                Text(
                    "流程：清槽 → 同源启动页写 isGuest 并校验未误注册 → 登录核对目标账号 → 任务中心签到 → 收藏/点赞/阅读 3 本 → 领奖并复查 → 清书架并复查 → 退出登录 → 清槽 → 立即下一账号（无等待）。",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        item {
            DailyCard("每日配置（保存后仅影响后续批次或次日）") {
                Text("账号范围", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = draft.scope == DailyScope.ALL,
                        onClick = { draft = draft.copy(scope = DailyScope.ALL) },
                        label = { Text("全部成功账号") },
                    )
                    FilterChip(
                        selected = draft.scope == DailyScope.GROUPS,
                        onClick = { draft = draft.copy(scope = DailyScope.GROUPS) },
                        label = { Text("指定分组") },
                    )
                }
                if (draft.scope == DailyScope.GROUPS) {
                    if (groups.isEmpty()) {
                        Text("还没有分组可选。", style = MaterialTheme.typography.bodySmall)
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            groups.chunked(2).forEach { rowGroups ->
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    rowGroups.forEach { g ->
                                        val checked = g.id in draft.groupIds
                                        FilterChip(
                                            selected = checked,
                                            onClick = {
                                                val next = if (checked) draft.groupIds - g.id else draft.groupIds + g.id
                                                draft = draft.copy(groupIds = next)
                                            },
                                            label = { Text("${g.name}（${g.claimed}/${g.sizeLimit}）") },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Text("目标次数（0–10，0=跳过该任务；三项不能全为 0）", style = MaterialTheme.typography.titleSmall)
                TargetRow("收藏（任务 6）", draft.targets.shelf) { draft = draft.copy(targets = draft.targets.copy(shelf = it)) }
                TargetRow("点赞（任务 4）", draft.targets.like) { draft = draft.copy(targets = draft.targets.copy(like = it)) }
                TargetRow("阅读（任务 2）", draft.targets.read) { draft = draft.copy(targets = draft.targets.copy(read = it)) }
                Text("观看 30 分钟（任务 1）：1.0 不支持，固定不执行。", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { vm.saveDailyConfig(draft) }) { Text("保存每日配置") }
                    OutlinedButton(onClick = { draft = DailyConfig() }) { Text("恢复默认目标 3/3/3") }
                }
                if (draft != savedCfg.dailyConfig) {
                    Text("有未保存的修改。", color = Color(0xFFEF6C00), style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        item {
            DailyCard("运行列表（${runs.size}）") {
                if (runs.isEmpty()) {
                    Text("今日暂无运行记录。点击「开始每日任务」创建今日批次。", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        items(runs, key = { it.id }) { r ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(r.username, fontWeight = FontWeight.Medium)
                        Text(runStatusLabel(r.status), color = runStatusColor(r.status), fontWeight = FontWeight.Bold)
                        Text("重试次数 ${r.attemptCount}", style = MaterialTheme.typography.bodySmall)
                    }
                    Text(
                        "收藏 ${r.shelfCount}/${targets.shelf} · 点赞 ${r.likeCount}/${targets.like} · 阅读 ${r.readCount}/${targets.read} · 签到=${mark(r.signInDone)} · 领奖=${mark(r.claimDone)} · 清书架=${mark(r.cleanupDone)} · 退出=${mark(r.logoutDone)}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text("步骤：${r.lastStep.ifBlank { "—" }}${if (r.finishedAt != null) "　结束：${fmtTime(r.finishedAt)}" else ""}", style = MaterialTheme.typography.bodySmall)
                    r.lastError?.takeIf { it.isNotBlank() }?.let {
                        Text("错误：$it", color = Color(0xFFD32F2F), style = MaterialTheme.typography.bodySmall)
                    }
                    if (r.evidenceLogId != null) {
                        TextButton(onClick = { vm.openEvidence(r.evidenceLogId) }) { Text("查看失败证据") }
                    }
                }
            }
        }

        item {
            DailyCard("每日日志证据（${dailyLogs.size}）") {
                if (dailyLogs.isEmpty()) {
                    Text("暂无每日任务日志。", style = MaterialTheme.typography.bodySmall)
                } else {
                    Text("点击任一日志行查看详情/截图/页面文本。", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        items(dailyLogs.take(60), key = { "dlog-${it.id}" }) { e ->
            DailyLogRow(e) { vm.showLog(e) }
        }
    }
}

@Composable
private fun DailyCard(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
            content()
        }
    }
}

@Composable
private fun TargetRow(label: String, value: Int, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, modifier = Modifier.weight(1f))
        OutlinedButton(onClick = { if (value > 0) onChange(value - 1) }) { Text("−") }
        Text("$value", fontWeight = FontWeight.Bold)
        OutlinedButton(onClick = { if (value < 10) onChange(value + 1) }) { Text("+") }
    }
}

@Composable
private fun DailyLogRow(e: LogEntry, onClick: () -> Unit) {
    val color = when (e.level) {
        LogLevel.ERROR -> Color(0xFFD32F2F)
        LogLevel.WARN -> Color(0xFFEF6C00)
        LogLevel.INFO -> MaterialTheme.colorScheme.onSurface
        LogLevel.DEBUG -> Color(0xFF757575)
    }
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Column(Modifier.padding(10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(fmtTime(e.time), style = MaterialTheme.typography.bodySmall)
                Text(e.level.name, color = color, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
                Text(e.step, style = MaterialTheme.typography.bodySmall)
                e.dailyRunId?.let { Text("任务#$it", style = MaterialTheme.typography.bodySmall) }
            }
            Text(e.message, color = color)
        }
    }
}

private fun dailyStatusLabel(s: DailyBatchStatus?): String = when (s) {
    null -> "未开始"
    DailyBatchStatus.RUNNING -> "运行中"
    DailyBatchStatus.COMPLETED -> "已完成"
    DailyBatchStatus.STOPPED -> "已停止"
}

private fun runStatusLabel(s: DailyRunStatus): String = when (s) {
    DailyRunStatus.PENDING -> "待执行"
    DailyRunStatus.RUNNING -> "执行中"
    DailyRunStatus.SUCCESS -> "成功"
    DailyRunStatus.PARTIAL -> "部分成功"
    DailyRunStatus.FAILED -> "失败"
}

private fun runStatusColor(s: DailyRunStatus): Color = when (s) {
    DailyRunStatus.SUCCESS -> Color(0xFF2E7D32)
    DailyRunStatus.PARTIAL, DailyRunStatus.RUNNING -> Color(0xFFEF6C00)
    DailyRunStatus.FAILED -> Color(0xFFD32F2F)
    DailyRunStatus.PENDING -> Color(0xFF757575)
}

private fun mark(b: Boolean): String = if (b) "✓" else "✗"