package com.qyl.accountgrabber.data.export

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.qyl.accountgrabber.model.AccountInfo
import com.qyl.accountgrabber.model.ExportFormat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.put
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 导出（计划书 7）：CSV / TXT / JSON，内容与界面同源（AccountRepository.listForExport）。
 * Android 10+ 写 MediaStore Downloads/AccountGrabber；Android 8/9 由界面走 SAF（CreateDocument）。
 */
object Exporter {

    val defaultCsvColumns = listOf("group", "username", "password", "createdAt", "status")

    private fun formatTime(ts: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(ts))

    fun sanitizeFileName(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_").trim('_').ifEmpty { "export" }.take(60)

    fun buildFileName(groupName: String?, format: ExportFormat, timestamp: Long): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(timestamp))
        val prefix = sanitizeFileName(groupName ?: "全部分组")
        return "${prefix}_$stamp.${format.name.lowercase()}"
    }

    private fun csvCell(value: String?): String {
        val v = value ?: ""
        return if (v.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
            "\"" + v.replace("\"", "\"\"") + "\""
        } else v
    }

    fun buildCsv(
        accounts: List<AccountInfo>,
        includeInitPassword: Boolean = false,
        withBom: Boolean = true,
        columns: List<String> = defaultCsvColumns,
    ): String {
        val cols = if (includeInitPassword && !columns.contains("initPassword")) columns + "initPassword" else columns
        val sb = StringBuilder()
        if (withBom) sb.append('\uFEFF')
        sb.append(cols.joinToString(",")).append("\r\n")
        for (a in accounts) {
            sb.append(
                cols.joinToString(",") { col ->
                    val value: String? = when (col) {
                        "group" -> a.groupName
                        "username" -> a.username
                        "password" -> a.password ?: ""
                        "initPassword" -> a.initPassword ?: ""
                        "createdAt" -> formatTime(a.createdAt)
                        "status" -> a.status.name.lowercase()
                        "sourceTaskId" -> a.sourceTaskId?.toString() ?: ""
                        "sourceSlot" -> a.sourceSlot?.toString() ?: ""
                        else -> ""
                    }
                    csvCell(value)
                }
            ).append("\r\n")
        }
        return sb.toString()
    }

    fun buildTxt(
        accounts: List<AccountInfo>,
        includeGroupAndTime: Boolean = false,
        includeInitPassword: Boolean = false,
    ): String {
        val sb = StringBuilder()
        for (a in accounts) {
            val line = if (includeGroupAndTime) {
                listOf(
                    a.groupName,
                    a.username,
                    a.password ?: "",
                    formatTime(a.createdAt),
                ).plus(if (includeInitPassword) listOf(a.initPassword ?: "") else emptyList()).joinToString(",")
            } else {
                listOf(
                    a.username,
                    a.password ?: "",
                ).plus(if (includeInitPassword) listOf(a.initPassword ?: "") else emptyList()).joinToString(",")
            }
            sb.append(line).append('\n')
        }
        return sb.toString()
    }

    fun buildJson(accounts: List<AccountInfo>, pretty: Boolean = true, includeInitPassword: Boolean = false): String {
        val array = buildJsonArray {
            for (a in accounts) {
                addJsonObject {
                    put("group", a.groupName)
                    put("groupId", a.groupId)
                    put("username", a.username)
                    put("password", a.password ?: "")
                    if (includeInitPassword) put("initPassword", a.initPassword ?: "")
                    put("status", a.status.name.lowercase())
                    put("createdAt", a.createdAt)
                    put("sourceTaskId", a.sourceTaskId)
                    put("sourceSlot", a.sourceSlot)
                }
            }
        }
        val json = if (pretty) Json { prettyPrint = true } else Json
        return json.encodeToString(kotlinx.serialization.json.JsonArray.serializer(), array)
    }

    fun build(format: ExportFormat, accounts: List<AccountInfo>, includeInitPassword: Boolean = false, prettyJson: Boolean = true): String =
        when (format) {
            ExportFormat.CSV -> buildCsv(accounts, includeInitPassword)
            ExportFormat.TXT -> buildTxt(accounts, includeInitPassword = includeInitPassword)
            ExportFormat.JSON -> buildJson(accounts, prettyJson, includeInitPassword)
        }

    fun mimeOf(format: ExportFormat): String = when (format) {
        ExportFormat.CSV -> "text/csv"
        ExportFormat.TXT -> "text/plain"
        ExportFormat.JSON -> "application/json"
    }

    /** Android 10+：写入 MediaStore Downloads/AccountGrabber/<fileName>（不需要存储权限）。 */
    fun writeToDownloads(context: Context, fileName: String, format: ExportFormat, content: String): Uri? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        return try {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mimeOf(format))
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/AccountGrabber")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            resolver.openOutputStream(uri)?.use { it.write(content.toByteArray(Charsets.UTF_8)) }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            uri
        } catch (_: Throwable) {
            null
        }
    }

    /** Android 8/9：先写应用专属外部目录作为 SAF 不可用时的兜底；返回 File。 */
    fun writeToAppDownloads(context: Context, fileName: String, content: String): File? {
        return try {
            val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir, "exports")
            dir.mkdirs()
            val f = File(dir, fileName)
            f.writeText(content, Charsets.UTF_8)
            f
        } catch (_: Throwable) {
            null
        }
    }
}