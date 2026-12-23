package com.qyl.accountgrabber.recognition

import com.qyl.accountgrabber.model.PageSnapshot
import com.qyl.accountgrabber.model.Rules

/**
 * 识别端口（计划书第 2 节）：DOM 识别为主，OCR 只作为位图兜底。
 * 流程层只依赖本接口，单测可注入假实现。
 */
interface RecognitionPort {
    /** 从页面快照提取分发账号与初始密码 */
    fun extractDistribution(snapshot: PageSnapshot, rules: Rules): DistributionInfo

    /** 文本级提取（OCR 文本复用同一套规则） */
    fun extractDistributionFromText(text: String, rules: Rules): DistributionInfo =
        TextMatcher.extractDistribution(text, rules)
}

/** 位图文字识别端口（实现见 OcrRecognizer，ML Kit 离线中文模型） */
interface OcrPort {
    /** 返回识别到的整段文本（按行拼接）；失败返回 null */
    suspend fun recognizeText(imagePath: String): String?
}

/** DOM 文本识别器：不依赖控件 id/class，只按可见文本、标签关联与规则关键词定位 */
class DomTextRecognizer : RecognitionPort {
    override fun extractDistribution(snapshot: PageSnapshot, rules: Rules): DistributionInfo {
        // 先整页文本，再按节点文本兜底（有些站点把账号拆在独立节点里）
        val fromPage = TextMatcher.extractDistribution(snapshot.pageText, rules)
        if (fromPage.complete) return fromPage
        if (!snapshot.nodes.isEmpty()) {
            val joined = snapshot.nodes.filter { it.visible && it.text.isNotBlank() }.joinToString("\n") { it.text }
            val fromNodes = TextMatcher.extractDistribution(joined, rules)
            return DistributionInfo(
                account = fromPage.account ?: fromNodes.account,
                initPassword = fromPage.initPassword ?: fromNodes.initPassword,
                hasMarker = fromPage.hasMarker || fromNodes.hasMarker,
            )
        }
        return fromPage
    }
}