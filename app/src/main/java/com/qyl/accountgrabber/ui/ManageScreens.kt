package com.qyl.accountgrabber.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import com.qyl.accountgrabber.model.ExportFormat
import com.qyl.accountgrabber.model.GroupInfo
import com.qyl.accountgrabber.model.GroupStatus
import com.qyl.accountgrabber.model.SchedulerState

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
            hint = "仅影响之后领取的账号；已领取账号的密码不变。",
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

// ======================= 账号列表（V1.014：分组折叠、账号/密码字段、手动添加与删除确认） =======================

@Composable
fun AccountsScreen(vm: AppViewModel) {
    val groups by vm.groups.collectAsState()
    val expanded by vm.expandedGroups.collectAsState()
    val groupAccounts by vm.groupAccounts.collectAsState()
    val snap by vm.snapshot.collectAsState()
    var showExport by remember { mutableStateOf(false) }
    var showAdd by remember { mutableStateOf(false) }

    Column(Modifier.padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("成功账号（按分组）", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = {
                if (groups.isEmpty()) vm.toast("请先到分组页新建分组") else showAdd = true
            }) { Text("手动添加") }
            OutlinedButton(onClick = { vm.refreshAll() }) { Text("刷新") }
            Button(onClick = { showExport = true }) { Text("导出") }
        }
        Text(
            "只显示改密成功的账号；点击分组查看账号和密码。领取失败请到「日志」查看。",
            style = MaterialTheme.typography.bodySmall,
        )
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(top = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (groups.isEmpty()) {
                item { Text("暂无分组。", style = MaterialTheme.typography.bodySmall) }
            }
            items(groups, key = { it.id }) { g ->
                GroupAccountsCard(
                    g = g,
                    expanded = g.id in expanded,
                    state = groupAccounts[g.id],
                    isSchedulerRunningThisGroup = snap.state == SchedulerState.RUNNING && snap.currentGroup?.id == g.id,
                    vm = vm,
                )
            }
        }
    }

    if (showAdd) {
        ManualAddAccountDialog(
            groups = groups,
            onDismiss = { showAdd = false },
            onAdd = { gid, username, password, onResult ->
                vm.addManualAccount(gid, username, password, onResult)
            },
        )
    }

    if (showExport) {
        ExportDialog(
            groups = groups,
            onDismiss = { showExport = false },
            onExport = { fmt, gid, incInit ->
                vm.export(fmt, gid, incInit)
                showExport = false
            },
        )
    }
}

