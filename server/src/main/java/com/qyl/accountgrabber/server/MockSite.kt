package com.qyl.accountgrabber.server

import com.qyl.accountgrabber.update.ApkVerifier
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Method
import fi.iki.elonen.NanoHTTPD.Response
import java.io.File
import java.util.UUID

/**
 * 内置 Mock 站点（计划书 12.1）：/mock/ 未登录 → 分发账号与初始密码 + 登录表单；
 * 登录成功 → 系统设置/退出登录/修改密码；改密校验原密码与新密码并提示"修改成功"；退出回到未登录页。
 * 控制接口：/mock/control?reset=1|deny=N|clear=1|updateVersionCode=..&updateVersionName=..&updateForce=1|updateApk=/path
 * 更新测试钩子（V1.2）：/mock/update.json 与 /mock/update.apk。
 */
class MockSite(private val state: MockState) {
    private val dailySite = MockDailySite()

    private val placeholderApk: ByteArray by lazy { "MOCK-APK-PLACEHOLDER-NOT-INSTALLABLE".repeat(64).toByteArray() }

    private val css = "body{font-family:sans-serif;margin:0;padding:16px;background:#fafafa;color:#222}" +
        "input{display:block;width:100%;box-sizing:border-box;padding:10px;margin:4px 0 12px;font-size:16px}" +
        "button{padding:10px 16px;font-size:16px;width:100%;margin-top:6px}" +
        "label{font-size:14px;color:#444}.card{background:#fff;padding:16px;border-radius:8px;box-shadow:0 1px 3px rgba(0,0,0,.1);margin-bottom:12px}" +
        ".note{color:#666;font-size:12px;margin-top:16px;word-break:break-all}h1{font-size:20px}h2{font-size:18px}"

    private fun page(title: String, body: String): String =
        "<!doctype html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">" +
            "<title>$title</title><style>$css</style></head><body>$body</body></html>"

    private fun html(status: Response.IStatus, content: String, sid: String, newCookie: Boolean = false): Response {
        val r = NanoHTTPD.newFixedLengthResponse(status, "text/html; charset=utf-8", content)
        if (newCookie) r.addHeader("Set-Cookie", "mock_sid=$sid; Path=/mock")
        return r
    }

    private fun json(status: Response.IStatus, content: String): Response =
        NanoHTTPD.newFixedLengthResponse(status, "application/json; charset=utf-8", content)

    private fun redirect(location: String, sid: String, newCookie: Boolean = false): Response {
        val r = NanoHTTPD.newFixedLengthResponse(Response.Status.REDIRECT, "text/html; charset=utf-8", "")
        r.addHeader("Location", location)
        if (newCookie) r.addHeader("Set-Cookie", "mock_sid=$sid; Path=/mock")
        return r
    }

    private fun param(session: IHTTPSession, key: String): String? = session.parameters[key]?.firstOrNull()

    private fun sidOf(session: IHTTPSession): Pair<String, Boolean> {
        val cookie = session.headers["cookie"] ?: ""
        val m = Regex("mock_sid=([A-Za-z0-9-]+)").find(cookie)
        if (m != null) return m.groupValues[1] to false
        return UUID.randomUUID().toString() to true
    }

    private fun ensureSession(session: IHTTPSession): Pair<MockState.Session, Boolean> {
        val (sid, isNew) = sidOf(session)
        val s = state.session(sid) ?: state.createSession(sid)
        return s to isNew
    }

    fun handle(session: IHTTPSession): Response? {
        val uri = session.uri.trimEnd('/').ifEmpty { "/" }
        if (!uri.startsWith("/mock")) return null
        val method = session.method
        if (uri == "/mock/daily" || uri.startsWith("/mock/daily/")) {
            return dailySite.handle(session, uri, method)
        }
        val files = HashMap<String, String>()
        if (method == Method.POST) {
            try {
                session.parseBody(files)
            } catch (_: Throwable) {
            }
        }
        return when {
            uri == "/mock/control" -> handleControl(session)
            uri == "/mock/update.json" -> handleUpdateJson(session)
            uri == "/mock/update.apk" -> handleUpdateApk()
            state.variant == "popup" && uri.startsWith("/mock/popup") -> handlePopupRoute(session, uri, method)
            state.variant == "popup" && (uri == "/mock" || uri == "/") -> handlePopupEntry(session)
            uri == "/mock/uni/login" && method == Method.POST -> handleUniLogin(session)
            uri == "/mock/uni/login" -> handleUniLoginPage(session, error = null)
            uri == "/mock/uni/change" && method == Method.POST -> handleUniChange(session)
            uri == "/mock/uni/change" -> handleUniChangePage(session)
            uri == "/mock/uni/logout" && method == Method.POST -> handleUniLogout(session)
            uri == "/mock/uni/settings" -> handleUniSettings(session)
            uri == "/mock/uni/me" -> handleUniMe(session)
            uri == "/mock/uni" -> handleUniHome(session)
            uri == "/mock/login" && method == Method.POST -> handleLogin(session)
            uri == "/mock/change" && method == Method.POST -> handleChange(session)
            uri == "/mock/logout" && method == Method.POST -> handleLogout(session)
            uri == "/mock/settings" -> handleSettings(session)
            uri == "/mock/change" -> handleChangePage(session)
            else -> handleHome(session)
        }
    }

    // ---------------- 页面 ----------------

