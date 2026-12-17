package com.inkas001.morago.core

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import java.util.UUID

/** 사진 속 글자 덩어리 하나 */
data class TextBlock(
    val id: String = UUID.randomUUID().toString(),
    val text: String,
    val rect: Rect,
    val lineCount: Int,
    val angle: Float,
    val background: Int = Color.WHITE,
    val darkText: Boolean = true,
    val translated: String? = null,
)

/** 글자 인식 (구글 ML Kit, 기기 안) */
object TextScanner {
    private val latin by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private val korean by lazy { TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build()) }
    private val japanese by lazy { TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build()) }
    private val chinese by lazy { TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build()) }

    fun recognizerFor(langId: String?): TextRecognizer = when (langId) {
        "ko" -> korean
        "ja" -> japanese
        "zh", "zh-Hant" -> chinese
        else -> latin
    }

    private fun isCjk(langId: String?) = langId == "ja" || langId == "zh" || langId == "zh-Hant"

    suspend fun scan(bitmap: Bitmap, langId: String?, sampleColors: Boolean): List<TextBlock> {
        val result = recognizerFor(langId).process(InputImage.fromBitmap(bitmap, 0)).await()
        return result.textBlocks.mapNotNull { b ->
            val rect = b.boundingBox ?: return@mapNotNull null
            val lines = b.lines
            val sep = if (isCjk(langId)) "" else " "
            val text = lines.joinToString(sep) { it.text }.trim()
            if (text.isEmpty()) return@mapNotNull null
            val angle = lines.firstOrNull()?.angle ?: 0f
            var bg = Color.WHITE
            var dark = true
            if (sampleColors) {
                bg = averageColor(bitmap, rect)
                val lum = (0.299 * Color.red(bg) + 0.587 * Color.green(bg) + 0.114 * Color.blue(bg)) / 255.0
                dark = lum > 0.5
            }
            TextBlock(text = text, rect = rect, lineCount = maxOf(1, lines.size), angle = angle, background = bg, darkText = dark)
        }
    }

    private fun averageColor(bmp: Bitmap, r: Rect): Int {
        val left = r.left.coerceIn(0, bmp.width - 1); val right = r.right.coerceIn(left + 1, bmp.width)
        val top = r.top.coerceIn(0, bmp.height - 1); val bottom = r.bottom.coerceIn(top + 1, bmp.height)
        var rs = 0L; var gs = 0L; var bs = 0L; var n = 0
        val stepX = maxOf(1, (right - left) / 12); val stepY = maxOf(1, (bottom - top) / 6)
        var y = top
        while (y < bottom) {
            var x = left
            while (x < right) {
                val c = bmp.getPixel(x, y)
                rs += Color.red(c); gs += Color.green(c); bs += Color.blue(c); n++
                x += stepX
            }
            y += stepY
        }
        if (n == 0) return Color.WHITE
        return Color.rgb((rs / n).toInt(), (gs / n).toInt(), (bs / n).toInt())
    }

    /** 여러 덩어리를 한 번에 번역: AI 가 있으면 한 번의 호출로, 아니면 구글 기기 번역 */
    suspend fun translateAll(texts: List<String>, from: Lang, to: Lang, allowAI: Boolean): List<String?> {
        if (texts.isEmpty()) return emptyList()
        val engine = if (allowAI) TranslationService.translationEngine else null
        if (engine != null) {
            val system = "Translate each item of the JSON array from ${from.englishName} to ${to.englishName}. " +
                "These are texts from a photo (menu, sign, document). Return ONLY a JSON array of strings with the same number of items, in the same order."
            val input = JSONArray(texts).toString()
            val raw = TranslationService.within(20000) { AIClient.complete(engine, system, input, maxTokens = 2000) }
            if (raw != null) {
                AIUsage.record(input.length)
                val s = raw.indexOf('['); val e = raw.lastIndexOf(']')
                if (s >= 0 && e > s) {
                    try {
                        val arr = JSONArray(raw.substring(s, e + 1))
                        if (arr.length() == texts.size) return (0 until arr.length()).map { arr.optString(it) }
                    } catch (_: Exception) {}
                }
            }
        }
        return texts.map { t -> try { MlTranslate.translate(t, from, to) } catch (e: Exception) { null } }
    }
}
