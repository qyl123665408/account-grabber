package com.qyl.accountgrabber.config

import com.qyl.accountgrabber.model.AppConfig
import com.qyl.accountgrabber.model.Rules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigValidationTest {

    @Test fun defaultConfigIsValid() {
        assertTrue(AppConfigValidator.validate(AppConfig()).isEmpty())
    }

    @Test fun configJsonRoundTripUsesDefaultsAndIgnoresUnknown() {
        val decoded = AppConfigCodec.decode("""{"intervalInitSec": 300, "futureField": true}""")
        assertEquals(300, decoded.intervalInitSec)
        assertEquals(0, decoded.successDelaySec)
        assertEquals(30, decoded.intervalStepSec)
        assertEquals(24, decoded.updateCheckIntervalHours)
        assertEquals("", decoded.updateCdnBaseUrl)
        val json = AppConfigCodec.encode(decoded)
        assertEquals(300, AppConfigCodec.decode(json).intervalInitSec)
    }

    @Test fun invalidPortConcurrencyIntervalGroupRejected() {
        val errs = AppConfigValidator.validate(
            AppConfig(
                httpPort = 80,
                concurrency = 7,
                intervalInitSec = 20,
                intervalMinSec = 60,
                intervalStepSec = 0,
                groupSize = 501,
                retryCount = 11,
            )
        )
        assertTrue(errs.any { it.contains("端口") })
        assertTrue(errs.any { it.contains("并发") })
        assertTrue(errs.any { it.contains("初始间隔") })
        assertTrue(errs.any { it.contains("步长") })
        assertTrue(errs.any { it.contains("分组大小") })
        assertTrue(errs.any { it.contains("重试") })
        assertTrue(AppConfig().copy(intervalMinSec = 30).let { AppConfigValidator.validate(it).any { e -> e.contains("最短等待") } })
        assertTrue(AppConfigValidator.validate(AppConfig(successDelaySec = -1)).any { it.contains("成功后下一轮延迟") })
        assertTrue(AppConfigValidator.validate(AppConfig(successDelaySec = 86401)).any { it.contains("成功后下一轮延迟") })
        assertTrue(AppConfigValidator.validate(AppConfig(successDelaySec = 0)).isEmpty())
        assertTrue(AppConfigValidator.validate(AppConfig(successDelaySec = 30)).isEmpty())
    }

    @Test fun baseUrlMustBeHttpAndNonEmptyToStart() {
        assertTrue(AppConfigValidator.validate(AppConfig(baseUrl = "ftp://x")).isNotEmpty())
        val startErrs = AppConfigValidator.validateForStart(AppConfig(baseUrl = "", defaultGroupPassword = ""))
        assertTrue(startErrs.any { it.contains("baseUrl") })
        assertTrue(startErrs.any { it.contains("默认小组密码") })
        assertTrue(AppConfigValidator.validateForStart(AppConfig(baseUrl = "http://127.0.0.1:8080/mock/", defaultGroupPassword = "Team@2026")).isEmpty())
    }

    @Test fun updateFieldsValidated() {
        assertTrue(AppConfigValidator.validate(AppConfig(updateCheckIntervalHours = 0)).any { it.contains("小时") })
        assertTrue(AppConfigValidator.validate(AppConfig(updateCdnBaseUrl = "not a url")).any { it.contains("CDN") })
        assertTrue(AppConfigValidator.validate(AppConfig(updateManifestUrl = "ftp://x")).any { it.contains("清单") })
        assertTrue(AppConfigValidator.validate(AppConfig(updateCdnBaseUrl = "https://cdn.example.com/ag")).isEmpty())
    }

    @Test fun claimFlowConfigValidated() {
        assertTrue(AppConfigValidator.validate(AppConfig(claimFlowMode = "unknown")).any { it.contains("claimFlowMode") })
        assertTrue(AppConfigValidator.validate(AppConfig(claimPopupTimeoutMs = 200)).any { it.contains("claimPopupTimeoutMs") })
        assertTrue(AppConfigValidator.validate(AppConfig(claimPopupCloseTimeoutMs = 100)).any { it.contains("claimPopupCloseTimeoutMs") })
        assertTrue(AppConfigValidator.validate(AppConfig(claimFlowMode = "formLogin", claimPopupTimeoutMs = 1000, claimPopupCloseTimeoutMs = 500)).isEmpty())
    }

    @Test fun oldRulesJsonWithoutClaimStillValid() {
        val json = RulesCodec.defaultJson()
        val node = kotlinx.serialization.json.Json.parseToJsonElement(json) as kotlinx.serialization.json.JsonObject
        val stripped = kotlinx.serialization.json.JsonObject(node - "claim").toString()
        assertTrue(RuleValidator.validate(stripped).errors.toString(), RuleValidator.validate(stripped).ok)
        val rules = RulesCodec.decode(stripped)
        assertEquals("您已成功注册", rules.claim.popup.markers.first())
        assertEquals(listOf("new", "confirm"), rules.claim.changePasswordForm.passwordFieldRoles)
        assertEquals(listOf("isGuest"), rules.logout.clearLocalStorageKeys)
        assertEquals(listOf("announcement:home"), rules.logout.clearSessionStorageKeys)
        assertTrue(RulesCodec.encode(Rules()).contains("\"claim\""))
        assertTrue(RulesCodec.encode(Rules()).contains("clearLocalStorageKeys"))
        assertTrue(RulesCodec.encode(Rules()).contains("clearSessionStorageKeys"))
    }

    @Test fun defaultRulesJsonValidAndDecodable() {
        val json = RulesCodec.defaultJson()
        assertTrue(RuleValidator.validate(json).errors.toString(), RuleValidator.validate(json).ok)
        val r = RulesCodec.decode(json)
        assertEquals(Rules(), r)
    }

    @Test fun partialRulesJsonFillsDefaults() {
        val r = RulesCodec.decode("""{"schemaVersion":1,"login":{"submitButtons":["进入"]}}""")
        assertEquals(listOf("进入"), r.login.submitButtons)
        assertEquals(listOf("系统设置", "设置"), r.settings.entryKeywords)
    }

    @Test fun badJsonAndBadRegexRejected() {
        assertFalse(RuleValidator.validate("{ not json").ok)
        val badRegex = """{"schemaVersion":1,"distribution":{"markers":["账号"],"accountRegex":["(未闭合"],"passwordRegex":["密码"]},"login":{},"settings":{},"changePassword":{},"logout":{}}"""
        val res = RuleValidator.validate(badRegex)
        assertFalse(res.ok)
        assertTrue(res.errors.any { it.contains("正则") })
    }

    @Test fun missingRequiredDistributionRejected() {
        val res = RuleValidator.validate("""{"schemaVersion":1,"login":{}}""")
        assertFalse(res.ok)
        assertTrue(res.errors.any { it.contains("distribution") })
    }

    @Test fun rulesStoreRejectsInvalidAndPersistsValid() {
        val dir = java.nio.file.Files.createTempDirectory("rules").toFile()
        val file = java.io.File(dir, "rules.json")
        val store = RulesStore(file)
        assertNotNull(store.load())
        assertTrue(file.exists())
        assertFalse(store.saveRaw("{bad").ok)
        assertEquals(RulesCodec.defaultJson(), file.readText())
        val edited = RulesCodec.encode(Rules().copy(login = Rules().login.copy(submitButtons = listOf("进入"))))
        assertTrue(store.saveRaw(edited).ok)
        assertEquals(listOf("进入"), store.load().login.submitButtons)
        store.resetToDefault()
        assertEquals(Rules(), store.load())
        dir.deleteRecursively()
    }
}