    private fun handleHome(session: IHTTPSession): Response {
        if (state.variant == "uni") return handleUniHome(session)
        val (s, isNew) = ensureSession(session)
        if (s.loggedIn) return redirect("/mock/settings", s.id, isNew)
        val issued = state.tryIssue(s)
        val distBlock = if (issued) {
            """
            <div class="card">
              <h2>已为您分配</h2>
              <p>账号：<b>${s.account}</b></p>
              <p>初始密码：<b>${s.initialPassword}</b></p>
              <p class="note">请登录后及时修改密码并妥善保存。</p>
            </div>
            """.trimIndent()
        } else {
            """<div class="card"><p>暂无可领取账号，请稍后再试。</p></div>"""
        }
        val body = """
            $distBlock
            <div class="card">
              <h2>账号登录</h2>
              <form method="post" action="/mock/login">
                <label for="username">账号</label>
                <input id="username" name="username" type="text" autocomplete="off">
                <label for="password">密码</label>
                <input id="password" name="password" type="password">
                <button type="submit">登录</button>
              </form>
            </div>
            <div class="note">sessionId: ${s.id}</div>
        """.trimIndent()
        return html(Response.Status.OK, page("Mock 领取页", body), s.id, isNew)
    }

    private fun handleLogin(session: IHTTPSession): Response {
        val (s, isNew) = ensureSession(session)
        val u = param(session, "username")?.trim().orEmpty()
        val p = param(session, "password").orEmpty()
        if (u.isNotEmpty() && u == s.account && p.isNotEmpty() && p == s.password) {
            s.loggedIn = true
            return redirect("/mock/settings", s.id, isNew)
        }
        val body = """
            <div class="card"><p>账号或密码错误</p></div>
            <div class="card">
              <h2>账号登录</h2>
              <form method="post" action="/mock/login">
                <label for="username">账号</label>
                <input id="username" name="username" type="text" autocomplete="off">
                <label for="password">密码</label>
                <input id="password" name="password" type="password">
                <button type="submit">立即登录</button>
              </form>
            </div>
            <div class="note">sessionId: ${s.id}</div>
        """.trimIndent()
        return html(Response.Status.OK, page("Mock 登录失败", body), s.id, isNew)
    }

    private fun settingsBody(s: MockState.Session, extra: String = ""): String = """
        <div class="card">
          <h1>系统设置</h1>
          $extra
          <p>当前账号：${s.account}</p>
          <p><a href="/mock/change">修改密码</a></p>
          <form method="post" action="/mock/logout">
            <button type="submit">退出登录</button>
          </form>
        </div>
        <div class="note">sessionId: ${s.id}</div>
    """.trimIndent()

    private fun handleSettings(session: IHTTPSession): Response {
        val (s, isNew) = ensureSession(session)
        if (!s.loggedIn) return redirect("/mock/", s.id, isNew)
        return html(Response.Status.OK, page("系统设置", settingsBody(s)), s.id, isNew)
    }

    private fun handleChangePage(session: IHTTPSession): Response {
        val (s, isNew) = ensureSession(session)
        if (!s.loggedIn) return redirect("/mock/", s.id, isNew)
        val body = """
            <div class="card">
              <h1>修改密码</h1>
              <form method="post" action="/mock/change">
                <label for="oldpwd">原密码</label>
                <input id="oldpwd" name="oldpwd" type="password">
                <label for="newpwd">新密码</label>
                <input id="newpwd" name="newpwd" type="password">
                <label for="confirmpwd">确认密码</label>
                <input id="confirmpwd" name="confirmpwd" type="password">
                <button type="submit">确定</button>
              </form>
              <p><a href="/mock/settings">返回系统设置</a></p>
            </div>
            <div class="note">sessionId: ${s.id}</div>
        """.trimIndent()
        return html(Response.Status.OK, page("修改密码", body), s.id, isNew)
    }

    private fun handleChange(session: IHTTPSession): Response {
        val (s, isNew) = ensureSession(session)
        if (!s.loggedIn) return redirect("/mock/", s.id, isNew)
        val old = param(session, "oldpwd").orEmpty()
        val new = param(session, "newpwd").orEmpty()
        val confirm = param(session, "confirmpwd").orEmpty()
        val error = when {
            old != s.password -> "原密码错误"
            new.isEmpty() -> "新密码不能为空"
            new != confirm -> "两次输入的新密码不一致"
            else -> null
        }
        if (error != null) {
            val body = """
                <div class="card">
                  <h1>修改密码</h1>
                  <p>$error</p>
                  <form method="post" action="/mock/change">
                    <label for="oldpwd">原密码</label>
                    <input id="oldpwd" name="oldpwd" type="password">
                    <label for="newpwd">新密码</label>
                    <input id="newpwd" name="newpwd" type="password">
                    <label for="confirmpwd">确认密码</label>
                    <input id="confirmpwd" name="confirmpwd" type="password">
                    <button type="submit">确定</button>
                  </form>
                </div>
                <div class="note">sessionId: ${s.id}</div>
            """.trimIndent()
            return html(Response.Status.OK, page("修改失败", body), s.id, isNew)
        }
        s.password = new
        return html(Response.Status.OK, page("修改成功", settingsBody(s, "<p>修改成功</p>")), s.id, isNew)
    }

    private fun handleLogout(session: IHTTPSession): Response {
        val (s, isNew) = ensureSession(session)
        state.rotateOnLogout(s)
        return redirect("/mock/", s.id, isNew)
    }

    // ---------------- uni 变体（仿实测站点布局，供登录/退出/切换适配真机验收） ----------------
    // 特征：红色顶栏 + 页头“登录”干扰入口；屏幕外隐藏第二套表单；登录提交按钮为折叠下方的 <uni-button>；
    // “我的”页头部“请登录/账号”，列表含“系统设置”，“退出登录”在页面底部且走 JS confirm；
    // 系统设置页：密码修改 / 绑定手机 / 更换帐号 / 找回帐号；改密页只有新密码+确认新密码。

