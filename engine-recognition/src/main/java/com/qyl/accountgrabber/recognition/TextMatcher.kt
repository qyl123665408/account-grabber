package com.qyl.accountgrabber.recognition

import com.qyl.accountgrabber.model.NormalizeRules
import com.qyl.accountgrabber.model.PageNode
import com.qyl.accountgrabber.model.PageSnapshot
import com.qyl.accountgrabber.model.Rules

/** 分发信息提取结果 */
data class DistributionInfo(
    val account: String? = null,
    val initPassword: String? = null,
    val hasMarker: Boolean = false,
) {
    val complete: Boolean get() = !account.isNullOrBlank() && !initPassword.isNullOrBlank()
    val anyFound: Boolean get() = !account.isNullOrBlank() || !initPassword.isNullOrBlank()
}

/**
 * 文案匹配（计划书 1.3 / 8.1）：归一化 + 关键词匹配 + 分发账号/密码正则提取。
 * 纯 Kotlin，无 Android 依赖，便于 JVM 单测。
 */
object TextMatcher {

    private val zeroWidth = Regex("[\\u200b\\u200c\\u200d\\ufeff]")
    private val spaces = Regex("[\\s\\u00a0\\u3000]+")
    private val punctuationTrim = charArrayOf(':', '：', '*', '＊', ' ', '\t', '\u3000')

    fun normalize(text: String, rules: NormalizeRules = NormalizeRules()): String {
        var s = zeroWidth.replace(text, "")
        s = s.replace('\u00a0', ' ').replace('\u3000', ' ')
        if (rules.collapseSpaces) s = spaces.replace(s, " ")
        if (rules.trim) s = s.trim()
        return s
    }

    /** 去掉关键词可能带的冒号/星号等装饰，仅用于关键词匹配比较 */
    fun keywordKey(text: String): String = normalize(text).trim(*punctuationTrim)

    fun containsKeyword(text: String, keyword: String, rules: NormalizeRules = NormalizeRules()): Boolean {
        val k = normalize(keyword, rules)
        if (k.isEmpty()) return false
        return normalize(text, rules).contains(k)
    }

    /** 按 keywords 列表顺序（优先级从高到低）返回第一个命中的关键词；都不命中返回 null */
    fun firstMatchedKeyword(text: String, keywords: List<String>, rules: NormalizeRules = NormalizeRules()): String? {
        val n = normalize(text, rules)
        if (n.isEmpty()) return null
        for (k in keywords) {
            val nk = normalize(k, rules)
            if (nk.isNotEmpty() && n.contains(nk)) return k
        }
        return null
    }

    fun findAnyKeyword(text: String, keywords: List<String>, rules: NormalizeRules = NormalizeRules()): String? =
        firstMatchedKeyword(text, keywords, rules)

    /**
     * 从页面文本提取分发账号与初始密码（规则完全来自 rules.distribution）。
     * 依次在「折叠空白文本」和「去空白文本」上尝试，兼容冒号/空格/换行/标签分行等变体。
     */
    fun extractDistribution(text: String, rules: Rules): DistributionInfo {
        val collapsed = normalize(text, rules.normalize)
        val stripped = collapsed.replace(" ", "")
        val candidates = listOf(collapsed, stripped)
        var account: String? = null
        var password: String? = null
        for (c in candidates) {
            if (account == null) account = firstMatch(c, rules.distribution.accountRegex)
            if (password == null) password = firstMatch(c, rules.distribution.passwordRegex)
            if (account != null && password != null) break
        }
        val hasMarker = rules.distribution.markers.any { m ->
            val nm = normalize(m, rules.normalize)
            nm.isNotEmpty() && (collapsed.contains(nm) || stripped.contains(nm.replace(" ", "")))
        }
        return DistributionInfo(
            account = account?.trim(),
            initPassword = password?.trim(),
            hasMarker = hasMarker,
        )
    }

    /** 按任意账号/密码正则从文本提取（弹窗/OCR 复用）：依次折叠空白、去空白两种文本尝试 */
    fun extractByRegexes(
        text: String,
        accountRegex: List<String>,
        passwordRegex: List<String>,
        normalizeRules: NormalizeRules = NormalizeRules(),
    ): DistributionInfo {
        val collapsed = normalize(text, normalizeRules)
        val stripped = collapsed.replace(" ", "")
        val candidates = listOf(collapsed, stripped)
        var account: String? = null
        var password: String? = null
        for (c in candidates) {
            if (account == null) account = firstMatch(c, accountRegex)
            if (password == null) password = firstMatch(c, passwordRegex)
            if (account != null && password != null) break
        }
        return DistributionInfo(account = account?.trim(), initPassword = password?.trim(), hasMarker = false)
    }

    private fun firstMatch(text: String, regexes: List<String>): String? {
        for (pattern in regexes) {
            try {
                val m = Regex(pattern).find(text)
                val g = m?.groupValues?.getOrNull(1)
                if (!g.isNullOrBlank()) return g.trim()
            } catch (_: Throwable) {
                // 非法正则在规则校验阶段已拦截；运行时跳过
            }
        }
        return null
    }

    /** 页面文本是否包含任一关键词（先归一化页面文本） */
    fun pageContainsAny(pageText: String, keywords: List<String>, rules: Rules): Boolean =
        firstMatchedKeyword(pageText, keywords, rules.normalize) != null

    /**
     * 找到包含任一关键词且可见的节点（用于"退出登录"按钮等依赖 DOM 文案的场景）。
     * 优先返回文本最短/精确命中的节点。
     */
    fun findNodesByKeywords(snapshot: PageSnapshot, keywords: List<String>, rules: Rules): List<PageNode> {
        val result = mutableListOf<PageNode>()
        for (node in snapshot.nodes) {
            if (!node.visible || !node.enabled) continue
            val hay = listOf(node.text, node.label).filter { it.isNotBlank() }.joinToString(" ")
            if (hay.isBlank()) continue
            if (firstMatchedKeyword(hay, keywords, rules.normalize) != null) result.add(node)
        }
        return result.sortedBy { it.text.length }
    }
}