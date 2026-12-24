package com.qyl.accountgrabber.recognition

import com.qyl.accountgrabber.model.NormalizeRules
import com.qyl.accountgrabber.model.PageNode
import com.qyl.accountgrabber.model.PageSnapshot

/**
 * 标签-输入框关联（计划书 12.2：关键词匹配优先级、标签-输入框关联）。
 * 依据：输入框自身 aria-label/placeholder/label[for] > 同行左侧文本 > 上方文本。
 */
object FieldAssociator {

    private val cleanChars = charArrayOf(':', '：', '*', '＊', ' ', '\u00a0')
    private val conflictingPrefixes = listOf("原", "旧", "当前", "新", "确认", "重复")

    data class Association(val input: PageNode, val labelText: String, val source: String, val score: Int)

    private fun clean(s: String): String = TextMatcher.normalize(s).trim(*cleanChars)

    private fun inputsOf(snapshot: PageSnapshot, excludeIds: Set<Int>): List<PageNode> =
        snapshot.nodes.filter { it.editable && it.visible && it.enabled && it.id !in excludeIds }

    private fun textNodesOf(snapshot: PageSnapshot): List<PageNode> =
        snapshot.nodes.filter { !it.editable && it.visible && it.text.isNotBlank() && it.rect.width > 0f && it.rect.height > 0f }

    /** 输入框可能对应的所有标签文本（来源与得分） */
    private fun candidatesFor(input: PageNode, snapshot: PageSnapshot): List<Pair<String, String>> {
        val list = mutableListOf<Pair<String, String>>()
        if (input.label.isNotBlank()) list.add(input.label to "attr")
        if (input.text.isNotBlank()) list.add(input.text to "attr")
        val inRect = input.rect
        val texts = textNodesOf(snapshot)
        for (t in texts) {
            val tr = t.rect
            if (tr.width >= inRect.width * 2.5f && tr.height >= inRect.height * 1.5f) {
                // 大容器节点（如表单外层 div）不作为标签文本
                continue
            }
            val sameRow = overlap(tr.y, tr.y + tr.height, inRect.y, inRect.y + inRect.height) /
                minOf(tr.height, inRect.height).coerceAtLeast(1f) >= 0.5f
            if (sameRow) {
                val gap = inRect.x - (tr.x + tr.width)
                if (gap >= -8f && gap <= 140f) list.add(t.text to "left")
            } else {
                val hOverlap = overlap(tr.x, tr.x + tr.width, inRect.x, inRect.x + inRect.width)
                val gap = inRect.y - (tr.y + tr.height)
                if (hOverlap > 0f && gap >= -6f && gap <= 70f) list.add(t.text to "above")
            }
        }
        return list
    }

    private fun overlap(a1: Float, a2: Float, b1: Float, b2: Float): Float =
        (minOf(a2, b2) - maxOf(a1, b1)).coerceAtLeast(0f)

    /** 检查标签文本是否命中某关键词，返回 0–100 的分值（未命中返回 null） */
    private fun scoreLabel(labelText: String, keyword: String, source: String, rules: NormalizeRules): Int? {
        val t = clean(TextMatcher.normalize(labelText, rules))
        val k = clean(TextMatcher.normalize(keyword, rules))
        if (t.isEmpty() || k.isEmpty()) return null
        val idx = t.indexOf(k)
        if (idx < 0) return null
        // "原密码"/"新密码"/"确认密码" 不应被通用关键词 "密码" 误匹配
        if (t != k && idx > 0) {
            val before = t.substring(0, idx)
            if (conflictingPrefixes.any { before.endsWith(it) }) return null
        }
        val base = when {
            t == k -> 100
            t.contains(k) && t.length <= k.length + 6 -> 82 - (t.length - k.length) * 2
            else -> 55 - (t.length - k.length).coerceAtMost(20)
        }
        val sourceBonus = when (source) {
            "attr" -> 8
            "left" -> 4
            "above" -> 0
            else -> 0
        }
        return (base + sourceBonus).coerceIn(1, 120)
    }