    private val uniCss = "*{box-sizing:border-box}" +
        "body{margin:0;padding:0 0 64px;background:#f6f6f6;font-family:sans-serif;color:#222}" +
        ".header{background:#e8382f;color:#fff;padding:14px 16px;display:flex;align-items:center;justify-content:space-between;font-size:18px}" +
        ".header .back{color:#fff;font-size:22px;width:28px;cursor:pointer}" +
        ".header .title{font-weight:bold}" +
        ".header .login-link{color:#fff;font-size:14px;text-decoration:none;border:1px solid rgba(255,255,255,.7);padding:4px 10px;border-radius:14px}" +
        ".profile{background:#e8382f;color:#fff;padding:24px 18px 28px}" +
        ".profile .big{font-size:20px;font-weight:bold}.profile .sub{font-size:13px;opacity:.9;margin-top:6px}" +
        ".list{margin-top:10px;background:#fff}" +
        ".cell{display:flex;justify-content:space-between;align-items:center;padding:16px;border-bottom:1px solid #eee;font-size:16px;color:#222;text-decoration:none;cursor:pointer}" +
        ".cell .arrow{color:#bbb}" +
        ".card{background:#fff;margin:10px;padding:14px;border-radius:8px}" +
        "input{display:block;width:100%;padding:12px 14px;margin:8px 0;font-size:16px;border:1px solid #ddd;border-radius:20px;background:#f7f7f7}" +
        "uni-button,.uni-button{display:block;background:#e8382f;color:#fff;text-align:center;padding:13px 0;border-radius:24px;font-size:17px;margin:18px 0 8px;cursor:pointer;border:none;width:100%}" +
        ".link{color:#e8382f;text-align:center;display:block;margin:10px 0;font-size:14px}" +
        ".plain-link{color:#888;text-align:center;display:block;font-size:14px}" +
        ".error{background:#fff3f3;color:#d33;padding:10px 14px;font-size:14px}" +
        ".tabbar{position:fixed;left:0;right:0;bottom:0;height:56px;background:#fff;border-top:1px solid #eee;display:flex}" +
        ".tabbar a{flex:1;text-align:center;padding-top:16px;color:#666;text-decoration:none;font-size:14px}" +
        ".tabbar a.active{color:#e8382f}" +
        ".logout-outline{margin:16px;border:1px solid #eee;border-radius:10px;background:#fff}" +
        ".logout-btn{display:block;width:100%;padding:14px;background:#fff;border:none;color:#e8382f;font-size:17px;border-radius:10px}" +
        ".small-note{color:#999;font-size:12px;text-align:center;margin-top:14px}" +
        ".spacer{height:1800px}.form-wrap{padding:10px 22px}.logo{width:96px;height:96px;border-radius:16px;background:#ffd400;margin:28px auto 12px}"

    private fun uniPage(title: String, body: String): String =
        "<!doctype html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">" +
            "<title>$title</title><style>$css$uniCss</style></head><body>$body</body></html>"

    private fun handleUniHome(session: IHTTPSession): Response {
        val (s, isNew) = ensureSession(session)
        if (s.loggedIn) return redirect("/mock/uni/me", s.id, isNew)
        val issued = state.tryIssue(s)
        val distBlock = if (issued) {
            """
            <div class="card">
              <h2>已为您分配</h2>
              <p>账号：<b>${s.account}</b></p>
              <p>初始密码：<b>${s.initialPassword}</b></p>
              <p class="small-note">请登录后及时修改密码并妥善保存。</p>
            </div>
            """.trimIndent()
        } else {
            """<div class="card"><p>暂无可领取账号，请稍后再试。</p></div>"""
        }
        val body = """
            <div class="header"><span class="title">首页</span><a class="login-link" href="/mock/uni/login">登录</a></div>
            $distBlock
            <div class="card">
              <h2>账号登录</h2>
              <form id="uniForm" method="post" action="/mock/uni/login">
                <input id="uniUsername" name="username" type="text" placeholder="请输入帐号 / 手机号" autocomplete="off">
                <input id="uniPassword" name="password" type="password" placeholder="请输入密码">
              </form>
              <a class="link" href="/mock/uni/login">切换为手机登录</a>
              <div style="height:900px"></div>
              <uni-button id="uniLoginBtn" class="uni-button" onclick="document.getElementById('uniForm').submit()"><uni-text>登录</uni-text></uni-button>
              <a class="plain-link" href="/mock/uni/login">没有帐号？注册帐号</a>
            </div>
            <div style="position:absolute;left:-9999px;top:0;width:320px">
              <form method="post" action="/mock/uni/login">
                <input name="username" type="text" placeholder="请输入帐号 / 手机号">
                <input name="password" type="password" placeholder="请输入密码">
                <button type="submit">登录</button>
              </form>
            </div>
            <div class="note">sessionId: ${s.id}</div>
        """.trimIndent()
        return html(Response.Status.OK, uniPage("首页", body), s.id, isNew)
    }

    private fun uniLoginPage(s: MockState.Session, error: String?): String {
        val errBlock = if (error != null) """<div class="error">$error</div>""" else ""
        val body = """
            <div class="header"><span class="back" onclick="history.back()">&lt;</span><span class="title">登录</span><span style="width:28px"></span></div>
            <div class="logo"></div>
            $errBlock
            <div class="form-wrap">
              <form id="uniLoginForm" method="post" action="/mock/uni/login">
                <input id="loginUser" name="username" type="text" placeholder="请输入帐号 / 手机号" autocomplete="off">
                <input id="loginPwd" name="password" type="password" placeholder="请输入密码">
              </form>
              <a class="link" href="/mock/uni/login">切换为手机登录</a>
              <uni-button class="uni-button" onclick="document.getElementById('uniLoginForm').submit()"><uni-text>登录</uni-text></uni-button>
              <a class="plain-link" href="/mock/uni/login">没有帐号？注册帐号</a>
            </div>
            <div class="note">sessionId: ${s.id}</div>
        """.trimIndent()
        return uniPage("登录", body)
    }

