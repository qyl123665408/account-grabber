package com.qyl.accountgrabber.recognition

import com.qyl.accountgrabber.model.PageNode
import com.qyl.accountgrabber.model.PageRect
import com.qyl.accountgrabber.model.PageSnapshot
import com.qyl.accountgrabber.model.Rules

/** 识别结果：命中节点 / 原因 / 是否歧义 / 候选数 */
data class AuthPick(
    val node: PageNode? = null,
    val reason: String = "OK",
    val ambiguous: Boolean = false,
    val candidates: Int = 0,
) {
    val ok: Boolean get() = node != null
}

/**
 * 通用登录 / 退出 / 切换识别（照《登录与账号切换通用适配参考》§5）。
 * 纯 Kotlin，不依赖站点选择器；只依赖快照里的语义字段。
 */
object AuthRecognizer {

    private val accountHints = listOf(
        "账号", "帐号", "用户名", "登录名", "手机号", "手机", "邮箱", "email", "account", "username", "user", "phone", "mobile",
    )
    private val verifyHints = listOf("验证码", "校验码", "动态码", "verification", "code", "otp")
    private val passwordHints = listOf("密码", "password", "passwd", "pwd")
    private val nonTextInputTypes = setOf(
        "hidden", "checkbox", "radio", "submit", "button", "file", "image", "range", "color", "reset", "password",
    )
    private val customButtonTags = setOf("uni-button", "van-button", "taro-button-core")
    private val buttonClassPattern = Regex("(^|[\\s_-])(btn|button|submit)([\\s_-]|$)|btn-|btn_|-btn$|button-", RegexOption.IGNORE_CASE)
    private val tabLikeClassPattern = Regex("(^|[\\s_-])(tab|switch|link|title)([\\s_-]|$)", RegexOption.IGNORE_CASE)
    private val navClassPattern = Regex("(^|[\\s_-])(cell|item|row|menu|list-item)([\\s_-]|$)", RegexOption.IGNORE_CASE)
    private val navScoreClassPattern = Regex("(setting|account|logout|switch|menu|item|cell)", RegexOption.IGNORE_CASE)

    // ---------- 基础判定 ----------

    private fun textOf(n: PageNode): String = AuthTexts.visibleText(n)

    /** 日志用：节点可见文案截断 */
    fun safeTextOf(n: PageNode, max: Int = 24): String = textOf(n).take(max)

    private fun isStrictVisible(n: PageNode): Boolean =
        n.visible && n.enabled && n.inViewport && !n.clipped && !n.obscured

    private fun isClickableLike(n: PageNode): Boolean {
        if (n.clickable) return true
        val tag = n.tag.lowercase()
        if (tag == "button" || tag == "a" || tag == "uni-button" || tag == "van-button" || tag == "taro-button-core") return true
        if (tag == "input" && (n.type.equals("submit", true) || n.type.equals("button", true))) return true
        if (n.role.equals("button", true)) return true
        if (n.className.isNotBlank() && buttonClassPattern.containsMatchIn(n.className)) return true
        return false
    }

    private fun viewportH(snap: PageSnapshot): Float =
        if (snap.viewportHeight > 0f) snap.viewportHeight else 1920f

    private fun viewportW(snap: PageSnapshot): Float =
        if (snap.viewportWidth > 0f) snap.viewportWidth else 1080f

    private fun rectContains(outer: PageRect, inner: PageRect): Boolean {
        val tol = 4f
        return outer.x <= inner.x + tol && outer.y <= inner.y + tol &&
            outer.x + outer.width >= inner.x + inner.width - tol &&
            outer.y + outer.height >= inner.y + inner.height - tol
    }

    // ---------- §5.1 密码框 ----------

    private fun isPasswordNode(n: PageNode): Boolean =
        n.tag.equals("input", true) && n.type.equals("password", true) && n.editable

    fun findPasswordInput(snap: PageSnapshot): AuthPick {
        val all = snap.nodes.filter { isPasswordNode(it) && it.visible && it.enabled }
        val strict = all.filter {
            it.inViewport && !it.clipped && !it.obscured && it.rect.width >= 30f && it.rect.height >= 12f
        }
        return when {
            strict.size == 1 -> AuthPick(strict[0], "OK", candidates = 1)
            strict.size > 1 -> AuthPick(null, "AMBIGUOUS_PASSWORD", ambiguous = true, candidates = strict.size)
            all.isEmpty() -> AuthPick(null, "NO_PASSWORD_INPUT")
            else -> AuthPick(null, "PASSWORD_OFFSCREEN")
        }
    }

    // ---------- §5.2 账号框 ----------

