package com.qyl.accountgrabber.update

import com.qyl.accountgrabber.model.AppConfig
import com.qyl.accountgrabber.model.TimeSource
import com.qyl.accountgrabber.model.UpdateMeta
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCoreTest {

    private val sha = "a".repeat(64)

    private fun manifestJson(
        code: Int,
        name: String = "1.0.$code",
        sha256: String = sha,
        urls: List<String> = listOf("https://example.com/app.apk"),
        extra: String = "",
    ): String {
        val urlArr = urls.joinToString(",") { "\"$it\"" }
        return """{"versionCode":$code,"versionName":"$name","apkUrls":[$urlArr],"apkSha256":"$sha256","apkSize":12345$extra}"""
    }

    // ---------------- 版本比较 ----------------

    @Test
    fun versionComparator_usesVersionCode() {
        assertTrue(VersionComparator.isNewer(2, 1))
        assertFalse(VersionComparator.isNewer(1, 1))
        assertFalse(VersionComparator.isNewer(1, 2))
        assertTrue(VersionComparator.compare(3, 2) > 0)
        assertEquals(0, VersionComparator.compare(5, 5))
    }

    // ---------------- 清单解析 ----------------

    @Test
    fun parser_acceptsValidManifest_andPreservesUrlOrder_ignoresUnknownKeys() {
        val json = """{
            "versionCode": 2, "versionName": "1.0.1",
            "apkUrls": ["https://cdn.example.com/a.apk", "https://gcore.jsdelivr.net/gh/u/r@v1.0.1/apk/a.apk"],
            "apkSha256": "${sha.uppercase()}", "apkSize": 100, "notes": "修复", "force": true,
            "publishedAt": "2026-12-23", "unknownField": {"a": 1}
        }"""
        val m = UpdateManifestParser.parse(json)
        assertEquals(2, m.versionCode)
        assertEquals("1.0.1", m.versionName)
        assertEquals(
            listOf("https://cdn.example.com/a.apk", "https://gcore.jsdelivr.net/gh/u/r@v1.0.1/apk/a.apk"),
            m.apkUrls,
        )
        assertEquals(sha, m.apkSha256)
        assertTrue(m.force)
        assertEquals(100L, m.apkSize)
    }

    @Test
    fun parser_acceptsLegacyApkUrlAndFallback_inOrder() {
        val json = """{"versionCode":2,"versionName":"1.0.1","apkUrl":"https://a.example.com/x.apk",
            "apkUrlFallback":"https://b.example.com/x.apk","apkSha256":"$sha"}"""
        val m = UpdateManifestParser.parse(json)
        assertEquals(listOf("https://a.example.com/x.apk", "https://b.example.com/x.apk"), m.orderedApkUrls())
    }

    @Test(expected = ManifestParseException::class)
    fun parser_rejectsMissingVersionCode() {
        UpdateManifestParser.parse("""{"versionName":"1.0.1","apkUrls":["https://a/x.apk"],"apkSha256":"$sha"}""")
    }

    @Test(expected = ManifestParseException::class)
    fun parser_rejectsMissingVersionName() {
        UpdateManifestParser.parse("""{"versionCode":2,"apkUrls":["https://a/x.apk"],"apkSha256":"$sha"}""")
    }

    @Test(expected = ManifestParseException::class)
    fun parser_rejectsMissingUrls() {
        UpdateManifestParser.parse("""{"versionCode":2,"versionName":"1.0.1","apkSha256":"$sha"}""")
    }

    @Test(expected = ManifestParseException::class)
    fun parser_rejectsBadShaLength() {
        UpdateManifestParser.parse(manifestJson(2, sha256 = "abc123"))
    }

    @Test(expected = ManifestParseException::class)
    fun parser_rejectsNonHexSha() {
        UpdateManifestParser.parse(manifestJson(2, sha256 = "z".repeat(64)))
    }

    @Test(expected = ManifestParseException::class)
    fun parser_rejectsNonHttpsUrl() {
        UpdateManifestParser.parse(manifestJson(2, urls = listOf("http://example.com/app.apk")))
    }

    @Test(expected = ManifestParseException::class)
    fun parser_rejectsOversizedManifest() {
        val big = manifestJson(2, extra = ""","notes":"${"x".repeat(UpdateManifestParser.MAX_BYTES + 10)}""" + "}")
        UpdateManifestParser.parse(big)
    }

    @Test
    fun parser_debugHookAllowsLoopbackHttp() {
        val m = UpdateManifestParser.parse(
            manifestJson(2, urls = listOf("http://127.0.0.1:8080/mock/update.apk")),
            allowLoopbackHttp = true,
        )
        assertEquals(listOf("http://127.0.0.1:8080/mock/update.apk"), m.apkUrls)
    }

    // ---------------- 清单线路构造（无梯子） ----------------

    @Test
    fun sources_defaultOrder_jsdelivrThreeNodesThenRawMain() {
        val urls = UpdateSources.manifestUrls(AppConfig(), isDebugBuild = false, now = 1000L)
        assertEquals(4, urls.size)
        assertTrue(urls[0].startsWith("https://gcore.jsdelivr.net/gh/qyl123665408/account-grabber@latest/update.json?t=1000"))
        assertTrue(urls[1].startsWith("https://fastly.jsdelivr.net/gh/qyl123665408/account-grabber@latest/update.json?t=1000"))
        assertTrue(urls[2].startsWith("https://cdn.jsdelivr.net/gh/qyl123665408/account-grabber@latest/update.json?t=1000"))
        assertEquals("https://raw.githubusercontent.com/qyl123665408/account-grabber/main/update.json?t=1000", urls[3])
    }

    @Test
    fun sources_cdnBaseUrl_isFirstWhenConfigured() {
        val urls = UpdateSources.manifestUrls(
            AppConfig(updateCdnBaseUrl = "https://cdn.example.com/account-grabber/"),
            isDebugBuild = false, now = 5L,
        )
        assertEquals("https://cdn.example.com/account-grabber/update.json?t=5", urls[0])
        assertTrue(urls.any { it.contains("raw.githubusercontent.com") })
        // 不调用 GitHub API
        assertTrue(urls.none { it.contains("api.github.com") })
    }

    @Test
    fun sources_debugOverride_takesPrecedenceOnlyInDebug() {
        val cfg = AppConfig(updateManifestUrl = "http://127.0.0.1:8080/mock/update.json", updateCdnBaseUrl = "https://cdn.example.com")
        val debugUrls = UpdateSources.manifestUrls(cfg, isDebugBuild = true, now = 7L)
        assertEquals(listOf("http://127.0.0.1:8080/mock/update.json?t=7"), debugUrls)
        val releaseUrls = UpdateSources.manifestUrls(cfg, isDebugBuild = false, now = 7L)
        assertFalse(releaseUrls.any { it.contains("127.0.0.1") })
        assertEquals("https://cdn.example.com/update.json?t=7", releaseUrls[0])
    }

    @Test
    fun appendCacheBuster_handlesExistingQuery() {
        assertEquals("https://a/x?y=1&t=9", UpdateSources.appendCacheBuster("https://a/x?y=1", 9))
        assertEquals("https://a/x?t=9", UpdateSources.appendCacheBuster("https://a/x", 9))
    }

    // ---------------- 并发取最高 ----------------

    @Test
    fun checker_picksHighestVersion_amongSlowOldFailedAndNewest() = runTest {
        val clock = TimeSource { testScheduler.currentTime }
        val checker = UpdateChecker(
            fetcher = { url ->
                when (url) {
                    "line1" -> { delay(20_000); manifestJson(99) }          // 超时
                    "line2" -> { delay(200); manifestJson(2, "1.0.1") }      // 旧版本
                    "line3" -> null                                         // 失败
                    "line4" -> { delay(800); manifestJson(3, "1.0.2") }      // 最高（在 3s 宽限内）
                    else -> null
                }
            },
            time = clock,
        )
        val result = checker.check(localVersionCode = 1, urls = listOf("line1", "line2", "line3", "line4"))
        assertTrue(result is UpdateCheckResult.UpdateAvailable)
        val avail = result as UpdateCheckResult.UpdateAvailable
        assertEquals(3, avail.manifest.versionCode)
        assertEquals("line4", avail.sourceUrl)
        // 首条成功 200ms + 宽限 3000ms = 3200ms 内结束
        assertTrue(testScheduler.currentTime <= 3200)
    }

    @Test
    fun checker_givesUpAfterFirstSuccessGrace() = runTest {
        val clock = TimeSource { testScheduler.currentTime }
        val checker = UpdateChecker(
            fetcher = { url ->
                when (url) {
                    "fast" -> { delay(100); manifestJson(2, "1.0.1") }
                    "slow" -> { delay(5000); manifestJson(5, "1.0.4") }
                    else -> { delay(8000); manifestJson(6) }
                }
            },
            time = clock,
        )
        val result = checker.check(localVersionCode = 1, urls = listOf("fast", "slow", "slow2"))
        assertTrue(result is UpdateCheckResult.UpdateAvailable)
        assertEquals(2, (result as UpdateCheckResult.UpdateAvailable).manifest.versionCode)
        assertTrue(testScheduler.currentTime <= 3200)
    }

    @Test
    fun checker_allLinesFail_returnsFailed() = runTest {
        val clock = TimeSource { testScheduler.currentTime }
        val checker = UpdateChecker(
            fetcher = { url -> if (url == "bad") "not-json" else null },
            time = clock,
        )
        val result = checker.check(1, listOf("a", "b", "bad"))
        assertTrue(result is UpdateCheckResult.Failed)
    }

    @Test
    fun checker_equalOrLower_returnsUpToDate() = runTest {
        val clock = TimeSource { testScheduler.currentTime }
        val checker = UpdateChecker(
            fetcher = { manifestJson(5, "1.0.5") },
            time = clock,
        )
        val same = checker.check(5, listOf("a"))
        assertTrue(same is UpdateCheckResult.UpToDate)
        val lower = checker.check(6, listOf("a"))
        assertTrue(lower is UpdateCheckResult.UpToDate)
    }

    // ---------------- 节流与跳过版本 ----------------

    @Test
    fun throttle_autoCheckEvery24h() {
        val cfg = AppConfig(updateCheckEnabled = true, updateCheckIntervalHours = 24)
        val now = 1_000_000_000L
        assertTrue(UpdateThrottle.shouldAutoCheck(cfg, UpdateMeta(lastCheckAt = null), now))
        assertFalse(UpdateThrottle.shouldAutoCheck(cfg, UpdateMeta(lastCheckAt = now - 23 * 3600_000L), now))
        assertTrue(UpdateThrottle.shouldAutoCheck(cfg, UpdateMeta(lastCheckAt = now - 24 * 3600_000L), now))
        assertFalse(UpdateThrottle.shouldAutoCheck(cfg.copy(updateCheckEnabled = false), UpdateMeta(lastCheckAt = null), now))
    }

    @Test
    fun throttle_skipVersionOnlySuppressesBanner() {
        val m = UpdateManifest(versionCode = 7, versionName = "1.0.7")
        val skipped = UpdateMeta(skippedVersionCode = 7)
        assertFalse(UpdateThrottle.shouldShowBanner(m, 1, skipped))
        assertTrue(UpdateThrottle.shouldShowBanner(m, 1, UpdateMeta(skippedVersionCode = 6)))
        assertTrue(UpdateThrottle.isSkipped(m, skipped))
    }

    // ---------------- SHA-256 判定 ----------------

    @Test
    fun apkVerifier_shaAndSizeCheck() {
        val bytes = "hello-apk".toByteArray()
        val hex = ApkVerifier.sha256Hex(bytes)
        assertEquals(64, hex.length)
        assertEquals(hex, ApkVerifier.sha256Hex(bytes))
        assertTrue(ApkVerifier.constantTimeEquals(hex, hex))
        assertFalse(ApkVerifier.constantTimeEquals(hex, hex.dropLast(1) + "0"))
        val tmp = java.io.File.createTempFile("ag-verify", ".apk")
        try {
            tmp.writeBytes(bytes)
            val ok = UpdateManifest(versionCode = 2, apkSha256 = hex, apkSize = bytes.size.toLong())
            assertTrue(ApkVerifier.checkFile(tmp, ok).ok)
            val badSha = ok.copy(apkSha256 = "b".repeat(64))
            assertFalse(ApkVerifier.checkFile(tmp, badSha).ok)
            val badSize = ok.copy(apkSize = 1L)
            assertFalse(ApkVerifier.checkFile(tmp, badSize).ok)
        } finally {
            tmp.delete()
        }
    }
}