    private fun handleUniLoginPage(session: IHTTPSession, error: String? = null): Response {
        val (s, isNew) = ensureSession(session)
        if (s.loggedIn) return redirect("/mock/uni/me", s.id, isNew)
        return html(Response.Status.OK, uniLoginPage(s, error), s.id, isNew)
    }

    private fun handleUniLogin(session: IHTTPSession): Response {
        val (s, isNew) = ensureSession(session)
        val u = param(session, "username")?.trim().orEmpty()
        val p = param(session, "password").orEmpty()
        if (u.isNotEmpty() && u == s.account && p.isNotEmpty() && p == s.password) {
            s.loggedIn = true
            return redirect("/mock/uni/me", s.id, isNew)
        }
        return html(Response.Status.OK, uniLoginPage(s, "账号或密码错误"), s.id, isNew)
    }

    private fun handleUniMe(session: IHTTPSession): Response {
        val (s, isNew) = ensureSession(session)
        val profile = if (s.loggedIn) {
            """<div class="profile"><div class="big">${s.account}</div><div class="sub">密码：******</div></div>"""
        } else {
            """<div class="profile"><div class="big">请登录</div><div class="sub">密码：请登录</div></div>"""
        }
        val cells = """
            <div class="list">
              <div class="cell"><span>任务中心</span><span class="arrow">›</span></div>
              <div class="cell"><span>绑定手机</span><span class="arrow">›</span></div>
              <div class="cell"><span>在线客服（7x24小时为您服务）</span><span class="arrow">›</span></div>
              <div class="cell"><span>常见问题</span><span class="arrow">›</span></div>
              <a class="cell" href="/mock/uni/settings"><span>系统设置</span><span class="arrow">›</span></a>
              <div class="cell"><span>加入代理</span><span class="arrow">›</span></div>
            </div>
        """.trimIndent()
        val logoutBlock = if (s.loggedIn) {
            """
            <div class="spacer"></div>
            <div class="logout-outline">
              <form method="post" action="/mock/uni/logout" onsubmit="return confirm('确定退出当前账号吗？')">
                <button type="submit" class="logout-btn">退出登录</button>
              </form>
            </div>
            """.trimIndent()
        } else ""
        val tabbar = """<nav class="tabbar"><a href="/mock/uni">首页</a><a class="active" href="/mock/uni/me">我的</a></nav>"""
        val body = "$profile$cells$logoutBlock$tabbar<div class=\"note\">sessionId: ${s.id}</div>"
        return html(Response.Status.OK, uniPage("我的", body), s.id, isNew)
    }

    private fun uniSettingsBody(s: MockState.Session, extra: String = ""): String = """
        <div class="header"><span class="back" onclick="history.back()">&lt;</span><span class="title">系统设置</span><span style="width:28px"></span></div>
        $extra
        <div class="list">
          <a class="cell" href="/mock/uni/change"><span>密码修改</span><span class="arrow">›</span></a>
          <div class="cell"><span>绑定手机</span><span class="arrow">›</span></div>
          <a class="cell" href="/mock/uni/login"><span>更换帐号</span><span class="arrow">›</span></a>
          <div class="cell"><span>找回帐号</span><span class="arrow">›</span></div>
        </div>
        <div class="note">sessionId: ${s.id}</div>
    """.trimIndent()

    private fun handleUniSettings(session: IHTTPSession): Response {
        val (s, isNew) = ensureSession(session)
        if (!s.loggedIn) return redirect("/mock/uni/me", s.id, isNew)
        return html(Response.Status.OK, uniPage("系统设置", uniSettingsBody(s)), s.id, isNew)
    }

    private fun uniChangePage(s: MockState.Session, error: String?): String {
        val errBlock = if (error != null) """<div class="error">$error</div>""" else ""
        val body = """
            <div class="header"><span class="back" onclick="history.back()">&lt;</span><span class="title">修改帐户密码</span><span style="width:28px"></span></div>
            $errBlock
            <div class="form-wrap">
              <form method="post" action="/mock/uni/change">
                <input name="account" type="text" value="${s.account}" readonly placeholder="账号">
                <input name="newpwd" type="password" placeholder="请输入新密码">
                <input name="confirmpwd" type="password" placeholder="请确认新密码">
                <div class="small-note" style="text-align:left">首次修改将使用本机保存的原密码</div>
                <button type="submit" class="uni-button">确认修改</button>
              </form>
            </div>
            <div class="note">sessionId: ${s.id}</div>
        """.trimIndent()
        return uniPage("修改帐户密码", body)
    }

    private fun handleUniChangePage(session: IHTTPSession): Response {
        val (s, isNew) = ensureSession(session)
        if (!s.loggedIn) return redirect("/mock/uni/me", s.id, isNew)
        return html(Response.Status.OK, uniChangePage(s, null), s.id, isNew)
    }

    private fun handleUniChange(session: IHTTPSession): Response {
        val (s, isNew) = ensureSession(session)
        if (!s.loggedIn) return redirect("/mock/uni/me", s.id, isNew)
        val new = param(session, "newpwd").orEmpty()
        val confirm = param(session, "confirmpwd").orEmpty()
        val error = when {
            new.isEmpty() -> "新密码不能为空"
            new != confirm -> "两次输入的新密码不一致"
            else -> null
        }
        if (error != null) return html(Response.Status.OK, uniChangePage(s, error), s.id, isNew)
        s.password = new
        return html(Response.Status.OK, uniPage("系统设置", uniSettingsBody(s, """<div class="card"><p>修改成功</p></div>""")), s.id, isNew)
    }