    fun findAccountInput(snap: PageSnapshot, rules: Rules, pwd: PageNode? = findPasswordInput(snap).node): AuthPick {
        val accountWords = (accountHints + rules.login.accountLabels).map { AuthTexts.compact(it) }.filter { it.isNotEmpty() }
        val verifyWords = verifyHints.map { AuthTexts.compact(it) }.filter { it.isNotEmpty() }

        data class Scored(val node: PageNode, val score: Int, val nearPwd: Boolean)

        val candidates = snap.nodes.filter { n ->
            n.editable && !isPasswordNode(n) &&
                (n.tag.equals("input", true) || n.tag.equals("textarea", true)) &&
                !nonTextInputTypes.contains(n.type.lowercase()) &&
                n.visible && n.enabled && n.inViewport && !n.clipped && !n.obscured &&
                n.rect.width >= 40f && n.rect.height >= 16f
        }
        if (candidates.isEmpty()) return AuthPick(null, "NO_ACCOUNT_INPUT")

        val scored = candidates.map { n ->
            var score = 0
            val labelText = AuthTexts.compact(n.label + " " + n.text + " " + n.inputValue)
            if (accountWords.any { labelText.contains(it) }) score += 65
            if (verifyWords.any { labelText.contains(it) }) score -= 150
            if (n.inViewport) score += 45 else score -= 70

            var near = false
            if (pwd != null) {
                val dx = kotlin.math.abs(n.rect.centerX - pwd.rect.centerX)
                val dy = kotlin.math.abs(n.rect.centerY - pwd.rect.centerY)
                if (dx <= 60f && dy <= 260f) {
                    score += 25
                    near = true
                }
                val gapAbove = pwd.rect.y - (n.rect.y + n.rect.height)
                when {
                    gapAbove in 0f..160f -> score += 30
                    gapAbove in 160f..320f -> score += 15
                    n.rect.y >= pwd.rect.y + pwd.rect.height -> score -= 25
                }
                if (dx <= 48f) score += 15
            }
            Scored(n, score, near)
        }.sortedWith(
            compareByDescending<Scored> { it.score }
                .thenBy { if (pwd != null) kotlin.math.abs(it.node.rect.centerY - pwd.rect.centerY) else 0f }
                .thenBy { it.node.rect.y }
                .thenBy { it.node.id }
        )

        val top = scored.first()
        if (top.score < 40) return AuthPick(null, "ACCOUNT_LOW_SCORE:$top.score", candidates = scored.size)
        if (scored.size >= 2) {
            val second = scored[1]
            if (top.score - second.score < 10) {
                val clearlyNearer = top.nearPwd && !second.nearPwd
                if (!clearlyNearer) {
                    return AuthPick(null, "AMBIGUOUS_ACCOUNT", ambiguous = true, candidates = scored.size)
                }
            }
        }
        return AuthPick(top.node, "OK", candidates = scored.size)
    }

    // ---------- §5.3 登录按钮 ----------

    fun findLoginButton(snap: PageSnapshot, rules: Rules, pwd: PageNode? = findPasswordInput(snap).node): AuthPick {
        val submitWords = rules.login.submitButtons.map { AuthTexts.compact(it) }
        data class Scored(val node: PageNode, val score: Int)

        fun textMatches(t: String): Boolean =
            AuthTexts.LOGIN_SUBMIT.any { t == AuthTexts.compact(it) || t.contains(AuthTexts.compact(it)) } ||
                submitWords.any { it.isNotEmpty() && (t == it || t.contains(it)) }

        fun eligible(n: PageNode, loose: Boolean): Boolean {
            if (!n.visible || !n.enabled) return false
            if (!isClickableLike(n)) return false
            // 输入框本身不是提交按钮（仅 input[type=submit/button] 例外）；否则带 placeholder 的账号/密码框
            // 会混进候选池，导致严格池非空但全是 -1000 的输入框，从而永远不会回退到 loose 池
            if (n.editable && !(n.tag.equals("input", true) && (n.type.equals("submit", true) || n.type.equals("button", true)))) return false
            val t = AuthTexts.compact(textOf(n))
            if (t.isEmpty() || t.length > 14) return false
            if (!textMatches(t)) return false
            if (AuthTexts.isForbidden(textOf(n))) return false
            if (AuthTexts.SUBMIT_EXCLUDE.any { t.contains(it) }) return false
            if (AuthTexts.PASSWORD_TABS.any { t == AuthTexts.compact(it) }) return false
            if (pwd != null && n.rect.y + n.rect.height <= pwd.rect.y + 10f) return false
            // 密码框上方的“登录”页头/标题一律排除（文档 §5.3 干扰项）
            if (!loose) {
                if (!n.inViewport || n.clipped || n.obscured) return false
            }
            return true
        }

        fun scoreOf(n: PageNode): Int {
            var s = 0
            val tag = n.tag.lowercase()
            val type = n.type.lowercase()
            val cls = n.className
            when {
                tag == "input" && type == "submit" -> s += 60
                tag == "button" -> s += 55
                tag in customButtonTags || (cls.isNotBlank() && buttonClassPattern.containsMatchIn(cls)) -> s += 55
                n.role.equals("button", true) -> s += 30
            }
            if (pwd != null) {
                val dx = kotlin.math.abs(n.rect.centerX - pwd.rect.centerX)
                val dy = kotlin.math.abs(n.rect.centerY - pwd.rect.centerY)
                if (dx <= 48f && dy <= 320f) s += 30
                val below = n.rect.y >= pwd.rect.y + pwd.rect.height - 8f
                if (below) {
                    s += 20
                    if (n.rect.centerY - pwd.rect.centerY <= 320f) s += 15
                }
                if (dx <= 48f) s += 15
            }
            if (n.inViewport) s += 25
            if (n.rect.height > 120f) s -= 80
            if (cls.isNotBlank() && tabLikeClassPattern.containsMatchIn(cls)) s -= 20
            if (n.inBar) s -= 25
            // 文案必须与登录提交词有交集（或 equals 规则提交词）
            val t = AuthTexts.compact(textOf(n))
            val textOk = AuthTexts.LOGIN_SUBMIT.any { t == AuthTexts.compact(it) || t.contains(AuthTexts.compact(it)) } ||
                submitWords.any { it.isNotEmpty() && (t == it || t.contains(it)) }
            if (!textOk) return -1000
            return s
        }

        var pool = snap.nodes.filter { eligible(it, loose = false) }
        if (pool.isEmpty()) pool = snap.nodes.filter { eligible(it, loose = true) }
        if (pool.isEmpty()) return AuthPick(null, "NO_LOGIN_BUTTON")

        val scored = pool.map { Scored(it, scoreOf(it)) }
            .filter { it.score > -500 }
            .sortedWith(compareByDescending<Scored> { it.score }.thenBy { it.node.rect.y }.thenBy { it.node.id })
        if (scored.isEmpty()) return AuthPick(null, "NO_LOGIN_BUTTON")
        val top = scored.first()
        if (top.score < 30) return AuthPick(null, "LOGIN_BUTTON_LOW_SCORE:${top.score}", candidates = scored.size)
        if (scored.size >= 2 && top.score - scored[1].score < 8) {
            return AuthPick(null, "AMBIGUOUS_LOGIN_BUTTON", ambiguous = true, candidates = scored.size)
        }
        return AuthPick(top.node, "OK", candidates = scored.size)
    }

