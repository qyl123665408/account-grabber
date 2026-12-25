package com.qyl.accountgrabber.model

import kotlinx.serialization.Serializable

/** 识别规则（计划书 8.1，全部外置为 JSON，网站改版只改规则） */
@Serializable
data class Rules(
    val schemaVersion: Int = 1,
    val normalize: NormalizeRules = NormalizeRules(),
    val distribution: DistributionRules = DistributionRules(),
    val login: LoginRules = LoginRules(),
    val settings: SettingsRules = SettingsRules(),
    val changePassword: ChangePasswordRules = ChangePasswordRules(),
    val logout: LogoutRules = LogoutRules(),
    /** 计划书 1.02：注册成功自动登录弹窗领取流程（与旧表单登录流程并存，由 config.claimFlowMode 切换） */
    val claim: ClaimRules = ClaimRules(),
    /** addfunction1.0：任务中心每日任务站点选择器/路由/存储/API 配置 */
    val daily: DailyRules = DailyRules(),
)

@Serializable
data class DailyRules(
    val homeRoute: String = "/pages/index/index",
    val infoRoute: String = "/pages/comic/info",
    val contentRoute: String = "/pages/comic/content",
    val taskRoute: String = "/pages/extents/task",
    /** 底部 tab「我的」用户中心（游客态「请登录」，登录后底部「退出登录」） */
    val userRoute: String = "/pages/user/index",
    /** 独立登录页（账号/密码表单，每日登录首跳目标） */
    val loginRoute: String = "/pages/extents/login",
    /** 我的漫画/书架页（非 tab，仅从用户中心或任务流程 navigateTo 进入） */
    val myRoute: String = "/pages/my/index",
    val cardSelector: String = ".mh-item",
    val shelfBtnSelector: String = ".m-btn",
    val likeBtnSelector: String = ".v-btn",
    val likeDoneSelector: String = ".v-btn-dis",
    val readBtnSelector: String = ".m-btn2",
    val taskRowSelector: String = ".t-m-list-view-item",
    val rewardBtnSelector: String = ".l-v-i-r-btn-give",
    val signDoneSelector: String = ".b-mask",
    /** 书架页顶栏「编辑」节点（真实站点：.m-c-menu 内右侧 .m-c-m-r，文本恰为“编辑”，容器本身不绑定点击） */
    val shelfMenuSelector: String = ".m-c-menu .m-c-m-r",
    /** 书架编辑态的「完成」节点（真实站点：.edit-btn，同时存在“清空/完成”两个，按文本匹配） */
    val shelfDoneSelector: String = ".m-c-menu .edit-btn",
    val shelfDeleteSelector: String = ".close-btn",
    val taskNoRead: Int = 2,
    val taskNoLike: Int = 4,
    val taskNoShelf: Int = 6,
    val taskNoWatch: Int = 1,
    val localTaskProgressKey: String = "task1",
    val localTaskConfigKey: String = "taskConfig",
    val localFavKey: String = "favList",
    val localPraiseKey: String = "praiseList",
    val localUserInfoKey: String = "userInfo",
    val localMemberSessionKey: String = "memberSession",
    val localGuestKey: String = "isGuest",
    val sessionAnnouncementKey: String = "announcement:home",
    val apiUserInfo: String = "user/getUserInfo",
    val apiTaskList: String = "user/getTaskList",
    val apiCheckSign: String = "user/checkSign",
    val apiUpdateFav: String = "user/updateUserFav",
    val storageKeyLocal: String = "local",
    val storageKeySession: String = "session",
)

/** 计划书 1.02 领取流程规则块 */
@Serializable
data class ClaimRules(
    val popup: ClaimPopupRules = ClaimPopupRules(),
    val changePasswordForm: ClaimChangePasswordRules = ClaimChangePasswordRules(),
    val autoLogin: ClaimAutoLoginRules = ClaimAutoLoginRules(),
    val navigation: ClaimNavigationRules = ClaimNavigationRules(),
)

@Serializable
data class ClaimPopupRules(
    val markers: List<String> = listOf("您已成功注册", "账号", "密码", "请截图保存"),
    val accountRegex: List<String> = listOf(
        "(?:账号|帐号|用户名|登录名)\\s*[:：]?\\s*([A-Za-z0-9][A-Za-z0-9._@-]{1,63})"
    ),
    val passwordRegex: List<String> = listOf(
        "(?:初始)?密码\\s*[:：]?\\s*([!-~]{4,64})"
    ),
    val close: ClaimPopupCloseRules = ClaimPopupCloseRules(),
)

@Serializable
data class ClaimPopupCloseRules(
    val iconMode: Boolean = true,
    val ariaLabels: List<String> = listOf("关闭", "close", "Close", "×", "✕", "✖"),
    val ocrTokens: List<String> = listOf("×", "✕", "✖", "x", "X"),
    val ocrFallback: Boolean = true,
)