    private fun handleUniLogout(session: IHTTPSession): Response {
        val (s, isNew) = ensureSession(session)
        state.rotateOnLogout(s)
        return redirect("/mock/uni/me", s.id, isNew)
    }

    // ---------------- popup 变体（计划书 1.03：打开自动登录并弹注册成功弹窗，关闭后回漫画首页） ----------------
    // 特征：登录页不操作；页面加载后自动登录并弹出“您已成功注册”弹窗（账号/密码/请截图保存/我已截图），
    // 弹窗右上角是纯图标小叉（无文字，aria 可选）；关闭后落在“漫画”首页（标题 漫画，只有底部首页/我的导航，无登录标志）；
    // 点击底部“我的”才进入我的页（系统设置/退出登录）；我的→系统设置→密码修改；
    // “修改账户密码”页只有只读账号框+两个无标签密码框+确认修改；提交成功显示瞬时“修改成功”浮层；
    // 退出只走我的页底部“退出登录”（JS confirm）。

    private val popupCss = ".uni-popup{position:fixed;left:0;right:0;top:0;bottom:0;margin:auto;background:rgba(0,0,0,.55);display:flex;align-items:center;justify-content:center;z-index:999}" +
        ".popup-box{position:relative;width:78%;max-width:560px;background:#fff;border-radius:14px;padding:34px 22px 22px;text-align:center;box-shadow:0 8px 30px rgba(0,0,0,.25)}" +
        ".popup-close{position:absolute;right:6px;top:6px;width:40px;height:40px;display:flex;align-items:center;justify-content:center;cursor:pointer}" +
        ".popup-close svg{display:block;width:18px;height:18px}" +
        ".reg-title{font-size:20px;font-weight:bold;color:#222;margin-bottom:18px}" +
        ".reg-line{font-size:17px;color:#333;margin:10px 0}.reg-line b{color:#e8382f}" +
        ".reg-tip{font-size:13px;color:#e8382f;margin:16px 0 18px}" +
        ".reg-btn{display:block;width:100%;padding:12px;border-radius:22px;border:none;background:#e8382f;color:#fff;font-size:16px}" +
        ".toast{position:fixed;left:50%;top:38%;transform:translate(-50%,-50%);background:rgba(0,0,0,.78);color:#fff;padding:12px 22px;border-radius:8px;font-size:15px;z-index:2000}" +
        ".acct-input{background:#f2f2f2;color:#888}" +
        ".pwd-input{margin-top:12px}" +
        ".page-scroll{position:relative;flex:1 1 auto;min-height:0;width:100%;overflow-y:auto;-webkit-overflow-scrolling:touch}" +
        "body.nested-scroll{height:100vh;overflow:hidden;padding-bottom:56px;display:flex;flex-direction:column}"

    private fun popupPage(title: String, body: String): String {
        val bodyClass = if (state.nestedScroll) " class=\"nested-scroll\"" else ""
        return "<!doctype html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">" +
            "<title>$title</title><style>$css$uniCss$popupCss</style></head><body$bodyClass>$body</body></html>"
    }

    private fun handlePopupRoute(session: IHTTPSession, uri: String, method: Method): Response = when {
        uri == "/mock/popup/login" && method == Method.POST -> handlePopupLogin(session)
        uri == "/mock/popup/login" -> handlePopupLoginPage(session)
        uri == "/mock/popup/change" && method == Method.POST -> handlePopupChange(session)
        uri == "/mock/popup/change" -> handlePopupChangePage(session)
        uri == "/mock/popup/settings" -> handlePopupSettings(session)
        uri == "/mock/popup/me" -> handlePopupMe(session)
        uri == "/mock/popup/logout" && method == Method.POST -> handlePopupLogout(session)
        uri == "/mock/popup/loggedout" -> handlePopupLoggedOut(session)
        uri == "/mock/popup/home" -> handlePopupHome(session)
        uri == "/mock/popup/guest" -> handlePopupGuest(session)
        uri == "/mock/popup" || uri == "/mock/popup/entry" -> handlePopupEntry(session)
        else -> handlePopupHome(session)
    }

    /** V1.013 Mock：模拟真实站点入口先按 localStorage.isGuest 判定游客，游客只看到无账号公告框 */
    private fun handlePopupEntry(session: IHTTPSession): Response {
        val (s, isNew) = ensureSession(session)
        val body = """
            <div class="header"><span class="title">漫画</span></div>
            <div style="padding:16px">正在进入…</div>
            <script>
            (function(){
              try {
                if (localStorage.getItem('isGuest') !== null) location.replace('/mock/popup/guest');
                else location.replace('/mock/popup/home');
              } catch (e) { location.replace('/mock/popup/home'); }
            })();
            </script>
        """.trimIndent()
        return html(Response.Status.OK, popupPage("漫画", body), s.id, isNew)
    }

    /** V1.013 Mock：退出写入 isGuest=1 后下一轮只弹公告（无真实账号/初始密码），用于验证不误判分发 */
    private fun handlePopupGuest(session: IHTTPSession): Response {
        val (s, isNew) = ensureSession(session)
        val close = popupCloseHtml().replace("regPopup", "annPopup")
        val body = """
            ${popupComicBody(s)}
            <div id="annPopup" class="uni-popup" role="dialog" aria-modal="true">
              <div class="popup-box">
                $close
                <div class="reg-title">歪歪漫画</div>
                <div class="reg-line">备用网址：yymh1627.com</div>
                <div class="reg-line">永久邮箱：service@example.com</div>
                <div class="reg-line">在线客服：请点击右下方【账号】-【在线客服】</div>
                <button type="button" class="reg-btn" onclick="document.getElementById('annPopup').style.display='none'">我已截图</button>
              </div>
            </div>
        """.trimIndent()
        return html(Response.Status.OK, popupPage("漫画", body), s.id, isNew)
    }