    // ---------- 密码登录标签 / 登录入口 / 我的 ----------

    fun findPasswordTab(snap: PageSnapshot): PageNode? {
        data class S(val n: PageNode, val score: Int)
        val cands = snap.nodes.filter { n ->
            n.visible && n.enabled && n.inViewport && !n.clipped && !n.obscured && !n.editable && !n.inDialog &&
                AuthTexts.PASSWORD_TABS.any { AuthTexts.compact(textOf(n)) == AuthTexts.compact(it) }
        }.map { n ->
            var sc = 0
            if (AuthTexts.PASSWORD_TABS.take(3).any { AuthTexts.compact(textOf(n)) == AuthTexts.compact(it) }) sc += 10
            if (isClickableLike(n)) sc += 5
            if (n.rect.centerY < viewportH(snap) * 0.55f) sc += 5
            S(n, sc)
        }.sortedWith(compareByDescending<S> { it.score }.thenBy { it.n.rect.y }.thenBy { it.n.id })
        return cands.firstOrNull()?.n
    }

    /** 页面上的“登录 / 立即登录 / 请登录”入口（未登录态或页头干扰项） */
    fun findLoginEntry(snap: PageSnapshot): PageNode? {
        val entryWords = listOf("登录", "登陆", "立即登录", "去登录", "请登录", "点击登录", "登录/注册", "登录注册", "请先登录")
        data class S(val n: PageNode, val score: Int)
        val vh = viewportH(snap)
        val cands = snap.nodes.filter { n ->
            if (!n.visible || !n.enabled || !n.inViewport || n.clipped || n.obscured || n.editable || n.inDialog) return@filter false
            val t = AuthTexts.compact(textOf(n))
            if (t.isEmpty() || t.length > 6) return@filter false
            if (AuthTexts.isForbidden(textOf(n))) return@filter false
            // 只认“登录 / 立即登录 / 请登录”这类纯入口文案，排除“退出登录 / 切换账号 / 登录其他账号”等
            if (t.contains("退出") || t.contains("注销") || t.contains("切换") || t.contains("注册") && !t.contains("登录")) return@filter false
            entryWords.any { t == AuthTexts.compact(it) } && isClickableLike(n)
        }.map { n ->
            var sc = 0
            if (isClickableLike(n)) sc += 10
            if (n.rect.centerY < vh * 0.45f) sc += 25
            if (n.inBar) sc += 5
            if (n.rect.centerY > vh * 0.85f) sc -= 20
            S(n, sc)
        }.sortedWith(compareByDescending<S> { it.score }.thenBy { it.n.rect.y }.thenBy { it.n.id })
        return cands.firstOrNull()?.takeIf { it.score >= 20 }?.n
    }

    /** 底部栏“我 / 我的” tab */
    fun findMeTab(snap: PageSnapshot): PageNode? = findBottomTab(snap, AuthTexts.ME_TABS)

