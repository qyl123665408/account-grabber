package com.qyl.accountgrabber.recognition

import android.graphics.BitmapFactory
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import kotlin.coroutines.resume

/**
 * ML Kit 中文离线 OCR（计划书 1.3 路线 B 兜底）：WebView 位图截图 → 文本。
 * 仅当 DOM 取不到分发信息且 ocrMode != DOM 时使用；模型随 APK 打包，不联网。
 */
class OcrRecognizer : OcrPort {

    private val recognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    override suspend fun recognizeText(imagePath: String): String? {
        val file = File(imagePath)
        if (!file.exists() || file.length() == 0L) return null
        val bitmap = try {
            BitmapFactory.decodeFile(imagePath)
        } catch (_: Throwable) {
            null
        } ?: return null
        return try {
            val image = InputImage.fromBitmap(bitmap, 0)
            suspendCancellableCoroutine<String?> { cont ->
                recognizer.process(image)
                    .addOnSuccessListener { result ->
                        if (cont.isActive) cont.resume(result.text)
                    }
                    .addOnFailureListener {
                        if (cont.isActive) cont.resume(null)
                    }
            }
        } catch (_: Throwable) {
            null
        } finally {
            try {
                bitmap.recycle()
            } catch (_: Throwable) {
            }
        }
    }

    fun close() {
        try {
            recognizer.close()
        } catch (_: Throwable) {
        }
    }
}