    private fun popupLoginForm(s: MockState.Session, error: String?): String {
        val errBlock = if (error != null) """<div class="error">$error</div>""" else ""
        return """
            <div class="header"><span class="back" onclick="history.back()">&lt;</span><span class="title">登录</span><span style="width:28px"></span></div>
            <div class="logo"></div>
            $errBlock
            <div class="form-wrap">
              <form id="popupLoginForm" method="post" action="/mock/popup/login">
                <input id="popupLoginUser" name="username" type="text" placeholder="请输入帐号 / 手机号" autocomplete="off">
                <input id="popupLoginPwd" name="password" type="password" placeholder="请输入密码">
              </form>
              <a class="link" href="/mock/popup/login">切换为手机登录</a>
              <button type="submit" class="uni-button" onclick="document.getElementById('popupLoginForm').submit()">登录</button>
              <a class="plain-link" href="/mock/popup/login">没有帐号？注册帐号</a>
            </div>
            <div class="note">sessionId: ${s.id}</div>
        """.trimIndent()
    }

    private fun popupMyBody(s: MockState.Session, loggedIn: Boolean): String {
        val profile = if (loggedIn) {
            """<div class="profile"><div class="big">${s.account}</div><div class="sub">密码：******</div></div>"""
        } else {
            """<div class="profile"><div class="big">请登录</div><div class="sub">密码：请登录</div></div>"""
        }
        val cells = """
            <div class="list">
              <div class="cell"><span>任务中心</span><span class="arrow">›</span></div>
              <div class="cell"><span>绑定手机</span><span class="arrow">›</span></div>
              <div class="cell"><span>在线客服（7x24小时为您服务）</span><span class="arrow">›</span></div>
              <div class="cell"><span>常见问题</span><span class="arrow">›</span></div>
              <a class="cell" href="/mock/popup/settings"><span>系统设置</span><span class="arrow">›</span></a>
              <div class="cell"><span>加入代理</span><span class="arrow">›</span></div>
            </div>
        """.trimIndent()
        val logoutBlock = if (loggedIn && state.logoutEntry) {
            """
            <div class="spacer"></div>
            <div class="logout-outline">
              <form method="post" action="/mock/popup/logout" onsubmit="return confirm('确定退出当前账号吗？')">
                <button type="submit" class="logout-btn">退出登录</button>
              </form>
            </div>
            """.trimIndent()
        } else ""
        val tabbar = """<nav class="tabbar"><a href="/mock/popup">首页</a><a class="active" href="/mock/popup/me">我的</a></nav>"""
        return if (state.nestedScroll) {
            """<div class="page-scroll">$profile$cells$logoutBlock<div class="note">sessionId: ${s.id}</div></div>$tabbar"""
        } else {
            "$profile$cells$logoutBlock$tabbar<div class=\"note\">sessionId: ${s.id}</div>"
        }
    }

    private fun popupComicBody(s: MockState.Session): String {
        val tabbar = """<nav class="tabbar"><a class="active" href="/mock/popup">首页</a><a href="/mock/popup/me">我的</a></nav>"""
        return """
            <div class="header"><span class="title">漫画</span></div>
            <div style="padding:16px">
              <div class="reg-title" style="text-align:left">热门漫画</div>
              <div style="height:150px;background:#eee;border-radius:12px;margin-bottom:12px"></div>
              <div class="reg-title" style="text-align:left">最近更新</div>
              <div style="height:150px;background:#f2f2f2;border-radius:12px"></div>
            </div>
            $tabbar
            <div class="note">sessionId: ${s.id}</div>
        """.trimIndent()
    }

    private fun popupCloseHtml(): String {
        if (state.popupClose == "none") return ""
        val aria = if (state.popupClose == "aria") " aria-label=\"关闭\"" else ""
        return """<span class="popup-close" role="button"$aria onclick="document.getElementById('regPopup').style.display='none'">""" +
            """<svg width="18" height="18" viewBox="0 0 24 24"><path d="M6 6L18 18M18 6L6 18" stroke="#999" stroke-width="2.4" stroke-linecap="round"/></svg></span>"""
    }

    private fun popupOverlayHtml(s: MockState.Session): String {
        val hidden = if (state.popupMode == "delay") " style=\"display:none\"" else ""
        val delayScript = if (state.popupMode == "delay") {
            "setTimeout(function(){var p=document.getElementById('regPopup');if(p)p.style.display='flex';},${state.popupDelayMs});"
        } else ""
        // V1.1.1：real 结构模拟真实站点节点顺序——父节点直接文本是值、子元素才是“账号：”标签
        val accountLine = if (state.popupDom == "real") {
            """<div class="reg-line"><span class="reg-label">账号：</span>${s.account}</div>"""
        } else {
            """<div class="reg-line">账号：<b>${s.account}</b></div>"""
        }
        val passwordLine = if (state.popupDom == "real") {
            """<div class="reg-line"><span class="reg-label">密码：</span>${s.initialPassword}</div>"""
        } else {
            """<div class="reg-line">密码：<b>${s.initialPassword}</b></div>"""
        }
        return """
            <div id="regPopup" class="uni-popup" role="dialog" aria-modal="true"$hidden>
              <div class="popup-box">
                ${popupCloseHtml()}
                <div class="reg-title">您已成功注册！</div>
                $accountLine
                $passwordLine
                <div class="reg-tip">请截图保存，防止账号丢失！</div>
                <button type="button" class="reg-btn" onclick="document.getElementById('regPopup').style.display='none'">我已截图</button>
              </div>
            </div>
            <script>
            (function(){
              try {
                var p = document.getElementById('regPopup');
                // V1.013 Mock：公告每会话只展示一次；同会话 reload 时不再显示账号弹窗（模拟 sessionStorage announcement:home 阻断）
                if (sessionStorage.getItem('announcement:home') === '1') {
                  if (p) p.style.display = 'none';
                } else {
                  sessionStorage.setItem('announcement:home', '1');
                  $delayScript
                }
              } catch (e) {}
            })();
            </script>
        """.trimIndent()
    }

