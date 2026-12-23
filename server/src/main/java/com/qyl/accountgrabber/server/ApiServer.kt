package com.qyl.accountgrabber.server

import com.qyl.accountgrabber.model.AccountRepository
import com.qyl.accountgrabber.model.AccountStatus
import com.qyl.accountgrabber.model.GroupRepository
import com.qyl.accountgrabber.model.GroupStatus
import com.qyl.accountgrabber.model.SchedulerState
import com.qyl.accountgrabber.model.SystemTimeSource
import com.qyl.accountgrabber.scheduler.Scheduler
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Method
import fi.iki.elonen.NanoHTTPD.Response
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * 外部 HTTP 接口（计划书第 6 节）+ 内置 Mock 站点：
 *  GET  /groups、/groups/{id}/accounts、/status、/health（含版本字段）
 *  POST /groups/{id}/continue
 *  Mock：/mock/ 下所有路径（仅 mockEnabled=true 时暴露）
 * 鉴权：apiToken 非空时所有 API 请求须带 X-Api-Token，否则 401（Mock 测试面板不校验）。
 */
class ApiServer(
    port: Int,
    hostname: String,
    private val tokenProvider: () -> String,
    private val groups: GroupRepository,
    private val accounts: AccountRepository,
    private val scheduler: Scheduler,
    private val versionName: String,
    private val versionCode: Long,
    private val mockEnabled: () -> Boolean,
    val mockState: MockState = MockState(),
) : NanoHTTPD(hostname, port) {

    private val mockSite = MockSite(mockState)
    private val time = SystemTimeSource

    override fun serve(session: IHTTPSession): Response {
        val uri = session.uri.trimEnd('/').ifEmpty { "/" }
        return try {
            if (uri == "/mock" || uri.startsWith("/mock/")) {
                if (!mockEnabled()) return err(Response.Status.NOT_FOUND, "NOT_FOUND", "Mock 站点未启用")
                return mockSite.handle(session) ?: err(Response.Status.NOT_FOUND, "NOT_FOUND", "Mock 路径不存在")
            }
            val token = tokenProvider().trim()
            if (token.isNotEmpty()) {
                val given = session.headers["x-api-token"] ?: ""
                if (given != token) return err(Response.Status.UNAUTHORIZED, "UNAUTHORIZED", "缺少或错误的 X-Api-Token")
            }
            route(session, uri)
        } catch (t: Throwable) {
            err(Response.Status.INTERNAL_ERROR, "INTERNAL_ERROR", t.message ?: t.javaClass.simpleName)
        }
    }

    private fun route(session: IHTTPSession, uri: String): Response {
        val method = session.method
        val segs = uri.trim('/').split('/')
        return when {
            method == Method.GET && uri == "/health" -> okJson(buildJsonObject {
                put("status", "ok")
                put("versionName", versionName)
                put("versionCode", versionCode)
                put("serverTime", time.now())
            })
            method == Method.GET && uri == "/status" -> okJson(JsonResponses.statusJson(scheduler.snapshot.value))
            method == Method.GET && uri == "/groups" -> blocking {
                okJson(buildJsonArray { groups.listGroups().forEach { add(JsonResponses.groupJson(it)) } })
            }
            method == Method.GET && segs.size == 3 && segs[0] == "groups" && segs[2] == "accounts" ->
                groupAccounts(session, segs[1].toLongOrNull())
            method == Method.POST && segs.size == 3 && segs[0] == "groups" && segs[2] == "continue" ->
                continueGroup(segs[1].toLongOrNull())
            else -> err(Response.Status.NOT_FOUND, "NOT_FOUND", "未知接口：${method.name} $uri")
        }
    }

    private fun groupAccounts(session: IHTTPSession, groupId: Long?): Response {
        if (groupId == null) return err(Response.Status.BAD_REQUEST, "INVALID_ARGUMENT", "分组 id 非法")
        val page = param(session, "page")?.let { it.toIntOrNull() ?: return err(Response.Status.BAD_REQUEST, "INVALID_ARGUMENT", "page 必须是整数") } ?: 1
        if (page < 1) return err(Response.Status.BAD_REQUEST, "INVALID_ARGUMENT", "page 必须 ≥ 1")
        val pageSize = param(session, "pageSize")?.let { it.toIntOrNull() ?: return err(Response.Status.BAD_REQUEST, "INVALID_ARGUMENT", "pageSize 必须是整数") } ?: 50
        if (pageSize !in 1..200) return err(Response.Status.BAD_REQUEST, "INVALID_ARGUMENT", "pageSize 必须在 1–200")
        val status = when (param(session, "status")?.lowercase()) {
            null, "" -> null
            "success" -> AccountStatus.SUCCESS
            "failed" -> AccountStatus.FAILED
            else -> return err(Response.Status.BAD_REQUEST, "INVALID_ARGUMENT", "status 只能是 success 或 failed")
        }
        return blocking {
            groups.getGroup(groupId) ?: return@blocking err(Response.Status.NOT_FOUND, "GROUP_NOT_FOUND", "分组不存在")
            val total = accounts.countAccounts(groupId, status)
            val items = accounts.listAccounts(groupId, status, null, pageSize, (page - 1) * pageSize)
            okJson(buildJsonObject {
                put("page", page)
                put("pageSize", pageSize)
                put("total", total)
                putJsonArray("items") { items.forEach { add(JsonResponses.accountJson(it)) } }
            })
        }
    }

    private fun continueGroup(groupId: Long?): Response {
        if (groupId == null) return err(Response.Status.BAD_REQUEST, "INVALID_ARGUMENT", "分组 id 非法")
        val snap = scheduler.snapshot.value
        if (snap.state == SchedulerState.IDLE || snap.state == SchedulerState.STOPPED) {
            return err(Response.Status.SERVICE_UNAVAILABLE, "SERVICE_UNAVAILABLE", "调度未运行（服务未启动）")
        }
        return blocking {
            val group = groups.getGroup(groupId) ?: return@blocking err(Response.Status.NOT_FOUND, "GROUP_NOT_FOUND", "分组不存在")
            when {
                snap.state == SchedulerState.PAUSED && snap.currentGroup?.id == groupId -> {
                    val r = scheduler.resume()
                    if (r.ok) {
                        val g = groups.getGroup(groupId)
                        okJson(buildJsonObject {
                            put("action", "resumed")
                            putJsonObject("group") {
                                put("id", groupId)
                                put("status", g?.status?.name ?: GroupStatus.ACTIVE.name)
                            }
                        })
                    } else {
                        err(Response.Status.CONFLICT, "CONFLICT", r.message)
                    }
                }
                snap.state == SchedulerState.STAGNATED && group.status == GroupStatus.COMPLETED && groupId == groups.latestCompletedGroup()?.id -> {
                    val r = scheduler.continueNextGroup()
                    if (r.ok) {
                        val ng = groups.activeGroup()
                        okJson(buildJsonObject {
                            put("action", "nextGroupCreated")
                            putJsonObject("group") {
                                put("id", ng?.id ?: 0L)
                                put("name", ng?.name ?: "")
                                put("status", ng?.status?.name ?: GroupStatus.ACTIVE.name)
                                put("sizeLimit", ng?.sizeLimit ?: 0)
                            }
                        })
                    } else {
                        err(Response.Status.CONFLICT, "CONFLICT", r.message)
                    }
                }
                group.status == GroupStatus.ACTIVE && snap.state == SchedulerState.RUNNING ->
                    err(Response.Status.CONFLICT, "CONFLICT", "该分组正在运行中")
                else -> err(Response.Status.CONFLICT, "CONFLICT", "当前分组状态不允许该操作（当前调度状态：${snap.state.name}）")
            }
        }
    }

    // ---------------- 辅助 ----------------

    private fun param(session: IHTTPSession, key: String): String? = session.parameters[key]?.firstOrNull()

    private fun <T> blocking(block: suspend () -> T): T = runBlocking { withTimeout(10000) { block() } }

    private fun okJson(data: JsonElement): Response =
        NanoHTTPD.newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", JsonResponses.ok(data))

    private fun err(status: Response.IStatus, code: String, message: String): Response =
        NanoHTTPD.newFixedLengthResponse(status, "application/json; charset=utf-8", JsonResponses.error(code, message))

    companion object {
        /** 构造监听地址：bindLan=false 时仅本机回环 */
        fun hostFor(bindLan: Boolean): String = if (bindLan) "0.0.0.0" else "127.0.0.1"
    }
}