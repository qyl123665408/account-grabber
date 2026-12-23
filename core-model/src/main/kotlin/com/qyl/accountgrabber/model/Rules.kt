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
    val submitButtons: List<String> = listOf("确定", "保存", "修改", "提交"),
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
)