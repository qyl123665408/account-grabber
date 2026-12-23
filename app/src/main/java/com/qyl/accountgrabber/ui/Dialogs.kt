package com.qyl.accountgrabber.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qyl.accountgrabber.model.LogEntry
import com.qyl.accountgrabber.update.UpdateCheckResult
import com.qyl.accountgrabber.update.UpdateManifest
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun fmtTime(ts: Long?): String {
    if (ts == null || ts <= 0) return "—"
    return SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date(ts))
}

@Composable
fun UpdateBanner(manifest: UpdateManifest, onClick: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF4E5)),
        onClick = onClick,
    ) {
        Row(modifier = Modifier.padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Column(modifier = Modifier.weight(1f)) {
                Text("发现新版本 v${manifest.versionName}（versionCode ${manifest.versionCode}）", style = MaterialTheme.typography.titleSmall)
                Text("点击查看更新说明；运行中只会提示，不会打断领取", style = MaterialTheme.typography.bodySmall)
            }
            Text("查看", color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 8.dp))
        }
    }
}

@Composable
fun UpdateDialog(manifest: UpdateManifest, state: UpdateUiState, vm: AppViewModel, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = { if (!state.downloading) onDismiss() },
        title = { Text("发现新版本 v${manifest.versionName}") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text("versionCode：${manifest.versionCode}（当前 ${com.qyl.accountgrabber.BuildConfig.VERSION_CODE}）")
                if (manifest.force) Text("此版本为强制更新", color = Color(0xFFD32F2F))
                manifest.apkSize?.let { Text("安装包大小：${"%.2f".format(it / 1024.0 / 1024.0)} MB") }
                val source = (state.result as? UpdateCheckResult.UpdateAvailable)?.sourceUrl
                if (!source.isNullOrBlank()) {
                    Text("清单来源：$source", style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(8.dp))
                Text("更新说明：", style = MaterialTheme.typography.titleSmall)
                Text(manifest.notes.ifBlank { "（无）" })
                if (state.downloading) {
                    Spacer(Modifier.height(10.dp))
                    LinearProgressIndicator(progress = { state.progress / 100f }, modifier = Modifier.fillMaxWidth())
                    Text("下载中 ${state.progress}%…")
                }
                state.message?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it, style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "更新不经 GitHub 页面下载：清单走 自有 CDN → jsDelivr → raw 兜底，下载按线路自动换线；" +
                        "安装前校验 SHA-256、包名、版本号与签名证书，任一不符会删除更新包。",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = !state.downloading,
                onClick = {
                    vm.requestUpdate(manifest)
                    onDismiss()
                },
            ) { Text("立即更新") }
        },
        dismissButton = {
            Row {
                TextButton(enabled = !state.downloading, onClick = { vm.skipVersion(manifest.versionCode) }) { Text("跳过此版本") }
                TextButton(enabled = !state.downloading, onClick = onDismiss) { Text("关闭") }
            }
        },
    )
}

@Composable
fun LogDetailDialog(entry: LogEntry, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${entry.level.name} · ${entry.step} · ${fmtTime(entry.time)}") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(entry.message)
                entry.detailJson?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(it, style = MaterialTheme.typography.bodySmall)
                }
                entry.screenshotPath?.let { path ->
                    val f = File(path)
                    if (f.exists()) {
                        val bmp = remember(path) { BitmapFactory.decodeFile(path) }
                        if (bmp != null) {
                            Spacer(Modifier.height(8.dp))
                            Text("失败截图：", style = MaterialTheme.typography.titleSmall)
                            Image(bitmap = bmp.asImageBitmap(), contentDescription = "失败截图", modifier = Modifier.fillMaxWidth())
                        }
                    } else {
                        Text("截图文件不存在：$path", style = MaterialTheme.typography.bodySmall)
                    }
                }
                entry.pageTextPath?.let { path ->
                    val f = File(path)
                    if (f.exists()) {
                        Spacer(Modifier.height(8.dp))
                        Text("页面文本（前 1500 字）：", style = MaterialTheme.typography.titleSmall)
                        Text(remember(path) { runCatching { f.readText().take(1500) }.getOrDefault("") }, style = MaterialTheme.typography.bodySmall)
                    } else {
                        Text("页面文本文件不存在：$path", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}