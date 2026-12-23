package com.inkas001.morago.core

import kotlinx.coroutines.launch
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** 음성 출력 (안드로이드 TTS) + 통역용 읽기 대기줄 */
object Speaker {
    private var tts: TextToSpeech? = null
    private val main = Handler(Looper.getMainLooper())
    var ready by mutableStateOf(false); private set
    /** 읽기 문제 안내 (예: 한국어 음성 데이터 없음) */
    var problem by mutableStateOf<String?>(null)

    /** 지금 읽고 있는 줄의 id (화면에서 파란색 표시) */
    var speakingId by mutableStateOf<String?>(null); private set
    val isSpeaking: Boolean get() = speakingId != null || active

    /** 줄 하나를 다 읽었을 때 (그 줄의 id) */
    var onItemDone: ((String) -> Unit)? = null

    /** 읽기가 시작/끝날 때 (듣기 멈춤용) */
    var onSpeakingChanged: ((Boolean) -> Unit)? = null

    private class Item(val id: String, val text: String, val lang: Lang, val rate: Float,
                       val adaptive: Boolean, val onSkip: (() -> Unit)?)

    private val queue = ArrayDeque<Item>()
    private var active = false
    private const val MAX_WAITING = 2

    private var appContext: Context? = null
    private var enginePkg: String? = null

    /** 폰에 설치된 음성 엔진 (구글, 삼성 등) */
    fun engines(): List<TextToSpeech.EngineInfo> = try { tts?.engines ?: emptyList() } catch (e: Exception) { emptyList() }

    /** 음성 엔진 바꾸기 (null: 폰 기본) */
    fun switchEngine(pkg: String?) {
        if (pkg == enginePkg && tts != null) return
        try { tts?.stop(); tts?.shutdown() } catch (_: Exception) {}
        tts = null
        ready = false
        appContext?.let { init(it) }
    }

