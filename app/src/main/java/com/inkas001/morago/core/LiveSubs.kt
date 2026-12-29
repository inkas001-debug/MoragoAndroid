package com.inkas001.morago.core

import android.content.Context
import android.content.Intent
import android.media.AudioRecord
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
    /** divider = '다음 영상' 구분선, epoch = 몇 번째 화면(영상)에서 나온 말인지 */
    data class Sub(val text: String, val tr: String, val lang: Lang?, val epoch: Int = 0, val divider: Boolean = false)

    /** 지금 화면(영상) 번호: 다음 영상으로 넘기면 1 늘어남 */
    @Volatile var epoch = 0; private set
    /** 지금 말소리가 들리는 중 (🎙 … 표시) */
    @Volatile var hearing = false; private set
    private var lastNewScreen = 0L

    internal fun setHearing(on: Boolean) { if (hearing != on) { hearing = on; post { } } }

    /** 🧹 지우기: 쌓인 자막을 모두 지움 (받아 적기는 계속) */
    fun clear() {
        // 번호는 바로 올림 (지금 받아 적는 문장도 새 번호를 받게)
        synchronized(this) { epoch++ }
        post { lines.clear() }
    }

    /** 다음 영상·다른 화면: 작은 자막은 비우고 큰 창 기록에는 구분선 */
    fun newScreen() {
        if (!running) return
        val now = System.currentTimeMillis()
        if (now - lastNewScreen < 1500) return
        lastNewScreen = now
        // 번호를 바로 올려야 다음 문장이 새 영상 것으로 들어감 (나중에 올리면 투명창에 안 보였음)
        val e = synchronized(this) { ++epoch }
        post { if (lines.isNotEmpty() && !lines.last().divider) lines.add(Sub("", "", null, e, divider = true)) }
    }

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
    private var queue = Channel<Pair<ByteArray, Int>>(6, BufferOverflow.DROP_OLDEST)
    private const val RATE = 16000

    private fun post(f: () -> Unit) = main.post { f(); version++; listener?.invoke() }

    @Volatile private var capturing = false

    // ---------- 빠른 방식: 언어를 알면 휴대폰 음성인식으로 (말하는 대로 원문이 바로 보임) ----------
    /** 말하는 중인 원문 (아직 문장이 안 끝남) */
    var partial: String = ""; private set
    /** 화면을 다시 그려야 할 때마다 늘어남 */
    var version = 0; private set
    private var appCtx: Context? = null
    private var device: Hearing? = null
    @Volatile private var deviceLang: Lang? = null
    /** 기기 인식 중 소리는 나는데 글자가 안 나온 시간 → 길면 언어가 바뀐 것으로 보고 AI로 다시 확인 */
    @Volatile private var deafMs = 0
    private var deviceJob: kotlinx.coroutines.Job? = null
    val usingDevice get() = device != null

    private fun deviceFor(lang: Lang): Hearing? {
        val c = appCtx ?: return null
        val voskOk = VoskModels.isInstalled(c, lang)
        return when {
            AppSettings.speechEngine == SpeechEngine.VOSK && voskOk -> VoskPcmHearing(c)
            Build.VERSION.SDK_INT >= 31 && MlKitSpeech.locale(lang) != null -> MlKitPcmHearing()
            voskOk -> VoskPcmHearing(c)
            else -> null
        }
    }

    /** 이 언어로 휴대폰 음성인식 시작 (안 되면 AI 방식 그대로) */
    private fun useDevice(lang: Lang) {
        if (deviceLang?.id == lang.id && device != null) return
        stopDevice()
        val h = deviceFor(lang) ?: return
        deviceLang = lang
        deviceJob = mainScope.launch {
            post { status = "${lang.name} 음성인식 준비 중…" }
            val ok = try { h.prepare(lang) } catch (e: Exception) { false }
            if (!ok || !running || deviceLang?.id != lang.id) { deviceLang = null; post { status = "듣는 중…" }; return@launch }
            h.onPartial = { t -> partial = t; deafMs = 0; post { } }
            h.onFinal = { t -> deafMs = 0; partial = ""; onDeviceFinal(t, lang) }
            h.onFail = { why -> post { status = "음성인식 멈춤 · AI로 들어요" }; stopDevice() }
            h.start()
            device = h; deafMs = 0
            post { status = "듣는 중… (빠른 인식 · ${lang.name})" }
        }
    }

    /** 언어 고르기 (null = 자동: AI로 알아낸 뒤 빠른 인식) */
    fun setLanguage(lang: Lang?) {
        fixed = lang
        main.post { stopDevice(); if (lang != null && running) useDevice(lang); post { } }
    }

    private fun stopDevice() {
        deviceJob?.cancel(); deviceJob = null
        val h = device; device = null; deviceLang = null; partial = ""
        try { h?.stop() } catch (_: Exception) {}
    }

    /** 기기 인식이 한 문장을 끝냄 → 줄을 바로 넣고, 번역은 글자로 빠르게 */
    private fun onDeviceFinal(text: String, lang: Lang) {
        val t = text.trim(); if (t.isEmpty()) return
        val my = ChatAssist.mine()
        val sub = Sub(t, if (lang.id == my.id) t else "…", lang, epoch)
        post { lines.add(sub); if (lines.size > 300) lines.removeAt(0) }
        if (lang.id == my.id) return
        mainScope.launch {
            val ctxLines = lines.takeLast(4).map { it.text }
            val tr = try { TranslationService.translate(t, lang, my, 5000, ctxLines) } catch (e: Exception) { null }
            post {
                val i = lines.indexOfFirst { it === sub }
                if (i >= 0) lines[i] = sub.copy(tr = tr?.takeIf { it.isNotBlank() } ?: "(번역 실패)")
            }
        }
    }
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** 시작 (화면·소리 받기가 이미 허용되어 있어야 함: ScreenHub) */
    fun start(ctx: Context): Boolean {
        if (running) return true
        val r = ScreenHub.playbackRecorder() ?: return false
        appCtx = ctx.applicationContext
        deafMs = 0
        running = true; paused = false; detected = null; hearing = false
        synchronized(this) { epoch = 0 }
        post { lines.clear(); status = "듣는 중…" }
        queue = Channel(6, BufferOverflow.DROP_OLDEST)
        val q = queue
        scope.launch { for ((pcm, ep) in q) work(pcm, ep) }
        capture(r)
        // 언어를 직접 골랐으면 처음부터 빠른 인식
        fixed?.let { useDevice(it) }
        return true
    }

    /** 소리를 문장(말 → 0.7초 조용, 최대 8초) 단위로 잘라 넘김. 3초 넘게 조용하면 다음 영상으로 봄 */
    private fun capture(r: AudioRecord) {
        capturing = true
        try { r.startRecording() } catch (_: Exception) { stoppedBySystem("소리를 받지 못했습니다"); return }
        Thread {
            val rate = 16000
            val buf = ShortArray(1600); val bytes = ByteArray(3200)
            var cur = ByteArrayOutputStream()
            var heard = false; var quietMs = 0; var lenMs = 0; var ep = 0; var silentMs = 0; var hadLines = false
            while (capturing) {
                val n = r.read(buf, 0, buf.size)
                if (n <= 0) continue
                var peak = 0
                for (i in 0 until n) {
                    val v = kotlin.math.abs(buf[i].toInt()); if (v > peak) peak = v
                    bytes[i * 2] = (buf[i].toInt() and 0xff).toByte(); bytes[i * 2 + 1] = (buf[i].toInt() shr 8 and 0xff).toByte()
                }
                val ms = n * 1000 / rate
                // 빠른 인식 중이면 소리를 휴대폰 음성인식으로 바로 넘김
                if (device != null && !paused) {
                    InternalAudio.sink?.invoke(bytes, n * 2)
                    if (peak > 700) deafMs += ms
                    // 소리는 계속 나는데 8초 넘게 글자가 없음 → 언어가 다를 수 있으니 AI로 다시 확인
                    if (deafMs > 8000 && fixed == null) { deafMs = 0; main.post { stopDevice(); post { status = "언어 다시 확인 중…" } } }
                }
                if (peak > 700) {
                    if (!heard) {
                        // 오래 조용했다가 다시 소리 → 다음 영상
                        if (hadLines && silentMs >= 3000) newScreenNow()
                        ep = epoch; setHearing(true)
                    }
                    heard = true; quietMs = 0; silentMs = 0
                } else { quietMs += ms; silentMs += ms }
                if (heard) { cur.write(bytes, 0, n * 2); lenMs += ms }
                if (heard && (quietMs >= 700 || lenMs >= 8000)) {
                    // 빠른 인식 중에는 AI로 보내지 않음 (언어를 알아낼 때만 AI)
                    if (lenMs - quietMs >= 500 && device == null) feed(cur.toByteArray(), ep)
                    if (lenMs - quietMs >= 500) hadLines = true
                    cur = ByteArrayOutputStream(); heard = false; quietMs = 0; lenMs = 0
                    setHearing(false)
                }
            }
            try { r.stop(); r.release() } catch (_: Exception) {}
        }.start()
    }
    private fun newScreenNow() { lastNewScreen = 0L; newScreen() }

    fun stop(ctx: Context) {
        if (!running) return
        running = false; hearing = false; capturing = false
        main.post { stopDevice() }
        queue.close()
        post { status = "자막 꺼짐" }
    }

    /** 서비스가 '자막 꺼짐'을 알릴 때 (시스템에서 녹화를 멈춘 경우 등) */
    internal fun stoppedBySystem(reason: String?) {
        if (!running) return
        running = false; capturing = false; queue.close()
        main.post { stopDevice() }
        post { status = reason ?: "자막 꺼짐" }
    }

    /** 문장 한 조각 (서비스 스레드) */
    internal fun feed(pcm: ByteArray, ep: Int) { if (running && !paused) queue.trySend(pcm to ep) }

    private suspend fun work(pcm: ByteArray, ep: Int) {
        if (AppSettings.apiKey(Engine.GEMINI).isBlank()) { post { status = "AI(Gemini) 키가 있어야 자막을 만들 수 있습니다" }; return }
        post { status = "받아 적는 중…" }
        val prev = synchronized(lines) { lines.takeLast(2).joinToString(" ") { it.text } }
        val r = try { recognize(pcm, prev) } catch (e: Exception) {
            post { status = "AI 응답 오류로 한 문장을 건너뜀" + (e.message?.takeIf { it.length <= 6 }?.let { " ($it)" } ?: "") }; return }
        if (r == null) { post { status = if (paused) "일시정지" else "듣는 중…" }; return }
        AIUsage.record(r.text.length * 2 + 300)
        // 언어를 알았으니 다음부터는 휴대폰 음성인식으로 (빠름·AI 사용 줄임)
        val dl = fixed ?: r.lang
        if (dl != null && running) main.post { if (device == null) useDevice(dl) }
        post {
            if (r.lang != null) detected = r.lang
            val sub = r.copy(epoch = ep)
            if (ep == epoch) lines.add(sub)
            else {
                // 넘기기 전 영상의 말이 늦게 도착: 큰 창 기록에서 그 영상 자리(다음 구분선 앞)에 넣음
                val idx = lines.indexOfFirst { it.divider && it.epoch == ep + 1 }
                if (idx >= 0) lines.add(idx, sub) else lines.add(sub)
            }
            if (lines.size > 300) lines.removeAt(0)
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
            "Write every character directly as normal text (no escape codes, no JSON, no quotes). " +
            "Reply with exactly three lines and nothing else:\nLANG: <ISO code>\nTEXT: <original words>\nTR: <translation>\n" +
            "If there is no speech, reply: LANG: -"
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray()
                .put(JSONObject().put("text", prompt))
                .put(JSONObject().put("inline_data", JSONObject().put("mime_type", "audio/wav")
                    .put("data", Base64.encodeToString(wav(pcm), Base64.NO_WRAP)))))))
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
        // 세 줄 글 (LANG / TEXT / TR). 혹시 JSON으로 오면 그것도 읽음
        fun line(k: String) = Regex("(?im)^\\s*\\**$k\\**\\s*[:：]\\s*(.*)$").find(txt)?.groupValues?.get(1)?.trim().orEmpty()
        var text = line("TEXT"); var tr = line("TR"); var lcRaw = line("LANG")
        if (text.isEmpty() && txt.contains('{')) {
            val j = parseLoose(txt.substring(txt.indexOf('{'), txt.lastIndexOf('}') + 1))
            text = j.optString("text"); tr = j.optString("tr"); lcRaw = j.optString("lang")
        }
        text = unescape(text).trim().trim('"'); tr = unescape(tr).trim().trim('"')
        if (lcRaw.trim() == "-" || text.isEmpty() || text == "-") return null
        val lc = lcRaw.lowercase().trim().substringBefore('-').take(3)
        val lang = Lang.all.firstOrNull { it.mlKitCode == lc || it.id == lc }
        // AI 번역이 비었거나 깨졌으면 기기 번역으로
        if ((tr.isEmpty() || looksBroken(tr)) && lang != null && lang.id != my.id)
            tr = try { kotlinx.coroutines.runBlocking { TranslationService.translate(text, lang, my, 6000) } } catch (_: Exception) { null } ?: ""
        return Sub(text, if (lang?.id == my.id) text else tr.ifEmpty { "(번역 실패)" }, lang)
    }

    /** 글 속의 \\uXXXX 코드를 원래 글자로, 되돌릴 수 없는 찌꺼기는 지움 */
    private fun unescape(s: String): String {
        var t = Regex("\\\\\\s*u([0-9a-fA-F]{4})").replace(s) { it.groupValues[1].toInt(16).toChar().toString() }
        t = t.replace(Regex("\\\\u[0-9a-fA-F]{0,3}"), "").replace("\\n", " ").replace("\\\"", "\"")
        return t.replace("\\", "")
    }
    /** 한글 바로 옆에 16진수 찌꺼기(예: "섐ac0")가 붙어 있으면 깨진 번역 */
    private fun looksBroken(s: String) = Regex("[가-힣][0-9]*[a-f][0-9a-f]{1,3}(?![0-9a-zA-Z])").containsMatchIn(s) || s.contains("\\u")

    /** AI가 가끔 깨진 JSON(잘못된 \u 이스케이프 등)을 줌 → 고쳐서 읽기, 안 되면 글자만 뽑기 */
    private fun parseLoose(raw: String): JSONObject {
        try { return JSONObject(raw) } catch (_: Exception) {}
        var s = raw.replace(Regex("\\\\\\s+u"), "\\\\u")                       // "\ uc2ec" → "\uc2ec"
        s = s.replace(Regex("\\\\u(?![0-9a-fA-F]{4})"), "")                        // 4자리 아닌 \u 버림
        s = s.replace(Regex("\\\\(?![\"\\\\/bfnrtu])"), "")                   // 쓸 수 없는 \ 버림
        try { return JSONObject(s) } catch (_: Exception) {}
        fun field(k: String) = Regex("\"$k\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(raw)?.groupValues?.get(1)
            ?.replace(Regex("\\\\[^\"]"), "")?.trim().orEmpty()
        return JSONObject().put("lang", field("lang")).put("text", field("text")).put("tr", "")
    }
}
