package com.qyl.accountgrabber.model

import kotlinx.serialization.Serializable

@Serializable
data class PageRect(
    val x: Float = 0f,
    val y: Float = 0f,
    val width: Float = 0f,
    val height: Float = 0f,
) {
    val area: Float get() = width * height
    val centerX: Float get() = x + width / 2f
    val centerY: Float get() = y + height / 2f
}

@Serializable
data class PageNode(
    val id: Int = 0,
    val text: String = "",
    /** 关联文案：aria-label / placeholder / 关联 label 的文本（由注入脚本附带） */
    val label: String = "",
    val tag: String = "",
    val type: String = "",
    val rect: PageRect = PageRect(),
    val visible: Boolean = true,
    val enabled: Boolean = true,
    val editable: Boolean = false,
    val inputValue: String = "",
    val inputLength: Int = 0,
    val inViewport: Boolean = true,
)

@Serializable
data class PageSnapshot(
    val pageText: String = "",
    val nodes: List<PageNode> = emptyList(),
    val finalUrl: String = "",
    val title: String = "",
    val viewportWidth: Float = 0f,
    val viewportHeight: Float = 0f,
    val devicePixelRatio: Float = 1f,
    val takeAt: Long = 0,
)

@Serializable
data class LoadResult(
    val ok: Boolean = true,
    val finalUrl: String = "",
    val title: String = "",
    val httpError: Int? = null,
    val error: String? = null,
)

@Serializable
data class WaitResult(
    val matched: Boolean = false,
    val text: String = "",
    val nodeId: Int? = null,
)

@Serializable
data class TapResult(
    val ok: Boolean = false,
    val method: String = "",
    val error: String? = null,
    val rect: PageRect? = null,
)

@Serializable
data class WorkerCapabilities(
    val pid: Int = 0,
    val webViewVersion: String = "",
    val profileSupported: Boolean = false,
    val backend: String = "serial",
)

/** 页面操作网关：主进程通过 Worker IPC（RemotePageGateway）实现，测试可用假实现 */
interface PageGateway {
    suspend fun ping(): WorkerCapabilities
    suspend fun load(url: String, timeoutMs: Long): LoadResult
    suspend fun snapshot(): PageSnapshot
    suspend fun waitForText(keywords: List<String>, timeoutMs: Long): WaitResult
    suspend fun tapNode(nodeId: Int, fallbackClick: Boolean = false): TapResult
    suspend fun typeInto(nodeId: Int, value: String): Boolean
    suspend fun screenshot(): String?
    suspend fun clearSession(): Boolean
}