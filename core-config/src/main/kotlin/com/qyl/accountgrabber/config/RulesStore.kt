package com.qyl.accountgrabber.config

import com.qyl.accountgrabber.model.DailyRules
import com.qyl.accountgrabber.model.Rules
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/** 规则读写：默认规则来自代码内默认值，首次启动复制为 files/rules.json（计划书 8.1）。 */
object RulesCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    fun defaultRules(): Rules = Rules()

    fun defaultJson(): String = json.encodeToString(defaultRules())

    fun encode(rules: Rules): String = json.encodeToString(rules)

    fun decode(text: String): Rules = json.decodeFromString<Rules>(text)

    /** 旧版落盘规则补丁：已安装设备上的 rules.json 不含后续新增的兼容词，读取时合并并写回 */
    private val COMPAT_CHANGE_PASSWORD_KEYWORDS = listOf("密码修改", "修改帐户密码", "修改账户密码")
    private val BARE_LOGOUT_WORDS = setOf("退出", "注销")
    private val COMPAT_LOGOUT_BUTTONS = listOf(
        "退出登录", "退出登陆", "退出帐号", "退出账号", "退出当前账号", "退出当前帐号",
        "退出此账号", "退出此帐号", "安全退出", "注销登录",
    )
    private val AUTO_LOGIN_DEFAULT_LOGGED_IN = listOf("退出登录")
    private val AUTO_LOGIN_DEFAULT_LOGGED_OUT = listOf("请登录", "密码：请登录", "密码登录", "账号登录")
    private val AUTO_LOGIN_OLD_DEFAULT_LOGGED_OUT = listOf("请登录", "密码登录", "账号登录")
    /** V1.03 移除「任务中心」；V1.09 实测未登录我的页也显示「系统设置」，两者都不能作为已登录标志 */
    private val AUTO_LOGIN_REMOVED_MARKERS = setOf("任务中心", "系统设置")
    /** v1.1.3：旧默认把「编辑」点在整个 .m-c-menu 容器上（真实站点容器无点击事件），迁移到右侧 .m-c-m-r */
    private const val OLD_SHELF_MENU_SELECTOR = ".m-c-menu"
    private val SHELF_EDIT_DEFAULT = DailyRules().shelfMenuSelector
    private val SHELF_DONE_DEFAULT = DailyRules().shelfDoneSelector

    fun migrate(rules: Rules): Rules {
        val oldSettings = rules.settings
        val changeKeywords = oldSettings.changePasswordKeywords +
            COMPAT_CHANGE_PASSWORD_KEYWORDS.filterNot { it in oldSettings.changePasswordKeywords }
        val oldLogout = rules.logout
        val safeButtons = oldLogout.buttons.filterNot { it.trim() in BARE_LOGOUT_WORDS }
        val logoutButtons = safeButtons + COMPAT_LOGOUT_BUTTONS.filterNot { it in safeButtons }
        val oldCp = rules.changePassword
        // 实测站点改密提交按钮为“确认修改”，旧规则仅含 确定/保存/修改/提交 时会点空
        val submitButtons = if ("确认修改" in oldCp.submitButtons) oldCp.submitButtons
            else listOf("确认修改") + oldCp.submitButtons
        // V1.03/V1.09：未登录我的页也会出现「任务中心」「系统设置」，不能作为已登录标志；清理后为空补「退出登录」
        val oldAuto = rules.claim.autoLogin
        val cleanedLoggedIn = oldAuto.loggedInMarkers
            .map { it.trim() }
            .filter { it.isNotEmpty() && it !in AUTO_LOGIN_REMOVED_MARKERS }
            .distinct()
        val loggedInMarkers = cleanedLoggedIn.ifEmpty { AUTO_LOGIN_DEFAULT_LOGGED_IN }
        val loggedOutMarkers = if (oldAuto.loggedOutMarkers == AUTO_LOGIN_OLD_DEFAULT_LOGGED_OUT) {
            AUTO_LOGIN_DEFAULT_LOGGED_OUT
        } else {
            oldAuto.loggedOutMarkers
        }
        val newAuto = oldAuto.copy(loggedInMarkers = loggedInMarkers, loggedOutMarkers = loggedOutMarkers)
        // v1.1.3：旧默认 .m-c-menu 容器无点击事件，迁移到真实站点可点击的 .m-c-menu .m-c-m-r
        val oldDaily = rules.daily
        val migratedShelfMenu = oldDaily.shelfMenuSelector.trim().let { sel ->
            if (sel.isEmpty() || sel == OLD_SHELF_MENU_SELECTOR) SHELF_EDIT_DEFAULT else oldDaily.shelfMenuSelector
        }
        val newDaily = oldDaily.copy(
            shelfMenuSelector = migratedShelfMenu,
            shelfDoneSelector = oldDaily.shelfDoneSelector.ifBlank { SHELF_DONE_DEFAULT },
        )
        if (changeKeywords == oldSettings.changePasswordKeywords && logoutButtons == oldLogout.buttons &&
            submitButtons == oldCp.submitButtons && newAuto == oldAuto && newDaily == oldDaily
        ) return rules
        return rules.copy(
            settings = oldSettings.copy(changePasswordKeywords = changeKeywords),
            changePassword = oldCp.copy(submitButtons = submitButtons),
            logout = oldLogout.copy(buttons = logoutButtons),
            claim = rules.claim.copy(autoLogin = newAuto),
            daily = newDaily,
        )
    }
}

class RulesStore(private val file: File) {

    fun ensureExists(): Unit {
        if (!file.exists()) {
            file.parentFile?.mkdirs()
            file.writeText(RulesCodec.defaultJson(), Charsets.UTF_8)
        }
    }

    fun load(): Rules {
        ensureExists()
        return try {
            val decoded = RulesCodec.decode(file.readText(Charsets.UTF_8))
            val merged = RulesCodec.migrate(decoded)
            if (merged != decoded) {
                try {
                    file.writeText(RulesCodec.encode(merged), Charsets.UTF_8)
                } catch (_: Throwable) {
                }
            }
            merged
        } catch (_: Throwable) {
            RulesCodec.defaultRules()
        }
    }

    fun loadRaw(): String {
        ensureExists()
        return file.readText(Charsets.UTF_8)
    }

    /** 校验通过后保存（热加载：下次 load() 即生效）。 */
    fun saveRaw(text: String): ValidationResult {
        val result = RuleValidator.validate(text)
        if (!result.ok) return result
        RulesCodec.decode(text) // 确保可反序列化
        file.parentFile?.mkdirs()
        file.writeText(text, Charsets.UTF_8)
        return result
    }

    fun resetToDefault() {
        file.parentFile?.mkdirs()
        file.writeText(RulesCodec.defaultJson(), Charsets.UTF_8)
    }
}