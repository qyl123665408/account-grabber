package com.qyl.accountgrabber.server

import com.qyl.accountgrabber.model.AccountInfo
import com.qyl.accountgrabber.model.AccountStatus
import com.qyl.accountgrabber.model.GroupInfo
import com.qyl.accountgrabber.model.SchedulerSnapshot
import com.qyl.accountgrabber.model.SchedulerState
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** 统一 JSON 响应（计划书第 6 节）：成功 {"ok":true,"data":...}；失败 {"ok":false,"error":{"code","message"}} */
object JsonResponses {

    fun ok(data: Any?): String = buildJsonObject {
        put("ok", true)
        when (data) {
            null -> put("data", kotlinx.serialization.json.JsonNull)
            is kotlinx.serialization.json.JsonElement -> put("data", data)
            else -> put("data", data.toString())
        }
    }.toString()

    fun ok(data: kotlinx.serialization.json.JsonElement): String = buildJsonObject {
        put("ok", true)
        put("data", data)
    }.toString()

    fun error(code: String, message: String): String = buildJsonObject {
        put("ok", false)
        putJsonObject("error") {
            put("code", code)
            put("message", message)
        }
    }.toString()

    fun groupJson(g: GroupInfo): JsonObject = buildJsonObject {
        put("id", g.id)
        put("name", g.name)
        put("status", g.status.name)
        put("sizeLimit", g.sizeLimit)
        put("claimed", g.claimed)
        put("groupPassword", g.groupPassword)
        put("createdAt", g.createdAt)
        g.completedAt?.let { put("completedAt", it) }
    }

    fun accountJson(a: AccountInfo): JsonObject = buildJsonObject {
        put("id", a.id)
        put("username", a.username)
        put("password", a.password)
        put("initPassword", a.initPassword)
        put("status", a.status.name.lowercase())
        put("createdAt", a.createdAt)
        a.sourceTaskId?.let { put("sourceTaskId", it) }
        a.sourceSlot?.let { put("sourceSlot", it) }
        a.failureStep?.let { put("failureStep", it) }
        a.lastError?.let { put("lastError", it) }
    }

    fun statusJson(s: SchedulerSnapshot): JsonObject {
        val nextRun = s.tasks.mapNotNull { it.nextRunAt }.minOrNull()
        val countdown = s.tasks.filter { it.nextRunAt != null }.minOfOrNull { it.countdownSec } ?: 0
        return buildJsonObject {
            put("mode", s.mode.name.lowercase())
            put("isolationBackend", s.isolationBackend)
            put("incognito", s.incognito)
            put("running", s.running)
            put("stagnated", s.stagnated)
            put("state", s.state.name)
            s.currentGroup?.let { g ->
                putJsonObject("currentGroup") {
                    put("id", g.id)
                    put("name", g.name)
                    put("claimed", g.claimed)
                    put("sizeLimit", g.sizeLimit)
                }
            } ?: put("currentGroup", kotlinx.serialization.json.JsonNull)
            if (nextRun != null) put("nextRunAt", nextRun) else put("nextRunAt", kotlinx.serialization.json.JsonNull)
            put("countdownSec", countdown)
            put("concurrency", s.concurrency)
            putJsonArray("tasks") {
                s.tasks.forEach { t ->
                    add(buildJsonObject {
                        put("slot", t.slot)
                        put("state", t.state.name)
                        put("intervalSec", t.intervalSec)
                        if (t.nextRunAt != null) put("nextRunAt", t.nextRunAt) else put("nextRunAt", kotlinx.serialization.json.JsonNull)
                        put("countdownSec", t.countdownSec)
                        put("lastResult", t.lastResult)
                    })
                }
            }
            put("serverTime", s.serverTime)
        }
    }

    fun statusValue(s: SchedulerSnapshot): String = s.state.name
}