package com.inkas001.morago.core

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.audio.AudioSource
import com.google.mlkit.genai.speechrecognition.SpeechRecognition
import com.google.mlkit.genai.speechrecognition.SpeechRecognizer
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerOptions
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerResponse
import com.google.mlkit.genai.speechrecognition.speechRecognizerOptions
import com.google.mlkit.genai.speechrecognition.speechRecognizerRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * 동시통역의 "귀": 계속 듣기용 음성인식 엔진.
 * ① ML Kit 기기 안 인식  ② Vosk 오프라인 인식  ③ 안드로이드 Google 인식 (비상용)
 */
interface Hearing {
    val label: String
    var onPartial: (String) -> Unit
    var onFinal: (String) -> Unit
    var onLevel: (Float) -> Unit
    /** 이 엔진으로 더 이상 못 들음 → 다음 엔진으로 바꿔야 함 */
    var onFail: (String) -> Unit
    /** 이 언어로 쓸 수 있으면 준비(필요하면 내려받기)하고 true */
    suspend fun prepare(lang: Lang): Boolean
    fun start()
    fun stop()
    fun pause()
    fun resume()
}

private val hearingScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

/** 음성인식이 바꿔 둔 소리 모드(통화 모드 등)를 원래대로 */
object AudioRelease {
    var appContext: Context? = null
    fun resetMode() {
        val am = appContext?.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager ?: return
        try {
            if (am.mode != android.media.AudioManager.MODE_NORMAL) am.mode = android.media.AudioManager.MODE_NORMAL
            if (android.os.Build.VERSION.SDK_INT >= 31) am.clearCommunicationDevice()
        } catch (_: Throwable) {}
    }
}

// MARK: ① ML Kit 기기 안 음성인식 (안드로이드 12 이상)

object MlKitSpeech {
    /** ML Kit 기본 모드가 지원하는 언어 */
    fun locale(lang: Lang): Locale? = when (lang.id) {
        "zh" -> Locale.forLanguageTag("cmn-Hans-CN")
        "zh-Hant" -> Locale.forLanguageTag("cmn-Hant-TW")
        "en" -> Locale.forLanguageTag("en-US")
        "de", "es", "fr", "hi", "it", "ja", "ko", "pl", "ru", "tr", "vi" -> Locale.forLanguageTag(lang.locale)
        "pt" -> Locale.forLanguageTag("pt-BR")
        else -> null
    }

    fun client(lang: Lang): SpeechRecognizer? {
        if (Build.VERSION.SDK_INT < 31) return null
        val loc = locale(lang) ?: return null
        return try {
            SpeechRecognition.getClient(speechRecognizerOptions {
                locale = loc
                preferredMode = SpeechRecognizerOptions.Mode.MODE_BASIC
            })
        } catch (e: Throwable) { null }
    }

    /** 모델이 준비됐는지 (필요하면 내려받기). progress: 받은 바이트 */
    suspend fun ensure(lang: Lang, download: Boolean, progress: (Long) -> Unit = {}): Boolean {
        val c = client(lang) ?: return false
        return try {
            when (c.checkStatus()) {
                FeatureStatus.AVAILABLE -> true
                FeatureStatus.DOWNLOADABLE, FeatureStatus.DOWNLOADING -> {
                    if (!download) return false
                    var ok = false
                    c.download().collect { st ->
                        when (st) {
                            is DownloadStatus.DownloadProgress -> progress(st.totalBytesDownloaded)
                            is DownloadStatus.DownloadCompleted -> ok = true
                            is DownloadStatus.DownloadFailed -> ok = false
                            else -> {}
                        }
                    }
                    ok || c.checkStatus() == FeatureStatus.AVAILABLE
                }
                else -> false
            }
        } catch (e: Throwable) { false } finally { try { c.close() } catch (_: Throwable) {} }
    }
}

class MlKitHearing : Hearing {
    override val label = "기기 안 인식 (ML Kit)"
    override var onPartial: (String) -> Unit = {}
    override var onFinal: (String) -> Unit = {}
    override var onLevel: (Float) -> Unit = {}
    override var onFail: (String) -> Unit = {}

    private var lang: Lang = Lang.find("en")
    private var client: SpeechRecognizer? = null
    private var source: AudioSource? = null
    private var job: Job? = null
    private var watchdog: Job? = null
    private var running = false
    private var paused = false
    private var lastEvent = 0L
    private var failures = 0
    /** 멈춘 뒤 늦게 도는 세션이 마이크를 다시 잡지 않게 하는 번호 */
    private var gen = 0

    override suspend fun prepare(lang: Lang): Boolean {
        this.lang = lang
        if (!MlKitSpeech.ensure(lang, download = true)) return false
        client = MlKitSpeech.client(lang)
        return client != null
    }

    override fun start() {
        running = true
        paused = false
        failures = 0
        session()
        watchdog?.cancel()
        watchdog = hearingScope.launch {
            while (running) {
                delay(2000)
                // 10초 넘게 아무 신호가 없으면 다시 시작
                if (running && !paused && System.currentTimeMillis() - lastEvent > 10_000) session()
            }
        }
    }

