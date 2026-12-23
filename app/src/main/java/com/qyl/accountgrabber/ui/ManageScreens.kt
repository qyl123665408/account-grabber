package com.qyl.accountgrabber.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.qyl.accountgrabber.model.AccountInfo
import com.qyl.accountgrabber.model.AccountStatus
import com.qyl.accountgrabber.model.ExportFormat
import com.qyl.accountgrabber.model.GroupInfo
import com.qyl.accountgrabber.model.GroupStatus

@Composable
fun GroupsScreen(vm: AppViewModel) {
    val groups by vm.groups.collectAsState()
    val snap by vm.snapshot.collectAsState()
    val config by vm.config.collectAsState()
    var showCreate by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<GroupInfo?>(null) }
    var pwdTarget by remember { mutableStateOf<GroupInfo?>(null) }
    var deleteTarget by remember { mutableStateOf<GroupInfo?>(null) }

    Column(Modifier.padding(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { showCreate = true }) { Text("新建分组") }
            OutlinedButton(onClick = { vm.refreshAll() }) { Text("刷新") }
        }
        Spacer(Modifier.width(4.dp))
        if (config.defaultGroupPassword.isBlank()) {
            Text("提示：尚未设置默认小组密码，新建分组前请先到「设置」填写。", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (groups.isEmpty()) {
                item { Text("暂无分组。", style = MaterialTheme.typography.bodySmall) }
            }
            items(groups) { g ->
                GroupCard(
                    g = g,
                    isCurrent = snap.currentGroup?.id == g.id,
                    onRename = { renameTarget = g },
                    onChangePwd = { pwdTarget = g },
                    onDelete = { deleteTarget = g },
                )
            }
        }
    }

    if (showCreate) {
        TextInputDialog(
            title = "新建分组",
            label = "分组名称",
            initial = "分组 ${groups.size + 1}",
            hint = "将使用默认小组密码（设置中）与每组数量 N=${config.groupSize}；运行中不能新建。",
            confirmText = "创建",
            onDismiss = { showCreate = false },
            onConfirm = { name -> vm.createGroup(name); showCreate = false },
        )
    }
    renameTarget?.let { g ->
        TextInputDialog(
            title = "重命名分组",
            label = "新名称",
            initial = g.name,
            hint = null,
            confirmText = "保存",
            onDismiss = { renameTarget = null },
            onConfirm = { name -> vm.renameGroup(g.id, name); renameTarget = null },
        )
    }
    pwdTarget?.let { g ->
        TextInputDialog(
            title = "修改「${g.name}」组密码",
            label = "新组密码",
            initial = "",
            hint = "仅影响之后领取的账号；已领取账号密码不变。",
            confirmText = "更新",
            onDismiss = { pwdTarget = null },
            onConfirm = { pwd -> vm.updateGroupPassword(g.id, pwd); pwdTarget = null },
        )
    }
    deleteTarget?.let { g ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除分组「${g.name}」？") },
            text = { Text("将同时删除该组下已保存的账号记录（不可恢复）。运行/暂停/停滞中的当前分组不可删除。") },
            confirmButton = { TextButton(onClick = { vm.deleteGroup(g.id); deleteTarget = null }) { Text("删除") } },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun GroupCard(
    g: GroupInfo,
    isCurrent: Boolean,
    onRename: () -> Unit,
    onChangePwd: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(g.name, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                if (isCurrent) Text("【当前】", color = MaterialTheme.colorScheme.primary)
                Text(groupStatusLabel(g.status), style = MaterialTheme.typography.bodySmall)
            }
            Text("进度：${g.claimed}/${g.sizeLimit}　创建：${fmtTime(g.createdAt)}" + (g.completedAt?.let { "　完成：${fmtTime(it)}" } ?: ""), style = MaterialTheme.typography.bodySmall)
            Text("组密码：${g.groupPassword}", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onRename) { Text("改名") }
                OutlinedButton(onClick = onChangePwd) { Text("改密码") }
                OutlinedButton(onClick = onDelete) { Text("删除") }
            }
        }
    }
}

private fun groupStatusLabel(s: GroupStatus): String = when (s) {
    GroupStatus.ACTIVE -> "进行中"
    GroupStatus.PAUSED -> "已暂停"
    GroupStatus.COMPLETED -> "已完成"
}

