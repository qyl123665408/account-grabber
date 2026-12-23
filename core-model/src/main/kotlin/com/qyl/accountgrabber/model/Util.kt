package com.qyl.accountgrabber.model

/** URL 约束：清单/下载线路默认只接受 https，测试钩子允许 http（本地 Mock）。 */
object UrlRules {
    private val httpRegex = Regex("^https?://[^\\s/]+.*$", RegexOption.IGNORE_CASE)

    fun isHttpUrl(url: String): Boolean = httpRegex.matches(url.trim())

    fun isHttpsUrl(url: String): Boolean =
        url.trim().startsWith("https://", ignoreCase = true) && httpRegex.matches(url.trim())

    fun isLoopbackHttp(url: String): Boolean {
        val u = url.trim()
        return u.startsWith("http://127.0.0.1", true) || u.startsWith("http://localhost", true) ||
            u.startsWith("http://10.0.2.2", true)
    }

    fun normalizeBase(url: String): String = url.trim().trimEnd('/')
}

/**
 * 带失败分类的异常标记接口（跨层使用）：
 * 例如调度层的 Worker 崩溃/超时异常实现本接口，流程层据此记录正确的 FailureType。
 */
interface ClassifiedFailure {
    val failureType: FailureType
}

/** 脱敏工具：日志与错误信息中不出现明文密码 */
object Masking {
    fun maskSecret(secret: String?): String =
        if (secret.isNullOrEmpty()) "" else "*".repeat(secret.length.coerceAtMost(8))

    fun maskUsername(name: String): String = when {
        name.isEmpty() -> ""
        name.length <= 2 -> name.first() + "*"
        else -> name.take(2) + "***" + name.takeLast(1)
    }
}