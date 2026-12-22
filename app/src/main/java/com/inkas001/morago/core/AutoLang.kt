package com.inkas001.morago.core

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Base64
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.resume
import kotlin.math.sqrt

/**
 * 대화 번역 '자동': 한 번 켜 두면 말소리를 듣고 어느 언어인지 알아서 구분.
 * 1) AI(Gemini 키)가 있으면: 한 마디씩 녹음 → Gemini 가 받아쓰기 + 언어 구분 (모든 기기)
 * 2) 없으면: 안드로이드 14 이상 기기 안 음성인식의 '언어 자동 전환'
 */
object AutoLang {
    data class Heard(val text: String, val lang: Lang)

    /** 이 기기에서 자동 구분을 쓸 수 있는 방법 (없으면 null) */
    fun method(context: Context): String? = when {
        AppSettings.aiRefine && AppSettings.hasKey(Engine.GEMINI) -> "ai"
        Build.VERSION.SDK_INT >= 34 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context) -> "device"
        else -> null
    }

    // ---------- 1) 녹음 + Gemini ----------
    private const val RATE = 16000

    /** 한 마디 녹음: 말이 시작되면 담고, 0.9초 조용하면 끝 (최대 15초). 멈추면 null */
    @SuppressLint("MissingPermission")
    suspend fun recordUtterance(isOn: () -> Boolean, onLevel: (Float) -> Unit): ByteArray? = withContext(Dispatchers.IO) {
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 6400))
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return@withContext null }
        val buf = ByteArray(3200)            // 0.1초
        val pre = ArrayDeque<ByteArray>()    // 말 시작 직전 0.3초
        val out = ByteArrayOutputStream()
        var noise = 300.0; var started = false; var loud = 0; var quiet = 0; var chunks = 0
        try {
            rec.startRecording()
            while (isActive && isOn()) {
                // 앱이 읽어 주는 동안은 듣지 않음 (자기 목소리를 다시 듣지 않게)
                if (Speaker.busy) { rec.read(buf, 0, buf.size); if (started) break else { pre.clear(); continue } }
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) continue
                var sum = 0.0
                for (i in 0 until n / 2) { val s = ((buf[2 * i + 1].toInt() shl 8) or (buf[2 * i].toInt() and 0xff)).toShort().toDouble(); sum += s * s }
                val rms = sqrt(sum / (n / 2).coerceAtLeast(1))
                onLevel((rms / 3000.0).toFloat().coerceIn(0f, 1f))
                val th = maxOf(noise * 2.5, 350.0)
                val chunk = buf.copyOf(n)
                if (!started) {
                    noise = noise * 0.95 + rms * 0.05
                    pre.addLast(chunk); if (pre.size > 3) pre.removeFirst()
                    loud = if (rms > th) loud + 1 else 0
                    if (loud >= 2) { started = true; pre.forEach { out.write(it) }; pre.clear() }
                } else {
                    out.write(chunk); chunks++
                    quiet = if (rms < th * 0.8) quiet + 1 else 0
                    if (quiet >= 9 || chunks >= 150) break
                }
            }
        } finally {
            try { rec.stop() } catch (_: Exception) {}
            rec.release()
            onLevel(0f)
        }
        if (!started || out.size() < 3200 * 4) null else out.toByteArray()
    }

    private fun wav(pcm: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        fun i32(v: Int) { o.write(v and 0xff); o.write(v shr 8 and 0xff); o.write(v shr 16 and 0xff); o.write(v shr 24 and 0xff) }
        fun i16(v: Int) { o.write(v and 0xff); o.write(v shr 8 and 0xff) }
        o.write("RIFF".toByteArray()); i32(36 + pcm.size); o.write("WAVE".toByteArray())
        o.write("fmt ".toByteArray()); i32(16); i16(1); i16(1); i32(RATE); i32(RATE * 2); i16(2); i16(16)
        o.write("data".toByteArray()); i32(pcm.size); o.write(pcm)
        return o.toByteArray()
    }

    /** Gemini 받아쓰기 + 두 언어 중 어느 쪽인지 */
    suspend fun transcribe(pcm: ByteArray, a: Lang, b: Lang): Heard? = withContext(Dispatchers.IO) {
        val key = AppSettings.apiKey(Engine.GEMINI)
        val prompt = "This audio is one person speaking either ${a.englishName} or ${b.englishName}. " +
            "Transcribe exactly what was said, in the original language, and say which of the two languages it is. " +
            "Reply ONLY with JSON: {\"lang\":\"${a.id}\" or \"${b.id}\",\"text\":\"...\"}. " +
            "If there is no clear speech, reply {\"lang\":\"\",\"text\":\"\"}."
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray()
                .put(JSONObject().put("text", prompt))
                .put(JSONObject().put("inline_data", JSONObject().put("mime_type", "audio/wav")
                    .put("data", Base64.encodeToString(wav(pcm), Base64.NO_WRAP)))))))
            .put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
        val model = Engine.GEMINI.defaultModel
        val conn = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent").openConnection() as HttpURLConnection
        conn.requestMethod = "POST"; conn.connectTimeout = 8000; conn.readTimeout = 20000; conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("x-goog-api-key", key)
        conn.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = conn.responseCode
        val resp = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.readText() ?: ""
        if (code !in 200..299) throw IllegalStateException("AI 오류 $code")
        val txt = JSONObject(resp).getJSONArray("candidates").getJSONObject(0).getJSONObject("content")
            .getJSONArray("parts").getJSONObject(0).getString("text")
        val j = JSONObject(txt.substring(txt.indexOf('{'), txt.lastIndexOf('}') + 1))
        val text = j.optString("text").trim()
        AIUsage.record(text.length + 200)
        if (text.isEmpty()) return@withContext null
        val lang = when (j.optString("lang")) { a.id -> a; b.id -> b; else -> LangDetect.detect(text)?.let { d ->
            if (d.mlKitCode == a.mlKitCode) a else if (d.mlKitCode == b.mlKitCode) b else null } ?: a }
        Heard(text, lang)
    }

    // ---------- 2) 기기 안 음성인식 (안드로이드 14+) ----------
    /** 한 마디 듣기. 말하는 동안 onPartial. 멈추거나 실패하면 null */
    suspend fun listenDevice(context: Context, a: Lang, b: Lang, onPartial: (String) -> Unit, onLevel: (Float) -> Unit): Heard? {
        if (Build.VERSION.SDK_INT < 34) return null
        return withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { cont ->
                val sr = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                var detected: String? = null
                var done = false
                fun finish(h: Heard?) { if (!done) { done = true; try { sr.destroy() } catch (_: Exception) {}; if (cont.isActive) cont.resume(h) } }
                sr.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(p: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(v: Float) { onLevel(((v + 2f) / 12f).coerceIn(0f, 1f)) }
                    override fun onBufferReceived(p: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onError(e: Int) { finish(null) }
                    override fun onPartialResults(r: Bundle?) {
                        r?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let(onPartial)
                    }
                    override fun onLanguageDetection(results: Bundle) {
                        detected = results.getString(SpeechRecognizer.DETECTED_LANGUAGE) ?: detected
                    }
                    override fun onResults(r: Bundle?) {
                        val text = r?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                        if (text.isEmpty()) { finish(null); return }
                        val d = detected?.substringBefore('-')?.lowercase()
                        val lang = when {
                            d != null && a.locale.substringBefore('-').lowercase() == d -> a
                            d != null && b.locale.substringBefore('-').lowercase() == d -> b
                            else -> null
                        }
                        if (lang != null) finish(Heard(text, lang))
                        else CoroutineScope(Dispatchers.Main).launch {
                            val g = LangDetect.detect(text)
                            finish(Heard(text, if (g != null && g.mlKitCode == b.mlKitCode) b else a))
                        }
                    }
                    override fun onEvent(t: Int, p: Bundle?) {}
                })
                val langs = arrayListOf(a.locale, b.locale)
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, a.locale)
                    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    .putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION, true)
                    .putStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES, langs)
                    .putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH, RecognizerIntent.LANGUAGE_SWITCH_BALANCED)
                    .putStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES, langs)
                try { sr.startListening(intent) } catch (e: Exception) { finish(null) }
                cont.invokeOnCancellation { CoroutineScope(Dispatchers.Main).launch { try { sr.cancel(); sr.destroy() } catch (_: Exception) {} } }
            }
        }
    }
}