    private fun session() {
        val c = client ?: return
        if (!running || paused) return
        val myGen = gen
        job?.cancel()
        try { source?.close() } catch (_: Throwable) {}
        lastEvent = System.currentTimeMillis()
        job = hearingScope.launch {
            try {
                if (myGen != gen || !running) return@launch
                val src = AudioSource.fromMic()
                source = src
                c.startRecognition(speechRecognizerRequest { audioSource = src }).collect { r ->
                    lastEvent = System.currentTimeMillis()
                    when (r) {
                        is SpeechRecognizerResponse.PartialTextResponse -> if (r.text.isNotBlank()) onPartial(r.text.trim())
                        is SpeechRecognizerResponse.FinalTextResponse -> { failures = 0; if (r.text.isNotBlank()) onFinal(r.text.trim()) }
                        is SpeechRecognizerResponse.AudioLevelResponse -> onLevel((r.audioLevel / 100f).coerceIn(0f, 1f))
                        is SpeechRecognizerResponse.ErrorResponse -> throw r.e
                        else -> {}
                    }
                }
                // 세션이 끝나면 계속 듣기
                if (running && !paused) { delay(100); session() }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                failures++
                if (!running) return@launch
                if (failures >= 3) { running = false; onFail(e.message ?: "ML Kit 인식 오류") }
                else { delay(500L * failures); if (running && !paused) session() }
            }
        }
    }

    override fun stop() {
        running = false
        gen++
        watchdog?.cancel()
        val c = client
        val src = source
        client = null
        source = null
        // 마이크를 확실히 놓기: 인식 멈춤 → 소리 입력 닫기 → 작업 취소 (취소되지 않는 정리 작업으로)
        hearingScope.launch(kotlinx.coroutines.NonCancellable) {
            try { c?.stopRecognition() } catch (_: Throwable) {}
            try { src?.close() } catch (_: Throwable) {}
            job?.cancel()
            try { c?.close() } catch (_: Throwable) {}
            AudioRelease.resetMode()
        }
    }

    override fun pause() {
        if (!running || paused) return
        paused = true
        job?.cancel()
        val c = client
        hearingScope.launch {
            try { c?.stopRecognition() } catch (_: Throwable) {}
            try { source?.close() } catch (_: Throwable) {}
        }
    }

    override fun resume() {
        if (!running || !paused) return
        paused = false
        hearingScope.launch { delay(200); if (running && !paused) session() }
    }
}

// MARK: ② Vosk 오프라인 음성인식 (언어별 모델을 내려받아 사용)

object VoskModels {
    private val names = mapOf(
        "en" to "vosk-model-small-en-us-0.15", "ja" to "vosk-model-small-ja-0.22", "zh" to "vosk-model-small-cn-0.22",
        "ko" to "vosk-model-small-ko-0.22", "es" to "vosk-model-small-es-0.42", "fr" to "vosk-model-small-fr-0.22",
        "de" to "vosk-model-small-de-0.15", "ru" to "vosk-model-small-ru-0.22", "it" to "vosk-model-small-it-0.22",
        "pt" to "vosk-model-small-pt-0.3", "vi" to "vosk-model-small-vn-0.4", "hi" to "vosk-model-small-hi-0.22",
        "tr" to "vosk-model-small-tr-0.3", "nl" to "vosk-model-small-nl-0.22", "pl" to "vosk-model-small-pl-0.22",
        "uk" to "vosk-model-small-uk-v3-small",
    )
    /** 대략적인 크기 (MB) */
    val sizesMb = mapOf("en" to 40, "ja" to 48, "zh" to 42, "ko" to 82, "es" to 39, "fr" to 41, "de" to 45, "ru" to 45,
        "it" to 48, "pt" to 31, "vi" to 32, "hi" to 42, "tr" to 35, "nl" to 39, "pl" to 50, "uk" to 133)

    /** 번체 중국어는 간체 모델을 같이 씀 */
    private fun key(lang: Lang) = if (lang.id == "zh-Hant") "zh" else lang.id

    fun supported(lang: Lang) = names.containsKey(key(lang))

    private fun dir(context: Context, lang: Lang) = File(context.filesDir, "vosk/${key(lang)}")

    fun isInstalled(context: Context, lang: Lang): Boolean = File(dir(context, lang), "ready").exists()

    fun modelPath(context: Context, lang: Lang): String? {
        val d = dir(context, lang)
        if (!File(d, "ready").exists()) return null
        // 압축 안의 최상위 폴더
        return d.listFiles()?.firstOrNull { it.isDirectory }?.absolutePath
    }

