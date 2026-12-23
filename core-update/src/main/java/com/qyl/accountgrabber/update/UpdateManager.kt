package com.qyl.accountgrabber.update

import android.content.Context
import com.qyl.accountgrabber.model.AppConfig
import com.qyl.accountgrabber.model.ConfigRepository
import com.qyl.accountgrabber.model.SystemTimeSource
import com.qyl.accountgrabber.model.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** 极简 HTTP 文本抓取（静态文件）：7s 级超时、跟随重定向、只接受 200、读取上限 256KB+1 */
object HttpFetcher {
    suspend fun getText(url: String, timeoutMs: Int = 7000): String? = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            val u = URL(url)
            if (u.protocol != "http" && u.protocol != "https") return@withContext null
            conn = (u.openConnection() as HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = true
                requestMethod = "GET"
                setRequestProperty("Accept", "application/json, text/plain, */*")
                setRequestProperty("Cache-Control", "no-cache")
                setRequestProperty("User-Agent", "AccountGrabber-UpdateClient")
            }
            if (conn.responseCode != 200) return@withContext null
            val limit = UpdateManifestParser.MAX_BYTES + 1
            val out = ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buf = ByteArray(8192)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    if (out.size() > limit) break
                }
            }
            String(out.toByteArray(), Charsets.UTF_8)
        } catch (_: Throwable) {
            null
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Throwable) {
            }
        }
    }
}

/**
 * 检查更新对外门面（计划书 16.7）：供 UI / 前台服务调用。
 * 「无梯子」：GitHub 只做源码与发布源头，App 只请求静态 update.json（自有 CDN → jsDelivr @latest ×3 → raw main），
 * 不调用 GitHub API；下载按清单 apkUrls 顺序换线；安装前四项校验全部通过才调起系统安装器。
 */
class UpdateManager(
    private val context: Context,
    private val configRepo: ConfigRepository,
    val localVersionCode: Long,
    val localVersionName: String,
    private val isDebugBuild: Boolean,
    private val time: TimeSource = SystemTimeSource,
    private val checkerFactory: (allowLoopbackHttp: Boolean) -> UpdateChecker = { allow ->
        UpdateChecker(
            fetcher = { url -> HttpFetcher.getText(url, timeoutMs = 7000) },
            time = time,
            allowLoopbackHttp = allow,
        )
    },
) {
    private val downloader = UpdateDownloader(context)
    private val installer = UpdateInstaller(context)

    val updateFile: File get() = downloader.defaultUpdateFile()

    private fun isLoopback(url: String): Boolean =
        url.startsWith("http://127.0.0.1", true) || url.startsWith("http://localhost", true) || url.startsWith("http://10.0.2.2", true)

    /** 自动检查是否到点（默认 24h 节流） */
    suspend fun shouldAutoCheck(): Boolean {
        val cfg = configRepo.load()
        val meta = configRepo.loadUpdateMeta()
        return UpdateThrottle.shouldAutoCheck(cfg, meta, time.now())
    }

    /**
     * 检查更新（手动/自动共用）：无论结果如何都更新 update_last_check_at。
     * 自动检查失败由调用方静默；手动检查展示 Failed.reason。
     */
    suspend fun check(manual: Boolean): UpdateCheckResult {
        val cfg: AppConfig = configRepo.load()
        val now = time.now()
        val urls = UpdateSources.manifestUrls(cfg, isDebugBuild, now)
        val allowLoopback = isDebugBuild && (isLoopback(cfg.updateManifestUrl.trim()) || isLoopback(cfg.updateCdnBaseUrl.trim()))
        val result = try {
            checkerFactory(allowLoopback).check(localVersionCode, urls)
        } catch (t: Throwable) {
            UpdateCheckResult.Failed("检查更新失败：${t.message ?: t.javaClass.simpleName}")
        }
        try {
            configRepo.updateLastCheckAt(time.now())
        } catch (_: Throwable) {
        }
        return result
    }

    /** 已下载未安装的包可复用（重新做 SHA-256/大小校验） */
    fun reusablePackage(manifest: UpdateManifest): File? {
        val f = updateFile
        return if (f.exists() && ApkVerifier.checkFile(f, manifest).ok) f else null
    }

    suspend fun download(manifest: UpdateManifest, onProgress: (Int) -> Unit = {}): DownloadResult =
        downloader.downloadWithFallback(manifest, updateFile, onProgress)

    /** 四项校验（SHA-256+size → 包名 → versionCode → 签名证书）；失败时删除更新包 */
    fun verify(file: File, manifest: UpdateManifest): VerifyResult {
        val r = ApkPackageVerifier(context, localVersionCode).verify(file, manifest)
        if (!r.ok) {
            try {
                file.delete()
            } catch (_: Throwable) {
            }
        }
        return r
    }

    fun canRequestPackageInstalls(): Boolean = installer.canRequestPackageInstalls()

    fun unknownSourcesSettingsIntent() = installer.unknownSourcesSettingsIntent()

    fun installIntent(file: File) = installer.installIntent(file)
}