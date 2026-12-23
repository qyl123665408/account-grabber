package com.qyl.accountgrabber.update

import com.qyl.accountgrabber.model.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class ManifestCandidate(val manifest: UpdateManifest, val sourceUrl: String, val fetchCostMs: Long = 0)

sealed class UpdateCheckResult {
    data class UpdateAvailable(val manifest: UpdateManifest, val sourceUrl: String) : UpdateCheckResult()
    data class UpToDate(val latestVersionCode: Int, val latestVersionName: String) : UpdateCheckResult()
    data class Failed(val reason: String) : UpdateCheckResult()
}

/**
 * 清单并发拉取（计划书 16.5）：所有线路并发 GET，单线超时 7s，总等待 ≤ 9s；
 * 首条成功后最多再等 3s 收其他线路；取所有成功响应中 versionCode 最大的一份。
 * 纯逻辑：网络由注入的 [fetcher] 完成（返回正文字符串，失败返回 null），便于 JVM 单测。
 */
class UpdateChecker(
    private val fetcher: suspend (url: String) -> String?,
    private val time: TimeSource,
    private val perLineTimeoutMs: Long = 7000,
    private val totalTimeoutMs: Long = 9000,
    private val afterFirstSuccessMs: Long = 3000,
    private val allowLoopbackHttp: Boolean = false,
) {

    /** 并发抓取全部线路，返回所有成功且合法的清单候选（含失败线路原因） */
    suspend fun fetchAll(urls: List<String>): List<ManifestCandidate> = coroutineScope {
        if (urls.isEmpty()) return@coroutineScope emptyList()
        val channel = Channel<ManifestCandidate?>(Channel.UNLIMITED)
        val start = time.now()
        val jobs = urls.map { url ->
            launch {
                val candidate: ManifestCandidate? = try {
                    withTimeoutOrNull(perLineTimeoutMs) {
                        val body = fetcher(url)
                        if (body == null) {
                            null
                        } else {
                            val manifest = try {
                                UpdateManifestParser.parse(body, allowLoopbackHttp)
                            } catch (_: Throwable) {
                                null
                            }
                            manifest?.let { ManifestCandidate(it, url, time.now() - start) }
                        }
                    }
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Throwable) {
                    null
                }
                channel.send(candidate)
            }
        }
        val closer = launch {
            jobs.forEach { it.join() }
            channel.close()
        }
        val all = ArrayList<ManifestCandidate>()
        var deadline = start + totalTimeoutMs
        var received = 0
        try {
            while (true) {
                val remaining = deadline - time.now()
                if (remaining <= 0) break
                val res = withTimeoutOrNull(remaining) { channel.receiveCatching() } ?: break
                if (res.isClosed) break
                received += 1
                val c = res.getOrNull()
                if (c != null) {
                    all.add(c)
                    if (all.size == 1) {
                        // 首条成功后最多再等 afterFirstSuccessMs 收其他线路
                        deadline = minOf(deadline, time.now() + afterFirstSuccessMs)
                    }
                    if (all.size >= urls.size) break
                }
                if (received >= urls.size) break
            }
        } finally {
            // 到点/已足够即取消未完成线路，保证总等待不超过截止时间
            jobs.forEach { it.cancel() }
            closer.cancel()
            channel.cancel()
        }
        all
    }

    suspend fun check(localVersionCode: Long, urls: List<String>): UpdateCheckResult {
        if (urls.isEmpty()) return UpdateCheckResult.Failed("没有可用的更新清单线路")
        val candidates = fetchAll(urls)
        if (candidates.isEmpty()) return UpdateCheckResult.Failed("所有更新线路均不可用或清单无效（已尝试 ${urls.size} 条线路）")
        val best = candidates.sortedWith(compareByDescending<ManifestCandidate> { it.manifest.versionCode }.thenBy { it.fetchCostMs }).first()
        return if (VersionComparator.isNewer(best.manifest.versionCode, localVersionCode)) {
            UpdateCheckResult.UpdateAvailable(best.manifest, best.sourceUrl)
        } else {
            UpdateCheckResult.UpToDate(best.manifest.versionCode, best.manifest.versionName)
        }
    }
}