@Serializable
data class ClaimChangePasswordRules(
    val entry: List<String> = listOf("密码修改", "修改密码", "修改账户密码", "修改帐户密码", "更改密码", "重置密码"),
    val pageMarkers: List<String> = listOf("修改账户密码", "修改帐户密码", "首次修改将使用本机保存的原密码"),
    val submitButtons: List<String> = listOf("确认修改", "确定", "保存", "修改", "提交"),
    val successMarkers: List<String> = listOf("修改成功", "密码修改成功", "操作成功"),
    /** 仅两个密码框，按页面顺序：第一个=新密码，第二个=确认新密码 */
    val passwordFieldRoles: List<String> = listOf("new", "confirm"),
    val keepAccountField: Boolean = true,
)

@Serializable
data class ClaimAutoLoginRules(
    /** V1.09：只认「退出登录」这类强标志；「系统设置」「任务中心」在未登录我的页也会出现，不能作为已登录依据 */
    val loggedInMarkers: List<String> = listOf("退出登录"),
    val loggedOutMarkers: List<String> = listOf("请登录", "密码：请登录", "密码登录", "账号登录"),
)

@Serializable
data class ClaimNavigationRules(
    val homeTab: List<String> = listOf("首页"),
    val mineTab: List<String> = listOf("我的", "我"),
    val settingsEntry: List<String> = listOf("系统设置", "设置"),
    val changePasswordEntry: List<String> = listOf("密码修改", "修改密码", "更改密码", "重置密码"),
    val logoutEntry: List<String> = listOf(
        "退出登录", "退出登陆", "退出帐号", "退出账号", "退出当前账号", "退出当前帐号",
    ),
    val confirm: List<String> = listOf("确定", "确认", "退出"),
)

@Serializable
data class NormalizeRules(
    val trim: Boolean = true,
    val collapseSpaces: Boolean = true,
)

@Serializable
data class DistributionRules(
    val markers: List<String> = listOf("账号", "密码", "初始密码", "已为您分配"),
    val accountRegex: List<String> = listOf(
        "(?:账号|用户名|登录名)\\s*[:：]?\\s*([A-Za-z0-9][A-Za-z0-9._@-]{1,63})"
    ),
    val passwordRegex: List<String> = listOf(
        "(?:初始)?密码\\s*[:：]?\\s*([!-~]{4,64})"
    ),
)

@Serializable
data class LoginRules(
    val accountLabels: List<String> = listOf("账号", "用户名", "登录账号", "手机号/账号"),
    val passwordLabels: List<String> = listOf("密码", "登录密码"),
    val submitButtons: List<String> = listOf("登录", "立即登录"),
    val successMarkers: List<String> = listOf("系统设置", "退出登录", "个人中心"),
)

@Serializable
data class SettingsRules(
    val entryKeywords: List<String> = listOf("系统设置", "设置"),
    // 实测站点系统设置页的入口文案是“密码修改”（词序与常见写法相反），一并纳入
    val changePasswordKeywords: List<String> = listOf("修改密码", "更改密码", "重置密码", "密码修改", "修改帐户密码", "修改账户密码"),
)

@Serializable
data class ChangePasswordRules(
    val oldPasswordLabels: List<String> = listOf("原密码", "当前密码", "旧密码"),
    val newPasswordLabels: List<String> = listOf("新密码", "新登录密码"),
    val confirmPasswordLabels: List<String> = listOf("确认密码", "确认新密码", "重复密码"),
    val submitButtons: List<String> = listOf("确认修改", "确定", "保存", "修改", "提交"),
    val successMarkers: List<String> = listOf("修改成功", "密码修改成功", "操作成功"),
)

@Serializable
data class LogoutRules(
    // 安全白名单（参考文档 §4.1）：不含裸“退出 / 注销”，避免误点危险操作
    val buttons: List<String> = listOf(
        "退出登录", "退出登陆", "退出帐号", "退出账号", "退出当前账号", "退出当前帐号",
        "退出此账号", "退出此帐号", "安全退出", "注销登录",
    ),
    val loggedOutMarkers: List<String> = listOf("登录", "账号登录"),
    /** V1.013：退出成功后清理的 localStorage 键（站点实测退出写入 isGuest=1，阻断下一轮分发） */
    val clearLocalStorageKeys: List<String> = listOf("isGuest"),
    /** V1.013：退出成功后清理的 sessionStorage 键（公告弹窗每会话只弹一次，同会话 reload 会抑制账号弹窗） */
    val clearSessionStorageKeys: List<String> = listOf("announcement:home"),
)