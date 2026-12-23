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

    // ---------------- 控制接口 ----------------

    private fun handleControl(session: IHTTPSession): Response {
        if (param(session, "reset") == "1") {
            state.reset()
            state.updateVersionCode = 2
            state.updateVersionName = "1.0.1"
            state.updateForce = false
            state.updateNotes = "Mock 测试更新包"
            state.updateApkPath = null
        }
        param(session, "deny")?.toIntOrNull()?.let { state.denyRemaining = it.coerceAtLeast(0) }
        if (param(session, "clear") == "1") state.clearSessions()
        param(session, "updateVersionCode")?.toIntOrNull()?.let { state.updateVersionCode = it }
        param(session, "updateVersionName")?.let { state.updateVersionName = it }
        param(session, "updateForce")?.let { state.updateForce = it == "1" || it == "true" }
        param(session, "updateNotes")?.let { state.updateNotes = it }
        param(session, "updateApk")?.let { state.updateApkPath = it.ifBlank { null } }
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