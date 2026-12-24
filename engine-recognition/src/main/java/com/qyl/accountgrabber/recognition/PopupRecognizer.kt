package com.qyl.accountgrabber.recognition

import com.qyl.accountgrabber.model.PageNode
import com.qyl.accountgrabber.model.PageSnapshot
import com.qyl.accountgrabber.model.Rules
import kotlin.math.abs
import kotlin.math.max

/** 弹窗可见性/文本信息（计划书 1.02：注册成功弹窗） */
data class PopupInfo(
    val visible: Boolean,
    val nodes: List<PageNode>,
    val text: String,
    val hasStrongMarker: Boolean,
    /** V1.013：是否从弹窗文本识别出真实账号+初始密码值（公告框只有关键词不算分发） */
    val complete: Boolean = false,
)

/** 弹窗关闭图标候选（含位置评分与策略） */
data class PopupClosePick(
    val node: PageNode,
    val strategy: String,
    val score: Int,
)

/**
 * 计划书 1.02 新流程识别：
 * - 注册成功弹窗识别（弹窗容器内文本 + 标记，识别不到容器时按整页强标记兜底）
 * - 弹窗内账号/初始密码提取（严格限定弹窗范围，避免整页残留文本干扰）
 * - 纯图标关闭小叉候选（aria/位置/小尺寸/可点击）+ OCR 坐标兜底在 ClaimFlow 实现
 * - 改密页两个无标签密码框与提交成功浮层、自动登录态判定
 */
object PopupRecognizer {

    fun compact(text: String): String = TextMatcher.normalize(text).replace(" ", "")

    private fun containsAny(text: String, keywords: List<String>): Boolean {
        val n = TextMatcher.normalize(text)
        val c = n.replace(" ", "")
        return keywords.any { k ->
            val nk = TextMatcher.normalize(k)
            val ck = nk.replace(" ", "")
            nk.isNotEmpty() && (n.contains(nk) || (ck.isNotEmpty() && c.contains(ck)))
        }
    }

    private fun strongMarkers(rules: Rules): List<String> {
        val strong = rules.claim.popup.markers.filter {
            it.contains("成功注册") || it.contains("注册成功") || it.contains("截图保存")
        }
        return strong.ifEmpty { listOf("成功注册", "注册成功", "截图保存") }
    }

    /** 弹窗容器内的可见节点（inDialog=true 由 DOM 快照按弹窗类名/role/大面积 fixed 浮层判定） */
    fun dialogNodes(snap: PageSnapshot): List<PageNode> =
        snap.nodes.filter { it.inDialog && it.visible && it.enabled }

    /**
     * V1.1.1：Kotlin 侧视觉行兜底。节点顺序可能与视觉顺序不一致（父节点值在子标签之前），
     * 按 rect 的 y/x 还原视觉行；同一行内冒号标签优先于纯值，避免把“账号：809954”提取成错误账号。
     */
    private fun dialogText(nodes: List<PageNode>): String {
        val textNodes = nodes.filter { !it.editable && it.text.isNotBlank() }
        if (textNodes.isEmpty()) return ""
        val sorted = textNodes.sortedWith(compareBy({ it.rect.centerY }, { it.rect.x }))
        val lines = mutableListOf<MutableList<PageNode>>()
        for (n in sorted) {
            val last = lines.lastOrNull()
            if (last != null && kotlin.math.abs(last.first().rect.centerY - n.rect.centerY) <= 24f) {
                last += n
            } else {
                lines += mutableListOf(n)
            }
        }
        return lines.joinToString("\n") { line ->
            line.sortedWith(
                compareBy(
                    {
                        val t = it.text.trimEnd()
                        if (t.endsWith("：") || t.endsWith(":")) 0 else 1
                    },
                    { it.rect.x },
                ),
            ).joinToString(" ") { it.text.trim() }
        }
    }

    fun info(snap: PageSnapshot, rules: Rules): PopupInfo {
        val inDialog = dialogNodes(snap)
        // V1.1.1：优先使用快照注入脚本取到的最上层弹窗根视觉文本（innerText）；无则用 Kotlin 视觉行兜底
        val dText = snap.dialogText.trim().ifBlank { dialogText(inDialog) }
        val strong = strongMarkers(rules)
        val text = dText.ifBlank { snap.pageText }
        val hasStrong = containsAny(text, strong)
        val markerHit = containsAny(text, rules.claim.popup.markers)
        val extracted = TextMatcher.extractByRegexes(
            text,
            rules.claim.popup.accountRegex,
            rules.claim.popup.passwordRegex,
            rules.normalize,
        )
        val complete = extracted.complete
        // V1.013：分发成功必须以识别到真实账号+初始密码值为准。
        // 公告框只有“账号/密码/客服”等关键词、没有真实账密值时不算分发弹窗，避免提前报 POPUP_EXTRACT_FAILED。
        val visible = if (inDialog.isNotEmpty()) {
            complete && (hasStrong || markerHit)
        } else {
            // 没有 class/role 等弹窗容器标记时：整页出现强标记且能完整提取账密才视作弹窗
            hasStrong && complete
        }
        return PopupInfo(
            visible = visible,
            nodes = inDialog,
            text = text,
            hasStrongMarker = hasStrong,
            complete = complete,
        )
    }