    /** 底部栏通用 tab 识别（按规则自定义 mineTab 或其他 tab 文案） */
    fun findBottomTab(snap: PageSnapshot, words: List<String>): PageNode? {
        val vh = viewportH(snap)
        val compactWords = words.map { AuthTexts.compact(it) }.filter { it.isNotEmpty() }.ifEmpty { AuthTexts.ME_TABS }
        data class S(val n: PageNode, val score: Int)
        val cands = snap.nodes.filter { n ->
            n.visible && n.enabled && n.inViewport && !n.clipped && !n.obscured && !n.editable &&
                compactWords.any { AuthTexts.compact(textOf(n)) == it }
        }.map { n ->
            var sc = 0
            if (n.inBar) sc += 20
            if (n.rect.centerY > vh * 0.6f) sc += 20
            if (isClickableLike(n)) sc += 10
            if (AuthTexts.compact(textOf(n)) == "我的") sc += 5
            S(n, sc)
        }.sortedWith(compareByDescending<S> { it.score }.thenByDescending { it.n.rect.area }.thenBy { it.n.rect.y })
        val top = cands.firstOrNull() ?: return null
        if (top.score < 20) return null
        val second = cands.getOrNull(1)
        if (second != null && top.score - second.score < 8) {
            // 嵌套节点（外层按钮包含内层文字）视为同一目标，取外层更大的；rect 相同则是两个并列 tab
            val contains = rectContains(top.n.rect, second.n.rect) || rectContains(second.n.rect, top.n.rect)
            val areaDiff = kotlin.math.abs(top.n.rect.area - second.n.rect.area)
            if (contains && areaDiff > 1f) {
                return if (top.n.rect.area > second.n.rect.area) top.n else second.n
            }
            return null
        }
        return top.n
    }

    // ---------- §5.4 分层导航入口 ----------

    private fun safeLogoutWords(rules: Rules): List<String> {
        val fromRules = rules.logout.buttons.filter {
            val c = AuthTexts.compact(it)
            c.isNotEmpty() && c != "退出" && c != "注销" && !AuthTexts.isForbidden(it)
        }
        return (AuthTexts.PAGE_LOGOUT + fromRules).distinct()
    }

    fun findPageLogout(snap: PageSnapshot, rules: Rules): PageNode? {
        val words = safeLogoutWords(rules).map { AuthTexts.compact(it) }
        val vh = viewportH(snap)
        data class S(val n: PageNode, val score: Int)
        val cands = snap.nodes.filter { n ->
            if (!n.visible || !n.enabled || n.editable) return@filter false
            val raw = textOf(n)
            val t = AuthTexts.compact(raw)
            if (t.isEmpty() || t.length > 16) return@filter false
            if (t == "退出" || t == "注销") return@filter false
            if (AuthTexts.isForbidden(raw)) return@filter false
            val exact = words.any { w -> t == w }
            if (!exact && !words.any { w -> t.contains(w) }) return@filter false
            val clickable = isClickableLike(n)
            // 弹层内只接受可点击的精确退出按钮：既避免把弹层标题当按钮，也兼容整页被误判成弹层或确认弹层按钮
            if (n.inDialog && !(clickable && exact)) return@filter false
            // V1.07：真实站点退出按钮在视口内、可点击，但中心点被透明层/固定浮层盖住（obs=true）。
            // 仍返回该节点，由 AuthFlow 改用 DOM click() 直接触发，绕过遮挡物的触摸拦截。
            if (n.obscured && !(exact && clickable && n.inViewport && !n.clipped && !n.inBar)) return@filter false
            true
        }.map { n ->
            var sc = 0
            if (n.inViewport) sc += 20 else sc -= 30
            if (n.rect.centerY > vh * 0.15f && n.rect.centerY < vh * 0.92f) sc += 10
            if (isClickableLike(n)) sc += 10
            if (n.inBar) sc -= 10
            if (n.inDialog) sc -= 5
            if (n.obscured) sc -= 10
            S(n, sc)
        }.sortedWith(compareByDescending<S> { it.score }.thenByDescending { it.n.rect.y }.thenBy { it.n.id })
        val top = cands.firstOrNull() ?: return null
        return top.n.takeIf { top.score >= 20 }
    }

    /**
     * 不限是否在视口内，找出最像页面级“退出登录”的节点（用于先 scrollIntoView 直接定位）。
     * 仍然只接受退出白名单，绝不包含“更换帐号/切换账号”。
     */
    fun findLogoutTargetAnywhere(snap: PageSnapshot, rules: Rules): PageNode? {
        val words = safeLogoutWords(rules).map { AuthTexts.compact(it) }
        data class S(val n: PageNode, val exact: Boolean, val score: Int)
        val cands = snap.nodes.mapNotNull { n ->
            if (!n.visible || !n.enabled || n.editable || n.inBar) return@mapNotNull null
            val t = AuthTexts.compact(textOf(n))
            if (t.isEmpty() || t.length > 16) return@mapNotNull null
            if (t == "退出" || t == "注销") return@mapNotNull null
            if (AuthTexts.isForbidden(textOf(n))) return@mapNotNull null
            val exact = words.any { it == t }
            if (!exact && !words.any { t.contains(it) }) return@mapNotNull null
            if (n.inDialog && !(isClickableLike(n) && exact)) return@mapNotNull null
            var sc = 0
            if (exact) sc += 25
            if (isClickableLike(n)) sc += 15
            if (n.inViewport) sc += 5
            if (n.obscured) sc -= 3
            S(n, exact, sc)
        }.sortedWith(
            compareByDescending<S> { it.exact }.thenByDescending { it.score }
                .thenByDescending { it.n.rect.y }.thenBy { it.n.id }
        )
        return cands.firstOrNull()?.n
    }

