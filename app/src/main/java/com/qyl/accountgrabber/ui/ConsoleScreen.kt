package com.qyl.accountgrabber.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.qyl.accountgrabber.model.RunMode
import com.qyl.accountgrabber.model.SchedulerSnapshot
import com.qyl.accountgrabber.model.SchedulerState
import com.qyl.accountgrabber.model.TaskSnapshot
import com.qyl.accountgrabber.model.TaskState
import com.qyl.accountgrabber.update.UpdateCheckResult

@Composable
fun ConsoleScreen(vm: AppViewModel) {
    val snap by vm.snapshot.collectAsState()
    val updateState by vm.update.collectAsState()
    val serverStatus by vm.serverStatus.collectAsState()
    var showUpdateDialog by remember { mutableStateOf(false) }

    LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            updateState.banner?.let { m ->
                UpdateBanner(m) { showUpdateDialog = true }
            }
        }
        item { StatusCard(snap) }
        item { ControlButtons(snap, vm) }
        if (snap.state == SchedulerState.STAGNATED) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
                    Column(Modifier.padding(12.dp)) {
                        Text(
                            "当前分组「${snap.currentGroup?.name ?: ""}」已达 ${snap.currentGroup?.claimed}/${snap.currentGroup?.sizeLimit}，全部槽位已停发。",
                            fontWeight = FontWeight.Medium,
                        )
                        Spacer(Modifier.height(8.dp))
                        Button(onClick = { vm.continueNextGroup() }) { Text("继续下一组") }
                    }
                }
            }
        }
        item {
            Text("槽位任务（${snap.tasks.size}）", style = MaterialTheme.typography.titleMedium)
        }
        if (snap.tasks.isEmpty()) {
            item { Text("当前没有任务记录。点击「开始」按配置新建任务。", style = MaterialTheme.typography.bodySmall) }
        }
        items(snap.tasks) { t -> TaskCard(t) }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("本机 HTTP 接口（局域网手机操控）", style = MaterialTheme.typography.titleSmall)
                    Text(serverStatus, style = MaterialTheme.typography.bodySmall)
                    Text("接口：/groups、/groups/{id}/accounts、/status、/health、POST /groups/{id}/continue；写接口需请求头 X-Api-Token（在设置中查看）。", style = MaterialTheme.typography.bodySmall)
                    snap.tasks.firstOrNull()?.let {
                        Text("操作：长按/下拉无法刷新时，切到其他页签再回来即可刷新。", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }

    if (showUpdateDialog) {
        val m = updateState.banner ?: (updateState.result as? UpdateCheckResult.UpdateAvailable)?.manifest
        if (m != null) {
            UpdateDialog(m, updateState, vm) { showUpdateDialog = false }
        } else {
            showUpdateDialog = false
        }
    }
}

@Composable
private fun StatusCard(snap: SchedulerSnapshot) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row {
                Text("状态：", fontWeight = FontWeight.Medium)
                Text(stateLabel(snap.state), fontWeight = FontWeight.Bold)
            }
            Row {
                Text("运行模式：", fontWeight = FontWeight.Medium)
                Text(
                    "${if (snap.mode == RunMode.PARALLEL) "无痕并行（多 Profile 隔离）" else "串行"}" +
                        "｜隔离后端：${snap.isolationBackend}｜并发 ${snap.effectiveConcurrency}${if (snap.incognito) "｜无痕" else ""}"
                )
            }
            val g = snap.currentGroup
            if (g != null) {
                Text("当前分组：「${g.name}」 ${g.claimed}/${g.sizeLimit}", fontWeight = FontWeight.Medium)
                LinearProgressIndicator(
                    progress = { if (g.sizeLimit > 0) g.claimed.toFloat() / g.sizeLimit else 0f },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Text("当前分组：无", fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun ControlButtons(snap: SchedulerSnapshot, vm: AppViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { vm.start() },
                enabled = snap.state == SchedulerState.IDLE || snap.state == SchedulerState.STOPPED,
                modifier = Modifier.weight(1f),
            ) { Text("开始") }
            Button(
                onClick = { vm.pause() },
                enabled = snap.state == SchedulerState.RUNNING,
                modifier = Modifier.weight(1f),
            ) { Text("暂停") }
            Button(
                onClick = { vm.resume() },
                enabled = snap.state == SchedulerState.PAUSED,
                modifier = Modifier.weight(1f),
            ) { Text("继续") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { vm.runNow() },
                enabled = snap.state == SchedulerState.RUNNING || snap.state == SchedulerState.PAUSED,
                modifier = Modifier.weight(1f),
            ) { Text("立即执行") }
            OutlinedButton(
                onClick = { vm.stop() },
                enabled = snap.state != SchedulerState.IDLE && snap.state != SchedulerState.STOPPED,
                modifier = Modifier.weight(1f),
            ) { Text("停止服务") }
        }
    }
}

@Composable
private fun TaskCard(t: TaskSnapshot) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("槽位 ${t.slot + 1}", fontWeight = FontWeight.Medium)
                Text("· ${taskStateLabel(t.state)}")
                if (t.nextRunAt != null && (t.state == TaskState.WAITING || t.state == TaskState.PREPARE || t.state == TaskState.STOPPED)) {
                    Text("· 倒计时 ${t.countdownSec}s / 间隔 ${t.intervalSec}s")
                } else {
                    Text("· 间隔 ${t.intervalSec}s")
                }
            }
            val lr = t.lastResult
            if (!lr.isNullOrBlank()) {
                Text("上次结果：$lr", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

fun taskStateLabel(state: TaskState): String = when (state) {
    TaskState.IDLE -> "空闲"
    TaskState.WAITING -> "等待间隔/退避"
    TaskState.PREPARE -> "准备执行"
    TaskState.AWAIT_DISTRIBUTION -> "等待分发窗口"
    TaskState.LOGIN -> "登录中"
    TaskState.OPEN_SETTINGS -> "进入设置"
    TaskState.CHANGE_PASSWORD -> "修改密码"
    TaskState.LOGOUT -> "退出登录"
    TaskState.SAVE_SUCCESS -> "保存账号"
    TaskState.FAILED -> "失败"
    TaskState.STOPPED -> "已停止"
}