    fun isVisible(snap: PageSnapshot, rules: Rules): Boolean = info(snap, rules).visible

    /** 严格限定弹窗范围提取账号与初始密码（页面没有弹窗时返回空，不解析整页残留文本） */
    fun extract(snap: PageSnapshot, rules: Rules): DistributionInfo {
        val info = info(snap, rules)
        // 无弹窗容器且未完整命中时，绝不解析整页残留文本
        if (info.nodes.isEmpty() && !info.visible) return DistributionInfo(hasMarker = info.hasStrongMarker)
        val extracted = TextMatcher.extractByRegexes(
            info.text,
            rules.claim.popup.accountRegex,
            rules.claim.popup.passwordRegex,
            rules.normalize,
        )
        val markerHit = info.hasStrongMarker || containsAny(info.text, rules.claim.popup.markers)
        return extracted.copy(hasMarker = markerHit)
    }

    /** OCR 文本提取（DOM 识别不到/不完整时的兜底）：同样要求强标记 + 可提取账密 */
    fun extractFromText(text: String, rules: Rules): DistributionInfo {
        val strong = containsAny(text, strongMarkers(rules))
        val extracted = TextMatcher.extractByRegexes(
            text,
            rules.claim.popup.accountRegex,
            rules.claim.popup.passwordRegex,
            rules.normalize,
        )
        val markerHit = strong || containsAny(text, rules.claim.popup.markers)
        return extracted.copy(hasMarker = markerHit)
    }

    /** OCR 文本是否像注册成功弹窗：必须有强标记（成功注册/注册成功/截图保存），登录页的“账号/密码”标签不算 */
    fun textLooksLikePopup(text: String, rules: Rules): Boolean =
        containsAny(text, strongMarkers(rules))

    private fun isCloseToken(text: String, rules: Rules): Boolean {
        val t = compact(text)
        if (t in setOf("×", "✕", "✖", "╳", "x", "X", "✖️")) return true
        return t.isNotEmpty() && t.length <= 2 && rules.claim.popup.close.ocrTokens.any { compact(it).equals(t, ignoreCase = true) }
    }

    /**
     * 弹窗关闭图标候选排序。只接受：
     *  - aria/title/alt 为关闭（关闭/close/× 等）+ 小尺寸
     *  - 文本就是 ×/✕/✖/x（不能是“我已截图”等长文案）
     *  - 无文字但可点击/图标/类名带 close 的小尺寸近似方形节点
     * 排除所有输入框、长文案按钮、大面积容器。
     */
    fun closeCandidates(snap: PageSnapshot, rules: Rules): List<PopupClosePick> {
        val info = info(snap, rules)
        val dialog = info.nodes
        if (dialog.isEmpty() && !info.visible) return emptyList()

        val closeCfg = rules.claim.popup.close
        val labels = closeCfg.ariaLabels.map { compact(it).lowercase() }.filter { it.isNotEmpty() }
        val tokens = (listOf("×", "✕", "✖", "╳", "x") + closeCfg.ocrTokens).map { it.lowercase() }.toSet()

        // 弹窗内容文本区域（用于偏好右上角附近的图标）
        val ref = dialog.filter { !it.editable && it.text.isNotBlank() && !isCloseToken(it.text, rules) }
            .ifEmpty { dialog.filter { !it.editable && it.text.isNotBlank() } }
        val textRight = ref.maxOfOrNull { it.rect.x + it.rect.width } ?: snap.viewportWidth
        val textTop = ref.minOfOrNull { it.rect.y } ?: 0f
        val maxSize = max(96f, snap.viewportWidth * 0.32f)
        val closeHint = Regex(
            "(close|dismiss|icon[-_]?close|close[-_]?icon|close[-_]?btn|btn[-_]?close|popup[-_]?close|dialog[-_]?close|close[-_]?wrap|icon[-_]?x)"
        )

        val picks = ArrayList<PopupClosePick>()
        for (n in snap.nodes) {
            if (!n.visible || !n.enabled || n.editable) continue
            if (dialog.isNotEmpty() && !n.inDialog) continue
            val r = n.rect
            if (r.width <= 0f || r.height <= 0f) continue
            // 视口外/被裁剪/被遮挡的图标不可点，直接不进入候选（避免误点）
            if (!n.inViewport || n.clipped || n.obscured) continue
            if (r.width > maxSize || r.height > maxSize) continue
            val ratio = r.width / r.height
            if (ratio < 0.4f || ratio > 2.5f) continue

            val t = compact(n.text)
            val lab = compact(n.label).lowercase()
            val clsId = (n.className + " " + n.role).lowercase()
            val explicitLabel = lab.isNotEmpty() && lab.length <= 12 && labels.any { lab == it || lab.contains(it) }
            val tokenText = t.isNotEmpty() && isCloseToken(n.text, rules) && (t.length <= 2 && t.lowercase() in tokens || isCloseToken(n.text, rules))
            val hint = explicitLabel || closeHint.containsMatchIn(clsId)
            val emptyIcon = t.isEmpty() && lab.isEmpty()
            val iconTag = n.tag in setOf("img", "svg", "i", "em", "button")
            val clickish = n.clickable || n.tag in setOf("button", "a")
            if (!explicitLabel && !tokenText && !(emptyIcon && (clickish || hint || iconTag))) continue
            // 纯文字节点若不可点击且所在区域不是图标（例如标题里单独的 × 装饰）降权但仍保留；日志会记录候选
            var score = 0
            if (n.inDialog) score += 30
            if (explicitLabel) score += 90
            if (tokenText) score += 55
            if (emptyIcon) score += 10
            if (n.clickable) score += 35
            if (hint) score += 55
            if (iconTag) score += 10
            if (n.tag in setOf("span", "div")) score += 5

            val cx = r.x + r.width / 2f
            val cy = r.y + r.height / 2f
            val dx = abs(cx - textRight)
            val dy = abs(cy - textTop)
            if (dx <= 100f && dy <= 100f) score += 35
            else if (cx >= textRight - 60f && cy <= textTop + 140f) score += 20
            if (cx > snap.viewportWidth * 0.5f && cy < snap.viewportHeight * 0.65f) score += 15
            // 顶部/底部全宽条上的纯文本 × 多半不是弹窗关闭按钮
            if (n.inBar) score -= 60

            val strategy = when {
                explicitLabel -> "aria/title/alt=${n.label}"
                tokenText -> "text=${n.text}"
                hint -> "class=${n.className.ifBlank { n.role }}"
                else -> "icon(${n.tag})"
            }
            picks.add(PopupClosePick(node = n, strategy = strategy, score = score))
        }
        return picks.filter { it.score > 0 }.sortedWith(
            compareByDescending<PopupClosePick> { it.score }.thenBy { it.node.rect.y }.thenBy { it.node.rect.x }
        )
    }

