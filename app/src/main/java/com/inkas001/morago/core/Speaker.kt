package com.inkas001.morago.core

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

    fun init(context: Context) {
        if (tts != null) return
        tts = TextToSpeech(context.applicationContext) { status ->
            ready = status == TextToSpeech.SUCCESS
        }.also { t ->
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
        return all.filter { it.locale.language == code && !it.features.contains("notInstalled") }
            .sortedWith(compareBy<Voice>({ it.isNetworkConnectionRequired }, { -it.quality }, { it.name }))
    }

    fun voiceLabel(v: Voice, index: Int): String {
        val quality = when {
            v.quality >= Voice.QUALITY_VERY_HIGH -> "최고 품질"
            v.quality >= Voice.QUALITY_HIGH -> "고품질"
            else -> "기본"
        }
        val where = if (v.isNetworkConnectionRequired) "인터넷" else "기기 안"
        val region = v.locale.country
        return "목소리 ${index + 1} · $quality · $where" + if (region.isNotBlank()) " ($region)" else ""
    }

    private fun applyVoice(t: TextToSpeech, lang: Lang, rate: Float) {
        val chosen = AppSettings.voiceName(lang.id)?.let { name -> voices(lang).firstOrNull { it.name == name } }
        if (chosen != null) t.voice = chosen else t.language = lang.javaLocale
        t.setSpeechRate(rate)
        t.setPitch(AppSettings.speechPitch)
    }

    /** 하나만 바로 읽기 (앞에 읽던 것은 멈춤) */
    fun speak(text: String, lang: Lang, rate: Float = AppSettings.speechRate, id: String? = null) {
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
    fun enqueue(text: String, lang: Lang, id: String, adaptive: Boolean = true, onSkip: (() -> Unit)? = null) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        queue.addLast(Item(id, clean, lang, AppSettings.speechRate, adaptive, onSkip))
        while (queue.size > MAX_WAITING) queue.removeFirst().onSkip?.invoke()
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
        val wasActive = active
        active = true
        speakingId = item.id
        if (!wasActive) onSpeakingChanged?.invoke(true)
        t.speak(item.text, TextToSpeech.QUEUE_FLUSH, Bundle(), "q${System.nanoTime()}")
    }

    private fun finished() {
        speakingId?.let { id -> onItemDone?.invoke(id) }
        if (queue.isNotEmpty()) next() else {
            active = false
            speakingId = null
            onSpeakingChanged?.invoke(false)
        }
    }

    fun stop() {
        queue.clear()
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
        "es" -> "Hola. Esta es la voz de traducción de Morago."
        else -> "Hello. This is the Morago translation voice."
    }
}
