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
    /** class 属性原文（用于识别自定义按钮 / 导航项等） */
    val className: String = "",
    val role: String = "",
    /** 复选框是否已勾选（协议未勾选检测用） */
    val checked: Boolean = false,
    /** 位于弹层容器内（role=dialog/alertdialog、aria-modal=true 或 modal/dialog 等浮层） */
    val inDialog: Boolean = false,
    /** 语义可点击（含 uni-button/van-button/.btn 等自定义按钮） */
    val clickable: Boolean = false,
    /** 中心点被祖先 overflow hidden/clip 裁剪 */
    val clipped: Boolean = false,
    /** 视口内中心点被其他元素遮挡 */
    val obscured: Boolean = false,
    /** 遮挡物摘要（tag#id.class[pos,z-index,pointer-events,text]），退出失败诊断用 */
    val obscuredBy: String = "",
    /** 位于 header/nav/footer/顶栏/底栏/tabbar 等导航条容器内 */
    val inBar: Boolean = false,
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
    /** V1.1.1：当前最上层可见弹窗根的视觉文本（innerText，按行保留；无弹窗时为空） */
    val dialogText: String = "",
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

/** DOM 级弹层确认结果（V1.11：绕过离屏 WebView opacity/visibility 过滤，直接找弹层主按钮并 DOM click） */
@Serializable
data class ModalConfirmResult(
    val found: Boolean = false,
    val clicked: Boolean = false,
    val text: String = "",
    val tag: String = "",
    val className: String = "",
    val container: String = "",
    val rect: PageRect? = null,
    val candidates: List<String> = emptyList(),
    val reason: String = "",
)

/** V1.013：退出后清理站点存储键的结果（由 Worker 在页面 JS 中删除并回读验证） */
@Serializable
data class StorageCleanupResult(
    val ok: Boolean = false,
    val stillLocal: List<String> = emptyList(),
    val stillSession: List<String> = emptyList(),
    val reason: String = "",
)

@Serializable
data class WorkerCapabilities(
    val pid: Int = 0,
    val webViewVersion: String = "",
    val profileSupported: Boolean = false,
    val backend: String = "serial",
)

/** JS confirm 自动确认策略（登录/退出/切换通用适配参考 §2.3） */
object DialogAutoConfirm {
    const val OFF = "off"
    const val LOGOUT_SWITCH = "logout_switch"

    /** 仅退出/切换语境下的 confirm 文案允许自动确认 */
    private val pattern = Regex("退出登录|退出当前账号|退出账号|退出帐号|切换账号|切换帐号|更换账号|更换帐号")

    fun shouldAccept(mode: String, message: String?): Boolean =
        mode == LOGOUT_SWITCH && message != null && pattern.containsMatchIn(message)
}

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

    /** 刷新当前页面（退出登录后刷新再关闭页面用）；默认假实现返回 false */
    suspend fun refresh(): Boolean = false

    /** 关闭当前槽位页面（保留 Cookie/Profile，仅销毁 WebView）；默认假实现返回 false */
    suspend fun closePage(): Boolean = false

    /** 滚动到页面底部（我的页懒加载退出入口用）；默认假实现返回 false */
    suspend fun scrollToBottom(): Boolean = false

    /** 把指定快照节点滚入视口中央（直接定位“退出登录”按钮用）；默认假实现返回 false */
    suspend fun scrollNodeIntoView(nodeId: Int): Boolean = false

    /** 同站历史回退一次（二级页找不到入口时）；默认不支持 */
    suspend fun goBack(): Boolean = false

    /** 设置 window.confirm 自动确认策略（DialogAutoConfirm.OFF / LOGOUT_SWITCH）；默认不支持 */
    suspend fun setDialogAutoConfirm(mode: String): Boolean = false

    /** 按 CSS 坐标点击（OCR 兜底点弹窗图标小叉用）；默认不支持 */
    suspend fun tapAt(x: Float, y: Float, viewportWidth: Float): Boolean = false

    /** DOM 级退出确认弹层兜底：在页面弹层容器内找主确认按钮并 DOM click（绕过 opacity/节点过滤）；默认不支持 */
    suspend fun clickModalConfirm(): ModalConfirmResult = ModalConfirmResult(reason = "UNSUPPORTED")

    /** V1.013：删除指定 localStorage/sessionStorage 键并回读验证；默认假实现返回不支持 */
    suspend fun clearStorageKeys(
        localStorageKeys: List<String>,
        sessionStorageKeys: List<String>,
    ): StorageCleanupResult = StorageCleanupResult(ok = false, reason = "UNSUPPORTED")

    // ---- v1.1.0 每日任务窄能力（默认假实现不支持，便于旧测试桩兼容） ----

    /** 清 Profile 后通过同源启动页写 isGuest 并打开站点（不触发自动注册） */
    suspend fun bootstrapDailyGuest(baseUrl: String): DailyBootstrapResult = DailyBootstrapResult(reason = "UNSUPPORTED")

    /** uni.navigateTo / uni.switchTab（离开书架页必须用 navigateTo，不能用 goBack/switchTab 替代） */
    suspend fun dailyNavigate(route: String, switchTab: Boolean = false): Boolean = false

    /** 按 CSS 选择器查询页面（可带文本过滤与 nth），返回当前 URL 与命中信息 */
    suspend fun dailyQuery(selector: String, textEquals: String? = null, nth: Int = 0): DailyDomResult = DailyDomResult(reason = "UNSUPPORTED")

    /** 按 CSS 选择器 DOM click（可带文本过滤/nth 或点击全部），避免离屏/坐标点击差异 */
    suspend fun dailyClick(selector: String, textEquals: String? = null, nth: Int = 0, all: Boolean = false): DailyDomResult = DailyDomResult(reason = "UNSUPPORTED")

    /** 读取白名单 localStorage/sessionStorage 原始字符串值 */
    suspend fun dailyReadStorage(scope: String, keys: List<String>): DailyStorageResult = DailyStorageResult(reason = "UNSUPPORTED")

    /** 在当前页面上下文调用白名单 $httpRequest 端点（仅校验/兜底；领奖必须走 UI） */
    suspend fun dailyCallApi(endpoint: String, dataJson: String): DailyApiResult = DailyApiResult(error = "UNSUPPORTED")
}