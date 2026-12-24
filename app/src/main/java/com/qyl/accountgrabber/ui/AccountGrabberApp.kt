package com.qyl.accountgrabber.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun AccountGrabberApp(vm: AppViewModel) {
    val snackbarHost = remember { SnackbarHostState() }
    val message by vm.message.collectAsState()
    LaunchedEffect(message) {
        message?.let {
            snackbarHost.showSnackbar(it)
            vm.clearMessage()
        }
    }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val snapshot by vm.snapshot.collectAsState()
    val updateState by vm.update.collectAsState()
    val evidence by vm.evidenceLog.collectAsState()

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHost) },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = tab == 0,
                    onClick = { tab = 0 },
                    icon = { Icon(Icons.Filled.Home, contentDescription = null) },
                    label = { Text("控制台") },
                )
                NavigationBarItem(
                    selected = tab == 1,
                    onClick = { tab = 1; vm.refreshAll() },
                    icon = { Icon(Icons.Filled.Star, contentDescription = null) },
                    label = { Text("分组") },
                )
                NavigationBarItem(
                    selected = tab == 2,
                    onClick = { tab = 2; vm.refreshAll() },
                    icon = { Icon(Icons.Filled.DateRange, contentDescription = null) },
                    label = { Text("每日") },
                )
                NavigationBarItem(
                    selected = tab == 3,
                    onClick = { tab = 3; vm.refreshAll() },
                    icon = { Icon(Icons.Filled.List, contentDescription = null) },
                    label = { Text("账号") },
                )
                NavigationBarItem(
                    selected = tab == 4,
                    onClick = { tab = 4; vm.refreshAll() },
                    icon = { Icon(Icons.Filled.Info, contentDescription = null) },
                    label = { Text("日志") },
                )
                NavigationBarItem(
                    selected = tab == 5,
                    onClick = { tab = 5 },
                    icon = { Icon(Icons.Filled.Settings, contentDescription = null) },
                    label = { Text("设置") },
                )
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when (tab) {
                0 -> ConsoleScreen(vm)
                1 -> GroupsScreen(vm)
                2 -> DailyScreen(vm)
                3 -> AccountsScreen(vm)
                4 -> LogsScreen(vm)
                else -> SettingsScreen(vm)
            }
        }
    }

    // 运行中请求更新 → 确认"先停止服务再更新"
    updateState.pendingConfirmStop?.let { manifest ->
        AlertDialog(
            onDismissRequest = { vm.cancelPendingUpdate() },
            title = { Text("正在运行，先停止服务再更新？") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("当前调度状态：${stateLabel(snapshot.state)}（${snapshot.currentGroup?.let { "「${it.name}」 ${it.claimed}/${it.sizeLimit}" } ?: "无进行中分组"}）。")
                    Text("更新 v${manifest.versionName} 需要停止调度并退出 Worker 进程；进行中的分组进度会保留，更新安装后打开 App 会按「自动恢复」继续。")
                }
            },
            confirmButton = { TextButton(onClick = { vm.confirmStopAndUpdate() }) { Text("停止服务并更新") } },
            dismissButton = { TextButton(onClick = { vm.cancelPendingUpdate() }) { Text("取消") } },
        )
    }

    evidence?.let { entry ->
        LogDetailDialog(entry = entry, onDismiss = { vm.closeEvidence() })
    }
}

fun stateLabel(state: com.qyl.accountgrabber.model.SchedulerState): String = when (state) {
    com.qyl.accountgrabber.model.SchedulerState.IDLE -> "未运行"
    com.qyl.accountgrabber.model.SchedulerState.RUNNING -> "运行中"
    com.qyl.accountgrabber.model.SchedulerState.PAUSED -> "已暂停"
    com.qyl.accountgrabber.model.SchedulerState.STAGNATED -> "已满一组，等待继续"
    com.qyl.accountgrabber.model.SchedulerState.STOPPED -> "已停止"
}