@Composable
private fun ManualAddAccountDialog(
    groups: List<GroupInfo>,
    onDismiss: () -> Unit,
    onAdd: (groupId: Long, username: String, password: String, onResult: (String?) -> Unit) -> Unit,
) {
    var selectedId by remember { mutableStateOf(groups.firstOrNull()?.id) }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var menuExpanded by remember { mutableStateOf(false) }
    var submitting by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    val selected = groups.firstOrNull { it.id == selectedId }

    AlertDialog(
        onDismissRequest = { if (!submitting) onDismiss() },
        title = { Text("手动添加账号") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("分组", style = MaterialTheme.typography.titleSmall)
                Box {
                    OutlinedButton(
                        onClick = { if (!submitting) menuExpanded = true },
                        enabled = !submitting,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            selected?.let { "组 #${it.id} · ${it.name}（${it.claimed}/${it.sizeLimit}）" } ?: "请选择分组",
                            modifier = Modifier.weight(1f),
                        )
                        Text("▾")
                    }
                    DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                        groups.forEach { g ->
                            DropdownMenuItem(
                                text = { Text("组 #${g.id} · ${g.name}（${g.claimed}/${g.sizeLimit}）") },
                                onClick = {
                                    selectedId = g.id
                                    errorText = null
                                    menuExpanded = false
                                },
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it; errorText = null },
                    label = { Text("账号") },
                    singleLine = true,
                    enabled = !submitting,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it; errorText = null },
                    label = { Text("密码") },
                    singleLine = true,
                    enabled = !submitting,
                    modifier = Modifier.fillMaxWidth(),
                )
                errorText?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                Text("仅保存到本 App 的本机记录，不访问网站、不修改网站账号。", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(
                enabled = !submitting && selectedId != null,
                onClick = {
                    val gid = selectedId ?: return@TextButton
                    submitting = true
                    errorText = null
                    onAdd(gid, username, password) { error ->
                        submitting = false
                        if (error == null) onDismiss() else errorText = error
                    }
                },
            ) { Text(if (submitting) "添加中…" else "添加") }
        },
        dismissButton = {
            TextButton(enabled = !submitting, onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun GroupAccountsCard(
    g: GroupInfo,
    expanded: Boolean,
    state: GroupAccountsState?,
    isSchedulerRunningThisGroup: Boolean,
    vm: AppViewModel,
) {
    val clipboard = LocalClipboardManager.current
    var deleteTarget by remember { mutableStateOf<AccountInfo?>(null) }
    var deletingId by remember { mutableStateOf<Long?>(null) }
    var deleteError by remember { mutableStateOf<String?>(null) }
    Card(
        Modifier
            .fillMaxWidth()
            .clickable { vm.toggleGroup(g.id) },
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("组 #${g.id} · ${g.name}", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                    Text(
                        "成功 ${g.claimed} 个（上限 ${g.sizeLimit}）",
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Text(if (expanded) "▾" else "▸", style = MaterialTheme.typography.titleMedium)
            }
            if (expanded) {
                val items = state?.items.orEmpty()
                if (state == null || (state.loading && items.isEmpty())) {
                    Text("加载中…", style = MaterialTheme.typography.bodySmall)
                }
                state?.error?.let {
                    Text("加载失败：$it", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                if (state != null && !state.loading && state.error == null && items.isEmpty()) {
                    Text("暂无成功账号", style = MaterialTheme.typography.bodySmall)
                }
                items.forEach { a ->
                    val pwd = a.password ?: ""
                    Column(Modifier.fillMaxWidth().padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("账号：${a.username}")
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("密码：$pwd", modifier = Modifier.weight(1f))
                            TextButton(onClick = {
                                clipboard.setText(AnnotatedString("${a.username},$pwd"))
                                vm.toast("已复制：账号,密码")
                            }) { Text("复制") }
                            TextButton(onClick = {
                                deleteError = null
                                deleteTarget = a
                            }) { Text("删除") }
                        }
                    }
                }
                if (state?.loadingMore == true) {
                    Text("加载中…", style = MaterialTheme.typography.bodySmall)
                }
                if (state != null && state.hasMore && !state.loading && !state.loadingMore) {
                    TextButton(onClick = { vm.loadMoreGroup(g.id) }) {
                        Text("加载更多（已显示 ${items.size}/${state.total}）")
                    }
                }
            }
        }
    }

    deleteTarget?.let { a ->
        val deleting = deletingId == a.id
        AlertDialog(
            onDismissRequest = { if (!deleting) deleteTarget = null },
            title = { Text("删除账号？") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "将删除本机保存的账号「${a.username}」（分组 #${g.id}）。\n" +
                            "仅删除本 App 的账号记录，不影响网站账号；删除后不可恢复。" +
                            if (isSchedulerRunningThisGroup) "\n当前调度正在运行，删除后可能会按分组规则补领；建议先暂停调度。" else ""
                    )
                    deleteError?.let {
                        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !deleting,
                    onClick = {
                        deletingId = a.id
                        deleteError = null
                        vm.deleteAccount(a.id, a.username) { error ->
                            deletingId = null
                            if (error == null) deleteTarget = null else deleteError = error
                        }
                    },
                ) { Text(if (deleting) "删除中…" else "确认删除") }
            },
            dismissButton = {
                TextButton(enabled = !deleting, onClick = { deleteTarget = null }) { Text("取消") }
            },
        )
    }
}

@Composable
fun ExportDialog(
    groups: List<GroupInfo>,
    onDismiss: () -> Unit,
    onExport: (ExportFormat, Long?, Boolean) -> Unit,
) {
    var format by remember { mutableStateOf(ExportFormat.CSV) }
    var groupId by remember { mutableStateOf<Long?>(null) }
    var includeInit by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("导出成功账号") },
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
                    Switch(checked = includeInit, onCheckedChange = { includeInit = it })
                    Text("包含改密前初始密码")
                }
                Text("只导出成功账号。Android 10+ 写入系统 Download/AccountGrabber/；更低版本写入应用专属 Download 目录。", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = { onExport(format, groupId, includeInit) }) { Text("导出") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}