    /** 改密页密码输入框：可见/可编辑/当前视口内，按从上到下、从左到右排序；优先 inViewport 且未裁剪的 */
    fun passwordInputs(snap: PageSnapshot): List<PageNode> {
        val all = snap.nodes.filter {
            it.type.equals("password", ignoreCase = true) && it.editable && it.visible && it.enabled &&
                !it.inDialog && !it.clipped
        }
        val inView = all.filter { it.inViewport && !it.obscured }
        val usable = (if (inView.isNotEmpty()) inView else all.filter { it.inViewport }.ifEmpty { all })
        return usable.sortedWith(compareBy<PageNode> { it.rect.y }.thenBy { it.rect.x }.thenBy { it.id })
    }

    fun isChangePasswordPage(snap: PageSnapshot, rules: Rules): Boolean {
        val inputs = passwordInputs(snap)
        if (inputs.size >= 2) return true
        val markers = rules.claim.changePasswordForm.pageMarkers
        val pageHit = containsAny(snap.pageText, markers) ||
            snap.nodes.any { it.visible && !it.editable && containsAny(it.text, markers) }
        return pageHit && inputs.isNotEmpty()
    }

    fun isChangePasswordSuccess(snap: PageSnapshot, rules: Rules): Boolean {
        val markers = rules.claim.changePasswordForm.successMarkers
        if (containsAny(snap.pageText, markers)) return true
        return snap.nodes.any { it.visible && !it.editable && containsAny(it.text, markers) }
    }

    private fun visibleText(snap: PageSnapshot): String = buildString {
        append(snap.pageText)
        append(' ')
        append(snap.nodes.filter { it.visible && !it.editable }.joinToString(" ") { it.text })
    }

    /** 自动登录态判定（计划书 1.03/1.09）：仅在「我的」页调用；默认只认「退出登录」强标志，无未登录提示、无登录密码框 */
    fun isAutoLoggedIn(snap: PageSnapshot, rules: Rules): Boolean {
        val pwdInputs = passwordInputs(snap)
        if (pwdInputs.isNotEmpty()) return false
        val loginPwd = FieldAssociator.findInput(snap, rules.login.passwordLabels, rules = rules.normalize)
        val text = visibleText(snap)
        if (containsAny(text, rules.claim.autoLogin.loggedOutMarkers)) return false
        val hasMarker = containsAny(text, rules.claim.autoLogin.loggedInMarkers)
        if (!hasMarker) return false
        // 避免把“退出登录/登录”等登录入口所在登录页误判为已登录：存在登录密码框即不算
        if (loginPwd != null && loginPwd.inViewport && !loginPwd.obscured) return false
        return true
    }

    /** 「我的」页明确未登录：出现请登录文案、登录入口或登录密码框 */
    fun isLoggedOutOnMine(snap: PageSnapshot, rules: Rules): Boolean {
        if (passwordInputs(snap).isNotEmpty()) return true
        val loginPwd = FieldAssociator.findInput(snap, rules.login.passwordLabels, rules = rules.normalize)
        if (loginPwd != null && loginPwd.inViewport && !loginPwd.obscured) return true
        return containsAny(visibleText(snap), rules.claim.autoLogin.loggedOutMarkers)
    }
}