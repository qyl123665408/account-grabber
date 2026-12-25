package com.qyl.accountgrabber.flow

import com.qyl.accountgrabber.model.DialogAutoConfirm
import com.qyl.accountgrabber.model.ModalConfirmResult
import com.qyl.accountgrabber.model.PageGateway
import com.qyl.accountgrabber.model.PageNode
import com.qyl.accountgrabber.model.PageSnapshot
import com.qyl.accountgrabber.model.Rules
import com.qyl.accountgrabber.model.SystemTimeSource
import com.qyl.accountgrabber.model.TimeSource
import com.qyl.accountgrabber.recognition.AuthRecognizer
import com.qyl.accountgrabber.recognition.AuthTexts
import com.qyl.accountgrabber.recognition.PopupRecognizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** 登录/退出流程的可读失败（由 ClaimFlow 转成 StepFailure） */
class AuthException(message: String) : Exception(message)

/**
 * 通用登录 / 退出 / 切换助手（照《登录与账号切换通用适配参考》状态机）：
 * - login：等待登录表单（必要时点登录入口 / 密码登录标签）→ 填表 → 点登录 → 轮询核对结果；
 *   遇到验证码 / 滑块 / 未勾选协议 / 短信二次验证直接停止并给出可读原因。
 * - logoutOrSwitch：开启 JS confirm 自动确认（仅退出/切换语境，结束即恢复 OFF）→ 页面级退出按钮
 *   → DOM 弹层确认 → 我的 tab / 分层导航（最多 4 层，记录已点类别）→ 滚到底部 → 回退兜底 → 轮询重试。
 */
