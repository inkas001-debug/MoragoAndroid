package com.inkas001.morago.core

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * 영상 실시간 자막 (채팅 도우미 창 안에서 보기).
 * 휴대폰 안의 소리를 문장 단위로 잘라 AI(Gemini)로 받아 적기 + 언어 알아내기 + 번역을 한 번에.
 * 번역을 소리로 읽어 주지 않음.
 */
object LiveSubs {
    data class Sub(val text: String, val tr: String, val lang: Lang?)

    val lines = mutableListOf<Sub>()          // 메인 스레드에서만
    @Volatile var running = false; private set
    @Volatile var paused = false
    var detected: Lang? = null; private set   // 자동으로 알아낸 언어
    var fixed: Lang? = null                   // 사용자가 고른 언어 (null = 자동)
    var status: String = ""; private set
    /** 새 줄·상태가 바뀌면 (메인 스레드) */
    var listener: (() -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var queue = Channel<ByteArray>(6, BufferOverflow.DROP_OLDEST)
    private const val RATE = 16000

    private fun post(f: () -> Unit) = main.post { f(); listener?.invoke() }

    /** 허용을 받은 뒤 시작 */
    fun start(ctx: Context, code: Int, data: Intent) {
        if (running) return
        running = true; paused = false; detected = null
        post { lines.clear(); status = "듣는 중…" }
        queue = Channel(6, BufferOverflow.DROP_OLDEST)
        val q = queue
        scope.launch { for (pcm in q) work(pcm) }
        val i = Intent(ctx, SubsService::class.java).putExtra("code", code).putExtra("data", data)
        if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
    }

    fun stop(ctx: Context) {
        if (!running) return
        running = false
        queue.close()
        ctx.stopService(Intent(ctx, SubsService::class.java))
        post { status = "자막 꺼짐" }
    }

    /** 서비스가 '자막 꺼짐'을 알릴 때 (시스템에서 녹화를 멈춘 경우 등) */
    internal fun stoppedBySystem(reason: String?) {
        if (!running) return
        running = false; queue.close()
        post { status = reason ?: "자막 꺼짐" }
    }

    /** 문장 한 조각 (서비스 스레드) */
    internal fun feed(pcm: ByteArray) { if (running && !paused) queue.trySend(pcm) }

    private suspend fun work(pcm: ByteArray) {
        if (AppSettings.apiKey(Engine.GEMINI).isBlank()) { post { status = "AI(Gemini) 키가 있어야 자막을 만들 수 있습니다" }; return }
        post { status = "받아 적는 중…" }
        val prev = synchronized(lines) { lines.takeLast(2).joinToString(" ") { it.text } }
        val r = try { recognize(pcm, prev) } catch (e: Exception) { post { status = "AI 오류 · ${e.message ?: ""}" }; return }
        if (r == null) { post { status = if (paused) "일시정지" else "듣는 중…" }; return }
        AIUsage.record(r.text.length * 2 + 300)
        post {
            if (r.lang != null) detected = r.lang
            lines.add(r); if (lines.size > 300) lines.removeAt(0)
            status = if (paused) "일시정지" else "듣는 중…"
        }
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

    private fun recognize(pcm: ByteArray, prev: String): Sub? {
        val my = ChatAssist.mine()
        val langHint = fixed?.let { "The speech is in ${it.englishName}. " } ?: ""
        val prompt = "This is a short piece of audio from a video (TikTok, YouTube Shorts or X). $langHint" +
            "Transcribe the spoken words exactly in their original language, identify the language as an ISO 639-1 code, " +
            "and translate them into natural ${my.englishName}. " +
            (if (prev.isNotBlank()) "The previous subtitle was: \"$prev\" (for context only, do not repeat it). " else "") +
            "If there is only music, noise or no clear speech, return empty strings. " +
            "Reply ONLY with JSON: {\"lang\":\"en\",\"text\":\"...\",\"tr\":\"...\"}"
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray()
                .put(JSONObject().put("text", prompt))
                .put(JSONObject().put("inline_data", JSONObject().put("mime_type", "audio/wav")
                    .put("data", Base64.encodeToString(wav(pcm), Base64.NO_WRAP)))))))
            .put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
        val conn = URL("https://generativelanguage.googleapis.com/v1beta/models/${Engine.GEMINI.defaultModel}:generateContent")
            .openConnection() as HttpURLConnection
        conn.requestMethod = "POST"; conn.connectTimeout = 8000; conn.readTimeout = 20000; conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("x-goog-api-key", AppSettings.apiKey(Engine.GEMINI))
        conn.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = conn.responseCode
        val resp = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.readText() ?: ""
        if (code !in 200..299) throw IllegalStateException("$code")
        val txt = JSONObject(resp).getJSONArray("candidates").getJSONObject(0).getJSONObject("content")
            .getJSONArray("parts").getJSONObject(0).getString("text")
        val j = JSONObject(txt.substring(txt.indexOf('{'), txt.lastIndexOf('}') + 1))
        val text = j.optString("text").trim(); val tr = j.optString("tr").trim()
        if (text.isEmpty() || text == "-") return null
        val lc = j.optString("lang").lowercase().substringBefore('-')
        val lang = Lang.all.firstOrNull { it.mlKitCode == lc || it.id == lc }
        return Sub(text, if (lang?.id == my.id) text else tr, lang)
    }
}