@Composable
fun TextInputDialog(
    title: String,
    label: String,
    initial: String,
    hint: String?,
    confirmText: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = text, onValueChange = { text = it }, label = { Text(label) }, singleLine = true)
                hint?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(text) }) { Text(confirmText) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

// ======================= 账号列表 =======================

@Composable
fun AccountsScreen(vm: AppViewModel) {
    val accounts by vm.accounts.collectAsState()
    val total by vm.accountTotal.collectAsState()
    val groups by vm.groups.collectAsState()
    val initial = remember { vm.currentAccountFilter() }
    var groupFilter by remember { mutableStateOf(initial.first) }
    var statusFilter by remember { mutableStateOf(initial.second) }
    var query by remember { mutableStateOf(initial.third) }
    var showExport by remember { mutableStateOf(false) }

    Column(Modifier.padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = query,
                onValueChange = {
                    query = it
                    vm.setAccountFilter(groupFilter, statusFilter, it)
                },
                label = { Text("搜索账号") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            Button(onClick = { showExport = true }) { Text("导出") }
        }
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FilterChip(selected = groupFilter == null, onClick = { groupFilter = null; vm.setAccountFilter(null, statusFilter, query) }, label = { Text("全部分组") })
            groups.forEach { g ->
                FilterChip(
                    selected = groupFilter == g.id,
                    onClick = { groupFilter = g.id; vm.setAccountFilter(g.id, statusFilter, query) },
                    label = { Text(g.name) },
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(selected = statusFilter == null, onClick = { statusFilter = null; vm.setAccountFilter(groupFilter, null, query) }, label = { Text("全部状态") })
            FilterChip(selected = statusFilter == AccountStatus.SUCCESS, onClick = { statusFilter = AccountStatus.SUCCESS; vm.setAccountFilter(groupFilter, AccountStatus.SUCCESS, query) }, label = { Text("成功") })
            FilterChip(selected = statusFilter == AccountStatus.FAILED, onClick = { statusFilter = AccountStatus.FAILED; vm.setAccountFilter(groupFilter, AccountStatus.FAILED, query) }, label = { Text("失败") })
            Text("共 $total 条（显示 ${accounts.size}）", style = MaterialTheme.typography.bodySmall)
        }
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(top = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (accounts.isEmpty()) {
                item { Text("暂无账号记录。", style = MaterialTheme.typography.bodySmall) }
            }
            items(accounts, key = { it.id }) { a -> AccountCard(a, vm) }
        }
    }

    if (showExport) {
        ExportDialog(
            groups = groups,
            onDismiss = { showExport = false },
            onExport = { fmt, gid, incFailed, incInit ->
                vm.export(fmt, gid, incFailed, incInit)
                showExport = false
            },
        )
    }
}

@Composable
private fun AccountCard(a: AccountInfo, vm: AppViewModel) {
    val clipboard = LocalClipboardManager.current
    var showPwd by remember { mutableStateOf(false) }
    val success = a.status == AccountStatus.SUCCESS
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(a.username, fontWeight = FontWeight.Bold)
                Text(if (success) "成功" else "失败", color = if (success) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                Text("· ${a.groupName}", style = MaterialTheme.typography.bodySmall)
            }
            if (success) {
                val pwd = a.password ?: ""
                Text("账号密码：${if (showPwd) pwd else "••••••••"}")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = { showPwd = !showPwd }) { Text(if (showPwd) "隐藏" else "显示") }
                    TextButton(onClick = {
                        clipboard.setText(AnnotatedString("${a.username},$pwd"))
                        vm.toast("已复制：账号,密码")
                    }) { Text("复制账号密码") }
                    TextButton(onClick = {
                        clipboard.setText(AnnotatedString("${a.username},$pwd,${a.createdAt}"))
                        vm.toast("已复制：账号,密码,创建时间")
                    }) { Text("复制含时间") }
                }
            } else {
                Text("失败步骤：${a.failureStep ?: "—"}")
                Text("错误：${a.lastError ?: "—"}", style = MaterialTheme.typography.bodySmall)
                if (a.evidenceLogId != null) {
                    TextButton(onClick = { vm.openEvidence(a.evidenceLogId) }) { Text("查看失败证据（截图/页面文本）") }
                }
            }
            a.initPassword?.let {
                if (vm.config.collectAsState().value.keepInitPassword) {
                    Text("初始密码：$it", style = MaterialTheme.typography.bodySmall)
                }
            }
            Text("创建时间：${fmtTime(a.createdAt)}　来源：槽位 ${a.sourceSlot?.plus(1) ?: "—"} / 任务 ${a.sourceTaskId ?: "—"}", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
fun ExportDialog(
    groups: List<GroupInfo>,
    onDismiss: () -> Unit,
    onExport: (ExportFormat, Long?, Boolean, Boolean) -> Unit,
) {
    var format by remember { mutableStateOf(ExportFormat.CSV) }
    var groupId by remember { mutableStateOf<Long?>(null) }
    var includeFailed by remember { mutableStateOf(false) }
    var includeInit by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("导出账号") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("格式", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ExportFormat.values().forEach { f ->
                        FilterChip(selected = format == f, onClick = { format = f }, label = { Text(f.name) })
                    }
                }
                Text("范围", style = MaterialTheme.typography.titleSmall)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(selected = groupId == null, onClick = { groupId = null }, label = { Text("全部分组") })
                    groups.forEach { g ->
                        FilterChip(selected = groupId == g.id, onClick = { groupId = g.id }, label = { Text(g.name) })
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = includeFailed, onCheckedChange = { includeFailed = it })
                    Text("包含失败记录")
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = includeInit, onCheckedChange = { includeInit = it })
                    Text("包含改密前初始密码")
                }
                Text("Android 10+ 写入系统 Download/AccountGrabber/；更低版本写入应用专属 Download 目录。", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = { onExport(format, groupId, includeFailed, includeInit) }) { Text("导出") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}