class AuthFlow(
    private val gateway: PageGateway,
    private val rules: Rules,
    private val time: TimeSource = SystemTimeSource,
    private val pause: suspend (Long) -> Unit = { delay(it) },
    private val log: suspend (String, String) -> Unit = { _, _ -> },
) {

    private val pollMs = 600L

    // ---------------- 登录 ----------------

    /**
     * 用给定账号/密码登录并确认已登录。
     * 每次调用最多提交一次：提交后只轮询结果，绝不再填表/重复提交（真实站点成功后会先在登录页停留约 2 秒再 switchTab）。
     * @param storedLoginCheck 提交后本地登录态兜底探测（站点已写入 userInfo 但页面无登录后标志时用；仅在页面已无密码框时检查）
     * @param onBeforeSubmit 真正点击登录提交按钮成功之后回调（用于标记 loginAttempted）
     * @throws AuthException 表单缺失/不唯一、填写失败、验证码/协议拦截、登录报错或超时
     */
    suspend fun login(
        account: String,
        password: String,
        timeoutMs: Long,
        storedLoginCheck: suspend () -> Boolean = { false },
        onBeforeSubmit: () -> Unit = {},
    ) {
        val deadline = time.now() + timeoutMs.coerceAtLeast(3000)
        var submitted = false
        var entryClicked = 0
        var tabClicked = false
        var submittedAt = 0L

        while (true) {
            val snap = snapshotOrNull()
            if (snap == null) {
                if (time.now() >= deadline) throw AuthException("页面快照获取失败，无法登录")
                pause(pollMs)
                continue
            }

            // 1) 已确认登录成功
            if (AuthRecognizer.isLoggedIn(snap, rules)) {
                log("LOGIN_ASSIST", "已确认登录成功（页面出现登录后标志）")
                return
            }

            // 1.5) 页面出现登录报错文案（如“账号或密码错误”）→ 立即停止，不再重复提交
            AuthRecognizer.loginErrorText(snap, rules)?.let { throw AuthException("登录失败：$it") }

            // 2) 验证码 / 滑块 / 协议拦截
            AuthRecognizer.challengeReason(snap, rules)?.let { reason ->
                throw AuthException("登录页出现人机校验/协议拦截（$reason），已停止自动登录")
            }

            val pwdPick = AuthRecognizer.findPasswordInput(snap)
            val hasPasswordFormNode = snap.nodes.any {
                it.visible && it.tag.equals("input", ignoreCase = true) && it.type.equals("password", ignoreCase = true)
            }

            if (submitted) {
                // 已提交：只轮询核对结果，绝不再填表/重复提交。
                // 真实站点登录成功后仍会留在登录页约 2 秒（toast 淡出后密码框短暂重新可见）；
                // 此时若重复提交，第二次填表/点击会在站点切到 user/index 后落到新页面的同号节点，实测误点了底部“动漫”tab。
                // 本地登录态兜底：页面已完全离开登录表单（无密码框节点）但无「退出登录」等标志时，以本地 userInfo 判定成功。
                if (!hasPasswordFormNode && storedLoginCheck()) {
                    log("LOGIN_ASSIST", "已通过本地登录态确认登录成功（当前页=${snap.title}）")
                    return
                }
                if (time.now() >= deadline) throw AuthException("点击登录后未确认登录成功（超时）")
                pause(pollMs)
                continue
            }

            if (pwdPick.ok) {
                // 3) 表单就绪：填表并提交
                val pwd = pwdPick.node!!
                // 先确认账号框与登录按钮都唯一，再开始填写（歧义时“已停止自动填写”，不留半填状态）
                val accPick = AuthRecognizer.findAccountInput(snap, rules, pwd)
                if (accPick.ambiguous) throw AuthException("账号输入框不唯一（${accPick.reason}），无法确定填写目标")
                val acc = accPick.node ?: throw AuthException("未找到账号输入框（${accPick.reason}）")
                val preBtn = AuthRecognizer.findLoginButton(snap, rules, pwd)
                if (preBtn.ambiguous) throw AuthException("登录按钮不唯一（${preBtn.reason}），已停止自动填写")
                preBtn.node ?: throw AuthException("未找到登录按钮（${preBtn.reason}），已停止自动填写")
                if (!gateway.typeInto(acc.id, account)) throw AuthException("填写账号失败（输入框失效或值未写入）")
                if (!gateway.typeInto(pwd.id, password)) throw AuthException("填写密码失败（输入框失效或值未写入）")

                // 填写后必须用同一次新快照里的密码框与按钮：页面若已切换，不再回退使用旧快照按钮节点
                val snap2 = snapshotOrNull() ?: snap
                val pwd2Pick = AuthRecognizer.findPasswordInput(snap2)
                if (!pwd2Pick.ok) {
                    log("LOGIN_ASSIST", "填写后登录表单已消失（页面可能已切换），改为核对登录结果")
                    continue
                }
                val pwd2 = pwd2Pick.node!!
                val btnPick = AuthRecognizer.findLoginButton(snap2, rules, pwd2)
                if (btnPick.ambiguous) throw AuthException("登录按钮不唯一（${btnPick.reason}），已停止自动填写")
                val btn = btnPick.node
                if (btn == null) {
                    log("LOGIN_ASSIST", "填写后未找到登录按钮（页面可能已切换），改为核对登录结果")
                    continue
                }
                AuthRecognizer.loginErrorText(snap2, rules)?.let { throw AuthException("登录失败：$it") }
                if (!tap(btn.id)) {
                    // 快照与点击之间页面切换/重绘导致节点失效：回到主循环重新快照，若已登录直接确认成功
                    log("LOGIN_ASSIST", "点击登录按钮时节点已失效，重新核对页面")
                    pause(200)
                    continue
                }
                onBeforeSubmit()
                submitted = true
                submittedAt = time.now()
                log("LOGIN_ASSIST", "已提交登录（账号=${mask(account)}），等待结果")
                pause(300)
                continue
            }

            if (pwdPick.ambiguous) throw AuthException("密码输入框不唯一（${pwdPick.reason}），无法确定登录表单")

            // 4) 页面没有密码框：先尝试点“密码登录”标签，再尝试“登录/立即登录”入口
            if (!tabClicked) {
                val tab = AuthRecognizer.findPasswordTab(snap)
                if (tab != null) {
                    tabClicked = true
                    if (tap(tab.id)) {
                        log("LOGIN_ASSIST", "点击密码登录标签")
                        waitFor(1800) { s -> AuthRecognizer.hasPasswordForm(s) }
                        continue
                    }
                }
                tabClicked = true
            }
            if (entryClicked == 0) {
                val entry = AuthRecognizer.findLoginEntry(snap)
                if (entry != null) {
                    entryClicked = 1
                    if (tap(entry.id)) {
                        log("LOGIN_ASSIST", "点击登录入口")
                        waitFor(2500) { s -> AuthRecognizer.hasPasswordForm(s) }
                        continue
                    }
                }
                entryClicked = 1
            }

            // 5) 空结果：0.5–0.6s 轮询重试，直到超时
            if (time.now() >= deadline) throw AuthException("未找到登录表单（密码输入框）")
            pause(pollMs)
        }
    }

    // ---------------- 退出 / 切换到登录页 ----------------

    /**
     * 确保当前页面进入未登录态：按文档状态机执行退出/切换，失败抛 AuthException。
     * @param maxNavDepth 分层导航最多下钻层数（默认 4）
     * @return true 表示已确认未登录
     */
    suspend fun logoutOrSwitch(timeoutMs: Long, maxNavDepth: Int = 4): Boolean {
        if (timeoutMs <= 0) return false
        val deadline = time.now() + timeoutMs.coerceAtLeast(2000)
        val visited = mutableSetOf<String>()
        val scrollAttempts = mutableMapOf<String, Int>()
        var navDepth = 0
        var backCount = 0
        var policySet = false
        try {
            policySet = gateway.setDialogAutoConfirm(DialogAutoConfirm.LOGOUT_SWITCH)
            if (policySet) log("LOGOUT_ASSIST", "已开启 JS confirm 退出语境自动确认")

            while (true) {
                val snap = snapshotOrNull()
                if (snap == null) {
                    if (time.now() >= deadline) throw AuthException("页面快照获取失败，无法退出/切换账号")
                    pause(pollMs)
                    continue
                }

                // 1) 已确认未登录
                if (AuthRecognizer.isLoggedOut(snap, rules)) {
                    log("LOGOUT_ASSIST", "已确认进入未登录态")
                    return true
                }

                // 2) DOM 弹层已出现：优先点弹层内的确认按钮
                if (snap.nodes.any { it.inDialog }) {
                    val confirm = AuthRecognizer.dialogConfirmButton(snap, rules)
                    val confirmNode = confirm.node
                    if (confirmNode != null) {
                        log("LOGOUT_ASSIST", "点击弹层确认：${AuthRecognizer.safeTextOf(confirmNode)}")
                        tap(confirmNode.id)
                        if (waitFor(1500) { s -> AuthRecognizer.isLoggedOut(s, rules) } != null) return true
                        continue
                    }
                }

                // 3) 页面级“退出登录”按钮（白名单，非弹层）
                val pageLogout = AuthRecognizer.findPageLogout(snap, rules)
                if (pageLogout != null) {
                    log("LOGOUT_ASSIST", "点击页面级退出入口：${AuthRecognizer.safeTextOf(pageLogout)}")
                    tap(pageLogout.id)
                    val after = waitFor(2000) { s ->
                        AuthRecognizer.isLoggedOut(s, rules) || s.nodes.any { it.inDialog }
                    }
                    if (after != null && AuthRecognizer.isLoggedOut(after, rules)) return true
                    continue
                }

                // 4) 已经是登录表单页 → 视为未登录
                if (AuthRecognizer.hasPasswordForm(snap)) return true

                val sig = signature(snap)
                // 5) v1.1.2：先滚动当前页到底部找页面级「退出登录 / 切换账号」入口；
                //    真实站点退出按钮常藏在「我的」页长列表底部，不能没滚到就先点「系统设置」。
                val scrollTries = scrollAttempts[sig] ?: 0
                if (scrollTries < 1) {
                    scrollAttempts[sig] = scrollTries + 1
                    if (gateway.scrollToBottom()) {
                        log("LOGOUT_ASSIST", "先滚动当前页到底部查找退出入口（第 ${scrollTries + 1} 次）")
                        waitFor(900) { s -> AuthRecognizer.findPageLogout(s, rules) != null || s.nodes.any { it.inDialog } }
                        continue
                    }
                }

                // 6) 分层导航：退出登录 > 切换账号 > 添加账号 > 账号与安全/账号管理 > 系统设置/设置
                if (navDepth < maxNavDepth) {
                    val nav = AuthRecognizer.findNavAction(snap, rules, visited)
                    val navNode = nav.node
                    if (navNode != null) {
                        val kind = nav.reason
                        visited += kind
                        navDepth++
                        log("LOGOUT_ASSIST", "分层导航[$navDepth/$maxNavDepth] 点击[$kind]：${AuthRecognizer.safeTextOf(navNode)}")
                        val before = signature(snap)
                        tap(navNode.id)
                        waitFor(1500) { s -> signature(s) != before || AuthRecognizer.hasPasswordForm(s) || s.nodes.any { it.inDialog } }
                        continue
                    }
                }

                // 7) 页面底部懒加载：每个页面（按签名区分）最多滚 3 轮，兼容内层滚动容器与分批加载
                val laterScrollTries = scrollAttempts[sig] ?: 0
                if (laterScrollTries < 3) {
                    scrollAttempts[sig] = laterScrollTries + 1
                    if (gateway.scrollToBottom()) {
                        log("LOGOUT_ASSIST", "已滚动页面到底部查找退出入口（第 ${laterScrollTries + 1} 次）")
                        waitFor(900) { s -> AuthRecognizer.findPageLogout(s, rules) != null || s.nodes.any { it.inDialog } }
                        continue
                    }
                }

                // 8) 点“我 / 我的” tab 进入个人中心
                if ("me" !in visited) {
                    val me = AuthRecognizer.findMeTab(snap)
                    if (me != null) {
                        visited += "me"
                        navDepth++
                        log("LOGOUT_ASSIST", "点击“我的”导航进入个人中心")
                        val before = signature(snap)
                        tap(me.id)
                        waitFor(1200) { s -> signature(s) != before }
                        continue
                    }
                }

                // 9) 同站历史回退（最多 2 次）
                if (backCount < 2) {
                    val host = hostOf(snap.finalUrl)
                    if (host.isNotEmpty() && gateway.goBack()) {
                        backCount++
                        log("LOGOUT_ASSIST", "未发现退出/切换入口，同站回退第 $backCount 次")
                        waitFor(1000) { s -> hostOf(s.finalUrl) == host && (signature(s) != signature(snap) || AuthRecognizer.hasPasswordForm(s)) }
                        continue
                    }
                }

                // 10) 空结果：轮询重试直到超时
                if (time.now() >= deadline) {
                    throw AuthException("未找到退出登录或切换账号入口（已尝试页面按钮、我的/设置导航、滚动与回退）")
                }
                pause(pollMs)
            }
        } finally {
            if (policySet) {
                try {
                    gateway.setDialogAutoConfirm(DialogAutoConfirm.OFF)
                } catch (_: Throwable) {
                }
            }
        }
    }

    // ---------------- 计划书 1.02：领取流程专用退出（我的 → 退出登录，不用“更换帐号”） ----------------

    /**
     * 改密成功后立即退出：只走「我的 → 滚动到底部 → 页面级退出登录」，不使用“更换帐号/切换账号”。
     * 二级页（系统设置/修改账户密码）没有底部导航时，按 normalizeBeforeLogout 用历史回退归一化到「我的」页。
     * JS confirm 自动确认仅退出语境开启，结束恢复 OFF。
     */
    suspend fun logoutForClaim(timeoutMs: Long, normalizeBeforeLogout: Boolean = true): Boolean {
        if (timeoutMs <= 0) return false
        val deadline = time.now() + timeoutMs.coerceAtLeast(2000)
        val scrollAttempts = mutableMapOf<String, Int>()
        val nodeScrollAttempts = mutableMapOf<String, Int>()
        val domClickAttempts = mutableMapOf<String, Int>()
        val confirmClickAttempts = mutableMapOf<String, Int>()
        val meClickedSigs = mutableSetOf<String>()
        var backCount = 0
        var policySet = false
        var lastLogoutClickAt = -1L
        var domModalConfirmAttempts = 0
        var lastDomConfirm: ModalConfirmResult? = null
        try {
            policySet = gateway.setDialogAutoConfirm(DialogAutoConfirm.LOGOUT_SWITCH)
            if (policySet) log("CLAIM_LOGOUT", "已开启 JS confirm 退出语境自动确认（仅退出）")
            while (true) {
                val snap = snapshotOrNull()
                if (snap == null) {
                    if (time.now() >= deadline) throw AuthException("页面快照获取失败，无法退出登录")
                    pause(pollMs)
                    continue
                }
                // 1) 已确认未登录：循环入口只认强未登录判据，避免在“详情页/书架页无退出按钮但带我的 tab”时
                //    被弱兜底误判为已退出（v1.1.0 每日任务从详情页进入退出流程）；点击退出后的 waitFor 仍保留弱兜底
                if (AuthRecognizer.isLoggedOutStrong(snap, rules)) {
                    log("CLAIM_LOGOUT", "已确认退出登录成功（进入未登录态）")
                    return true
                }
                // 2) 退出确认弹层优先于 deadline 检查：真实站点点击「退出登录」后出现
                //    「退出当前帐户？ 取消 确定」uni.showModal 遮罩；即使弹层在截止前一刻才出现也要点确认。
                //    V1.10：兼容 uni.showModal 节点未被 inDialog 标记的情况（按整页确认语境 + 独立确认词兜底）。
                //    V1.11：弹层语境成立但快照未识别到确认按钮（离屏 WebView opacity:0 被过滤/多语言/裁剪）时，
                //    绝不继续点遮罩后的背景「退出登录」，改走 Worker DOM 级弹层确认兜底（绕过 styleVisible/opacity）。
                val confirmPick = AuthRecognizer.dialogConfirmButton(snap, rules)
                val confirmNode = confirmPick.node
                val modalContext = AuthRecognizer.isLogoutConfirmContext(snap)
                if (confirmNode != null) {
                    val key = "${signature(snap)}#${confirmNode.id}"
                    val tries = confirmClickAttempts[key] ?: 0
                    if (tries >= 2) {
                        throw AuthException(
                            "退出确认弹窗已出现，但连续两次点击确认按钮无效（确认按钮=${AuthRecognizer.safeTextOf(confirmNode)}," +
                                " id=${confirmNode.id}, inDialog=${confirmNode.inDialog}, reason=${confirmPick.reason}, " +
                                "page=${snap.title} url=${snap.finalUrl}）${logoutDiag(snap, rules)}"
                        )
                    }
                    confirmClickAttempts[key] = tries + 1
                    lastLogoutClickAt = time.now()
                    log(
                        "CLAIM_LOGOUT",
                        "检测到退出确认弹层（reason=${confirmPick.reason}, inDialog=${confirmNode.inDialog}），" +
                            "点击确认：${AuthRecognizer.safeTextOf(confirmNode)}（第 ${tries + 1} 次${if (tries == 0) "" else "，DOM click"}）",
                    )
                    if (tries == 0) {
                        tap(confirmNode.id)
                    } else {
                        try {
                            gateway.tapNode(confirmNode.id, fallbackClick = true)
                        } catch (c: CancellationException) {
                            throw c
                        } catch (_: Throwable) {
                        }
                    }
                    val after = waitFor(1800) { s ->
                        AuthRecognizer.isLoggedOut(s, rules) || !AuthRecognizer.isLogoutConfirmContext(s)
                    }
                    if (after != null && AuthRecognizer.isLoggedOut(after, rules)) return true
                    if (after != null && !AuthRecognizer.isLogoutConfirmContext(after)) {
                        // 确认框已关闭：给退出请求/页面跳转一点时间，避免立刻又重复点退出入口
                        if (waitFor(2500) { s -> AuthRecognizer.isLoggedOut(s, rules) } != null) return true
                        log("CLAIM_LOGOUT", "退出确认弹层已关闭，但页面仍未进入未登录态，继续复查")
                    }
                    continue
                }
                if (modalContext) {
                    if (domModalConfirmAttempts >= 2) {
                        val last = lastDomConfirm
                        throw AuthException(
                            "退出确认弹窗已出现，但连续两次 DOM 级确认点击无效（lastClicked=${last?.clicked}, " +
                                "text=${last?.text.orEmpty()}, cls=${last?.className.orEmpty().take(48)}, reason=${last?.reason.orEmpty()}, " +
                                "page=${snap.title} url=${snap.finalUrl}）${logoutDiag(snap, rules)}"
                        )
                    }
                    domModalConfirmAttempts += 1
                    lastLogoutClickAt = time.now()
                    log(
                        "CLAIM_LOGOUT",
                        "确认弹层已出现但快照未识别到确认按钮（context=true, reason=${confirmPick.reason}），" +
                            "调用 DOM 级弹层确认兜底（第 $domModalConfirmAttempts 次）",
                    )
                    val res: ModalConfirmResult = try {
                        gateway.clickModalConfirm()
                    } catch (c: CancellationException) {
                        throw c
                    } catch (t: Throwable) {
                        ModalConfirmResult(reason = "EX:${t.message ?: t.javaClass.simpleName}".take(120))
                    }
                    lastDomConfirm = res
                    log(
                        "CLAIM_LOGOUT",
                        "DOM 弹层确认结果：found=${res.found}, clicked=${res.clicked}, text=${res.text}, tag=${res.tag}, " +
                            "cls=${res.className.take(48)}, container=${res.container}, reason=${res.reason}, " +
                            "candidates=${res.candidates.joinToString(" | ").ifEmpty { "无" }}",
                    )
                    if (!res.clicked) {
                        if (domModalConfirmAttempts >= 2) {
                            throw AuthException(
                                "退出确认弹窗已出现，但 DOM 级确认按钮未找到/无法点击（reason=${res.reason}, found=${res.found}, " +
                                    "candidates=${res.candidates.joinToString(" | ").ifEmpty { "无" }}, " +
                                    "page=${snap.title} url=${snap.finalUrl}）${logoutDiag(snap, rules)}"
                            )
                        }
                        pause(400)
                        continue
                    }
                    val after = waitFor(1800) { s ->
                        AuthRecognizer.isLoggedOut(s, rules) || !AuthRecognizer.isLogoutConfirmContext(s)
                    }
                    if (after != null && AuthRecognizer.isLoggedOut(after, rules)) return true
                    if (after != null && !AuthRecognizer.isLogoutConfirmContext(after)) {
                        if (waitFor(2500) { s -> AuthRecognizer.isLoggedOut(s, rules) } != null) return true
                        log("CLAIM_LOGOUT", "DOM 级确认已点击且弹层消失，但页面仍未进入未登录态，继续复查")
                    }
                    continue
                }
                // 2b) 非确认框浮层（如历史回退后注册成功弹窗重新显示）会遮住退出按钮：先点小叉关闭
                if (snap.nodes.any { it.inDialog }) {
                    val close = PopupRecognizer.closeCandidates(snap, rules).firstOrNull()
                    if (close != null) {
                        log("CLAIM_LOGOUT", "退出前关闭遮挡浮层：${close.strategy}(id=${close.node.id},score=${close.score})")
                        tap(close.node.id)
                        waitFor(1500) { s -> s.nodes.none { it.inDialog } }
                        continue
                    }
                }
                if (time.now() >= deadline) {
                    throw AuthException(
                        "未找到页面级「退出登录」入口（已尝试我的页滚动与子页回退，不点更换帐号）" +
                            "page=${snap.title} url=${snap.finalUrl}${logoutDiag(snap, rules)}"
                    )
                }
                // 3) 页面级“退出登录”入口（白名单，不点“更换帐号”）
                val pageLogout = AuthRecognizer.findPageLogout(snap, rules)
                if (pageLogout != null) {
                    // 同一个退出入口在导航提交前不连续点击：每次点击都会提交一次 POST，
                    // 迟到的重复退出请求会把随后自动登录的新会话再次登出
                    val now = time.now()
                    if (lastLogoutClickAt >= 0 && now - lastLogoutClickAt < 1200) {
                        pause(pollMs)
                        continue
                    }
                    if (pageLogout.obscured) {
                        // V1.07：真实站点退出按钮在视口内、可点击，但中心点被透明层/固定浮层盖住（obs=true），
                        // 坐标触摸会落到遮挡层上；改用 JS DOM click() 直接触发按钮的 click 监听（事件仍会冒泡到父容器）。
                        val key = "${signature(snap)}#${pageLogout.id}"
                        val domTries = domClickAttempts[key] ?: 0
                        if (domTries < 2) {
                            domClickAttempts[key] = domTries + 1
                            lastLogoutClickAt = now
                            log(
                                "CLAIM_LOGOUT",
                                "退出入口在视口内但被遮挡（遮挡物=${pageLogout.obscuredBy.ifEmpty { "未知" }}），改用 DOM 点击：${AuthRecognizer.safeTextOf(pageLogout)}（第 ${domTries + 1} 次）",
                            )
                            val clicked = try {
                                gateway.tapNode(pageLogout.id, fallbackClick = true)
                            } catch (c: CancellationException) {
                                throw c
                            } catch (_: Throwable) {
                                null
                            }
                            if (clicked?.ok != true) {
                                log("CLAIM_LOGOUT", "DOM 点击未执行：${clicked?.error ?: "null"}")
                            }
                            val after = waitFor(3000) { s ->
                                AuthRecognizer.isLoggedOut(s, rules) ||
                                    AuthRecognizer.dialogConfirmButton(s, rules).node != null ||
                                    AuthRecognizer.isLogoutConfirmContext(s)
                            }
                            if (after != null && AuthRecognizer.isLoggedOut(after, rules)) return true
                            if (after != null && (AuthRecognizer.dialogConfirmButton(after, rules).node != null || AuthRecognizer.isLogoutConfirmContext(after))) continue
                            pause(600)
                            continue
                        }
                        // 两次 DOM 点击仍未确认退出 → 继续走下面的滚动/兜底，最终超时会带遮挡物诊断
                    } else {
                        log("CLAIM_LOGOUT", "点击页面级退出入口：${AuthRecognizer.safeTextOf(pageLogout)}")
                        lastLogoutClickAt = now
                        tap(pageLogout.id)
                        val after = waitFor(2500) { s ->
                            AuthRecognizer.isLoggedOut(s, rules) ||
                                AuthRecognizer.dialogConfirmButton(s, rules).node != null ||
                                AuthRecognizer.isLogoutConfirmContext(s)
                        }
                        if (after != null && AuthRecognizer.isLoggedOut(after, rules)) return true
                        if (after != null && (AuthRecognizer.dialogConfirmButton(after, rules).node != null || AuthRecognizer.isLogoutConfirmContext(after))) continue
                        // 未确认退出时给页面留出提交/跳转时间，再重新取快照判断
                        pause(600)
                        continue
                    }
                }
                val sig = signature(snap)
                val meTab = AuthRecognizer.findMeTab(snap)
                // 4) 归一化：系统设置/修改账户密码等子页没有底部导航 → 历史回退到「我的」页
                if (normalizeBeforeLogout && meTab == null && backCount < 4) {
                    val host = hostOf(snap.finalUrl)
                    if (gateway.goBack()) {
                        backCount++
                        log("CLAIM_LOGOUT", "退出归一化：页面无底部导航，回退第 $backCount 次回到「我的」页")
                        waitFor(1800) { s ->
                            hostOf(s.finalUrl) != host || signature(s) != sig || AuthRecognizer.findMeTab(s) != null
                        }
                        continue
                    }
                    val backCtl = findBackControl(snap)
                    if (backCtl != null) {
                        backCount++
                        log("CLAIM_LOGOUT", "退出归一化：点击页面返回控件（$backCount）")
                        tap(backCtl.id)
                        waitFor(1500) { s -> signature(s) != sig }
                        continue
                    }
                }
                // 5) 首页/漫画页等非「我的」页：先点底部「我的」进入个人页，再在个人页向下滚动
                if (meTab != null && !looksLikeMinePage(snap) && sig !in meClickedSigs) {
                    meClickedSigs += sig
                    log("CLAIM_LOGOUT", "点击底部「我的」进入个人页")
                    val before = signature(snap)
                    tap(meTab.id)
                    waitFor(1500) { s -> signature(s) != before || AuthRecognizer.findPageLogout(s, rules) != null }
                    continue
                }
                // 6a) 直接定位 DOM 里的退出登录节点，用浏览器原生 scrollIntoView 滚进视口：
                //     真实站点可能是多层嵌套滚动容器（uni-scroll-view / 内部 div / 固定底栏），
                //     与其猜哪个容器在滚，不如把退出按钮本身滚进视口。
                val remoteLogout = AuthRecognizer.findLogoutTargetAnywhere(snap, rules)
                if (remoteLogout != null) {
                    val key = "$sig#${remoteLogout.id}"
                    val nodeTries = nodeScrollAttempts[key] ?: 0
                    if (nodeTries < 2) {
                        nodeScrollAttempts[key] = nodeTries + 1
                        if (gateway.scrollNodeIntoView(remoteLogout.id)) {
                            log(
                                "CLAIM_LOGOUT",
                                "已定位并滚动到「${AuthRecognizer.safeTextOf(remoteLogout)}」入口（第 ${nodeTries + 1} 次）",
                            )
                            waitFor(900) { s -> AuthRecognizer.findPageLogout(s, rules) != null }
                            continue
                        }
                    }
                }
                // 6b) 兜底：页面还没渲染出退出入口（懒加载）→ 滚到底触发加载，每页最多 3 轮。
                //     注意只等“找到退出入口”，不能把任意 inDialog 当完成条件，否则整页误判弹层时会空转。
                val scrollTries = scrollAttempts[sig] ?: 0
                if (scrollTries < 3) {
                    scrollAttempts[sig] = scrollTries + 1
                    if (gateway.scrollToBottom()) {
                        log("CLAIM_LOGOUT", "已滚动页面到底部查找「退出登录」入口（第 ${scrollTries + 1} 次）")
                        waitFor(900) { s -> AuthRecognizer.findPageLogout(s, rules) != null }
                        continue
                    }
                }
                if (time.now() >= deadline) {
                    throw AuthException(
                        "未找到页面级「退出登录」入口（已尝试我的页滚动与子页回退，不点更换帐号）" +
                            "page=${snap.title} url=${snap.finalUrl}${logoutDiag(snap, rules)}"
                    )
                }
                pause(pollMs)
            }
        } finally {
            if (policySet) {
                try {
                    gateway.setDialogAutoConfirm(DialogAutoConfirm.OFF)
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun findBackControl(snap: PageSnapshot): PageNode? {
        data class S(val n: PageNode, val score: Int)
        val cands = snap.nodes.filter { n ->
            n.visible && n.enabled && !n.editable && n.clickable &&
                (n.inBar || n.rect.centerY < viewportHeight(snap) * 0.25f)
        }.map { n ->
            val t = AuthRecognizer.safeTextOf(n).trim()
            val cls = (n.className + " " + n.label + " " + n.role).lowercase()
            val textBack = t in setOf("‹", "<", "〈", "←", "«", "返回", "返回上页")
            val classBack = Regex("(^|[\\s_-])(back|back-btn|nav-back|header-back|arrow-left|icon-back)($|[\\s_-])").containsMatchIn(cls)
            val sc = if (textBack) 30 else if (classBack) 20 else 0
            S(n, sc)
        }.filter { it.score > 0 }.sortedByDescending { it.score }
        return cands.firstOrNull()?.n
    }

    private fun viewportHeight(snap: PageSnapshot): Float =
        if (snap.viewportHeight > 0f) snap.viewportHeight else 1920f

    /** 判断当前是否已经在「我的」页（用于避免在我的页重复点底部“我的”tab，或把首页误当我的页直接滚动） */
    private fun looksLikeMinePage(snap: PageSnapshot): Boolean {
        val title = snap.title.trim()
        if (title.contains("我的") || title.contains("个人中心")) return true
        val text = snap.pageText
        return text.contains("退出登录") || text.contains("退出登陆") || text.contains("系统设置") ||
            text.contains("绑定手机") || text.contains("常见问题") || text.contains("加入代理") ||
            text.contains("请登录") || text.contains("密码：请登录")
    }

    // ---------------- 辅助 ----------------

    private suspend fun snapshotOrNull(): PageSnapshot? = try {
        gateway.snapshot()
    } catch (c: CancellationException) {
        throw c
    } catch (_: Throwable) {
        null
    }

    private suspend fun tap(nodeId: Int): Boolean {
        val r = try {
            gateway.tapNode(nodeId, fallbackClick = false)
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            null
        }
        if (r?.ok == true) return true
        val r2 = try {
            gateway.tapNode(nodeId, fallbackClick = true)
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            null
        }
        return r2?.ok == true
    }

    /** 轮询快照直到条件成立（超时返回 null） */
    private suspend fun waitFor(timeoutMs: Long, predicate: (PageSnapshot) -> Boolean): PageSnapshot? {
        val end = time.now() + timeoutMs.coerceAtLeast(200)
        while (true) {
            val snap = snapshotOrNull()
            if (snap != null && predicate(snap)) return snap
            if (time.now() >= end) return null
            pause(300)
        }
    }

    /** 退出失败时把 DOM 里退出入口的状态压缩成一行诊断，方便从失败卡片直接看出卡在哪里 */
    private fun logoutDiag(snap: PageSnapshot, rules: Rules): String {
        val words = (listOf("退出登录", "退出登陆", "退出帐号", "退出账号", "安全退出", "注销登录") + rules.logout.buttons)
            .map { AuthTexts.compact(it) }
            .filter { it.isNotEmpty() }
            .distinct()
        val hits = snap.nodes.filter { n ->
            val t = AuthTexts.compact(AuthRecognizer.safeTextOf(n))
            words.any { w -> t.contains(w) }
        }
        val target = AuthRecognizer.findLogoutTargetAnywhere(snap, rules)
        return buildString {
            append("；诊断：命中=${hits.size}")
            hits.take(2).forEach { n ->
                append(" [vp=${n.inViewport},dlg=${n.inDialog},obs=${n.obscured},clk=${n.clickable},y=${n.rect.centerY.toInt()}")
                if (n.obscured && n.obscuredBy.isNotEmpty()) append(",by=${n.obscuredBy.take(80)}")
                append("]")
            }
            if (hits.isEmpty()) append(" 文本含退出=${snap.pageText.contains("退出")}")
            append(" 可滚动目标=${target?.id ?: -1}")
            val confirm = AuthRecognizer.dialogConfirmButton(snap, rules)
            append(" 确认按钮=${confirm.node?.let { "${it.id}:${AuthTexts.compact(AuthRecognizer.safeTextOf(it))}:dlg=${it.inDialog}" } ?: "未识别(${confirm.reason})"}")
            val modalContext = AuthRecognizer.isLogoutConfirmContext(snap)
            append(" 确认弹层上下文=$modalContext")
            if (modalContext) append(" ${AuthRecognizer.dialogFailureDiagnostic(snap)}")
        }
    }

    private fun signature(s: PageSnapshot): String =
        s.finalUrl + "|" + s.nodes.size + "|" + s.pageText.take(160) + "|" + s.nodes.firstOrNull()?.id

    private fun hostOf(url: String): String = try {
        java.net.URI(url).host ?: ""
    } catch (_: Throwable) {
        ""
    }

    private fun mask(account: String): String = when {
        account.length <= 2 -> "*".repeat(account.length)
        else -> account.take(2) + "*".repeat((account.length - 2).coerceAtMost(6))
    }
}