    private fun handlePopupHome(session: IHTTPSession): Response {
        val (s, isNew) = ensureSession(session)
        if (state.popupMode == "none") {
            if (s.loggedIn) return html(Response.Status.OK, popupPage("我的", popupMyBody(s, true)), s.id, isNew)
            return html(Response.Status.OK, popupPage("登录", popupLoginForm(s, null)), s.id, isNew)
        }
        // 已有登录态 → 漫画首页（没有登录标志）；如需判断登录态要先点底部「我的」
        if (s.loggedIn) return html(Response.Status.OK, popupPage("漫画", popupComicBody(s)), s.id, isNew)
        if (!s.issued) {
            val issued = state.tryIssue(s)
            if (!issued) return html(Response.Status.OK, popupPage("登录", popupLoginForm(s, "暂无可领取账号，请稍后再试")), s.id, isNew)
            if (state.autoLogin) {
                s.loggedIn = true
                s.password = s.initialPassword
            }
            // 弹窗浮在漫画首页上；点小叉关闭后停在漫画首页（不显示退出登录/系统设置）
            val body = "${popupComicBody(s)}${popupOverlayHtml(s)}"
            return html(Response.Status.OK, popupPage("漫画", body), s.id, isNew)
        }
        // 已分发但未自动登录（autoLogin=false 且弹窗已关）→ 登录页
        return html(Response.Status.OK, popupPage("登录", popupLoginForm(s, null)), s.id, isNew)
    }

    private fun handlePopupLoginPage(session: IHTTPSession): Response {
        val (s, isNew) = ensureSession(session)
        if (s.loggedIn) return redirect("/mock/popup/me", s.id, isNew)
        return html(Response.Status.OK, popupPage("登录", popupLoginForm(s, null)), s.id, isNew)
    }

    private fun handlePopupLogin(session: IHTTPSession): Response {
        val (s, isNew) = ensureSession(session)
        val u = param(session, "username")?.trim().orEmpty()
        val p = param(session, "password").orEmpty()
        if (u.isNotEmpty() && u == s.account && p.isNotEmpty() && p == s.password) {
            s.loggedIn = true
            return redirect("/mock/popup/me", s.id, isNew)
        }
        return html(Response.Status.OK, popupPage("登录", popupLoginForm(s, "账号或密码错误")), s.id, isNew)
    }

    private fun handlePopupMe(session: IHTTPSession): Response {
        val (s, isNew) = ensureSession(session)
        if (!s.loggedIn) return redirect("/mock/popup/loggedout", s.id, isNew)
        return html(Response.Status.OK, popupPage("我的", popupMyBody(s, true)), s.id, isNew)
    }

    private fun popupSettingsBody(s: MockState.Session, extra: String = ""): String {
        val cpCell = if (state.changePasswordEntry == "hidden") "" else
            """<a class="cell" href="/mock/popup/change"><span>${state.changePasswordEntry}</span><span class="arrow">›</span></a>"""
        return """
            <div class="header"><span class="back" onclick="history.back()">&lt;</span><span class="title">系统设置</span><span style="width:28px"></span></div>
            $extra
            <div class="list">
              $cpCell
              <div class="cell"><span>绑定手机</span><span class="arrow">›</span></div>
              <a class="cell" href="/mock/popup/login"><span>更换帐号</span><span class="arrow">›</span></a>
              <div class="cell"><span>找回帐号</span><span class="arrow">›</span></div>
            </div>
            <div class="note">sessionId: ${s.id}</div>
        """.trimIndent()
    }

    private fun handlePopupSettings(session: IHTTPSession): Response {
        val (s, isNew) = ensureSession(session)
        if (!s.loggedIn) return redirect("/mock/popup/loggedout", s.id, isNew)
        return html(Response.Status.OK, popupPage("系统设置", popupSettingsBody(s)), s.id, isNew)
    }

    private fun popupChangePage(s: MockState.Session, error: String?, toast: Boolean = false): String {
        val errBlock = if (error != null) """<div class="error">$error</div>""" else ""
        val toastBlock = if (toast) {
            """<div id="toast" class="toast">修改成功</div><script>setTimeout(function(){var t=document.getElementById('toast');if(t)t.style.display='none';},${state.successToastMs});</script>"""
        } else ""
        val body = """
            <div class="header"><span class="back" onclick="history.back()">&lt;</span><span class="title">修改账户密码</span><span style="width:28px"></span></div>
            $errBlock
            <div class="form-wrap">
              <form method="post" action="/mock/popup/change">
                <input class="acct-input" name="account" type="text" value="${s.account}" readonly placeholder="账号">
                <input class="pwd-input" id="newPwd" name="newpwd" type="password">
                <input class="pwd-input" id="confirmPwd" name="confirmpwd" type="password">
                <div class="small-note" style="text-align:left">首次修改将使用本机保存的原密码</div>
                <button type="submit" class="uni-button">确认修改</button>
              </form>
            </div>
            <div class="note">sessionId: ${s.id}</div>
            $toastBlock
        """.trimIndent()
        return popupPage("修改账户密码", body)
    }