    /** 分层导航候选：返回 kind（logout/switch/add/security/settings）或 NONE/AMBIGUOUS */
    fun findNavAction(snap: PageSnapshot, rules: Rules, visitedKinds: Set<String> = emptySet()): AuthPick {
        val vh = viewportH(snap)
        val logoutWords = safeLogoutWords(rules).map { AuthTexts.compact(it) }
        val switchWords = AuthTexts.SWITCH_ACCOUNT.map { AuthTexts.compact(it) }
        val addWords = AuthTexts.ADD_ACCOUNT.map { AuthTexts.compact(it) }
        val securityWords = AuthTexts.ACCOUNT_SECURITY.map { AuthTexts.compact(it) }
        val settingWords = (AuthTexts.SETTINGS + rules.settings.entryKeywords).map { AuthTexts.compact(it) }.filter { it.isNotEmpty() }

        fun kindOf(t: String): String? = when {
            logoutWords.any { w -> t == w || t.contains(w) } -> "logout"
            switchWords.any { w -> t == w || t.contains(w) } -> "switch"
            addWords.any { w -> t == w || t.contains(w) } -> "add"
            securityWords.any { w -> t == w || t.contains(w) } -> "security"
            settingWords.any { w -> w.length >= 2 && (t == w || (t.startsWith(w) && t.length <= w.length + 3)) } -> "settings"
            else -> null
        }

        data class S(val n: PageNode, val kind: String, val score: Int)

        val scored = snap.nodes.mapNotNull { n ->
            if (!n.visible || !n.enabled || n.editable || n.inDialog) return@mapNotNull null
            val raw = textOf(n)
            val t = AuthTexts.compact(raw)
            if (t.isEmpty() || t.length > 16) return@mapNotNull null
            if (t == "退出" || t == "注销") return@mapNotNull null
            if (AuthTexts.isForbidden(raw)) return@mapNotNull null
            val kind = kindOf(t) ?: return@mapNotNull null
            if (kind in visitedKinds) return@mapNotNull null
            var sc = 0
            if (n.inViewport) sc += 30 else sc -= 20
            val cy = n.rect.centerY
            if (cy > vh * 0.12f && cy < vh * 0.88f) sc += 10
            val tag = n.tag.lowercase()
            if (tag == "li" || tag == "a" || tag == "button" || n.role == "menuitem" || n.role == "menu" ||
                n.role == "button" || n.role == "row" || n.role == "cell" || n.role == "listitem" ||
                (n.className.isNotBlank() && navClassPattern.containsMatchIn(n.className))
            ) sc += 20
            if (n.inBar) sc -= 35
            if (n.className.isNotBlank() && navScoreClassPattern.containsMatchIn(n.className)) sc += 15
            // 低于 20 分的候选（如屏幕外/被折叠的“退出登录”）不算有效导航入口，避免挡住同页可用的“系统设置”
            if (sc < 20) return@mapNotNull null
            S(n, kind, sc)
        }

        for (kind in listOf("logout", "switch", "add", "security", "settings")) {
            val group = scored.filter { it.kind == kind }
                .sortedWith(compareByDescending<S> { it.score }.thenBy { it.n.rect.y }.thenBy { it.n.id })
            if (group.isEmpty()) continue
            val top = group.first()
            if (top.score < 20) return AuthPick(null, "NAV_LOW_SCORE:$kind", candidates = group.size)
            val second = group.getOrNull(1)
            if (second != null) {
                val contains = rectContains(second.n.rect, top.n.rect) || rectContains(top.n.rect, second.n.rect)
                val areaDiff = kotlin.math.abs(top.n.rect.area - second.n.rect.area)
                if (contains && areaDiff > 1f) {
                    // 同一按钮的内外层节点（外层 rect 更大）：取外层
                    val outer = if (top.n.rect.area > second.n.rect.area) top else second
                    return AuthPick(outer.n, kind, candidates = group.size)
                }
                if (top.score - second.score < 20) {
                    return AuthPick(null, "NAV_AMBIGUOUS:$kind", ambiguous = true, candidates = group.size)
                }
            }
            return AuthPick(top.n, kind, candidates = group.size)
        }
        return AuthPick(null, "NAV_NONE")
    }

    // ---------- §2.3 / §5.5 DOM 弹层确认（V1.11 多语言 + 结构兜底 + 失败诊断） ----------

    private val dialogConfirmWords = listOf(
        // 简中
        "确定", "确认", "确认退出", "确定退出", "好的", "是", "继续",
        // 繁中
        "確定", "確認", "確認退出", "確定退出", "好",
        // 英文
        "OK", "Ok", "ok", "Okay", "okay", "Confirm", "confirm", "Yes", "yes",
    ).map { AuthTexts.compact(it) }.toSet()

