package com.qyl.accountgrabber.flow

import com.qyl.accountgrabber.model.DialogAutoConfirm
import com.qyl.accountgrabber.model.PageGateway
import com.qyl.accountgrabber.model.PageNode
import com.qyl.accountgrabber.model.PageSnapshot
import com.qyl.accountgrabber.model.Rules
import com.qyl.accountgrabber.model.SystemTimeSource
import com.qyl.accountgrabber.model.TimeSource
import com.qyl.accountgrabber.recognition.AuthRecognizer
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
     * @param onBeforeSubmit 真正点击登录提交按钮之前回调（用于标记 loginAttempted）
     * @throws AuthException 表单缺失/不唯一、填写失败、验证码/协议拦截、登录报错或超时
     */
    suspend fun login(
        account: String,
        password: String,
        timeoutMs: Long,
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
            if (pwdPick.ok) {
                // 3) 表单就绪：填表并提交
                val pwd = pwdPick.node!!
                // 先确认账号框与登录按钮都唯一，再开始填写（歧义时“已停止自动填写”，不留半填状态）
                val accPick = AuthRecognizer.findAccountInput(snap, rules, pwd)
                if (accPick.ambiguous) throw AuthException("账号输入框不唯一（${accPick.reason}），无法确定填写目标")
                val acc = accPick.node ?: throw AuthException("未找到账号输入框（${accPick.reason}）")
                val preBtn = AuthRecognizer.findLoginButton(snap, rules, pwd)
                if (preBtn.ambiguous) throw AuthException("登录按钮不唯一（${preBtn.reason}），已停止自动填写")
                val preBtnNode = preBtn.node ?: throw AuthException("未找到登录按钮（${preBtn.reason}），已停止自动填写")
                if (!gateway.typeInto(acc.id, account)) throw AuthException("填写账号失败（输入框失效或值未写入）")
                if (!gateway.typeInto(pwd.id, password)) throw AuthException("填写密码失败（输入框失效或值未写入）")

                val snap2 = snapshotOrNull() ?: snap
                val pwd2 = AuthRecognizer.findPasswordInput(snap2).node ?: pwd
                val btnPick = AuthRecognizer.findLoginButton(snap2, rules, pwd2)
                if (btnPick.ambiguous) throw AuthException("登录按钮不唯一（${btnPick.reason}），已停止自动填写")
                val btn = btnPick.node ?: preBtnNode
                AuthRecognizer.loginErrorText(snap2, rules)?.let { throw AuthException("登录失败：$it") }
                onBeforeSubmit()
                if (!tap(btn.id)) throw AuthException("点击登录按钮失败（节点失效）")
                submitted = true
                submittedAt = time.now()
                log("LOGIN_ASSIST", "已提交登录（账号=${mask(account)}），等待结果")
                pause(300)
                continue
            }

            if (submitted) {
                // 已提交：轮询核对结果
                AuthRecognizer.loginErrorText(snap, rules)?.let { throw AuthException("登录失败：$it") }
                if (time.now() >= deadline) throw AuthException("点击登录后未确认登录成功（超时）")
                pause(pollMs)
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
        val scrolledSigs = mutableSetOf<String>()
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

                // 5) 分层导航：退出登录 > 切换账号 > 添加账号 > 账号与安全/账号管理 > 系统设置/设置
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

                // 6) 页面底部懒加载：每个页面（按签名区分）到底部找一次（只滚一次）
                val sig = signature(snap)
                if (sig !in scrolledSigs) {
                    scrolledSigs += sig
                    if (gateway.scrollToBottom()) {
                        log("LOGOUT_ASSIST", "已滚动到页面底部查找退出入口")
                        waitFor(1000) { s -> AuthRecognizer.findPageLogout(s, rules) != null || s.nodes.any { it.inDialog } }
                        continue
                    }
                }

                // 7) 点“我 / 我的” tab 进入个人中心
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

                // 8) 同站历史回退（最多 2 次）
                if (backCount < 2) {
                    val host = hostOf(snap.finalUrl)
                    if (host.isNotEmpty() && gateway.goBack()) {
                        backCount++
                        log("LOGOUT_ASSIST", "未发现退出/切换入口，同站回退第 $backCount 次")
                        waitFor(1000) { s -> hostOf(s.finalUrl) == host && (signature(s) != signature(snap) || AuthRecognizer.hasPasswordForm(s)) }
                        continue
                    }
                }

                // 9) 空结果：轮询重试直到超时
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