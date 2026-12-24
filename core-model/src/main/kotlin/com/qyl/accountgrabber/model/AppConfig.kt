package com.qyl.accountgrabber.model

import kotlinx.serialization.Serializable

/**
 * 运行配置（计划书 8.2 默认值）。
 * 注意：DB 中 apiToken / defaultGroupPassword 以密文列存储，此处为解密后的运行态模型。
 */
@Serializable
data class AppConfig(
    val baseUrl: String = "",
    /** V1.013：成功后下一轮延迟（秒，默认 0）；V1.014 起界面不再暴露，保存固定 0，仅保留字段兼容旧库 */
    val successDelaySec: Int = 0,
    /** V1.013 起仅用于未分发/异常退避的初始等待（不再用于成功后等待） */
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
    val backoffOnFlowFailure: Boolean = false,
    val firstRunImmediately: Boolean = true,
    val keepInitPassword: Boolean = true,
    val clearSlotOnTaskEnd: Boolean = false,
    val evidenceRetentionDays: Int = 7,
    val defaultGroupPassword: String = "",
    val rulesFile: String = "files/rules.json",
    val mockEnabled: Boolean = true,
    val isolationBackend: IsolationBackend = IsolationBackend.AUTO,
    // V1.02 领取流程模式（autoLoginPopup=登录页不操作，等注册成功弹窗；formLogin=旧版登录表单流程）
    val claimFlowMode: String = ClaimFlowModes.AUTO_LOGIN_POPUP,
    val claimPopupTimeoutMs: Long = 20000,
    val claimPopupCloseTimeoutMs: Long = 5000,
    val claimPopupCloseOcrFallback: Boolean = true,
    val claimAllowLoginFormFallback: Boolean = false,
    val claimNormalizeBeforeLogout: Boolean = true,
    /** V1.012 起已停用（界面不再显示）：改密成功立即落库才是主保障；仅保留数据库列与配置字段兼容旧库 */
    val claimPersistPopupDraft: Boolean = false,
    // V1.1 / V1.2 检查更新
    val updateCheckEnabled: Boolean = true,
    val updateCheckIntervalHours: Int = 24,
    val updateCdnBaseUrl: String = "",
    val updateManifestUrl: String = "",
    /** v1.1.0：每日任务配置（存 configs.daily_config_json） */
    val dailyConfig: DailyConfig = DailyConfig(),
    /** v1.1.0：上次自动化模式（claim/daily），供启动恢复互斥使用 */
    val lastAutomationMode: String = AutomationModes.CLAIM,
)

/** 领取流程模式取值（计划书 1.02） */
object ClaimFlowModes {
    const val AUTO_LOGIN_POPUP = "autoLoginPopup"
    const val FORM_LOGIN = "formLogin"
    val all: Set<String> = setOf(AUTO_LOGIN_POPUP, FORM_LOGIN)
}