    /** 站点退出语境下的独立确认按钮词：仅确认弹层上下文允许，且排除背景页面级退出按钮 */
    private val dialogLogoutConfirmWords = listOf(
        "退出", "退出登录", "退出登陆", "退出当前账号", "退出当前帐号", "退出当前帐户", "退出当前账户",
    ).map { AuthTexts.compact(it) }.toSet()

    private val dialogCancelWords = listOf(
        "取消", "取消退出", "关闭", "關閉", "返回", "注销", "註銷", "注销账号", "注销帐号",
        "cancel", "close", "back", "no", "nope",
    ).map { AuthTexts.compact(it) }.toSet()

    private fun looksLikeModalMask(s: String): Boolean {
        val low = s.lowercase()
        return listOf("uni-mask", "modal", "dialog", "popup", "overlay", "mask").any { low.contains(it) }
    }

    private fun isDialogCancelText(raw: String): Boolean {
        val t = AuthTexts.compact(raw)
        if (t.isEmpty()) return false
        if (t == "否" || t == "不" || t == "no" || t == "nope" || t == "cancel" || t == "close" || t == "back") return true
        if (t.contains("取消") || t.contains("关闭") || t.contains("關閉") || t.contains("返回")) return true
        if (t.contains("注销") || t.contains("註銷")) return true
        return false
    }

    private fun isPageLogoutText(compactText: String): Boolean =
        AuthTexts.PAGE_LOGOUT.any { compactText == AuthTexts.compact(it) }

    /**
     * V1.11：判断当前快照是否处于「退出确认弹层」语境（不依赖确认按钮节点是否进入快照）。
     * 1）整页/节点文本出现明确的退出确认文案；或
     * 2）页面级退出登录按钮已被 uni-mask/模态遮罩遮挡，且页面同时存在取消 + 确认词。
     */
    fun isLogoutConfirmContext(snap: PageSnapshot): Boolean {
        val page = AuthTexts.compact(snap.pageText + " " + snap.nodes.joinToString(" ") { textOf(it) })
        if (page.isEmpty()) return false
        // 先剔除背景页面级「退出登录」按钮文本，避免「确定」按钮 + 背景「退出登录」拼接成“确定退出”误判无关弹窗
        val pageNoPageLogout = page.replace("退出登录", "").replace("退出登陆", "")
        val explicitStrong = listOf(
            "退出当前帐户", "退出当前账号", "退出当前帐号", "退出当前账户", "退出此帐号", "退出此账号",
            "退出账号？", "退出帐号？", "是否退出", "退出登录吗", "退出登陆吗", "要退出吗",
            "确定要退出", "确认要退出",
            "logoutcurrentaccount", "signoutcurrentaccount",
        ).map { AuthTexts.compact(it) }.any { it.isNotEmpty() && page.contains(it) }
        val explicitWeak = listOf("确认退出", "确定退出").any { pageNoPageLogout.contains(it) }
        if (explicitStrong || explicitWeak) return true
        val logoutObscuredByModal = snap.nodes.any { n ->
            val t = AuthTexts.compact(textOf(n))
            val isLogout = isPageLogoutText(t) || t.contains("退出登录") || t.contains("退出登陆")
            isLogout && n.obscured && looksLikeModalMask(n.obscuredBy)
        }
        if (!logoutObscuredByModal) return false
        val hasCancel = page.contains("取消") || page.contains("cancel") || page.contains("关闭") || page.contains("關閉")
        val hasConfirm = dialogConfirmWords.any { page.contains(it) } || dialogLogoutConfirmWords.any { page.contains(it) }
        return hasCancel && hasConfirm
    }

    /** 确认失败诊断：遮罩信息 + 页面文本片段 + 可见按钮/可点击候选（最多 20 个） */
    fun dialogFailureDiagnostic(snap: PageSnapshot): String {
        val mask = snap.nodes.filter { n ->
            looksLikeModalMask(n.className) || looksLikeModalMask(n.obscuredBy)
        }.take(3).joinToString(" ; ") { n ->
            "${n.tag}.${n.className.take(32)}[obs=${n.obscured},by=${n.obscuredBy.take(48)}]".take(110)
        }.ifEmpty { "无" }
        val cands = snap.nodes.filter { n ->
            val t = safeTextOf(n, 20)
            !n.editable && t.isNotBlank() && (isClickableLike(n) || n.inDialog || n.className.contains("modal", true) || n.className.contains("btn", true))
        }.take(20).joinToString(" | ") { n ->
            "「${safeTextOf(n, 16)}」[tag=${n.tag},cls=${n.className.take(30)},dlg=${n.inDialog},clip=${n.clipped},obs=${n.obscured},rect=${n.rect.x.toInt()},${n.rect.y.toInt()},${n.rect.width.toInt()}x${n.rect.height.toInt()}]"
        }.ifEmpty { "无" }
        return "弹层语境=${isLogoutConfirmContext(snap)} 遮罩=$mask 页面文本=${AuthTexts.compact(snap.pageText).take(120)} 候选=$cands"
    }