    fun init(context: Context) {
        if (tts != null) return
        appContext = context.applicationContext
        enginePkg = AppSettings.ttsEngine
        val listener = TextToSpeech.OnInitListener { status ->
            ready = status == TextToSpeech.SUCCESS
            // 항상 미디어 소리(스피커/이어폰)로 읽기: 음성인식이 통화 모드로 바꿔도 작은 수화기 소리로 가지 않게
            tts?.setAudioAttributes(
                android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build())
            if (!ready && enginePkg != null) {
                // 고른 엔진이 안 되면 폰 기본 엔진으로
                problem = "고른 음성 엔진을 쓸 수 없어 기본 엔진으로 바꿉니다"
                AppSettings.updateTtsEngine(null)
                main.post { switchEngine(null) }
            }
        }
        tts = (if (enginePkg != null) TextToSpeech(context.applicationContext, listener, enginePkg)
               else TextToSpeech(context.applicationContext, listener)).also { t ->
            t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) { main.post { finished() } }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) { main.post { finished() } }
                override fun onError(utteranceId: String?, errorCode: Int) { main.post { finished() } }
                override fun onStop(utteranceId: String?, interrupted: Boolean) {}
            })
        }
    }

    /** 이 언어로 쓸 수 있는 목소리 (기기 안·고품질 먼저) */
    fun voices(lang: Lang): List<Voice> {
        val all = try { tts?.voices?.toList() } catch (e: Exception) { null } ?: return emptyList()
        val code = lang.javaLocale.language
        // 중국어(보통화) 목소리는 "cmn" 으로 표시되기도 함
        val codes = if (code == "zh") setOf("zh", "cmn") else setOf(code)
        return all.filter { it.locale.language in codes && !it.features.contains("notInstalled") &&
            !(code == "zh" && (it.locale.country == "HK" || it.name.contains("yue"))) }
            // 번체는 대만 목소리를 먼저
            .sortedBy { if (lang.id == "zh-Hant") (if (it.locale.country == "TW") 0 else 1) else 0 }
            .sortedWith(compareBy<Voice>({ it.isNetworkConnectionRequired }, { -it.quality }, { it.name }))
    }

    /**
     * 구글 음성 이름표로 본 성별 (안드로이드가 성별을 직접 알려 주지 않아 알려진 이름만 표시, 일부 틀릴 수 있음)
     */
    private val genderByCode = mapOf(
        // 한국어
        "ism" to "여성", "kob" to "여성", "koc" to "남성", "kod" to "남성",
        // 영어
        "iob" to "여성", "iog" to "여성", "iol" to "남성", "iom" to "남성", "tpc" to "여성", "tpd" to "남성",
        "tpf" to "여성", "sfg" to "여성", "gba" to "여성", "gbb" to "남성", "gbc" to "여성", "gbd" to "남성", "rjs" to "남성", "fis" to "여성",
        // 일본어
        "htm" to "여성", "jab" to "여성", "jac" to "남성", "jad" to "남성",
        // 중국어
        "ccc" to "여성", "ccd" to "남성", "cce" to "여성", "ssa" to "여성", "ssb" to "남성",
        // 스페인어·프랑스어·독일어
        "eea" to "여성", "eec" to "여성", "eed" to "남성", "eef" to "남성",
        "fra" to "여성", "frb" to "남성", "frc" to "여성", "frd" to "남성", "vlf" to "여성",
        "dea" to "여성", "deb" to "남성", "deg" to "남성", "nfh" to "여성",
    )

    fun gender(v: Voice): String? {
        val n = v.name.lowercase()
        // 삼성 엔진: 이름에 female/male, f00/m00 등이 들어감
        if ("female" in n || Regex("[-_]f\\d").containsMatchIn(n)) return "여성"
        if ("male" in n || Regex("[-_]m\\d").containsMatchIn(n)) return "남성"
        val code = Regex("-x-([a-z]{3})").find(n)?.groupValues?.get(1) ?: return null
        return genderByCode[code]
    }

    /** 목록에서 이 목소리 하나만 들어보기 */
    fun preview(v: Voice, lang: Lang) {
        val t = tts ?: return
        queue.clear()
        t.voice = v
        t.setSpeechRate(AppSettings.speechRate)
        t.setPitch(1f)
        active = true
        speakingId = "preview-${v.name}"
        t.speak(sample(lang), TextToSpeech.QUEUE_FLUSH, Bundle(), "p${System.nanoTime()}")
    }

    fun voiceLabel(v: Voice, index: Int): String {
        val quality = when {
            v.quality >= Voice.QUALITY_VERY_HIGH -> "최고 품질"
            v.quality >= Voice.QUALITY_HIGH -> "고품질"
            else -> "기본"
        }
        val where = if (v.isNetworkConnectionRequired) "인터넷" else "기기 안"
        val region = v.locale.country
        val g = gender(v)?.let { "$it · " } ?: ""
        return "목소리 ${index + 1} · $g$quality · $where" + if (region.isNotBlank()) " ($region)" else ""
    }

    private fun applyVoice(t: TextToSpeech, lang: Lang, rate: Float) {
        val chosen = AppSettings.voiceName(lang.id)?.let { name -> voices(lang).firstOrNull { it.name == name } }
        var ok = false
        if (chosen != null) ok = try { t.setVoice(chosen) == TextToSpeech.SUCCESS } catch (e: Exception) { false }
        if (!ok) {
            val r = t.setLanguage(lang.javaLocale)
            if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                // 이 언어 목소리가 없으면 그 언어의 아무 목소리라도
                val any = voices(lang).firstOrNull()
                if (any != null) t.voice = any
                else problem = "${lang.name} 음성 데이터가 없어 읽지 못했습니다. 폰 설정 → 텍스트 음성 변환에서 ${lang.name} 음성을 내려받으세요."
            } else problem = null
        } else problem = null
        t.setSpeechRate(rate)
        t.setPitch(1f)
    }

    /** 하나만 바로 읽기 (앞에 읽던 것은 멈춤) */
    private var aiJob: kotlinx.coroutines.Job? = null
    private var lastAiWarn = 0L
    private val aiScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main)

    fun speak(text: String, lang: Lang, rate: Float = AppSettings.speechRate, id: String? = null) {
        // AI 음성이 켜져 있으면 자연스러운 목소리로 (실패·오프라인이면 폰 음성)
        if (AiVoice.usable && text.isNotBlank()) { speakAi(text, lang, rate, id); return }
        speakDevice(text, lang, rate, id)
    }

    private fun speakAi(text: String, lang: Lang, rate: Float, id: String?) {
        queue.clear(); tts?.stop(); aiJob?.cancel(); AiVoice.stop()
        active = true
        val sid = id ?: "single"
        speakingId = sid
        onSpeakingChanged?.invoke(true)
        aiJob = aiScope.launch {
            val audio = kotlinx.coroutines.withTimeoutOrNull(8000) { AiVoice.synth(text) }
            if (speakingId != sid) return@launch
            if (audio == null) {
                // AI 음성이 안 되면 이유를 알려 주고 폰 음성으로 (1분에 한 번)
                val now = System.currentTimeMillis()
                if (now - lastAiWarn > 60_000) {
                    lastAiWarn = now
                    appContext?.let { android.widget.Toast.makeText(it, "AI 음성 안 됨 → 폰 음성으로 읽습니다\n${AiVoice.lastError ?: "응답 없음"}", android.widget.Toast.LENGTH_LONG).show() }
                }
                speakDevice(text, lang, rate, id); return@launch
            }
            try { AiVoice.play(audio.first, audio.second, rate.coerceIn(0.5f, 2f)) } catch (_: Exception) {}
            if (speakingId == sid) {
                active = false; speakingId = null
                onItemDone?.invoke(sid)
                onSpeakingChanged?.invoke(false)
            }
        }
    }

    private fun speakDevice(text: String, lang: Lang, rate: Float = AppSettings.speechRate, id: String? = null) {
        val t = tts ?: return
        queue.clear()
        applyVoice(t, lang, rate)
        active = true
        speakingId = id ?: "single"
        onSpeakingChanged?.invoke(true)
        t.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), "m${System.nanoTime()}")
    }

    /**
     * 통역 대기줄에 넣기.
     * adaptive: 긴 문장(+10%/+20%), 밀린 줄(+10%) 만큼 빨리, 최대 +25%. 3줄 이상 밀리면 오래된 줄은 건너뜀.
     */
    /** 읽기를 기다리는 줄 수 / 지금 읽는 중 */
    val waiting: Int get() = queue.size
    val busy: Boolean get() = active

    fun enqueue(text: String, lang: Lang, id: String, adaptive: Boolean = true, noSkip: Boolean = false, onSkip: (() -> Unit)? = null) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        queue.addLast(Item(id, clean, lang, AppSettings.speechRate, adaptive, onSkip))
        if (!noSkip) while (queue.size > MAX_WAITING) queue.removeFirst().onSkip?.invoke()
        if (!active) next()
    }

    private fun next() {
        val t = tts
        val item = queue.removeFirstOrNull()
        if (t == null || item == null) {
            active = false
            speakingId = null
            onSpeakingChanged?.invoke(false)
            return
        }
        var factor = 1f
        val length = if (item.adaptive) item.text.length else 0
        if (length > 80) factor *= 1.2f else if (length > 40) factor *= 1.1f
        if (item.adaptive && queue.isNotEmpty()) factor *= 1.1f
        factor = factor.coerceAtMost(1.25f)
        applyVoice(t, item.lang, item.rate * factor)
        lastAdaptive = item.adaptive
        val wasActive = active
        active = true
        speakingId = item.id
        if (!wasActive) onSpeakingChanged?.invoke(true)
        // 동시통역도 AI 음성 (설정에서 켰을 때). 늦거나 실패하면 폰 음성
        if (AiVoice.usable && AppSettings.aiVoiceLive) {
            val speed = (item.rate * factor).coerceIn(0.5f, 2f)
            aiJob = aiScope.launch {
                val audio = kotlinx.coroutines.withTimeoutOrNull(6000) { AiVoice.synth(item.text) }
                if (speakingId != item.id) return@launch
                if (audio == null) { t.speak(item.text, TextToSpeech.QUEUE_FLUSH, Bundle(), "q${System.nanoTime()}"); return@launch }
                try { AiVoice.play(audio.first, audio.second, speed) } catch (_: Exception) {}
                if (speakingId == item.id) finished()
            }
            return
        }
        t.speak(item.text, TextToSpeech.QUEUE_FLUSH, Bundle(), "q${System.nanoTime()}")
    }

    private var lastAdaptive = false
    private fun finished() {
        speakingId?.let { id -> onItemDone?.invoke(id) }
        // 통역 줄 사이에는 0.2초 쉼
        if (queue.isNotEmpty() && lastAdaptive) main.postDelayed({ if (active) next() }, 200)
        else if (queue.isNotEmpty()) next() else {
            active = false
            speakingId = null
            onSpeakingChanged?.invoke(false)
        }
    }

    fun stop() {
        queue.clear()
        aiJob?.cancel(); aiJob = null; AiVoice.stop()
        tts?.stop()
        val was = active
        active = false
        speakingId = null
        if (was) onSpeakingChanged?.invoke(false)
    }

    /** 설정의 '들어보기' 문장 */
    fun sample(lang: Lang): String = when (lang.id) {
        "ko" -> "안녕하세요. 모라고 번역 음성입니다."
        "ja" -> "こんにちは。モラゴの翻訳音声です。"
        "en" -> "Hello. This is the Morago translation voice."
        "zh" -> "你好，这是 Morago 的翻译语音。"
        "zh-Hant" -> "你好，這是 Morago 的翻譯語音。"
        "es" -> "Hola. Esta es la voz de traducción de Morago."
        else -> "Hello. This is the Morago translation voice."
    }
}
