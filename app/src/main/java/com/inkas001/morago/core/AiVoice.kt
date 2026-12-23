package com.inkas001.morago.core

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.PlaybackParams
import android.os.Build
import android.util.Base64
import kotlinx.coroutines.*
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * 자연스러운 AI 음성 (Gemini TTS, Gemini 키 사용).
 * 천천히 듣는 곳(입력 카드·답변 추천·대화 번역)에서만 쓰고, 실패하거나 오프라인이면 폰 음성으로 대신 읽음.
 */
object AiVoice {
    /** 고를 수 있는 목소리 (이름, 설명) */
    val voices = listOf(
        "Kore" to "여성 · 또렷함", "Aoede" to "여성 · 부드러움", "Leda" to "여성 · 젊음",
        "Puck" to "남성 · 밝음", "Charon" to "남성 · 차분함", "Fenrir" to "남성 · 힘있음",
    )
    private val models = listOf("gemini-3.8-flash-lite-tts", "gemini-3.8-flash-tts", "gemini-3.1-flash-tts-preview", "gemini-2.5-flash-preview-tts")
    @Volatile var goodModel: String? = null; private set

    /** 켜져 있고 Gemini 키가 있으면 사용 */
    val usable: Boolean get() = AppSettings.aiVoice && AppSettings.hasKey(Engine.GEMINI)

    // 같은 문장은 다시 받지 않음 (최근 40개)
    private val cache = object : LinkedHashMap<String, Pair<ByteArray, Int>>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Pair<ByteArray, Int>>) = size > 40
    }

    var lastError by androidx.compose.runtime.mutableStateOf<String?>(null)

    /** 문장 → PCM(16bit mono) 과 샘플레이트 */
    suspend fun synth(text: String): Pair<ByteArray, Int>? = withContext(Dispatchers.IO) {
        val voice = AppSettings.aiVoiceName
        val key = "$voice|$text"
        synchronized(cache) { cache[key] }?.let { return@withContext it }
        val apiKey = AppSettings.apiKey(Engine.GEMINI)
        val tryModels = goodModel?.let { listOf(it) + models.filter { m -> m != it } } ?: models
        for (model in tryModels) {
            try {
                val body = JSONObject()
                    .put("contents", JSONArray().put(JSONObject().put("role", "user")
                        .put("parts", JSONArray().put(JSONObject().put("text", text)))))
                    .put("generationConfig", JSONObject()
                        .put("responseModalities", JSONArray().put("AUDIO"))
                        .put("speechConfig", JSONObject().put("voiceConfig",
                            // 3.8 모델은 voice, 이전 모델은 prebuiltVoiceConfig
                            if (model.startsWith("gemini-3.8")) JSONObject().put("voice", voice)
                            else JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", voice)))))
                val conn = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
                    .openConnection() as HttpURLConnection
                conn.requestMethod = "POST"; conn.connectTimeout = 5000; conn.readTimeout = 15000; conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("x-goog-api-key", apiKey)
                conn.outputStream.use { it.write(body.toString().toByteArray()) }
                val code = conn.responseCode
                val resp = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.readText() ?: ""
                val msg = if (code !in 200..299) try { JSONObject(resp).optJSONObject("error")?.optString("message") } catch (e: Exception) { null } else null
                if (code == 404 || code == 400) { lastError = "AI 음성 $code ($model): ${msg?.take(80) ?: ""}"; continue }   // 이 모델이 안 되면 다음 모델
                if (code !in 200..299) { lastError = "AI 음성 오류 $code: ${msg?.take(80) ?: ""}"; return@withContext null }
                val part = JSONObject(resp).getJSONArray("candidates").getJSONObject(0)
                    .getJSONObject("content").getJSONArray("parts").getJSONObject(0)
                val inline = part.optJSONObject("inlineData") ?: part.optJSONObject("inline_data") ?: continue
                var pcm = Base64.decode(inline.getString("data"), Base64.DEFAULT)
                val mime = inline.optString("mimeType", inline.optString("mime_type"))
                var rate = Regex("rate=(\\d+)").find(mime)?.groupValues?.get(1)?.toIntOrNull() ?: 24000
                // WAV(RIFF 머리글)로 오면: 샘플레이트를 읽고 소리 부분만
                if (pcm.size > 44 && String(pcm, 0, 4) == "RIFF") {
                    rate = (pcm[24].toInt() and 0xff) or ((pcm[25].toInt() and 0xff) shl 8) or
                        ((pcm[26].toInt() and 0xff) shl 16) or ((pcm[27].toInt() and 0xff) shl 24)
                    var p = 12
                    while (p + 8 <= pcm.size) {
                        val id = String(pcm, p, 4)
                        val len = (pcm[p + 4].toInt() and 0xff) or ((pcm[p + 5].toInt() and 0xff) shl 8) or
                            ((pcm[p + 6].toInt() and 0xff) shl 16) or ((pcm[p + 7].toInt() and 0xff) shl 24)
                        if (id == "data") { pcm = pcm.copyOfRange(p + 8, minOf(pcm.size, p + 8 + len)); break }
                        p += 8 + len
                    }
                    if (rate !in 8000..48000) rate = 24000
                }
                goodModel = model
                lastError = null
                AIUsage.record(text.length)
                val out = pcm to rate
                synchronized(cache) { cache[key] = out }
                return@withContext out
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { lastError = e.message ?: e.javaClass.simpleName; return@withContext null }
        }
        null
    }

    @Volatile private var track: AudioTrack? = null

    /** 재생 (끝날 때까지 기다림). speed: 1.0 보통, 0.75 천천히 */
    suspend fun play(pcm: ByteArray, rate: Int, speed: Float) = withContext(Dispatchers.IO) {
        val t = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT) * 2)
            .build()
        track = t
        try {
            if (speed != 1f) try { t.playbackParams = PlaybackParams().setSpeed(speed) } catch (_: Exception) {}
            t.play()
            var off = 0
            while (off < pcm.size && isActive && track === t) {
                val n = t.write(pcm, off, minOf(8192, pcm.size - off))
                if (n <= 0) break
                off += n
            }
            // 남은 소리가 다 나올 때까지
            val frames = pcm.size / 2
            while (isActive && track === t && t.playbackHeadPosition < frames &&
                t.playState == AudioTrack.PLAYSTATE_PLAYING) delay(30)
        } finally {
            try { t.stop() } catch (_: Exception) {}
            t.release()
            if (track === t) track = null
        }
    }

    fun stop() {
        val t = track; track = null
        try { t?.pause(); t?.flush() } catch (_: Exception) {}
    }
}
