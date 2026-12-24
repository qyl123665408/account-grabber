package com.qyl.accountgrabber.config

import com.qyl.accountgrabber.model.AppConfig
import com.qyl.accountgrabber.model.ClaimFlowModes
import com.qyl.accountgrabber.model.UrlRules
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

data class ValidationResult(val ok: Boolean, val errors: List<String>)

/** AppConfig JSON 编解码与校验（计划书 8.2 校验规则） */
object AppConfigCodec {
    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    fun encode(config: AppConfig): String = json.encodeToString(config)

    fun decode(text: String): AppConfig = json.decodeFromString<AppConfig>(text)

    fun decodeOrNull(text: String): AppConfig? = try {
        decode(text)
    } catch (_: Throwable) {
        null
    }
}

object AppConfigValidator {

    /** 保存配置时的完整校验；返回空列表表示通过。 */
    fun validate(config: AppConfig): List<String> {
        val errors = mutableListOf<String>()
        if (config.successDelaySec !in 0..86400) errors.add("成功后下一轮延迟 successDelaySec 必须在 0–86400（可以为 0，立即进入下一轮）")
        if (config.intervalMinSec < 60) errors.add("异常/未分发最短等待 intervalMinSec 必须 ≥ 60（1 分钟）")
        if (config.intervalInitSec < config.intervalMinSec) errors.add("异常/未分发初始间隔 intervalInitSec 必须 ≥ 下限 intervalMinSec")
        if (config.intervalStepSec < 1) errors.add("退避步长 intervalStepSec 必须 ≥ 1")
        if (config.concurrency !in 1..6) errors.add("并发数 concurrency 必须在 1–6")
        if (config.groupSize !in 1..500) errors.add("分组大小 groupSize 必须在 1–500")
        if (config.httpPort !in 1024..65535) errors.add("HTTP 端口必须在 1024–65535")
        if (config.retryCount !in 0..10) errors.add("重试次数 retryCount 必须在 0–10")
        if (config.pageLoadTimeoutMs !in 1000..120000) errors.add("页面加载超时必须在 1000–120000 ms")
        if (config.waitAfterLoadMs !in 0..60000) errors.add("加载后等待时间必须在 0–60000 ms")
        if (config.stepTimeoutMs !in 500..120000) errors.add("步骤超时必须在 500–120000 ms")
        if (config.settleQuietMs !in 50..5000) errors.add("DOM 静默窗口必须在 50–5000 ms")
        if (config.evidenceRetentionDays !in 1..365) errors.add("证据保留天数必须在 1–365")
        if (config.claimFlowMode !in ClaimFlowModes.all) errors.add("领取流程模式 claimFlowMode 只能是 autoLoginPopup 或 formLogin")
        if (config.claimPopupTimeoutMs !in 1000..120000) errors.add("弹窗等待超时 claimPopupTimeoutMs 必须在 1000–120000 ms")
        if (config.claimPopupCloseTimeoutMs !in 500..60000) errors.add("弹窗关闭超时 claimPopupCloseTimeoutMs 必须在 500–60000 ms")
        if (config.updateCheckIntervalHours !in 1..168) errors.add("自动检查更新间隔必须在 1–168 小时")
        if (config.baseUrl.isNotBlank() && !UrlRules.isHttpUrl(config.baseUrl)) {
            errors.add("网站地址 baseUrl 必须是以 http:// 或 https:// 开头的合法地址")
        }
        if (config.updateCdnBaseUrl.isNotBlank() && !UrlRules.isHttpUrl(config.updateCdnBaseUrl)) {
            errors.add("自有 CDN 基址 updateCdnBaseUrl 必须是 http/https 地址")
        }
        if (config.updateManifestUrl.isNotBlank() && !UrlRules.isHttpUrl(config.updateManifestUrl)) {
            errors.add("更新清单覆盖地址 updateManifestUrl 必须是 http/https 地址")
        }
        return errors
    }

    /** 开始领取前的前置校验：baseUrl 非空且合法、默认小组密码非空。 */
    fun validateForStart(config: AppConfig): List<String> {
        val errors = validate(config).toMutableList()
        if (config.baseUrl.isBlank()) {
            errors.add("请先在设置中填写网站地址 baseUrl")
        }
        if (config.defaultGroupPassword.isBlank()) {
            errors.add("请先在设置中填写默认小组密码（新建分组需要）")
        }
        return errors
    }
}

