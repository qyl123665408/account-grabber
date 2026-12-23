package com.qyl.accountgrabber.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import java.io.File
import java.security.MessageDigest

data class VerifyResult(val ok: Boolean, val stage: String = "", val reason: String = "") {
    companion object {
        fun ok() = VerifyResult(true)
        fun fail(stage: String, reason: String) = VerifyResult(false, stage, reason)
    }
}

/** 纯字节层校验：SHA-256 与文件大小 */
object ApkVerifier {

    fun sha256Hex(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(bytes).joinToString("") { "%02x".format(it) }
    }

    fun sha256Hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
        return diff == 0
    }

    /** 第 1 项：文件 SHA-256 == 清单 apkSha256；若清单带 apkSize 同时核对字节数 */
    fun checkFile(file: File, manifest: UpdateManifest): VerifyResult {
        if (!file.exists() || file.length() == 0L) return VerifyResult.fail("FILE", "更新包不存在或为空")
        val expectedSize = manifest.apkSize
        if (expectedSize != null && file.length() != expectedSize) {
            return VerifyResult.fail("SIZE", "更新包大小（${file.length()}）与清单 apkSize（$expectedSize）不一致")
        }
        val actual = sha256Hex(file)
        if (!constantTimeEquals(actual, manifest.apkSha256.lowercase())) {
            return VerifyResult.fail("SHA256", "更新包 SHA-256 与清单不一致（可能被篡改或下载不完整）")
        }
        return VerifyResult.ok()
    }
}

/**
 * 安装前四项校验（计划书 16.6）：
 *  1) SHA-256 + apkSize；2) 包名 == 本应用包名；3) 归档 versionCode > 本机 versionCode；4) 签名证书指纹 == 当前已安装应用签名。
 * 镜像只是传输通道，签名才是安全边界；任一失败删除更新包并提示，不提供"忽略校验"。
 */
class ApkPackageVerifier(
    private val context: Context,
    private val localVersionCode: Long,
) {

    fun verify(file: File, manifest: UpdateManifest): VerifyResult {
        val fileCheck = ApkVerifier.checkFile(file, manifest)
        if (!fileCheck.ok) return fileCheck

        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val archiveFlags = if (Build.VERSION.SDK_INT >= 28) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val archiveInfo: PackageInfo = try {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(file.absolutePath, archiveFlags)
        } catch (_: Throwable) {
            null
        } ?: return VerifyResult.fail("PACKAGE", "无法解析更新包（不是合法 APK）")

        if (archiveInfo.packageName != context.packageName) {
            return VerifyResult.fail("PACKAGE", "更新包包名（${archiveInfo.packageName}）与本应用（${context.packageName}）不一致")
        }

        val archiveVersionCode = longVersionCode(archiveInfo)
        if (archiveVersionCode <= localVersionCode) {
            return VerifyResult.fail("VERSION", "更新包 versionCode（$archiveVersionCode）不高于当前版本（$localVersionCode），拒绝降级/同版本重装")
        }

        val archiveCerts = try {
            certFingerprints(archiveInfo)
        } catch (_: Throwable) {
            emptySet()
        }
        val selfCerts = try {
            @Suppress("DEPRECATION")
            val selfFlags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
            certFingerprints(pm.getPackageInfo(context.packageName, selfFlags))
        } catch (_: Throwable) {
            emptySet()
        }
        if (archiveCerts.isEmpty() || selfCerts.isEmpty()) {
            return VerifyResult.fail("SIGNATURE", "读取 APK 或当前应用签名证书失败")
        }
        if (archiveCerts != selfCerts) {
            return VerifyResult.fail("SIGNATURE", "更新包签名证书与当前应用不一致（镜像不可信或包被替换）")
        }
        return VerifyResult.ok()
    }

    private fun longVersionCode(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()

    private fun certFingerprints(info: PackageInfo): Set<String> {
        val sigs: List<Signature>? = if (Build.VERSION.SDK_INT >= 28) {
            val si = info.signingInfo
            if (si == null) null
            else if (si.hasMultipleSigners()) si.apkContentsSigners.toList()
            else (si.signingCertificateHistory?.toList() ?: si.apkContentsSigners.toList())
        } else {
            @Suppress("DEPRECATION")
            info.signatures?.toList()
        }
        return (sigs ?: emptyList()).map { cert ->
            val md = MessageDigest.getInstance("SHA-256")
            md.digest(cert.toByteArray()).joinToString("") { "%02x".format(it) }
        }.toSet()
    }
}