package com.inkas001.morago.core

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * 안드로이드 음성인식.
 * continuous = true 이면 한 문장이 끝날 때마다 바로 다시 듣기 시작 (동시통역용).
 */
class SpeechListener(private val context: Context) {
    var onPartial: (String) -> Unit = {}
    var onFinal: (String) -> Unit = {}
    var onRms: (Float) -> Unit = {}
    var onError: (String) -> Unit = {}
    /** continuous 가 아닐 때, 듣기가 끝났음을 알림 */
    var onEnd: () -> Unit = {}

    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var lang: Lang = Lang.find("en")
    private var continuous = false
    var running = false; private set
    private var paused = false
    private var muted = false
    private var errorStreak = 0

    val available: Boolean get() = SpeechRecognizer.isRecognitionAvailable(context)

    fun start(lang: Lang, continuous: Boolean) {
        stop()
        this.lang = lang
        this.continuous = continuous
        running = true
        paused = false
        errorStreak = 0
        if (continuous) muteBeeps(true)
        create()
        listen()
    }

    fun stop() {
        running = false
        main.removeCallbacksAndMessages(null)
        try { recognizer?.cancel() } catch (_: Exception) {}
        try { recognizer?.destroy() } catch (_: Exception) {}
        recognizer = null
        muteBeeps(false)
    }

    /** 지금까지 들은 말을 바로 끝내고 결과 받기 */
    fun finishNow() {
        try { recognizer?.stopListening() } catch (_: Exception) {}
    }

    /** 번역을 읽는 동안 잠시 멈춤 / 다시 듣기 */
    fun pause() {
        if (!running || paused) return
        paused = true
        try { recognizer?.cancel() } catch (_: Exception) {}
    }

    fun resume() {
        if (!running || !paused) return
        paused = false
        main.postDelayed({ if (running && !paused) listen() }, 250)
    }

    private fun create() {
        try { recognizer?.destroy() } catch (_: Exception) {}
        recognizer = SpeechRecognizer.createSpeechRecognizer(context).apply { setRecognitionListener(listener) }
    }

    private fun listen() {
        if (!running || paused) return
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang.locale)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang.locale)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, if (continuous) 900L else 1500L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, if (continuous) 700L else 1200L)
        }
        try {
            recognizer?.startListening(intent)
        } catch (e: Exception) {
            restartSoon(400, recreate = true)
        }
    }

    private fun restartSoon(delay: Long, recreate: Boolean = false) {
        if (!running) return
        main.postDelayed({
            if (!running || paused) return@postDelayed
            if (recreate) create()
            listen()
        }, delay)
    }

    private fun first(b: Bundle?): String =
        b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim() ?: ""

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) { onRms(rmsdB) }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onPartialResults(partialResults: Bundle?) {
            val t = first(partialResults)
            if (t.isNotEmpty()) onPartial(t)
        }
        override fun onResults(results: Bundle?) {
            errorStreak = 0
            val t = first(results)
            if (t.isNotEmpty()) onFinal(t)
            if (continuous) restartSoon(50) else { running = false; onEnd() }
        }
        override fun onError(error: Int) {
            if (!running) return
            when (error) {
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    running = false
                    onError("마이크 권한을 허용해 주세요.")
                    onEnd()
                }
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                    if (continuous) restartSoon(50) else { running = false; onEnd() }
                }
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER -> {
                    errorStreak++
                    if (errorStreak > 3) {
                        running = false
                        onError("음성인식 서버에 연결하지 못했습니다. 인터넷을 확인하세요.")
                        onEnd()
                    } else restartSoon(600, recreate = true)
                }
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> {
                    running = false
                    onError("${lang.name} 음성인식을 지원하지 않습니다. 설정 → Google → 음성 입력에서 언어를 추가하세요.")
                    onEnd()
                }
                else -> {
                    errorStreak++
                    if (errorStreak > 6) {
                        running = false
                        onError("음성인식이 계속 실패합니다. 잠시 뒤 다시 시도하세요.")
                        onEnd()
                    } else if (continuous) restartSoon(300, recreate = true) else { running = false; onEnd() }
                }
            }
        }
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    /** 연속 듣기 때 "띵" 소리가 반복되지 않게 시스템·알림 소리를 잠시 끔 */
    private fun muteBeeps(mute: Boolean) {
        if (mute == muted) return
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val dir = if (mute) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE
        for (stream in listOf(AudioManager.STREAM_SYSTEM, AudioManager.STREAM_NOTIFICATION)) {
            try { am.adjustStreamVolume(stream, dir, 0) } catch (_: Exception) {}
        }
        muted = mute
    }
}
