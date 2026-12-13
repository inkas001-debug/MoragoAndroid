package com.inkas001.morago.core

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** 음성 출력 (안드로이드 TTS, 보통 구글 음성 엔진) */
object Speaker {
    private var tts: TextToSpeech? = null
    var ready by mutableStateOf(false); private set

    fun init(context: Context) {
        if (tts != null) return
        tts = TextToSpeech(context.applicationContext) { status ->
            ready = status == TextToSpeech.SUCCESS
        }
    }

    /** 이 언어로 쓸 수 있는 목소리 (고품질·기기 안 음성 먼저) */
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
        val region = v.locale.country.ifBlank { "" }
        return "목소리 ${index + 1} · $quality · $where" + if (region.isNotBlank()) " ($region)" else ""
    }

    fun speak(text: String, lang: Lang, rate: Float = AppSettings.speechRate) {
        val t = tts ?: return
        val chosen = AppSettings.voiceName(lang.id)?.let { name -> voices(lang).firstOrNull { it.name == name } }
        if (chosen != null) t.voice = chosen else t.language = lang.javaLocale
        t.setSpeechRate(rate)
        t.setPitch(AppSettings.speechPitch)
        t.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), "morago-${System.nanoTime()}")
    }

    fun stop() { tts?.stop() }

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
