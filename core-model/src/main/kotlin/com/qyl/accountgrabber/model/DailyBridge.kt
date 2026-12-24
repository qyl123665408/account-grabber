package com.qyl.accountgrabber.model

import kotlinx.serialization.Serializable

/** v1.1.0：每日任务游客启动结果（清 Profile 后同源写 isGuest，再打开站点） */
@Serializable
data class DailyBootstrapResult(
    val ok: Boolean = false,
    val finalUrl: String = "",
    val hasGuestFlag: Boolean = false,
    val hasUserInfo: Boolean = false,
    val reason: String = "",
)

/** v1.1.0：页面 DOM 查询/点击结果（按规则选择器执行，点击走 DOM click） */
@Serializable
data class DailyDomResult(
    val ok: Boolean = false,
    val found: Boolean = false,
    val clicked: Int = 0,
    val count: Int = 0,
    val text: String = "",
    val value: String = "",
    val url: String = "",
    val reason: String = "",
)

/** v1.1.0：读取 localStorage / sessionStorage 白名单键，json 为键到原始字符串的 JSON 映射 */
@Serializable
data class DailyStorageResult(
    val ok: Boolean = false,
    val json: String = "{}",
    val reason: String = "",
)

/** v1.1.0：页面上下文 $httpRequest 白名单 API 调用结果 */
@Serializable
data class DailyApiResult(
    val ok: Boolean = false,
    val raw: String = "",
    val error: String = "",
)