/** 识别规则 JSON 的校验（计划书 8.1）：JSON 语法、正则可编译、字段类型与关键文案非空。 */
object RuleValidator {

    private val allowedKeys = setOf(
        "schemaVersion", "normalize", "distribution", "login", "settings", "changePassword", "logout", "claim"
    )

    fun validate(text: String): ValidationResult {
        val errors = mutableListOf<String>()
        val root: JsonElement = try {
            AppConfigCodec.json.parseToJsonElement(text)
        } catch (e: Throwable) {
            return ValidationResult(false, listOf("JSON 语法错误：${e.message?.take(160) ?: "无法解析"}"))
        }
        if (root !is JsonObject) return ValidationResult(false, listOf("规则根节点必须是 JSON 对象"))
        if (root.isEmpty()) return ValidationResult(false, listOf("规则不能为空对象"))

        val schema = root["schemaVersion"]?.jsonPrimitive?.takeIf { it.isString == false }?.content?.toIntOrNull()
        if (schema == null || schema < 1) errors.add("schemaVersion 缺失或不是 ≥1 的整数")

        root["distribution"]?.let { el ->
            if (el !is JsonObject) {
                errors.add("distribution 必须是对象")
            } else {
                validateStringList(el, "markers", "distribution.markers", errors, required = true)
                validateRegexList(el, "accountRegex", "distribution.accountRegex", errors, required = true)
                validateRegexList(el, "passwordRegex", "distribution.passwordRegex", errors, required = true)
            }
        } ?: errors.add("缺少 distribution 节点")

        root["login"]?.let { el ->
            if (el !is JsonObject) errors.add("login 必须是对象") else {
                validateStringList(el, "accountLabels", "login.accountLabels", errors)
                validateStringList(el, "passwordLabels", "login.passwordLabels", errors)
                validateStringList(el, "submitButtons", "login.submitButtons", errors)
                validateStringList(el, "successMarkers", "login.successMarkers", errors)
            }
        } ?: errors.add("缺少 login 节点")

        root["changePassword"]?.let { el ->
            if (el !is JsonObject) errors.add("changePassword 必须是对象") else {
                validateStringList(el, "oldPasswordLabels", "changePassword.oldPasswordLabels", errors)
                validateStringList(el, "newPasswordLabels", "changePassword.newPasswordLabels", errors)
                validateStringList(el, "confirmPasswordLabels", "changePassword.confirmPasswordLabels", errors)
                validateStringList(el, "submitButtons", "changePassword.submitButtons", errors)
                validateStringList(el, "successMarkers", "changePassword.successMarkers", errors)
            }
        } ?: errors.add("缺少 changePassword 节点")

        root["settings"]?.let { el ->
            if (el !is JsonObject) errors.add("settings 必须是对象") else {
                validateStringList(el, "entryKeywords", "settings.entryKeywords", errors)
                validateStringList(el, "changePasswordKeywords", "settings.changePasswordKeywords", errors)
            }
        } ?: errors.add("缺少 settings 节点")

        root["logout"]?.let { el ->
            if (el !is JsonObject) errors.add("logout 必须是对象") else {
                validateStringList(el, "buttons", "logout.buttons", errors)
                validateStringList(el, "loggedOutMarkers", "logout.loggedOutMarkers", errors)
                validateStringList(el, "clearLocalStorageKeys", "logout.clearLocalStorageKeys", errors)
                validateStringList(el, "clearSessionStorageKeys", "logout.clearSessionStorageKeys", errors)
            }
        } ?: errors.add("缺少 logout 节点")

        // claim 块为 V1.02 新增，可缺省（旧 rules.json 仍合法，内存使用默认值）
        root["claim"]?.let { el ->
            if (el !is JsonObject) {
                errors.add("claim 必须是对象")
            } else {
                el["popup"]?.let { p ->
                    if (p !is JsonObject) errors.add("claim.popup 必须是对象") else {
                        validateStringList(p, "markers", "claim.popup.markers", errors)
                        validateRegexList(p, "accountRegex", "claim.popup.accountRegex", errors)
                        validateRegexList(p, "passwordRegex", "claim.popup.passwordRegex", errors)
                        p["close"]?.let { c ->
                            if (c !is JsonObject) errors.add("claim.popup.close 必须是对象") else {
                                c["iconMode"]?.let { v -> if (v !is JsonPrimitive || v.isString) errors.add("claim.popup.close.iconMode 必须是布尔值") }
                                validateStringList(c, "ariaLabels", "claim.popup.close.ariaLabels", errors)
                                validateStringList(c, "ocrTokens", "claim.popup.close.ocrTokens", errors)
                                c["ocrFallback"]?.let { v -> if (v !is JsonPrimitive || v.isString) errors.add("claim.popup.close.ocrFallback 必须是布尔值") }
                            }
                        }
                    }
                }
                el["changePasswordForm"]?.let { c ->
                    if (c !is JsonObject) errors.add("claim.changePasswordForm 必须是对象") else {
                        validateStringList(c, "entry", "claim.changePasswordForm.entry", errors)
                        validateStringList(c, "pageMarkers", "claim.changePasswordForm.pageMarkers", errors)
                        validateStringList(c, "submitButtons", "claim.changePasswordForm.submitButtons", errors)
                        validateStringList(c, "successMarkers", "claim.changePasswordForm.successMarkers", errors)
                        validateStringList(c, "passwordFieldRoles", "claim.changePasswordForm.passwordFieldRoles", errors)
                        c["keepAccountField"]?.let { v -> if (v !is JsonPrimitive || v.isString) errors.add("claim.changePasswordForm.keepAccountField 必须是布尔值") }
                    }
                }
                el["autoLogin"]?.let { a ->
                    if (a !is JsonObject) errors.add("claim.autoLogin 必须是对象") else {
                        validateStringList(a, "loggedInMarkers", "claim.autoLogin.loggedInMarkers", errors)
                        validateStringList(a, "loggedOutMarkers", "claim.autoLogin.loggedOutMarkers", errors)
                    }
                }
                el["navigation"]?.let { n ->
                    if (n !is JsonObject) errors.add("claim.navigation 必须是对象") else {
                        validateStringList(n, "homeTab", "claim.navigation.homeTab", errors)
                        validateStringList(n, "mineTab", "claim.navigation.mineTab", errors)
                        validateStringList(n, "settingsEntry", "claim.navigation.settingsEntry", errors)
                        validateStringList(n, "changePasswordEntry", "claim.navigation.changePasswordEntry", errors)
                        validateStringList(n, "logoutEntry", "claim.navigation.logoutEntry", errors)
                        validateStringList(n, "confirm", "claim.navigation.confirm", errors)
                    }
                }
            }
        }

        val unknown = root.keys - allowedKeys
        if (unknown.isNotEmpty()) {
            // 仅提示，不阻断（向后兼容自定义扩展字段）
        }
        return ValidationResult(errors.isEmpty(), errors)
    }