    fun dialogConfirmButton(snap: PageSnapshot, rules: Rules): AuthPick {
        // 弹层语境校验：弹层里必须出现“退出/切换/更换账号”等文案，避免误点更新提示等无关弹窗的“确定”
        val dialogText = AuthTexts.compact(snap.nodes.filter { it.inDialog }.joinToString(" ") { textOf(it) })
        val inDialogContextOk = listOf("退出", "切换", "更换帐号", "更换账号").any { dialogText.contains(it) }
        // V1.10/V1.11：真实站点 uni.showModal 的确认按钮可能未被标记 inDialog，或整页只通过 pageText 体现退出语境。
        // V1.11 将「弹窗语境」与「候选是否允许兜底」解耦：只要处于退出确认语境，非 inDialog 的独立确认词也可作为候选。
        val pageContext = isLogoutConfirmContext(snap)
        if (!inDialogContextOk && !pageContext) return AuthPick(null, "DIALOG_NOT_LOGOUT_CONTEXT")
        val words = (AuthTexts.CONFIRM_WORDS + rules.logout.buttons).map { AuthTexts.compact(it) }.filter { it.isNotEmpty() }.distinct()
        data class S(val n: PageNode, val score: Int, val structural: Boolean)
        val scored = snap.nodes.mapNotNull { n ->
            if (!n.visible || !n.enabled || n.editable) return@mapNotNull null
            val raw = textOf(n)
            val t = AuthTexts.compact(raw)
            if (t.isEmpty() || t.length > 18) return@mapNotNull null
            if (raw.trim().endsWith("?") || raw.trim().endsWith("？")) return@mapNotNull null
            if (isDialogCancelText(raw)) return@mapNotNull null
            if (AuthTexts.isForbidden(raw)) return@mapNotNull null
            // 确认弹层打开时，背景被遮罩的按钮（尤其是页面级退出登录）绝不作为确认候选
            if (!n.inDialog && n.obscured) return@mapNotNull null
            val exactConfirm = t in dialogConfirmWords
            val exactLogoutConfirm = t in dialogLogoutConfirmWords
            val primary = n.className.contains("primary", true) || n.className.contains("confirm", true)
            val inConfirmPool = exactConfirm || words.any { w -> w.length >= 2 && t == w }
            val containsConfirm = !inConfirmPool && t.length <= 12 && words.any { w ->
                (w == "确定" || w == "确认" || w == "確定" || w == "確認" || w == "确定退出" || w == "确认退出" || w == "確認退出" || w == "確定退出") && t.contains(w)
            }
            if (!n.inDialog) {
                // 页面级文本兜底只接受独立确认词；页面级「退出登录/退出帐号」等入口永远排除（走 DOM 弹层兜底）
                if (isPageLogoutText(t)) return@mapNotNull null
                val modalButtonClass = n.className.contains("modal", true) || n.className.contains("dialog", true) ||
                    n.className.contains("popup", true) || n.className.contains("primary", true)
                val allowed = inConfirmPool || containsConfirm || exactLogoutConfirm ||
                    (primary && pageContext && modalButtonClass)
                if (!allowed) return@mapNotNull null
            } else {
                // 弹层内结构兜底：未知文案的非取消可点击按钮也允许作为候选（分数低于确认词/主按钮）
                val allowed = inConfirmPool || containsConfirm || exactLogoutConfirm || primary || (isClickableLike(n) && t.length <= 12)
                if (!allowed) return@mapNotNull null
            }
            var sc = when {
                inConfirmPool || containsConfirm -> 100
                exactLogoutConfirm -> 80
                primary -> 65
                else -> 30
            }
            if (n.inDialog) sc += 25
            if (isClickableLike(n)) sc += 12
            if (n.inViewport) sc += 5
            if (n.clipped) sc -= 18
            if (n.obscured) sc -= 30
            if (!n.inDialog) sc -= 12
            val structural = !(inConfirmPool || containsConfirm || exactLogoutConfirm)
            S(n, sc, structural)
        }.sortedWith(
            compareByDescending<S> { it.score }
                .thenByDescending { it.n.rect.centerY }
                .thenByDescending { it.n.rect.centerX }
                .thenBy { it.n.id }
        )
        val top = scored.firstOrNull() ?: return AuthPick(null, "NO_DIALOG_CONFIRM")
        val reason = when {
            top.n.inDialog -> "OK"
            top.structural -> "OK_STRUCT"
            else -> "OK_TEXT_MODAL"
        }
        return AuthPick(top.n, reason, candidates = scored.size)
    }

    // ---------- §6 验证码 / 滑块 / 协议 / 短信 ----------

