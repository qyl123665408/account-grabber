package com.qyl.accountgrabber.update

import com.qyl.accountgrabber.model.AppConfig
import com.qyl.accountgrabber.model.UrlRules
import com.qyl.accountgrabber.model.UpdateMeta

/** 版本比较（计划书 16.5）：以 versionCode 为准，versionName 仅展示 */
object VersionComparator {
    fun isNewer(remoteVersionCode: Int, localVersionCode: Long): Boolean = remoteVersionCode.toLong() > localVersionCode

    fun compare(remoteVersionCode: Int, localVersionCode: Long): Int = remoteVersionCode.toLong().compareTo(localVersionCode)
}

/** 自动检查节流（计划书 16.5/16.7）：默认 24 小时一次；跳过版本只抑制自动横幅 */
object UpdateThrottle {
    fun shouldAutoCheck(config: AppConfig, meta: UpdateMeta, now: Long): Boolean {
        if (!config.updateCheckEnabled) return false
        val last = meta.lastCheckAt ?: return true
        val intervalMs = config.updateCheckIntervalHours.coerceIn(1, 168) * 3600_000L
        return now - last >= intervalMs
    }

    fun isSkipped(manifest: UpdateManifest, meta: UpdateMeta): Boolean =
        meta.skippedVersionCode != null && manifest.versionCode == meta.skippedVersionCode

    fun shouldShowBanner(manifest: UpdateManifest, localVersionCode: Long, meta: UpdateMeta): Boolean =
        VersionComparator.isNewer(manifest.versionCode, localVersionCode) && !isSkipped(manifest, meta)
}

/**
 * 更新清单线路构造（计划书 16.5，V1.2「无梯子」）：
 *  debug 覆盖 > 自有 CDN 第一顺位 > jsDelivr 三节点 @latest > raw main 兜底；全程不调用 GitHub API。
 */
object UpdateSources {
    const val OWNER = "qyl123665408"
    const val REPO = "account-grabber"
    const val MANIFEST_FILE = "update.json"
    const val BRANCH = "main"
    const val LATEST_TAG = "@latest"

    val JSDELIVR_NODES = listOf("gcore", "fastly", "cdn")

    fun jsDelivrManifestUrl(node: String, ref: String = LATEST_TAG): String =
        "https://$node.jsdelivr.net/gh/$OWNER/$REPO$ref/$MANIFEST_FILE"

    fun rawManifestUrl(ref: String = BRANCH): String =
        "https://raw.githubusercontent.com/$OWNER/$REPO/$ref/$MANIFEST_FILE"

    /** 清单地址列表（保序）；debugOnlyOverride 仅 debug 构建生效 */
    fun manifestUrls(config: AppConfig, isDebugBuild: Boolean, now: Long): List<String> {
        val raw = ArrayList<String>()
        val override = config.updateManifestUrl.trim()
        if (isDebugBuild && override.isNotEmpty()) {
            return listOf(appendCacheBuster(override, now))
        }
        val cdn = config.updateCdnBaseUrl.trim()
        if (cdn.isNotEmpty()) {
            raw.add(UrlRules.normalizeBase(cdn) + "/" + MANIFEST_FILE)
        }
        for (node in JSDELIVR_NODES) raw.add(jsDelivrManifestUrl(node))
        raw.add(rawManifestUrl())
        return raw.map { appendCacheBuster(it, now) }
    }

    fun appendCacheBuster(url: String, now: Long): String = if (url.contains("?")) "$url&t=$now" else "$url?t=$now"

    /** APK 的 jsDelivr 版本化不可变地址（tag 如 v1.0.1；APK ≤ 20MB 时才使用） */
    fun jsDelivrApkUrl(node: String, versionName: String, fileName: String): String =
        "https://$node.jsdelivr.net/gh/$OWNER/$REPO@v$versionName/apk/$fileName"

    fun rawApkUrl(versionName: String, fileName: String): String =
        "https://raw.githubusercontent.com/$OWNER/$REPO/v$versionName/apk/$fileName"

    const val JSDELIVR_FILE_LIMIT_BYTES = 20L * 1024 * 1024
}