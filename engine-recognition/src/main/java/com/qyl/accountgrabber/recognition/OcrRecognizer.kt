package com.qyl.accountgrabber.recognition

import android.graphics.BitmapFactory
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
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

    override suspend fun recognizeText(imagePath: String): String? = recognize(imagePath)?.first

    override suspend fun recognizeTokens(imagePath: String): List<OcrToken> = recognize(imagePath)?.second ?: emptyList()

    private suspend fun recognize(imagePath: String): Pair<String, List<OcrToken>>? {
        val file = File(imagePath)
        if (!file.exists() || file.length() == 0L) return null
        val bitmap = try {
            BitmapFactory.decodeFile(imagePath)
        } catch (_: Throwable) {
            null
        } ?: return null
        val imageW = bitmap.width
        val imageH = bitmap.height
        return try {
            val image = InputImage.fromBitmap(bitmap, 0)
            suspendCancellableCoroutine<Pair<String, List<OcrToken>>?> { cont ->
                recognizer.process(image)
                    .addOnSuccessListener { result: Text ->
                        if (cont.isActive) {
                            val tokens = ArrayList<OcrToken>()
                            try {
                                for (block in result.textBlocks) {
                                    for (line in block.lines) {
                                        for (el in line.elements) {
                                            val bb = el.boundingBox
                                            val txt = el.text
                                            if (bb != null && txt.isNotBlank()) {
                                                tokens.add(
                                                    OcrToken(
                                                        text = txt,
                                                        cx = (bb.left + bb.right) / 2f,
                                                        cy = (bb.top + bb.bottom) / 2f,
                                                        imageWidth = imageW,
                                                        imageHeight = imageH,
                                                    )
                                                )
                                            }
                                        }
                                    }
                                }
                            } catch (_: Throwable) {
                            }
                            cont.resume(result.text to tokens)
                        }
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