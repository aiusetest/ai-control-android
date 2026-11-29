package com.example.aicontrol.percept

import android.graphics.Bitmap
import com.example.aicontrol.core.Logger
import com.google.mlkit.vision.text.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

/**
 * OCR 封装：ML Kit 中文模型（bundled，无需联网下载）。
 * 只在设置里 clientSideOcr=true 时启用；模型主要靠截图 + 节点表，OCR 是补充源。
 */
class OcrRecognizer {

    private val chineseRecognizer =
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    private val latinRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    @Volatile
    var lastError: String? = null
        private set

    /** 识别一张图，返回文本行（像素坐标）。 */
    suspend fun recognize(bitmap: Bitmap): List<RawOcrLine> {
        if (bitmap.isRecycled) {
            lastError = "bitmap recycled"
            return emptyList()
        }
        val image = InputImage.fromBitmap(bitmap, 0)
        return try {
            val text: Text = suspendCoroutine { cont ->
                chineseRecognizer.process(image)
                    .addOnSuccessListener { cont.resume(it) }
                    .addOnFailureListener { err ->
                        Logger.w(TAG, "中文识别失败，回退拉丁模型: ${err.message}")
                        latinRecognizer.process(image)
                            .addOnSuccessListener { cont.resume(it) }
                            .addOnFailureListener { e2 ->
                                lastError = e2.message ?: e2.javaClass.simpleName
                                Logger.e(TAG, "拉丁模型也失败: $lastError")
                                cont.resume(Text(""))
                            }
                    }
            }
            val out = ArrayList<RawOcrLine>()
            for (block in text.textBlocks) {
                for (line in block.lines) {
                    val b = line.boundingBox ?: continue
                    if (line.text.isBlank()) continue
                    out.add(RawOcrLine(line.text, b.left, b.top, b.right, b.bottom))
                }
            }
            Logger.d(TAG, "识别到 ${out.size} 行（图像 ${bitmap.width}x${bitmap.height}）")
            out
        } catch (e: Throwable) {
            lastError = e.message ?: e.javaClass.simpleName
            Logger.e(TAG, "识别异常: $lastError")
            emptyList()
        }
    }

    /** 中文模型未下载完成（bundled 不涉及）时先预热可减少首帧延迟。 */
    fun warmUp(onDone: (Boolean) -> Unit = {}) {
        runCatching { chineseRecognizer }.onFailure { onDone(false) }
        onDone(true)
    }

    fun release() {
        listOf(chineseRecognizer, latinRecognizer).forEach { runCatching { it.close() } }
    }

    /** 识别结果里的原始行（像素坐标，未缩放）。 */
    data class RawOcrLine(
        val text: String,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int
    )

    companion object {
        private const val TAG = "ocr"
    }
}