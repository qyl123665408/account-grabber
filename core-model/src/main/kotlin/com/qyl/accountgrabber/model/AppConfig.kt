package com.qyl.accountgrabber.model

import kotlinx.serialization.Serializable

/**
 * 运行配置（计划书 8.2 默认值）。
 * 注意：DB 中 apiToken / defaultGroupPassword 以密文列存储，此处为解密后的运行态模型。
 */
@Serializable
data class AppConfig(
    val baseUrl: String = "",
    val intervalInitSec: Int = 210,
    val intervalStepSec: Int = 30,
    val intervalMinSec: Int = 60,
    val groupSize: Int = 10,
    val concurrency: Int = 3,
    val incognito: Boolean = false,
    val retryCount: Int = 2,
    val httpPort: Int = 8080,
    val httpBindLan: Boolean = true,
    val apiToken: String = "",
    val ocrMode: OcrMode = OcrMode.AUTO,
    val pageLoadTimeoutMs: Long = 20000,
    val waitAfterLoadMs: Long = 5000,
    val stepTimeoutMs: Long = 10000,
    val settleQuietMs: Long = 500,
    val keepAwake: Boolean = true,
    val autoResumeOnLaunch: Boolean = true,
    val backoffOnFlowFailure: Boolean = true,
    val firstRunImmediately: Boolean = true,
    val keepInitPassword: Boolean = true,
    val clearSlotOnTaskEnd: Boolean = false,
    val evidenceRetentionDays: Int = 7,
    val defaultGroupPassword: String = "",
    val rulesFile: String = "files/rules.json",
    val mockEnabled: Boolean = true,
    val isolationBackend: IsolationBackend = IsolationBackend.AUTO,
    // V1.1 / V1.2 检查更新
    val updateCheckEnabled: Boolean = true,
    val updateCheckIntervalHours: Int = 24,
    val updateCdnBaseUrl: String = "",
    val updateManifestUrl: String = "",
)