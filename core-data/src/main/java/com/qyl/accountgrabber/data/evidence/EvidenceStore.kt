package com.qyl.accountgrabber.data.evidence

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 失败证据文件（计划书 5.3）：
 * files/evidence/<yyyyMMdd>/<attemptId>_<step>_<timestamp>.png / .txt
 */
class EvidenceStore(private val filesDir: File) {

    data class EvidencePaths(val screenshotPath: String? = null, val pageTextPath: String? = null)

    private val dayFormat = SimpleDateFormat("yyyyMMdd", Locale.US)

    private fun evidenceRoot(): File = File(filesDir, "evidence")

    fun save(
        attemptId: String,
        step: String,
        timestamp: Long,
        screenshotPng: ByteArray?,
        pageText: String?,
    ): EvidencePaths {
        val dir = File(evidenceRoot(), dayFormat.format(Date(timestamp)))
        dir.mkdirs()
        val safeAttempt = attemptId.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val safeStep = step.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val base = "${safeAttempt}_${safeStep}_${timestamp}"
        var pngPath: String? = null
        var txtPath: String? = null
        if (screenshotPng != null && screenshotPng.isNotEmpty()) {
            val png = File(dir, "$base.png")
            png.writeBytes(screenshotPng)
            pngPath = png.absolutePath
        }
        if (!pageText.isNullOrEmpty()) {
            val txt = File(dir, "$base.txt")
            txt.writeText(pageText, Charsets.UTF_8)
            txtPath = txt.absolutePath
        }
        return EvidencePaths(pngPath, txtPath)
    }

    /** 启动时清理超过保留期的证据目录；返回删除的目录数。 */
    fun cleanup(retentionDays: Int, now: Long): Int {
        val root = evidenceRoot()
        if (!root.exists()) return 0
        val cutoff = now - retentionDays.coerceAtLeast(1) * 24L * 3600L * 1000L
        var removed = 0
        root.listFiles()?.forEach { dayDir ->
            if (dayDir.isDirectory) {
                val keep = dayDir.listFiles()?.any { it.lastModified() >= cutoff } == true
                if (!keep && dayDir.lastModified() < cutoff) {
                    if (dayDir.deleteRecursively()) removed++
                }
            }
        }
        return removed
    }
}