    private fun handlePopupChangePage(session: IHTTPSession): Response {
        val (s, isNew) = ensureSession(session)
        if (!s.loggedIn) return redirect("/mock/popup/loggedout", s.id, isNew)
        return html(Response.Status.OK, popupChangePage(s, null), s.id, isNew)
    }

    private fun handlePopupChange(session: IHTTPSession): Response {
        val (s, isNew) = ensureSession(session)
        if (!s.loggedIn) return redirect("/mock/popup/loggedout", s.id, isNew)
        val new = param(session, "newpwd").orEmpty()
        val confirm = param(session, "confirmpwd").orEmpty()
        val error = when {
            new.isEmpty() -> "新密码不能为空"
            new != confirm -> "两次输入的新密码不一致"
            else -> null
        }
        if (error != null) return html(Response.Status.OK, popupChangePage(s, error), s.id, isNew)
        s.password = new
        return html(Response.Status.OK, popupChangePage(s, null, toast = true), s.id, isNew)
    }

    private fun handlePopupLogout(session: IHTTPSession): Response {
        val (s, isNew) = ensureSession(session)
        // 已退出会话的重复退出请求不再轮换账号，避免迟到的重复 POST 影响后续状态
        if (s.loggedIn) state.rotateOnLogout(s)
        return redirect("/mock/popup/loggedout", s.id, isNew)
    }

    private fun handlePopupLoggedOut(session: IHTTPSession): Response {
        val (s, isNew) = ensureSession(session)
        // V1.013 Mock：模拟真实站点退出后写入 localStorage.isGuest=1（不清除则下一轮只弹无账号公告）
        val body = "${popupMyBody(s, false)}<script>try{localStorage.setItem('isGuest','1');}catch(e){}</script>"
        return html(Response.Status.OK, popupPage("我的", body), s.id, isNew)
    }

    // ---------------- 控制接口 ----------------

    private fun handleControl(session: IHTTPSession): Response {
        if (param(session, "reset") == "1") {
            state.reset()
            state.updateVersionCode = 2
            state.updateVersionName = "1.0.1"
            state.updateForce = false
            state.updateNotes = "Mock 测试更新包"
            state.updateApkPath = null
            state.resetPopupDefaults()
        }
        param(session, "deny")?.toIntOrNull()?.let { state.denyRemaining = it.coerceAtLeast(0) }
        if (param(session, "clear") == "1") state.clearSessions()
        param(session, "updateVersionCode")?.toIntOrNull()?.let { state.updateVersionCode = it }
        param(session, "updateVersionName")?.let { state.updateVersionName = it }
        param(session, "updateForce")?.let { state.updateForce = it == "1" || it == "true" }
        param(session, "updateNotes")?.let { state.updateNotes = it }
        param(session, "updateApk")?.let { state.updateApkPath = it.ifBlank { null } }
        param(session, "variant")?.let { v ->
            state.variant = when (v) {
                "uni" -> "uni"
                "popup" -> "popup"
                else -> "standard"
            }
        }
        // 1.02 popup 变体控制项
        param(session, "popup")?.let { v -> if (v in setOf("show", "delay", "none")) state.popupMode = v }
        param(session, "popupClose")?.let { v -> if (v in setOf("icon", "aria", "none")) state.popupClose = v }
        param(session, "popupDom")?.let { v -> if (v in setOf("flat", "real")) state.popupDom = v }
        param(session, "popupDelayMs")?.toIntOrNull()?.let { state.popupDelayMs = it.coerceIn(0, 10000) }
        param(session, "successToastMs")?.toLongOrNull()?.let { state.successToastMs = it.coerceIn(50, 10000) }
        param(session, "autoLogin")?.let { state.autoLogin = it == "1" || it == "true" || it == "on" }
        param(session, "logoutEntry")?.let { v -> state.logoutEntry = v == "1" || v == "true" || v == "show" }
        param(session, "changePasswordEntry")?.let { v -> state.changePasswordEntry = if (v.isBlank()) "hidden" else v }
        param(session, "scrollLayout")?.let { v -> state.nestedScroll = (v == "nested") }
        return json(Response.Status.OK, state.summaryJson())
    }

    // ---------------- 更新测试钩子（V1.2） ----------------

    private fun apkBytes(): ByteArray {
        val path = state.updateApkPath
        if (!path.isNullOrBlank()) {
            try {
                val f = File(path)
                if (f.exists() && f.isFile && f.length() > 0) return f.readBytes()
            } catch (_: Throwable) {
            }
        }
        return placeholderApk
    }

    private fun handleUpdateJson(session: IHTTPSession): Response {
        val bytes = apkBytes()
        val sha = ApkVerifier.sha256Hex(bytes)
        val host = session.headers["host"] ?: "127.0.0.1"
        val notes = state.updateNotes.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
        val name = state.updateVersionName.replace("\"", "")
        val json = """{"versionCode":${state.updateVersionCode},"versionName":"$name","apkUrls":["http://$host/mock/update.apk"],"apkSha256":"$sha","apkSize":${bytes.size},"notes":"$notes","force":${state.updateForce}}"""
        return json(Response.Status.OK, json)
    }

    private fun handleUpdateApk(): Response {
        val bytes = apkBytes()
        return NanoHTTPD.newFixedLengthResponse(Response.Status.OK, "application/vnd.android.package-archive", bytes.inputStream(), bytes.size.toLong())
    }
}