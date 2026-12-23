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
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.qyl.accountgrabber.model.LogEntry
import com.qyl.accountgrabber.model.LogLevel

@Composable
fun LogsScreen(vm: AppViewModel) {
    val logs by vm.logs.collectAsState()
    Column(Modifier.padding(12.dp)) {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("最近日志（${logs.size} 条，最多 200）", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = { vm.refreshAll() }) { Text("刷新") }
        }
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(top = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (logs.isEmpty()) {
                item { Text("暂无日志。", style = MaterialTheme.typography.bodySmall) }
            }
            items(logs, key = { it.id }) { e ->
                LogRow(e) {
                    if (e.screenshotPath != null || e.pageTextPath != null || e.detailJson != null || e.level == LogLevel.ERROR) {
                        vm.showLog(e)
                    } else {
                        vm.showLog(e)
                    }
                }
            }
        }
    }
}

@Composable
private fun LogRow(e: LogEntry, onClick: () -> Unit) {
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
                e.slotIndex?.let { Text("槽位 ${it + 1}", style = MaterialTheme.typography.bodySmall) }
                if (e.screenshotPath != null) Text("📷", style = MaterialTheme.typography.bodySmall)
            }
            Text(e.message, color = color)
        }
    }
}