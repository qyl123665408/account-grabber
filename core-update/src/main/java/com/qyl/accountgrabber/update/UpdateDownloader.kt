package com.qyl.accountgrabber.update

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import kotlinx.coroutines.delay

sealed class DownloadResult {
    data class Success(val filePath: String, val url: String) : DownloadResult()
    data class Failed(val reason: String) : DownloadResult()
}

/**
 * 更新包下载（计划书 16.6）：DownloadManager 写入应用专属外部目录 Download/update.apk（无需存储权限、支持断点续传），
 * 按 manifest.orderedApkUrls() 顺序尝试（CDN → jsDelivr → 代理/raw），单线路失败自动换下一条。
 */
class UpdateDownloader(private val context: Context) {

    private val dm: DownloadManager by lazy { context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager }

    fun defaultUpdateFile(): java.io.File {
        val ext = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
        val dir = if (ext != null) java.io.File(ext, "") else java.io.File(context.filesDir, "update")
        dir.mkdirs()
        return java.io.File(dir, "update.apk")
    }

    fun enqueue(url: String, target: java.io.File): Long {
        val req = DownloadManager.Request(Uri.parse(url)).apply {
            setTitle("AccountGrabber 更新包")
            setDescription("正在下载新版本 APK")
            setMimeType("application/vnd.android.package-archive")
            setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            setAllowedOverMetered(true)
            setAllowedOverRoaming(true)
            setDestinationUri(Uri.fromFile(target))
        }
        return dm.enqueue(req)
    }

    fun cancel(id: Long) {
        try {
            dm.remove(id)
        } catch (_: Throwable) {
        }
    }

    suspend fun await(id: Long, target: java.io.File, timeoutMs: Long = 10 * 60_000L, onProgress: (Int) -> Unit = {}): DownloadResult {
        val deadline = System.currentTimeMillis() + timeoutMs
        var lastPercent = -1
        while (true) {
            val status = query(id)
            when {
                status == null -> return DownloadResult.Failed("下载任务不存在")
                status.status == DownloadManager.STATUS_SUCCESSFUL -> {
                    val file = status.localUri?.let { Uri.parse(it).path }?.let { java.io.File(it) } ?: target
                    if (!file.exists() || file.length() == 0L) return DownloadResult.Failed("下载完成但文件为空")
                    return DownloadResult.Success(file.absolutePath, status.uri ?: "")
                }
                status.status == DownloadManager.STATUS_FAILED -> {
                    val reason = "HTTP ${status.reason}：${reasonText(status.reason)}"
                    cancel(id)
                    return DownloadResult.Failed(reason)
                }
            }
            if (status.total > 0) {
                val p = ((status.downloaded * 100) / status.total).toInt().coerceIn(0, 100)
                if (p != lastPercent) {
                    lastPercent = p
                    try {
                        onProgress(p)
                    } catch (_: Throwable) {
                    }
                }
            }
            if (System.currentTimeMillis() >= deadline) {
                cancel(id)
                return DownloadResult.Failed("下载超时")
            }
            delay(400)
        }
    }

    private data class Status(val status: Int, val reason: Int, val downloaded: Long, val total: Long, val localUri: String?, val uri: String?)

    private fun query(id: Long): Status? {
        val cursor = try {
            dm.query(DownloadManager.Query().setFilterById(id))
        } catch (_: Throwable) {
            null
        } ?: return null
        cursor.use { c ->
            if (!c.moveToFirst()) return null
            val s = c.getColumnIndex(DownloadManager.COLUMN_STATUS)
            val r = c.getColumnIndex(DownloadManager.COLUMN_REASON)
            val d = c.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
            val t = c.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
            val l = c.getColumnIndex(DownloadManager.COLUMN_LOCAL_URI)
            val u = c.getColumnIndex(DownloadManager.COLUMN_URI)
            return Status(
                status = if (s >= 0) c.getInt(s) else 0,
                reason = if (r >= 0) c.getInt(r) else 0,
                downloaded = if (d >= 0) c.getLong(d) else 0,
                total = if (t >= 0) c.getLong(t) else -1,
                localUri = if (l >= 0) c.getString(l) else null,
                uri = if (u >= 0) c.getString(u) else null,
            )
        }
    }

    private fun reasonText(reason: Int): String = when (reason) {
        DownloadManager.ERROR_CANNOT_RESUME -> "无法续传"
        DownloadManager.ERROR_DEVICE_NOT_FOUND -> "存储不可用"
        DownloadManager.ERROR_FILE_ALREADY_EXISTS -> "文件已存在"
        DownloadManager.ERROR_FILE_ERROR -> "文件错误"
        DownloadManager.ERROR_HTTP_DATA_ERROR -> "HTTP 数据传输错误"
        DownloadManager.ERROR_INSUFFICIENT_SPACE -> "存储空间不足"
        DownloadManager.ERROR_TOO_MANY_REDIRECTS -> "重定向过多"
        DownloadManager.ERROR_UNHANDLED_HTTP_CODE -> "未处理的 HTTP 状态码"
        DownloadManager.ERROR_UNKNOWN -> "未知错误"
        else -> if (reason >= 400 && reason < 600) "HTTP $reason" else "错误码 $reason"
    }

    /** 按 apkUrls 顺序逐条尝试下载，全部失败返回最后一次失败原因汇总 */
    suspend fun downloadWithFallback(manifest: UpdateManifest, target: java.io.File, onProgress: (Int) -> Unit = {}): DownloadResult {
        val urls = manifest.orderedApkUrls()
        if (urls.isEmpty()) return DownloadResult.Failed("清单中没有可用的下载线路")
        val errors = ArrayList<String>()
        for (url in urls) {
            try {
                if (target.exists()) target.delete()
                val id = try {
                    enqueue(url, target)
                } catch (t: Throwable) {
                    errors.add("${hostOf(url)}: 无法创建下载任务（${t.message ?: ""}）")
                    continue
                }
                when (val r = await(id, target, onProgress = onProgress)) {
                    is DownloadResult.Success -> return r
                    is DownloadResult.Failed -> {
                        errors.add("${hostOf(url)}: ${r.reason}")
                        if (target.exists()) target.delete()
                    }
                }
            } catch (t: Throwable) {
                errors.add("${hostOf(url)}: ${t.message ?: t.javaClass.simpleName}")
            }
        }
        return DownloadResult.Failed("全部 ${urls.size} 条下载线路失败：" + errors.joinToString("；"))
    }

    private fun hostOf(url: String): String = try {
        Uri.parse(url).host ?: url
    } catch (_: Throwable) {
        url
    }
}