    fun challengeReason(snap: PageSnapshot, rules: Rules): String? {
        val visNodes = snap.nodes.filter { it.visible && it.inViewport && !it.clipped }
        val visText = AuthTexts.compact(visNodes.joinToString(" ") { textOf(it) })

        // 滑块 / 人机验证
        val sliderWords = listOf("滑块", "滑动验证", "拖动滑块", "向右滑动", "完成拼图", "请完成验证", "人机验证", "点击验证")
        sliderWords.firstOrNull { visText.contains(AuthTexts.compact(it)) }?.let { return "滑块验证:$it" }

        // 图形 / 短信验证码输入框（屏幕外隐藏表单不算）
        val codeNodes = visNodes.filter { n ->
            n.editable && !isPasswordNode(n) && AuthTexts.containsAny(textOf(n), listOf("验证码", "校验码", "动态码"))
        }
        if (codeNodes.isNotEmpty()) {
            val sms = AuthTexts.containsAny(visText, listOf("短信验证", "短信验证码", "发送验证码", "获取验证码", "短信安全验证"))
            return if (sms) "短信二次验证" else "图形验证码"
        }
        if (AuthTexts.containsAny(visText, listOf("短信验证", "短信安全验证"))) return "短信二次验证"

        // 未勾选协议
        val unchecked = visNodes.filter { it.tag.equals("input", true) && it.type.equals("checkbox", true) && !it.checked }
        if (unchecked.isNotEmpty()) {
            val agree = AuthTexts.containsAny(visText, listOf("同意", "已阅读", "请阅读")) &&
                AuthTexts.containsAny(visText, listOf("协议", "隐私政策", "用户协议"))
            if (agree) return "未勾选协议"
        }
        return null
    }

    fun loginErrorText(snap: PageSnapshot, rules: Rules): String? {
        val words = AuthTexts.LOGIN_ERROR_TEXTS.map { AuthTexts.compact(it) }.filter { it.isNotEmpty() }
        val vh = viewportH(snap)
        val nodes = snap.nodes.filter { it.visible && it.inViewport && !it.clipped && !it.inDialog && it.rect.centerY < vh * 0.9f }
        for (n in nodes) {
            val raw = textOf(n)
            if (raw.isEmpty() || raw.length > 60) continue
            val t = AuthTexts.compact(raw)
            if (words.any { t.contains(it) }) return raw
        }
        // v1.1.4：站点 toast 偶尔被快照节点过滤/遮挡时，页面正文末尾通常仍留有 toast 文案（uni-toast 追加在 body 末尾）。
        // 只检查末尾 160 字，避免把页面里的帮助文案误当登录报错。
        val tail = AuthTexts.compact(snap.pageText).takeLast(160)
        if (tail.isNotEmpty()) {
            val hit = words.filter { tail.contains(it) }.maxByOrNull { it.length }
            if (hit != null) return hit
        }
        return null
    }

    // ---------- 登录态判定（含文档兜底） ----------

    fun hasPasswordForm(snap: PageSnapshot): Boolean = findPasswordInput(snap).ok

    fun isLoggedIn(snap: PageSnapshot, rules: Rules): Boolean {
        if (findPasswordInput(snap).ok) return false
        val nodeText = AuthTexts.compact(snap.nodes.filter { it.visible && it.inViewport && !it.clipped && !it.inDialog }.joinToString(" ") { textOf(it) })
        val page = AuthTexts.compact(snap.pageText + " " + nodeText)
        // 实测站点：未登录的“我的”页头部是“请登录”，但菜单里同时有“系统设置”，
        // 所以先看未登录提示与页头登录入口，命中即判未登录。
        if (AuthTexts.LOGGED_OUT_HINTS.any { page.contains(AuthTexts.compact(it)) }) return false
        if (findLoginEntry(snap) != null) return false
        if (rules.login.successMarkers.any { m -> val c = AuthTexts.compact(m); c.isNotEmpty() && page.contains(c) }) return true
        if (findPageLogout(snap, rules) != null) return true
        return false
    }

    fun isLoggedOut(snap: PageSnapshot, rules: Rules): Boolean {
        if (isLoggedIn(snap, rules)) return false
        if (isLoggedOutStrong(snap, rules)) return true
        // 兜底：退出登录消失 + 仍在带“我/我的”的页面 + 不再出现请登录/登录入口 → 视为已退出
        if (findMeTab(snap) != null && findPageLogout(snap, rules) == null) return true
        return false
    }

    /** 强未登录判据：页面本身明确处于未登录态（不含“无退出按钮 + 有我的 tab”弱兜底，避免非我的页误判） */
    fun isLoggedOutStrong(snap: PageSnapshot, rules: Rules): Boolean {
        if (isLoggedIn(snap, rules)) return false
        if (findPasswordInput(snap).ok) return true
        val page = AuthTexts.compact(snap.pageText + " " + snap.nodes.filter { it.visible && it.inViewport }.joinToString(" ") { textOf(it) })
        if (AuthTexts.LOGGED_OUT_HINTS.any { page.contains(AuthTexts.compact(it)) }) return true
        if (rules.logout.loggedOutMarkers.any { val c = AuthTexts.compact(it); c.isNotEmpty() && page.contains(c) }) return true
        if (findLoginEntry(snap) != null) return true
        return false
    }
}