    private fun validateStringList(obj: JsonObject, key: String, path: String, errors: MutableList<String>, required: Boolean = false) {
        val el = obj[key]
        if (el == null) {
            if (required) errors.add("$path 缺失")
            return
        }
        val arr = try {
            el.jsonArray
        } catch (_: Throwable) {
            errors.add("$path 必须是字符串数组")
            return
        }
        if (arr.isEmpty()) {
            if (required) errors.add("$path 不能为空数组")
            return
        }
        arr.forEachIndexed { i, item ->
            val s = (item as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (s.isNullOrBlank()) errors.add("$path[$i] 必须是非空字符串")
        }
    }

    private fun validateRegexList(obj: JsonObject, key: String, path: String, errors: MutableList<String>, required: Boolean = false) {
        val el = obj[key]
        if (el == null) {
            if (required) errors.add("$path 缺失")
            return
        }
        val arr = try {
            el.jsonArray
        } catch (_: Throwable) {
            errors.add("$path 必须是字符串数组")
            return
        }
        if (arr.isEmpty()) {
            if (required) errors.add("$path 不能为空数组")
            return
        }
        arr.forEachIndexed { i, item ->
            val s = (item as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (s.isNullOrBlank()) {
                errors.add("$path[$i] 必须是非空字符串")
            } else {
                try {
                    Regex(s)
                } catch (e: Throwable) {
                    errors.add("$path[$i] 正则无法编译：${e.message?.take(80)}")
                }
            }
        }
    }
}