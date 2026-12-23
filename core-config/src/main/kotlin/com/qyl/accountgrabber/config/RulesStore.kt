package com.qyl.accountgrabber.config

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
            RulesCodec.decode(file.readText(Charsets.UTF_8))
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