    /** 내려받아 압축 풀기. progress: 0~1 */
    suspend fun download(context: Context, lang: Lang, progress: (Float) -> Unit = {}): Boolean = withContext(Dispatchers.IO) {
        val name = names[key(lang)] ?: return@withContext false
        val d = dir(context, lang)
        try {
            d.deleteRecursively(); d.mkdirs()
            val conn = URL("https://alphacephei.com/vosk/models/$name.zip").openConnection() as HttpURLConnection
            conn.connectTimeout = 20000; conn.readTimeout = 60000
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: ((sizesMb[key(lang)] ?: 50) * 1_000_000L)
            var read = 0L
            ZipInputStream(object : java.io.FilterInputStream(conn.inputStream) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    val n = super.read(b, off, len)
                    if (n > 0) { read += n; progress((read.toFloat() / total).coerceIn(0f, 1f)) }
                    return n
                }
            }).use { zip ->
                var e = zip.nextEntry
                while (e != null) {
                    val out = File(d, e.name)
                    if (!out.canonicalPath.startsWith(d.canonicalPath)) throw SecurityException("bad zip")
                    if (e.isDirectory) out.mkdirs() else {
                        out.parentFile?.mkdirs()
                        FileOutputStream(out).use { zip.copyTo(it) }
                    }
                    e = zip.nextEntry
                }
            }
            File(d, "ready").writeText(name)
            true
        } catch (e: Exception) {
            d.deleteRecursively()
            false
        }
    }
}

class VoskHearing(private val context: Context) : Hearing {
    override val label = "Vosk 오프라인 인식"
    override var onPartial: (String) -> Unit = {}
    override var onFinal: (String) -> Unit = {}
    override var onLevel: (Float) -> Unit = {}
    override var onFail: (String) -> Unit = {}

    private var lang: Lang = Lang.find("en")
    private var model: Model? = null
    private var service: SpeechService? = null
    private var lastPartial = ""

    override suspend fun prepare(lang: Lang): Boolean {
        this.lang = lang
        if (!VoskModels.supported(lang)) return false
        val path = VoskModels.modelPath(context, lang) ?: return false
        return try {
            model = withContext(Dispatchers.IO) { Model(path) }
            true
        } catch (e: Throwable) { false }
    }

    private fun clean(s: String): String {
        val t = s.trim()
        // 일본어·중국어는 단어 사이 공백 제거
        val joined = if (lang.isCjk) t.replace(" ", "") else t
        // Vosk 중국어 모델은 간체로 적으므로 번체가 필요하면 바꿈
        return if (lang.id == "zh-Hant") ChineseScript.toHant(joined) else joined
    }

    override fun start() {
        val m = model ?: run { onFail("Vosk 모델이 없습니다"); return }
        try {
            val rec = Recognizer(m, 16000f)
            service = SpeechService(rec, 16000f).also { s ->
                s.startListening(object : RecognitionListener {
                    override fun onPartialResult(hypothesis: String?) {
                        val t = clean(JSONObject(hypothesis ?: "{}").optString("partial"))
                        if (t.isNotEmpty() && t != lastPartial) { lastPartial = t; onPartial(t); onLevel(0.8f) }
                    }
                    override fun onResult(hypothesis: String?) {
                        val t = clean(JSONObject(hypothesis ?: "{}").optString("text"))
                        lastPartial = ""
                        if (t.isNotEmpty()) onFinal(t)
                    }
                    override fun onFinalResult(hypothesis: String?) {
                        val t = clean(JSONObject(hypothesis ?: "{}").optString("text"))
                        if (t.isNotEmpty()) onFinal(t)
                    }
                    override fun onError(exception: Exception?) { onFail(exception?.message ?: "Vosk 오류") }
                    override fun onTimeout() {}
                })
            }
        } catch (e: Throwable) {
            onFail(e.message ?: "Vosk를 시작하지 못했습니다")
        }
    }

    override fun stop() {
        try { service?.stop(); service?.shutdown() } catch (_: Throwable) {}
        service = null
        try { model?.close() } catch (_: Throwable) {}
        model = null
    }

    override fun pause() { try { service?.setPause(true) } catch (_: Throwable) {} }
    override fun resume() { try { service?.setPause(false) } catch (_: Throwable) {} }
}

// MARK: ③ 안드로이드 Google 음성인식 (비상용)

class GoogleHearing(private val context: Context) : Hearing {
    private var currentLabel = "Google 음성인식"
    override val label: String get() = currentLabel
    override var onPartial: (String) -> Unit = {}
    override var onFinal: (String) -> Unit = {}
    override var onLevel: (Float) -> Unit = {}
    override var onFail: (String) -> Unit = {}
    private val listener = SpeechListener(context.applicationContext)
    private var lang: Lang = Lang.find("en")
    private val main = Handler(Looper.getMainLooper())

    override suspend fun prepare(lang: Lang): Boolean { this.lang = lang; return listener.available }

    override fun start() {
        listener.onPartial = { onPartial(it) }
        listener.onFinal = { onFinal(it) }
        listener.onRms = { onLevel(((it + 2f) / 12f).coerceIn(0f, 1f)) }
        listener.onError = { msg -> main.post { onFail(msg) } }
        listener.onEnd = {}
        listener.start(lang, continuous = true)
        currentLabel = listener.engineLabel
    }

    override fun stop() = listener.stop()
    override fun pause() = listener.pause()
    override fun resume() = listener.resume()
}
