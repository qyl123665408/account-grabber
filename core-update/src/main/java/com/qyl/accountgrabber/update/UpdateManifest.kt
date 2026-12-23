package com.qyl.accountgrabber.update

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * 更新清单 update.json（计划书 16.4）。
 * apkUrls 为有序下载线路（CDN → jsDelivr@vX → 代理/raw 兜底）；兼容 apkUrl + apkUrlFallback 两字段写法。
 */
@Serializable
data class UpdateManifest(
    val versionCode: Int = 0,
    val versionName: String = "",
    val apkUrls: List<String> = emptyList(),
    val apkUrl: String? = null,
    val apkUrlFallback: String? = null,
    val apkSha256: String = "",
    val apkSize: Long? = null,
    val notes: String = "",
    val publishedAt: String? = null,
    val force: Boolean = false,
) {
    /** 按清单书写顺序汇总所有下载线路并去重 */
    fun orderedApkUrls(): List<String> {
        val out = ArrayList<String>()
        out.addAll(apkUrls)
        apkUrl?.let { out.add(it) }
        apkUrlFallback?.let { out.add(it) }
        return out.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }
}

class ManifestParseException(message: String) : Exception(message)

object UpdateManifestParser {
    const val MAX_BYTES = 256 * 1024
    private val sha256Regex = Regex("^[0-9a-fA-F]{64}$")

    private val json = Json { ignoreUnknownKeys = true; isLenient = false }

    /**
     * 解析并校验清单。默认只接受 https 线路；allowLoopbackHttp=true（仅 debug 测试钩子）时放行本机回环 http。
     * 必填缺失 / hex 非法 / 非 https / 超 256KB 均抛出 ManifestParseException。
     */
    fun parse(text: String, allowLoopbackHttp: Boolean = false): UpdateManifest {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_BYTES) throw ManifestParseException("清单超过 ${MAX_BYTES / 1024}KB 上限（${bytes.size} 字节）")
        val root = try {
            json.parseToJsonElement(text)
        } catch (e: Throwable) {
            throw ManifestParseException("清单 JSON 语法错误：${e.message?.take(120) ?: ""}")
        }
        if (root !is JsonObject) throw ManifestParseException("清单根节点必须是 JSON 对象")

        val versionCodeEl = root["versionCode"] ?: throw ManifestParseException("缺少必填字段 versionCode")
        val versionCode = versionCodeEl.jsonPrimitive.intOrNull ?: throw ManifestParseException("versionCode 必须是整数")
        if (versionCode < 1) throw ManifestParseException("versionCode 必须 ≥ 1")

        val versionName = root["versionName"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (versionName.isEmpty()) throw ManifestParseException("缺少必填字段 versionName")

        val sha = root["apkSha256"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (!sha256Regex.matches(sha)) throw ManifestParseException("apkSha256 必须是 64 位十六进制字符串")

        val urls = ArrayList<String>()
        root["apkUrls"]?.let { el ->
            val arr = try {
                el.jsonArray
            } catch (_: Throwable) {
                throw ManifestParseException("apkUrls 必须是字符串数组")
            }
            for ((i, item) in arr.withIndex()) {
                val s = item.jsonPrimitive.contentOrNull?.trim().orEmpty()
                if (s.isEmpty()) throw ManifestParseException("apkUrls[$i] 不能为空")
                urls.add(s)
            }
        }
        root["apkUrl"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let { urls.add(it) }
        root["apkUrlFallback"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let { urls.add(it) }

        val distinctUrls = urls.distinct()
        if (distinctUrls.isEmpty()) throw ManifestParseException("缺少必填字段 apkUrls（至少 1 条下载线路）")
        for (u in distinctUrls) {
            if (!isAllowedUrl(u, allowLoopbackHttp)) {
                throw ManifestParseException("下载线路必须是 https 地址：$u")
            }
        }

        val apkSize = root["apkSize"]?.jsonPrimitive?.longOrNull
        if (apkSize != null && apkSize <= 0) throw ManifestParseException("apkSize 必须为正整数")
        val force = root["force"]?.jsonPrimitive?.booleanOrNull ?: false
        val notes = root["notes"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val publishedAt = root["publishedAt"]?.jsonPrimitive?.contentOrNull

        return UpdateManifest(
            versionCode = versionCode,
            versionName = versionName,
            apkUrls = distinctUrls,
            apkUrl = null,
            apkUrlFallback = null,
            apkSha256 = sha.lowercase(),
            apkSize = apkSize,
            notes = notes,
            publishedAt = publishedAt,
            force = force,
        )
    }

    fun parseOrNull(text: String, allowLoopbackHttp: Boolean = false): UpdateManifest? = try {
        parse(text, allowLoopbackHttp)
    } catch (_: Throwable) {
        null
    }

    private fun isAllowedUrl(url: String, allowLoopbackHttp: Boolean): Boolean {
        val u = url.trim()
        if (u.startsWith("https://", ignoreCase = true)) return u.length > 8
        if (allowLoopbackHttp) {
            return u.startsWith("http://127.0.0.1", true) || u.startsWith("http://localhost", true) || u.startsWith("http://10.0.2.2", true)
        }
        return false
    }
}