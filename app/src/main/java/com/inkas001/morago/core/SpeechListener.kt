package com.inkas001.morago.core

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.speech.RecognitionService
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

    /** 연속 통역: 안드로이드 13+ 의 기기 안 인식기로 끊김 없이 듣기 (안 되면 Google 인식기) */
    private var onDeviceOk = true
    private var usingOnDevice = false
    private var segmented = false
    // 멈춤 감시: 인식기가 아무 신호 없이 멈추면 다시 시작
    private var lastEvent = 0L
    private var pausedAt = 0L
    private val watchdog = object : Runnable {
        override fun run() {
            if (!running) return
            val now = System.currentTimeMillis()
            if (paused) {
                // 읽기 끝 신호를 놓쳤을 때 대비: 25초 넘게 멈춰 있으면 다시 듣기
                if (now - pausedAt > 25_000) resume()
            } else if (now - lastEvent > 8_000) {
                lastEvent = now
                // 기기 안 인식기가 아무 신호도 없으면 Google 인식기로 바꿈
                if (usingOnDevice) onDeviceOk = false
                create()
                listen()
            }
            main.postDelayed(this, 2_000)
        }
    }
    private fun alive() { lastEvent = System.currentTimeMillis() }

    /** 화면에 보여 줄 지금 쓰는 인식기 */
    var engineLabel = ""; private set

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
        alive()
        if (continuous) main.postDelayed(watchdog, 2_000)
    }

    fun stop() {
        running = false
        main.removeCallbacksAndMessages(null)
        try { recognizer?.cancel() } catch (_: Exception) {}
        try { recognizer?.destroy() } catch (_: Exception) {}
        recognizer = null
        muteBeeps(false)
    }

    /** 한 번 듣기가 끝나면 인식기를 놓아 마이크가 남지 않게 */
    private fun release() {
        main.post {
            if (running) return@post
            try { recognizer?.destroy() } catch (_: Exception) {}
            recognizer = null
            muteBeeps(false)
        }
    }

    /** 지금까지 들은 말을 바로 끝내고 결과 받기 */
    fun finishNow() {
        try { recognizer?.stopListening() } catch (_: Exception) {}
    }

    /** 번역을 읽는 동안 잠시 멈춤 / 다시 듣기 */
    fun pause() {
        if (!running || paused) return
        paused = true
        pausedAt = System.currentTimeMillis()
        try { recognizer?.cancel() } catch (_: Exception) {}
    }

    fun resume() {
        if (!running || !paused) return
        paused = false
        alive()
        main.postDelayed({ if (running && !paused) listen() }, 250)
    }

    private fun create() {
        try { recognizer?.destroy() } catch (_: Exception) {}
        usingOnDevice = false
        val engine = AppSettings.speechEngine
        val r: SpeechRecognizer = when {
            false && continuous && onDeviceOk && Build.VERSION.SDK_INT >= 33 &&
                SpeechRecognizer.isOnDeviceRecognitionAvailable(context) -> {
                usingOnDevice = true
                engineLabel = "기기 안 연속 인식"
                SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            }
            engine == SpeechEngine.SYSTEM -> {
                engineLabel = "폰 기본 인식기"
                SpeechRecognizer.createSpeechRecognizer(context)
            }
            else -> {
                // 삼성 기본 인식기보다 Google 인식기를 우선 사용 (부분 결과·언어 지정이 더 정확)
                val google = googleService()
                engineLabel = if (google != null) "Google 인식" else "폰 기본 인식기"
                if (google != null) SpeechRecognizer.createSpeechRecognizer(context, google)
                else SpeechRecognizer.createSpeechRecognizer(context)
            }
        }
        r.setRecognitionListener(listener)
        recognizer = r
    }

    private fun offline(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager ?: return false
        return cm.activeNetwork == null
    }

    private fun googleService(): ComponentName? {
        val services = try {
            context.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
        } catch (e: Exception) { emptyList() }
        val preferred = listOf("com.google.android.googlequicksearchbox", "com.google.android.tts", "com.google.android.as")
        for (pkg in preferred) {
            services.firstOrNull { it.serviceInfo.packageName == pkg }?.let {
                return ComponentName(it.serviceInfo.packageName, it.serviceInfo.name)
            }
        }
        return null
    }

    private fun listen() {
        if (!running || paused) return
        alive()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang.locale)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang.locale)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            // 인터넷이 없으면 폰에 받아 둔 오프라인 음성 데이터로
            if (offline()) putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, if (continuous) 900L else 1500L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, if (continuous) 700L else 1200L)
            // 안드로이드 13+: 한 번 시작하면 문장마다 결과를 주면서 계속 듣기 (다시 시작할 때 생기는 끊김 없음)
            segmented = continuous && usingOnDevice && Build.VERSION.SDK_INT >= 33
            if (segmented) {
                putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 30L * 60 * 1000)
            }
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
        override fun onReadyForSpeech(params: Bundle?) { alive() }
        override fun onBeginningOfSpeech() { alive() }
        override fun onRmsChanged(rmsdB: Float) { alive(); onRms(rmsdB) }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onPartialResults(partialResults: Bundle?) {
            alive()
            errorStreak = 0
            val t = first(partialResults)
            if (t.isNotEmpty()) onPartial(t)
        }
        // 연속 세션: 문장 하나가 끝날 때마다
        override fun onSegmentResults(segmentResults: Bundle) {
            errorStreak = 0
            val t = first(segmentResults)
            if (t.isNotEmpty()) onFinal(t)
        }
        override fun onEndOfSegmentedSession() {
            if (continuous) restartSoon(50) else { running = false; onEnd() }
        }
        override fun onResults(results: Bundle?) {
            errorStreak = 0
            val t = first(results)
            if (t.isNotEmpty()) onFinal(t)
            if (continuous) restartSoon(50) else { running = false; release(); onEnd() }
        }
        override fun onError(error: Int) {
            if (!running) return
            alive()
            // 기기 안 인식기가 이 언어를 아직 못 쓰면: 언어 모델 내려받기를 요청하고 Google 인식기로 계속
            if (usingOnDevice && error in listOf(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
                    SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE, 14 /* ERROR_CANNOT_CHECK_SUPPORT */,
                    SpeechRecognizer.ERROR_CLIENT, SpeechRecognizer.ERROR_RECOGNIZER_BUSY)) {
                onDeviceOk = false
                if (Build.VERSION.SDK_INT >= 33) {
                    try {
                        recognizer?.triggerModelDownload(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang.locale))
                    } catch (_: Exception) {}
                }
                restartSoon(200, recreate = true)
                return
            }
            when (error) {
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    running = false
                    onError("마이크 권한을 허용해 주세요.")
                    onEnd()
                }
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                    if (continuous) restartSoon(50) else { running = false; release(); onEnd() }
                }
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER,
                11 /* ERROR_SERVER_DISCONNECTED */ -> {
                    errorStreak++
                    if (errorStreak > 4) {
                        running = false
                        onError("인터넷 없이 듣지 못했습니다. Google 앱 → 설정 → 음성 → 오프라인 음성 인식에서 ${lang.name}를 내려받으세요.")
                        onEnd()
                    } else restartSoon(800L * errorStreak, recreate = true)
                }
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> {
                    running = false
                    onError("${lang.name} 음성인식을 지원하지 않습니다. 설정 → Google → 음성 입력에서 언어를 추가하세요.")
                    onEnd()
                }
                else -> {
                    // 연속 통역에서는 포기하지 않고 조금씩 늦춰 가며 다시 시작 (삼성 기기의 '바쁨' 오류 대비)
                    errorStreak++
                    if (!continuous) { running = false; release(); onEnd() }
                    else restartSoon(minOf(300L * errorStreak, 2_000L), recreate = true)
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
