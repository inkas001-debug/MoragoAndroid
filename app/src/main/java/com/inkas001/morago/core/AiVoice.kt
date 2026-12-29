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
    /** 음성이 있는 AI: Gemini · DeepSeek · OpenAI (Claude는 음성 없음) */
    val ttsEngines = listOf(Engine.GEMINI, Engine.DEEPSEEK, Engine.OPENAI)

    /** AI별로 고를 수 있는 목소리 (이름, 설명) */
    fun voicesFor(e: Engine): List<Pair<String, String>> = when (e) {
        Engine.DEEPSEEK -> listOf("stella" to "여성", "tide" to "남성")
        Engine.OPENAI -> listOf("nova" to "여성 · 밝음", "shimmer" to "여성 · 부드러움", "coral" to "여성 · 따뜻함",
            "alloy" to "중성", "echo" to "남성 · 차분함", "onyx" to "남성 · 낮음")
        else -> listOf("Kore" to "여성 · 또렷함", "Aoede" to "여성 · 부드러움", "Leda" to "여성 · 젊음",
            "Puck" to "남성 · 밝음", "Charon" to "남성 · 차분함", "Fenrir" to "남성 · 힘있음")
    }
    /** 예전 코드 호환 (Gemini 목소리) */
    val voices get() = voicesFor(Engine.GEMINI)

    private val models = listOf("gemini-3.8-flash-lite-tts", "gemini-3.8-flash-tts", "gemini-3.1-flash-tts-preview", "gemini-2.5-flash-preview-tts")
    @Volatile var goodModel: String? = null; private set
    /** 마지막으로 읽어 준 AI 음성 */
    var lastEngine by androidx.compose.runtime.mutableStateOf<Engine?>(null); private set

    /** 한도 초과(429) 등으로 잠시 쉬는 AI → 다시 시도할 시각 */
    private val cooldown = java.util.concurrent.ConcurrentHashMap<Engine, Long>()

    /** 켜져 있고 음성이 되는 AI 키가 하나라도 있으면 사용 */
    val usable: Boolean get() = AppSettings.aiVoice && ttsEngines.any { AppSettings.hasKey(it) }

    /** 쓸 순서: 지금 고른 번역 AI의 음성 먼저 → 키가 있는 다른 AI 음성 */
    fun order(): List<Engine> {
        val primary = TranslationService.activeAIEngine
        val list = (listOfNotNull(primary?.takeIf { it in ttsEngines }) + ttsEngines).distinct().filter { AppSettings.hasKey(it) }
        val now = System.currentTimeMillis()
        val ready = list.filter { (cooldown[it] ?: 0L) <= now }
        return ready.ifEmpty { list }
    }
    /** 설정 화면에 보일 '지금 쓰는 음성' */
    val currentEngine: Engine? get() = order().firstOrNull()

    // 같은 문장은 다시 받지 않음 (최근 40개)
    private val cache = object : LinkedHashMap<String, Pair<ByteArray, Int>>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Pair<ByteArray, Int>>) = size > 40
    }

    var lastError by androidx.compose.runtime.mutableStateOf<String?>(null)

    private class TtsFail(val code: Int, msg: String) : Exception(msg)

    private fun friendly(e: Engine, code: Int, msg: String?): String = when (code) {
        429 -> "${e.title} 음성 한도를 다 썼어요" + (if (e == Engine.GEMINI) " (무료 한도는 오후 5시쯤 다시 채워져요)" else "")
        401, 403 -> "${e.title} 키가 맞지 않거나 음성 권한이 없어요"
        402 -> "${e.title} 잔액이 부족해요"
        else -> "${e.title} 음성 오류 $code" + (msg?.take(60)?.let { ": $it" } ?: "")
    }

    /** 문장 → PCM(16bit mono) 과 샘플레이트. 고른 AI 음성 → 다른 AI 음성 순서로 시도 */
    suspend fun synth(text: String): Pair<ByteArray, Int>? = withContext(Dispatchers.IO) {
        val errors = mutableListOf<String>()
        for (e in order()) {
            val voice = AppSettings.voiceFor(e)
            val key = "${e.name}|$voice|$text"
            synchronized(cache) { cache[key] }?.let { lastEngine = e; return@withContext it }
            try {
                val out = when (e) {
                    Engine.DEEPSEEK -> deepseek(text, voice)
                    Engine.OPENAI -> openai(text, voice)
                    else -> gemini(text, voice)
                } ?: continue
                lastEngine = e; lastError = null
                AIUsage.record(text.length)
                synchronized(cache) { cache[key] = out }
                return@withContext out
            } catch (c: CancellationException) { throw c
            } catch (f: TtsFail) {
                errors += friendly(e, f.code, f.message)
                // 한도·키 문제는 한동안 다시 시도하지 않고 바로 다음 음성으로
                if (f.code == 429) cooldown[e] = System.currentTimeMillis() + 60 * 60_000L
                if (f.code in listOf(401, 402, 403)) cooldown[e] = System.currentTimeMillis() + 10 * 60_000L
            } catch (x: Exception) { errors += "${e.title} 음성: ${x.message ?: x.javaClass.simpleName}" }
        }
        lastError = if (errors.isEmpty()) "음성이 되는 AI 키가 없어요 (Gemini·DeepSeek·OpenAI)" else errors.joinToString(" → ")
        null
    }

    private fun post(url: String, auth: Pair<String, String>, body: JSONObject): Pair<Int, ByteArray> {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"; conn.connectTimeout = 5000; conn.readTimeout = 15000; conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty(auth.first, auth.second)
        conn.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = conn.responseCode
        val bytes = (if (code in 200..299) conn.inputStream else conn.errorStream)?.use { it.readBytes() } ?: ByteArray(0)
        return code to bytes
    }
    private fun errMsg(b: ByteArray) = try { JSONObject(String(b)).let { it.optJSONObject("error")?.optString("message") ?: it.optString("message") } } catch (e: Exception) { null }

    /** DeepSeek 음성: 16bit mono PCM 24kHz */
    private fun deepseek(text: String, voice: String): Pair<ByteArray, Int>? {
        val (code, b) = post("https://api.deepseek.com/v1/tools/tts", "Authorization" to "Bearer ${AppSettings.apiKey(Engine.DEEPSEEK)}",
            JSONObject().put("text", text).put("voice_id", voice).put("format", "pcm"))
        if (code !in 200..299) throw TtsFail(code, errMsg(b) ?: "")
        return if (b.isEmpty()) null else stripWav(b, 24000)
    }

    /** OpenAI 음성: response_format=pcm → 16bit mono PCM 24kHz */
    private fun openai(text: String, voice: String): Pair<ByteArray, Int>? {
        val (code, b) = post("https://api.openai.com/v1/audio/speech", "Authorization" to "Bearer ${AppSettings.apiKey(Engine.OPENAI)}",
            JSONObject().put("model", "gpt-4o-mini-tts").put("input", text).put("voice", voice).put("response_format", "pcm"))
        if (code !in 200..299) throw TtsFail(code, errMsg(b) ?: "")
        return if (b.isEmpty()) null else stripWav(b, 24000)
    }

    /** WAV(RIFF 머리글)로 오면 샘플레이트를 읽고 소리 부분만 */
    private fun stripWav(data: ByteArray, defRate: Int): Pair<ByteArray, Int> {
        var pcm = data; var rate = defRate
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
            if (rate !in 8000..48000) rate = defRate
        }
        return pcm to rate
    }

    /** Gemini 음성 (모델을 차례로 시도) */
    private fun gemini(text: String, voice: String): Pair<ByteArray, Int>? {
        val apiKey = AppSettings.apiKey(Engine.GEMINI)
        val tryModels = goodModel?.let { listOf(it) + models.filter { m -> m != it } } ?: models
        var last: TtsFail? = null
        for (model in tryModels) {
            val body = JSONObject()
                .put("contents", JSONArray().put(JSONObject().put("role", "user")
                    .put("parts", JSONArray().put(JSONObject().put("text", text)))))
                .put("generationConfig", JSONObject()
                    .put("responseModalities", JSONArray().put("AUDIO"))
                    .put("speechConfig", JSONObject().put("voiceConfig",
                        // 3.8 모델은 voice, 이전 모델은 prebuiltVoiceConfig
                        if (model.startsWith("gemini-3.8")) JSONObject().put("voice", voice)
                        else JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", voice)))))
            val (code, b) = post("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent", "x-goog-api-key" to apiKey, body)
            if (code == 404 || code == 400) { last = TtsFail(code, "($model) " + (errMsg(b) ?: "")); continue }   // 이 모델이 안 되면 다음 모델
            if (code !in 200..299) throw TtsFail(code, errMsg(b) ?: "")
            val part = JSONObject(String(b)).getJSONArray("candidates").getJSONObject(0)
                .getJSONObject("content").getJSONArray("parts").getJSONObject(0)
            val inline = part.optJSONObject("inlineData") ?: part.optJSONObject("inline_data") ?: continue
            val raw = Base64.decode(inline.getString("data"), Base64.DEFAULT)
            val mime = inline.optString("mimeType", inline.optString("mime_type"))
            val rate = Regex("rate=(\\d+)").find(mime)?.groupValues?.get(1)?.toIntOrNull() ?: 24000
            goodModel = model
            return stripWav(raw, rate)
        }
        last?.let { throw it }
        return null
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