    /**
     * 为给定关键词列表找输入框：关键词列表顺序即优先级；同一关键词下按关联得分最高选。
     * excludeIds 用于多字段场景避免同一输入框被重复分配。
     */
    fun findInput(
        snapshot: PageSnapshot,
        keywords: List<String>,
        excludeIds: Set<Int> = emptySet(),
        rules: NormalizeRules = NormalizeRules(),
        inputs: List<PageNode>? = null,
    ): PageNode? {
        val candidates = inputs ?: inputsOf(snapshot, excludeIds)
        if (candidates.isEmpty()) return null
        for (keyword in keywords) {
            var best: Association? = null
            for (input in candidates) {
                if (input.id in excludeIds) continue
                for ((text, source) in candidatesFor(input, snapshot)) {
                    val s = scoreLabel(text, keyword, source, rules) ?: continue
                    if (best == null || s > best.score) {
                        best = Association(input, text, source, s)
                    }
                }
            }
            if (best != null) return best.input
        }
        return null
    }

    /** 多字段联合分配：groups 为 字段名 → 关键词列表（按调用顺序分配，互不重复） */
    fun assignInputs(
        snapshot: PageSnapshot,
        groups: List<Pair<String, List<String>>>,
        rules: NormalizeRules = NormalizeRules(),
        excludeIds: Set<Int> = emptySet(),
    ): Map<String, PageNode> {
        val inputs = inputsOf(snapshot, excludeIds)
        val used = excludeIds.toMutableSet()
        val out = LinkedHashMap<String, PageNode>()
        for ((name, keywords) in groups) {
            val node = findInput(snapshot, keywords, used, rules, inputs) ?: continue
            out[name] = node
            used.add(node.id)
        }
        return out
    }

    /**
     * 找可点击按钮/链接：精确文本 > 包含关键词 > 前缀；button/a/submit 优先；区域过大或文本过长降权。
     */
    fun findButton(
        snapshot: PageSnapshot,
        keywords: List<String>,
        excludeIds: Set<Int> = emptySet(),
        rules: NormalizeRules = NormalizeRules(),
    ): PageNode? {
        data class Scored(val node: PageNode, val score: Int, val kwIndex: Int)
        val scored = mutableListOf<Scored>()
        for (node in snapshot.nodes) {
            if (!node.visible || !node.enabled || node.id in excludeIds) continue
            val isSubmit = node.tag == "input" && node.type.lowercase() in setOf("submit", "button")
            if (node.editable && !isSubmit) continue
            val text = clean(TextMatcher.normalize(node.text.ifBlank { node.label }, rules))
            if (text.isEmpty()) continue
            val tagBonus = when (node.tag) {
                "button" -> 30
                "a" -> 18
                "input" -> if (isSubmit) 22 else 0
                else -> 0
            }
            val area = node.rect.area
            for ((idx, keyword) in keywords.withIndex()) {
                val k = clean(TextMatcher.normalize(keyword, rules))
                if (k.isEmpty()) continue
                val baseRaw: Int? = when {
                    text == k -> 200
                    text.contains(k) -> {
                        val extra = text.length - k.length
                        if (extra > 16) null else 150 - extra * 3
                    }
                    // 仅允许关键词被截断约 1/3 以内的前缀匹配；避免账号信息“密码：******”被清成“密码”后误配“密码修改”
                    k.startsWith(text) && text.length >= 2 && text.length * 2 >= k.length + 1 -> 90
                    else -> null
                }
                val base = baseRaw ?: continue
                var score = base + tagBonus
                if (area > 400f * 260f) score -= 60
                if (node.tag == "h1" || node.tag == "h2" || node.tag == "h3" || node.tag == "title") score -= 80
                if (!node.inViewport) score -= 5
                scored.add(Scored(node, score, idx))
            }
        }
        if (scored.isEmpty()) return null
        return scored.sortedWith(compareBy<Scored> { it.kwIndex }.thenByDescending { it.score }.thenBy { it.node.rect.area }).first().node
    }

    /**
     * 找可执行控件按钮：优先只在可点击节点（button/a/input submit/clickable）里按 findButton 打分，
     * 找不到再退回全量文本匹配。避免说明文字（如“首次修改将使用本机保存的原密码”含“保存”）因关键词顺序抢走真正的提交按钮。
     */
    fun findActionButton(
        snapshot: PageSnapshot,
        keywords: List<String>,
        excludeIds: Set<Int> = emptySet(),
        rules: NormalizeRules = NormalizeRules(),
    ): PageNode? {
        val controls = snapshot.copy(nodes = snapshot.nodes.filter { n ->
            if (!n.visible || !n.enabled) return@filter false
            val tag = n.tag.lowercase()
            val submitInput = tag == "input" && n.type.lowercase() in setOf("submit", "button")
            submitInput || tag == "button" || tag == "a" || n.clickable || n.role.equals("button", true)
        })
        return findButton(controls, keywords, excludeIds, rules) ?: findButton(snapshot, keywords, excludeIds, rules)
    }
}