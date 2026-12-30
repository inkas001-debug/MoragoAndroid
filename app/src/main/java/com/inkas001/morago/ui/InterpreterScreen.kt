package com.inkas001.morago.ui

import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.People
import androidx.compose.ui.draw.alpha
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.ChatBubbleOutline
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.inkas001.morago.core.PhraseBank
import com.inkas001.morago.core.ReplySuggester
import com.inkas001.morago.core.SmartReply
import com.inkas001.morago.core.TranslationMemory
import androidx.compose.material.icons.filled.Save
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.media.projection.MediaProjectionManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBackIos
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.inkas001.morago.core.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

// MARK: - 동시통역 로직

data class Line(
    val id: String = UUID.randomUUID().toString(),
    val original: String,
    val translated: String = "",
    val final: Boolean = false,
    val skipped: Boolean = false,
    val aiLate: Boolean = false,
    /** AI 가 번역한 줄 (저장 파일에 [AI]/[기기] 표시) */
    val byAI: Boolean = false,
    /** 저장해 둔 AI 번역을 다시 씀 ([저장]) */
    val byMemory: Boolean = false,
    /** 입력 카드: 이 말에 대한 추천 답변 */
    val replies: List<SmartReply> = emptyList(),
    val replyPending: Boolean = false,
    /** 뜻 없는 소리로 판단: 번역·읽기 안 함 */
    val noise: Boolean = false,
    /** 소리로 다 읽음 */
    val spoken: Boolean = false,
    /** 다 읽은 시각 (자막 창에서 조금 더 보여 준 뒤 지움) */
    val spokenAt: Long = 0L,
    /** 입력칸으로 넣은 문장 (저장되고, 언어를 바꿔도 지워지지 않음) */
    val typed: Boolean = false,
    /** 입력한 문장의 원문·번역 언어 (다시 듣기용) */
    val fromId: String = "",
    val toId: String = "",
)

const val NEED_PACK = "⚠️ 언어팩이 없어 번역하지 못했습니다 · 눌러서 언어팩 받기"

object InterpreterModel {
    val lines = mutableStateListOf<Line>()
    var isRunning by mutableStateOf(false); private set
    var errorMessage by mutableStateOf<String?>(null)
    var speakOut by mutableStateOf(true)
    /** true: 내부 소리(다른 앱 소리) / false: 외부 소리(마이크) */
    var internalMode by mutableStateOf(false)
    private var appContext: Context? = null
    var engineLabel by mutableStateOf("")

    private fun headsetConnected(context: Context): Boolean {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
        val types = setOf(
            android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET, android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            android.media.AudioDeviceInfo.TYPE_USB_HEADSET, 26 /* BLE_HEADSET */,
        )
        return am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).any { it.type in types }
    }

    private var hearing: Hearing? = null
    private var partialJob: Job? = null
    private var lastPartialAt = 0L
    var preparing by mutableStateOf(false); private set
    private var startJob: Job? = null

    private val their get() = AppSettings.theirLang
    private val my get() = AppSettings.myLang

    /** 설정에 따라 써 볼 엔진 순서 */
    private fun candidates(context: Context): List<() -> Hearing> {
        val app = context.applicationContext
        return when (AppSettings.speechEngine) {
            SpeechEngine.MLKIT -> listOf({ MlKitHearing() }, { GoogleHearing(app) })
            SpeechEngine.VOSK -> listOf({ VoskHearing(app) }, { GoogleHearing(app) })
            SpeechEngine.GOOGLE, SpeechEngine.SYSTEM -> listOf({ GoogleHearing(app) })
            SpeechEngine.AUTO -> listOf({ MlKitHearing() }, { VoskHearing(app) }, { GoogleHearing(app) })
        }
    }

    // ---------- 소리 자동 고르기 (번역 버튼 하나) ----------
    /** 0 자동 · 1 마이크 · 2 내부 소리 */
    var sourcePref by mutableStateOf(0)
    /** 화면에 내부 소리 허용 창을 띄워 달라는 요청 */
    var requestInternal by mutableStateOf(false)
    /** 소리 바뀜·마이크 막힘 안내 */
    var notice by mutableStateOf<String?>(null)
    var internalDenied = false
    private var playCb: android.media.AudioManager.AudioPlaybackCallback? = null
    private var recCb: android.media.AudioManager.AudioRecordingCallback? = null
    private var switchJob: kotlinx.coroutines.Job? = null
    private var silenced = false

    /** 지금 다른 앱이 내는 소리: (영상·음악 소리, 통화·음성채팅 소리) */
    fun otherSound(context: Context): Pair<Boolean, Boolean> {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
        val cfgs = try { am.activePlaybackConfigurations } catch (e: Exception) { emptyList() }
        val usages = cfgs.map { it.audioAttributes.usage }
        val media = !Speaker.busy && usages.any { it == android.media.AudioAttributes.USAGE_MEDIA ||
            it == android.media.AudioAttributes.USAGE_GAME || it == android.media.AudioAttributes.USAGE_UNKNOWN }
        val comm = usages.any { it == android.media.AudioAttributes.USAGE_VOICE_COMMUNICATION } ||
            am.mode == android.media.AudioManager.MODE_IN_COMMUNICATION
        return media to comm
    }

    private fun toastMain(msg: String) {
        val c = appContext ?: return
        android.os.Handler(android.os.Looper.getMainLooper()).post { android.widget.Toast.makeText(c, msg, android.widget.Toast.LENGTH_LONG).show() }
    }

    /** 통역 중: 다른 앱 소리가 바뀌면 내부↔마이크 자동 전환, 마이크가 막히면 알림 */
    private fun watch(context: Context) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        if (playCb == null) {
            val cb = object : android.media.AudioManager.AudioPlaybackCallback() {
                override fun onPlaybackConfigChanged(configs: MutableList<android.media.AudioPlaybackConfiguration>?) {
                    switchJob?.cancel()
                    switchJob = appScope.launch {
                        delay(1500)   // 잠깐 바뀐 것은 무시
                        if (!isRunning || preparing) return@launch
                        val (media, comm) = otherSound(context)
                        if (internalMode && sourcePref != 2 && comm && !media) {
                            switchToMic(context, "음성채팅(통화) 소리로 바뀌어 내부로 받을 수 없어요 · 마이크로 들어요 (소리를 스피커로 틀어 주세요)")
                        } else if (!internalMode && sourcePref == 0 && media && !comm && !internalDenied) {
                            notice = "영상 소리가 나와서 내부 소리로 바꿔요"
                            requestInternal = true
                        }
                    }
                }
            }
            am.registerAudioPlaybackCallback(cb, main); playCb = cb
        }
        if (recCb == null && Build.VERSION.SDK_INT >= 29) {
            val cb = object : android.media.AudioManager.AudioRecordingCallback() {
                override fun onRecordingConfigChanged(configs: MutableList<android.media.AudioRecordingConfiguration>?) {
                    if (!isRunning) return
                    val now = configs.orEmpty().any { it.isClientSilenced }
                    if (now && !silenced) {
                        silenced = true
                        notice = "다른 앱(예: 탠덤)이 마이크를 쓰고 있어 소리가 안 들어와요. 그 앱의 마이크를 끄면 다시 들어요"
                        toastMain(notice!!)
                    } else if (!now && silenced) {
                        silenced = false; notice = null
                        toastMain("다시 듣고 있어요")
                        // 오래 막혀서 인식기가 멈췄을 수 있으니 다시 켬
                        appContext?.let { c -> if (isRunning && !internalMode && hearing == null) start(c) }
                    }
                }
            }
            am.registerAudioRecordingCallback(cb, main); recCb = cb
        }
    }
    private fun unwatch() {
        val c = appContext ?: return
        val am = c.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
        playCb?.let { try { am.unregisterAudioPlaybackCallback(it) } catch (_: Exception) {} }; playCb = null
        recCb?.let { try { am.unregisterAudioRecordingCallback(it) } catch (_: Exception) {} }; recCb = null
        switchJob?.cancel(); silenced = false
    }

    /** 듣기만 멈춤 (화면의 줄은 그대로) */
    fun stopHearingOnly() {
        startJob?.cancel()
        if (InternalAudio.running) appContext?.let { InternalAudio.stop(it) }
        hearing?.stop(); hearing = null
    }

    /** 내부 소리 → 마이크 (줄은 그대로) */
    fun switchToMic(context: Context, why: String) {
        if (!isRunning || !internalMode) return
        stopHearingOnly()
        internalMode = false
        notice = why; toastMain(why)
        start(context)
    }

    /** 내부 소리 통역 시작 (CaptureService 가 소리를 넘겨줌) */
    fun startInternal(context: Context) {
        appContext = context.applicationContext
        errorMessage = null
        isRunning = true
        preparing = true
        engineLabel = "내부 소리 음성인식 준비 중…"
        checkAIOnStart()
        watch(context)
        val app = context.applicationContext
        val list: List<() -> Hearing> = when (AppSettings.speechEngine) {
            SpeechEngine.VOSK -> listOf({ VoskPcmHearing(app) }, { MlKitPcmHearing() })
            else -> listOf({ MlKitPcmHearing() }, { VoskPcmHearing(app) })
        }
        startJob?.cancel()
        startJob = appScope.launch { startFrom(context, list, 0, internal = true) }
    }

    /** 자막 창에서 ⇄: 소리 연결은 그대로 두고 언어만 바꿔 다시 듣기 */
    fun swapLanguagesInternal(context: Context) {
        val t = AppSettings.theirLangId
        AppSettings.updateTheirLang(AppSettings.myLangId); AppSettings.updateMyLang(t)
        clear()
        if (!isRunning || !internalMode) return
        hearing?.stop(); hearing = null
        Speaker.stop()
        val app = context.applicationContext
        val list: List<() -> Hearing> = listOf({ MlKitPcmHearing() }, { VoskPcmHearing(app) })
        startJob?.cancel()
        startJob = appScope.launch { startFrom(context, list, 0, internal = true) }
    }

    /** 알림·자막 창에서 꺼졌을 때 */
    fun stopFromService() { if (isRunning && internalMode) stop() }

    fun start(context: Context) {
        appContext = context.applicationContext
        errorMessage = null
        isRunning = true
        preparing = true
        engineLabel = "음성인식 준비 중…"
        checkAIOnStart()
        watch(context)
        startJob?.cancel()
        startJob = appScope.launch { startFrom(context, candidates(context), 0) }
    }

    /** index 번째 엔진부터 써 보고, 안 되면 다음 엔진으로 */
    private suspend fun startFrom(context: Context, list: List<() -> Hearing>, index: Int, internal: Boolean = false) {
        if (!isRunning) return
        if (index >= list.size) {
            preparing = false
            errorMessage = if (internal) "내부 소리 통역에는 기기 안 인식(ML Kit) 또는 Vosk 언어 데이터가 필요합니다. 설정 → 오프라인 데이터에서 받으세요."
                else "음성인식을 시작하지 못했습니다. 설정 → 오프라인 데이터에서 언어 데이터를 받거나 인터넷을 확인하세요."
            stop(); return
        }
        val h = list[index]()
        val ok = try { h.prepare(their) } catch (e: Throwable) { false }
        if (!isRunning) { h.stop(); return }
        if (!ok) { h.stop(); startFrom(context, list, index + 1, internal); return }
        // 멈춘 뒤 늦게 오는 인식 결과는 무시
        h.onPartial = { if (isRunning && hearing === h) partial(it) }
        h.onFinal = { if (isRunning && hearing === h) final(it) }
        h.onFail = { msg ->
            // 이 엔진이 멈추면 다음 엔진으로 자동 전환
            h.stop()
            if (isRunning) appScope.launch { startFrom(context, list, index + 1, internal) }
        }
        hearing = h
        // 이어폰이 없으면(폰 스피커) 번역 음성이 다시 마이크로 들어가므로 읽는 동안 자동으로 듣기 멈춤
        // (내부 소리는 Morago 자신의 소리를 빼고 받으므로 멈출 필요 없음)
        val pause = !internal && (AppSettings.pauseWhileSpeaking || !headsetConnected(context))
        Speaker.onSpeakingChanged = { speaking ->
            if (pause && isRunning) { if (speaking) hearing?.pause() else hearing?.resume() }
        }
        Speaker.onItemDone = { id -> update(id) { it.copy(spoken = true, spokenAt = System.currentTimeMillis()) } }
        h.start()
        preparing = false
        engineLabel = h.label + if (pause) " · 읽는 동안 듣기 멈춤" else ""
    }

    fun stop() {
        unwatch(); notice = null
        startJob?.cancel()
        if (InternalAudio.running) appContext?.let { InternalAudio.stop(it) }
        hearing?.stop()
        hearing = null
        AudioRelease.resetMode()
        Speaker.stop()
        Speaker.onSpeakingChanged = null
        Speaker.onItemDone = null
        partialJob?.cancel()
        partialBusy = false; partialPending = null; committed = 0; committedText = ""
        pauseJob?.cancel(); carryJob?.cancel(); carry = ""; lastText = ""
        speakOrder.clear(); speakReady.clear(); summarizing = false
        isRunning = false
        preparing = false
        // 끝나지 않은 줄 정리
        val i = lines.indexOfLast { !it.final }
        if (i >= 0) {
            if (lines[i].original.isBlank()) lines.removeAt(i)
            else lines[i] = lines[i].copy(final = true)   // 마지막 줄은 그대로 남기고 더 읽지 않음
        }
        Speaker.stop()
    }

    fun restartIfRunning(context: Context) {
        if (isRunning) { stop(); start(context) }
    }

    /** 음성 자막만 지우기 (입력한 문장은 남김) */
    fun clear() { Speaker.stop(); speakOrder.clear(); speakReady.clear(); carry = ""; lines.removeAll { !it.typed } }

    /** 모두 지우기 */
    fun clearAll() { Speaker.stop(); lines.clear(); save() }

    // 선택해서 지우기
    var selecting by mutableStateOf(false)
    val selected = mutableStateListOf<String>()
    fun deleteLine(id: String) { lines.removeAll { it.id == id }; save() }

    fun deleteSelected() {
        lines.removeAll { it.id in selected }
        selected.clear(); save()
        if (lines.isEmpty()) selecting = false
    }

    // 입력한 문장 저장
    private var file: java.io.File? = null
    fun load(context: Context) {
        if (file != null) return
        file = java.io.File(context.filesDir, "typed_lines.json")
        try {
            val arr = org.json.JSONArray(file!!.readText())
            val loaded = (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                val ra = o.optJSONArray("replies")
                val replies = if (ra == null) emptyList() else (0 until ra.length()).map { k ->
                    val r = ra.getJSONObject(k); SmartReply(r.optString("t"), r.optString("m"), r.optString("r"))
                }
                Line(id = o.getString("id"), original = o.getString("original"), translated = o.getString("translated"),
                    fromId = o.optString("fromId"), toId = o.optString("toId"),
                    final = true, spoken = true, typed = true, replies = replies)
            }
            if (loaded.isEmpty()) Unit   // 입력 번역 기능 없앰: 예전 입력 카드는 불러오지 않음
        } catch (_: Exception) {}
    }
    private fun save() {
        val arr = org.json.JSONArray()
        lines.filter { it.typed }.forEach {
            val ra = org.json.JSONArray()
            it.replies.forEach { r -> ra.put(org.json.JSONObject().put("t", r.text).put("m", r.meaning).put("r", r.reading)) }
            arr.put(org.json.JSONObject().put("id", it.id).put("original", it.original).put("translated", it.translated)
                .put("fromId", it.fromId).put("toId", it.toId).put("replies", ra))
        }
        try { file?.writeText(arr.toString()) } catch (_: Exception) {}
    }

    /** ⚠️ 줄을 누르면: 언어팩을 받은 뒤 다시 번역 */
    fun retry(line: Line) {
        val from = their; val to = my
        PackManager.ensure(from, to) {
            update(line.id) { it.copy(translated = "번역 중…") }
            appScope.launch {
                val t = TranslationService.translate(line.original, from, to, 6000)
                update(line.id) { it.copy(translated = t ?: NEED_PACK) }
                if (t != null) speak(line.id, t)
            }
        }
    }

    /** 입력한 문장 다시 듣기: 번역(아래) / 원문(위) */
    fun replay(line: Line) {
        if (line.translated.isBlank() || line.translated.startsWith("⚠️")) return
        if (Speaker.speakingId == line.id) { Speaker.stop(); return }
        Speaker.speak(line.translated, if (line.toId.isNotEmpty()) Lang.find(line.toId) else my, id = line.id)
    }

    fun replayOriginal(line: Line) {
        val key = "o-${line.id}"
        if (Speaker.speakingId == key) { Speaker.stop(); return }
        Speaker.speak(line.original, if (line.fromId.isNotEmpty()) Lang.find(line.fromId) else their, id = key)
    }

    private fun liveIndex(): Int {
        val i = lines.indexOfLast { !it.final }
        if (i >= 0) return i
        lines.add(Line(original = ""))
        return lines.size - 1
    }

    /** 지금 인식 구간에서 이미 줄로 확정한 글자 수 (긴 말이 끝나지 않을 때 문장 단위로 끊기) */
    private var committed = 0
    /** 이미 줄로 확정한 앞부분 글자 (인식기가 앞부분을 고쳐도 단어 중간에서 잘리지 않게) */
    private var committedText = ""

    /** 새로 받은 글자에서 '아직 확정 안 한 부분'이 시작하는 위치 */
    private fun alignStart(text: String): Int = snapWord(text, alignRaw(text))
    /** 확정한 곳이 단어 중간이면(예: organiz|ations) 그 단어 끝까지 건너뜀 */
    private fun snapWord(text: String, pos: Int): Int {
        var p = pos.coerceIn(0, text.length)
        if (!their.isCjk) while (p in 1 until text.length && text[p - 1].isLetterOrDigit() && text[p].isLetterOrDigit()) p++
        return p
    }
    private fun alignRaw(text: String): Int {
        if (committed == 0 || committedText.isEmpty()) return 0
        if (text.startsWith(committedText)) return committedText.length
        // 앞부분이 바뀌었으면: 확정한 글자의 끝부분을 찾아서 그 뒤부터
        val tail = committedText.takeLast(24).trim()
        if (tail.length >= 6) {
            val i = text.indexOf(tail)
            if (i >= 0) return i + tail.length
        }
        // 못 찾으면 비슷한 위치에서, 단어 중간이면 단어 끝까지 건너뜀
        var p = minOf(committed, text.length)
        if (!their.isCjk) while (p in 1 until text.length && text[p - 1].isLetterOrDigit() && text[p].isLetterOrDigit()) p++
        return p
    }
    private fun setCommitted(text: String, pos: Int) { committed = pos; committedText = text.substring(0, pos.coerceIn(0, text.length)) }
    private var partialBusy = false
    private var partialPending: Pair<String, String>? = null

    /** 문장이 끝난 곳(. ? ! 。 등) 또는 너무 길면 단어 사이에서 끊을 위치 */
    private fun cutPoint(s: String): Int {
        val cjk = their.isCjk
        var cut = -1
        for (i in s.indices) {
            val c = s[i]
            val end = c in ".?!。？！"
            if (end && (cjk || i == s.length - 1 || s.getOrNull(i + 1) == ' ')) {
                // 마지막 글자의 마침표는 아직 바뀔 수 있으니 다음 글자가 올 때까지 기다림
                if (i < s.length - 1) cut = i + 1
            }
        }
        if (cut > 0) return cut
        // 마침표가 없는 엔진(Vosk 등): 너무 길면 단어 사이에서 끊기
        val limit = if (cjk) 45 else 110
        if (s.length > limit) {
            val sp = s.lastIndexOf(' ', s.length - 15)
            return if (sp > limit / 2) sp + 1 else if (cjk) s.length - 10 else -1
        }
        return -1
    }

    // ---- 다 듣고 번역 ----
    private var pauseJob: Job? = null
    private var lastText = ""
    /** 짧게 잘린 조각: 다음 말과 합쳐서 번역 */
    private var carry = ""
    private var carryJob: Job? = null
    private fun join(a: String, b: String): String =
        if (a.isBlank()) b.trim() else if (b.isBlank()) a.trim() else if (their.isCjk) a.trim() + b.trim() else a.trim() + " " + b.trim()
    private val connectors = setOf("about", "and", "the", "to", "of", "a", "an", "for", "with", "in", "on", "at", "that",
        "which", "but", "or", "so", "because", "his", "her", "their", "my", "your", "our", "is", "are", "was", "were", "be",
        "from", "by", "as", "if", "than", "very", "really", "this", "these", "those", "who", "what", "when", "where")
    /** 한두 단어짜리 조각 (마침표가 있어도: 음성인식이 쉼마다 마침표를 찍음) */
    private fun isShort(t: String) = if (their.isCjk) t.trim().length < 8 else t.trim().split(Regex("\\s+")).size <= 3
    private fun endsSentence(t: String) = t.trimEnd().lastOrNull()?.let { it in ".?!。？！" } == true
    /** 이 문장은 아직 끝나지 않았다: 다음 말과 꼭 합쳐야 함 */
    private fun needsMore(t: String): Boolean {
        if (isShort(t)) return true
        if (their.isCjk) return !endsSentence(t)
        val last = t.trim().trimEnd('.', ',', ';', ':').split(Regex("\\s+")).lastOrNull()?.lowercase() ?: return false
        return last in connectors || !endsSentence(t)
    }
    /** 이어지는 말로 시작 (소문자로 시작) */
    private fun continues(t: String) = !their.isCjk && t.trimStart().firstOrNull()?.isLowerCase() == true
    private fun takeCarry(): String { val c = carry; carry = ""; carryJob?.cancel(); carryChecked = false; return c }
    /** 들고 있는 문장을 다음 말과 합칠지 이미 정했는지 */
    private var carryChecked = false

    /** 확정할 문장: 끝나지 않은 문장이면 다음 말과 합치고, 끝난 문장도 1초는 이어지는지 지켜봄 */
    private fun commit(textIn: String, allowHold: Boolean) {
        val full = join(takeCarry(), textIn)
        if (full.isBlank()) return
        if (allowHold && AppSettings.waitFull) {
            val more = needsMore(full)
            if (more || !their.isCjk) {
                carry = full
                val i = liveIndex(); lines[i] = lines[i].copy(original = full)
                carryJob = appScope.launch {
                    delay(if (more) 2500 else 1000)
                    if (carry.isNotBlank() && isRunning) finalize(takeCarry())
                }
                return
            }
        }
        finalize(full)
    }

    private fun partial(text: String) {
        val start = alignStart(text)
        setCommitted(text, start)
        lastText = text
        var rest = text.substring(start)
        if (AppSettings.waitFull) {
            // 다 듣고: 아주 긴 말만 문장 끝에서 미리 끊고, 나머지는 말이 0.8초 멈추면 확정
            val longLimit = if (their.isCjk) 80 else 220
            while (rest.length > longLimit) {
                val cut = cutPoint(rest)
                if (cut <= 0) break
                commit(rest.substring(0, cut).trim(), allowHold = false)
                setCommitted(text, committed + cut)
                rest = rest.substring(cut)
            }
            pauseJob?.cancel()
            pauseJob = appScope.launch {
                delay(800)
                if (!isRunning) return@launch
                val t = lastText
                val r = t.substring(alignStart(t)).trim()
                setCommitted(t, t.length)
                commit(r, allowHold = true)
            }
        } else {
            // 빠르게: 끝난 문장은 바로 한 줄로 확정해서 번역·읽기
            while (true) {
                val cut = cutPoint(rest)
                if (cut <= 0) break
                val sentence = rest.substring(0, cut).trim()
                if (sentence.isNotEmpty()) finalize(sentence)
                setCommitted(text, committed + cut)
                rest = rest.substring(cut)
            }
        }
        // 들고 있던 문장 뒤로 새 말이 오면: 이어지는 말이 아니면 들고 있던 문장을 먼저 번역
        if (AppSettings.waitFull && carry.isNotBlank() && rest.isNotBlank() && !carryChecked) {
            if (needsMore(carry) || continues(rest)) { carryChecked = true; carryJob?.cancel() }
            else finalize(takeCarry())
        }
        val live = join(carry, rest)
        if (live.isEmpty()) return
        val i = liveIndex()
        lines[i] = lines[i].copy(original = live)
        val now = System.currentTimeMillis()
        if (now - lastPartialAt < 250) return
        lastPartialAt = now
        translatePartial(lines[i].id, live)
    }

    /** 미리 번역: 앞의 번역이 끝나기 전에는 취소하지 않고, 끝나면 가장 최신 글자로 다시 번역 */
    private fun translatePartial(id: String, text: String) {
        if (partialBusy) { partialPending = id to text; return }
        partialBusy = true
        partialJob = appScope.launch {
            val t = try {
                if (TranslationService.translationEngine == null) deviceTranslate(text, their, my) else MlTranslate.translate(text, their, my)
            } catch (e: Exception) { null }
            if (t != null) update(id) { if (!it.final) it.copy(translated = t) else it }
            partialBusy = false
            partialPending?.let { (pid, ptext) -> partialPending = null; translatePartial(pid, ptext) }
        }
    }

    /** 인식기가 문장(구간)을 끝냈을 때: 아직 줄로 만들지 않은 나머지만 확정 */
    private fun final(text: String) {
        pauseJob?.cancel()
        val rest = text.substring(alignStart(text)).trim()
        committed = 0; committedText = ""; lastText = ""
        if (rest.isNotEmpty() || carry.isNotBlank()) commit(rest, allowHold = true)
        else {
            val i = lines.indexOfLast { !it.final }
            if (i >= 0 && lines[i].original.isBlank()) lines.removeAt(i)
        }
    }

    /** 입력칸에서 넣은 문장을 한 줄로 추가 (번역·AI·읽기는 음성과 같음) */
    fun addTyped(text: String) {
        val id = finalize(text, typed = true)
        save()
        if (id != null) makeReplies(id)
    }

    // ---- 입력 카드의 추천 답변 (Smart Talk 와 같은 방식) ----
    /** 펼쳐 둔 카드 */
    val repliesOpen = androidx.compose.runtime.mutableStateListOf<String>()
    fun toggleReplies(id: String) { if (id in repliesOpen) repliesOpen.remove(id) else repliesOpen.add(id) }

    fun makeReplies(id: String) {
        val line = lines.firstOrNull { it.id == id } ?: return
        val heard = if (line.fromId.isNotEmpty()) Lang.find(line.fromId) else their
        val right = if (line.toId.isNotEmpty()) Lang.find(line.toId) else my
        val replyLang = ReplySuggester.replyLanguage(heard, right)
        val meaningLang = if (replyLang.id == heard.id) right else heard
        // 1) 미리 만든 답변을 바로
        var basic = PhraseBank.replies(line.original, replyLang)
        if (meaningLang.id != "ko") basic = basic.map { it.copy(meaning = "") }
        val aiOn = TranslationService.activeAIEngine != null
        update(id) { it.copy(replies = basic, replyPending = aiOn) }; save()
        if (meaningLang.id != "ko" && basic.isNotEmpty()) appScope.launch {
            val filled = basic.map { r -> r.copy(meaning = try { MlTranslate.translate(r.text, replyLang, meaningLang) } catch (e: Exception) { "" }) }
            update(id) { if (it.replyPending || it.replies == basic) it.copy(replies = filled) else it }; save()
        }
        if (!aiOn) return
        // 2) AI 답변으로 바꿈
        val context = lines.filter { it.typed && it.id != id }.takeLast(2).map { it.original }
        appScope.launch {
            val r = try { ReplySuggester.suggest(line.original, context, heard, right) } catch (e: Exception) { null }
            update(id) { if (!r.isNullOrEmpty()) it.copy(replies = r, replyPending = false) else it.copy(replyPending = false) }
            save()
        }
    }

    fun speakReply(lineId: String, i: Int, r: SmartReply, lang: Lang, slow: Boolean = false) {
        val key = "tr-$lineId-$i"
        if (!slow && Speaker.speakingId == key) { Speaker.stop(); return }
        Speaker.speak(r.text, lang, rate = AppSettings.speechRate * (if (slow) 0.75f else 1f), id = key)
    }
    fun speakMeaning(lineId: String, i: Int, r: SmartReply, lang: Lang) {
        val key = "tm-$lineId-$i"
        if (Speaker.speakingId == key) { Speaker.stop(); return }
        Speaker.speak(r.meaning, lang, id = key)
    }

    private fun finalize(textIn: String, typed: Boolean = false): String? {
        partialJob?.cancel()
        // 앞에 남은 쉼표·마침표 지우기 (", Alabama" → "Alabama")
        val text = if (typed) textIn else textIn.trimStart(' ', ',', '.', ';', ':', '?', '!', '、', '。').trim()
        if (!typed && text.none { it.isLetterOrDigit() }) {
            val i = lines.indexOfLast { !it.final }
            if (i >= 0) lines.removeAt(i)
            return null
        }
        val i = liveIndex()
        // 군말만 있는 줄 ("Uh, you know?", "Like?"): 번역도 읽기도 안 함
        if (!typed && their.id == "en" && TextPolish.isEnglishFillerOnly(text)) {
            lines[i] = lines[i].copy(original = text, final = true, translated = "", noise = true)
            return null
        }
        val line = lines[i].copy(original = text, final = true, typed = typed,
            fromId = if (typed) their.id else "", toId = if (typed) my.id else "")
        lines[i] = line
        val id = line.id
        val from = their; val to = my
        // 앞 문장 5개: 원문 → 번역 (말투·용어를 맞추고 주제를 알아내도록)
        val context = lines.filter { it.final && !it.typed && it.id != id && it.translated.isNotBlank() && !it.translated.startsWith("⚠️") }
            .takeLast(5).map { "${it.original} → ${it.translated}" }
        val engine0 = TranslationService.translationEngine
        if (engine0 != null && !typed) reserveSpeak(id)   // 읽는 순서 자리 잡기
        appScope.launch {
            // 저장해 둔 AI 번역이 있으면 그걸 먼저 (오프라인에서도, AI 를 켰을 때도)
            val mem = try { withContext(Dispatchers.IO) { TranslationMemory.lookup(text, from, to) } } catch (e: Exception) { null }
            if (mem != null) {
                update(id) { it.copy(translated = mem, byMemory = true) }
                if (typed) speak(id, mem) else if (engine0 != null) readyToSpeak(id, mem) else speak(id, mem)
                return@launch
            }
            val ml = try { deviceTranslate(text, from, to) } catch (e: Exception) { null }
            val engine = engine0
            if (engine != null) {
                if (ml != null) update(id) { it.copy(translated = ml) }
                val short = !typed && (AppSettings.aiShort || (AppSettings.aiAuto && backlog() >= 2))
                val ai = async { TranslationService.within(20000) { TranslationService.aiTranslate(text, from, to, context, engine, short = short) } }
                // AI 번역만 읽기: 최대 5초 기다림 (첫 문장은 연결이 늦을 수 있어 8초)
                val first = lines.none { it.final && it.byAI && it.id != id }
                val fast = withTimeoutOrNull(if (first) 8000 else 5000) { ai.await() }
                if (!fast.isNullOrBlank() && fast.trim() == TranslationService.NOISE && !typed) {
                    // 뜻 없는 소리: 번역도 읽기도 안 함
                    update(id) { it.copy(translated = "", noise = true, byAI = true) }
                    readyToSpeak(id, "")
                } else if (!fast.isNullOrBlank()) {
                    update(id) { it.copy(translated = fast, byAI = true) }
                    TranslationMemory.put(text, fast, from, to)
                    if (typed) speak(id, fast) else readyToSpeak(id, fast)
                } else {
                    warnAI()
                    // 5초 넘음: 기기 번역으로 대신 읽기 (이미 많이 밀렸으면 건너뜀)
                    if (typed) { if (ml != null) speak(id, ml) }
                    else readyToSpeak(id, if (ml != null && backlog() < 3) ml else "")
                    val late = ai.await()
                    if (!late.isNullOrBlank() && late.trim() == TranslationService.NOISE) update(id) { it.copy(translated = "", noise = true, byAI = true) }
                    else if (!late.isNullOrBlank()) { update(id) { it.copy(translated = late, aiLate = true, byAI = true) }; TranslationMemory.put(text, late, from, to) }
                    else if (ml == null) update(id) { it.copy(translated = "⚠️ 번역하지 못했습니다") }
                }
            } else {
                if (ml != null && !typed && looksLikeNoise(text, ml)) {
                    // AI 없음: 한두 단어인데 번역해도 그대로면 잘못 들린 소리로 봄
                    update(id) { it.copy(translated = "", noise = true) }
                } else if (ml != null) {
                    update(id) { it.copy(translated = ml) }
                    speak(id, ml)
                } else update(id) { it.copy(translated = NEED_PACK) }
            }
        }
        return id
    }

    /** AI 없을 때: 영어는 군말·반복을 빼고 번역, 한국어는 띄어쓰기·말투(~습니다)를 다듬음 */
    private suspend fun deviceTranslate(text: String, from: Lang, to: Lang): String {
        val src0 = if (from.id == "en") TextPolish.englishBefore(text) else text
        // 이름·용어 사전: 기기 번역 전에 번역된 말로 바꿔 넣음
        val terms = try { withContext(Dispatchers.IO) { TranslationMemory.termsIn(src0, from, to) } } catch (e: Exception) { emptyList() }
        val src = TranslationMemory.applyTermsBefore(src0, terms, from)
        var out = MlTranslate.translate(src, from, to)
        out = TranslationMemory.applyTermsAfter(out, terms)
        // 기기 번역이 번역하지 못하고 그대로 돌려주면: 쉼표·and 에서 나눠서 다시 번역
        if (out.trim().equals(src.trim(), ignoreCase = true) && src.trim().split(Regex("\\s+")).size > 3) {
            val parts = src.split(Regex(""",\s+|\s+(?=and\s|but\s|because\s|so\s|which\s)""")).filter { it.isNotBlank() }
            if (parts.size > 1) out = parts.map { p -> try { MlTranslate.translate(p.trim(), from, to) } catch (e: Exception) { p } }
                .joinToString(" ")
        }
        return if (to.id == "ko") TextPolish.koreanAfter(out) else out
    }

    private fun looksLikeNoise(original: String, translated: String): Boolean {
        val clean = { s: String -> s.lowercase().replace(Regex("[\\p{Punct}\\s]+"), "") }
        val words = original.trim().split(Regex("\\s+")).size
        return !their.isCjk && words <= 2 && clean(original) == clean(translated)
    }

    /** AI 번역이 안 될 때 이유를 한 번 알려 줌 */
    private var aiWarned = false
    private fun warnAI() {
        if (aiWarned) return
        aiWarned = true
        val msg = TranslationService.lastAIError ?: "AI 응답이 늦어 기기 번역으로 대신 읽었습니다"
        appContext?.let { android.widget.Toast.makeText(it, "AI 번역: $msg", android.widget.Toast.LENGTH_LONG).show() }
    }
    private fun checkAIOnStart() {
        TranslationService.warmUp()
        aiWarned = false
        TranslationService.lastAIError = null
        TranslationService.aiUnavailableReason()?.let { r ->
            appContext?.let { android.widget.Toast.makeText(it, r, android.widget.Toast.LENGTH_LONG).show() }
        }
    }

    // ---- AI 번역을 순서대로 읽기 ----
    private val speakOrder = mutableListOf<String>()
    private val speakReady = mutableMapOf<String, String>()
    private var summarizing = false
    /** 밀린 정도: 읽기 대기 + AI 답 기다리는 줄 */
    private fun backlog() = Speaker.waiting + speakOrder.size
    private fun reserveSpeak(id: String) { if (speakOut && isRunning) speakOrder.add(id) }
    private fun readyToSpeak(id: String, text: String) {
        if (id !in speakOrder) return
        speakReady[id] = text
        pump()
    }
    private fun pump() {
        if (summarizing) return
        val ready = mutableListOf<Pair<String, String>>()
        for (id in speakOrder) { ready.add(id to (speakReady[id] ?: break)) }
        if (ready.isEmpty()) return
        val engine = TranslationService.translationEngine
        val texts = ready.filter { it.second.isNotBlank() }
        // 많이 밀렸으면 준비된 줄들을 한 문장으로 짧게 요약해서 읽기
        if (engine != null && Speaker.busy && texts.size >= 2 && Speaker.waiting + texts.size >= 3) {
            ready.forEach { (id, _) -> speakOrder.remove(id); speakReady.remove(id) }
            summarizing = true
            val to = my
            appScope.launch {
                val sum = TranslationService.within(4000) { TranslationService.aiSummarize(texts.map { it.second }, to, engine) }
                summarizing = false
                if (isRunning && speakOut) {
                    texts.dropLast(1).forEach { (id, _) -> update(id) { it.copy(skipped = true) } }
                    val (lastId, lastText) = texts.last()
                    Speaker.enqueue(sum?.takeIf { it.isNotBlank() } ?: lastText, to, lastId, adaptive = true, noSkip = true)
                }
                pump()
            }
            return
        }
        ready.forEach { (id, t) ->
            speakOrder.remove(id); speakReady.remove(id)
            if (t.isNotBlank() && speakOut && isRunning) Speaker.enqueue(t, my, id, adaptive = true, noSkip = true)
            else update(id) { it.copy(skipped = true) }
        }
    }

    private fun speak(id: String, text: String) {
        if (!speakOut) return
        // 번역을 멈춘 뒤에는 음성 줄을 읽지 않음 (입력한 문장만 예외)
        val typed = lines.firstOrNull { it.id == id }?.typed == true
        if (!isRunning && !typed) return
        Speaker.enqueue(text, my, id, adaptive = true) { update(id) { it.copy(skipped = true) } }
    }

    private fun update(id: String, change: (Line) -> Line) {
        val i = lines.indexOfFirst { it.id == id }
        if (i >= 0) {
            lines[i] = change(lines[i])
            if (lines[i].typed) save()
        }
    }

    fun originalText() = lines.filter { it.original.isNotBlank() && !it.typed }.joinToString("\n") { it.original }
    /** 대본처럼: 시간 순서대로 한 줄씩, 원문 아래에 번역 */
    /** 저장·내보내기에 답변 추천을 넣을지 (마지막 선택 기억) */
    var exportWithReplies by mutableStateOf(false)
    val hasReplies: Boolean get() = false   // 입력 번역(추천 답변) 없앰

    fun exportText(withReplies: Boolean = exportWithReplies): String {
        val head = "Morago 동시통역 · ${AppSettings.theirLang.name} → ${AppSettings.myLang.name} · " +
            java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.KOREA).format(java.util.Date())
        val body = lines.filter { it.original.isNotBlank() && !it.typed }.joinToString("\n\n") { l ->
            val t = when {
                l.noise -> "(뜻 없는 소리로 보고 번역하지 않음)"
                l.translated.isBlank() || l.translated.startsWith("⚠️") -> "(번역 없음)"
                else -> l.translated.trim()
            }
            val mark = if (l.noise) "" else if (l.byMemory) " [저장]" else if (l.byAI) " [AI]" else " [기기]"
            val rep = if (withReplies && l.replies.isNotEmpty())
                "\n  💬 답변 추천\n" + l.replies.mapIndexed { k, r ->
                    "  ${k + 1}. ${r.text}" + (if (r.meaning.isNotBlank()) " — ${r.meaning}" else "") +
                        (if (r.reading.isNotBlank()) " (${r.reading})" else "")
                }.joinToString("\n")
            else ""
            "${l.original.trim()}\n$t$mark$rep"
        }
        return head + "\n\n" + body + "\n"
    }
}

// MARK: - 동시통역 화면 (세로: 위 원문 / 아래 번역 · 가로: 왼쪽 원문 / 오른쪽 번역)

@Composable
fun InterpreterScreen(onBack: () -> Unit, openPhoto: () -> Unit = {}, openConversation: () -> Unit = {}, openSettings: () -> Unit = {}) {
    val context = LocalContext.current
    val m = InterpreterModel
    val withMic = rememberWithMic { m.errorMessage = "마이크 권한을 허용해야 통역할 수 있습니다." }
    var controlsVisible by remember { mutableStateOf(true) }
    var menuOpen by remember { mutableStateOf(false) }
    val saveLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) try {
            context.contentResolver.openOutputStream(uri)?.use { it.write(m.exportText().toByteArray()) }
            toast(context, "대본으로 저장했습니다")
        } catch (e: Exception) { toast(context, "저장하지 못했습니다") }
    }
    val view = LocalView.current
    fun doSave() = saveLauncher.launch("Morago_" + java.text.SimpleDateFormat("yyyyMMdd_HHmm", java.util.Locale.KOREA).format(java.util.Date()) + ".txt")
    fun doShare() {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, m.exportText())
        context.startActivity(Intent.createChooser(send, "통역 내용 보내기"))
    }
    // 저장·내보내기 전에 '답변 추천 포함' 고르기 (답변 추천이 있는 카드가 있을 때만)
    var exportAsk by remember { mutableStateOf<String?>(null) }
    exportAsk?.let { action ->
        AlertDialog(
            onDismissRequest = { exportAsk = null },
            title = { Text(if (action == "save") "대본으로 저장" else "내보내기") },
            text = {
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { m.exportWithReplies = !m.exportWithReplies }
                    .padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = m.exportWithReplies, onCheckedChange = { m.exportWithReplies = it })
                    Column {
                        Text("답변 추천 포함", fontSize = 15.sp)
                        Text("입력 카드의 추천 답변(뜻·발음)도 함께 넣습니다", fontSize = 12.sp, color = MColors.secondaryText)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { exportAsk = null; if (action == "save") doSave() else doShare() }) {
                    Text(if (action == "save") "저장" else "보내기", color = MColors.purple, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = { TextButton(onClick = { exportAsk = null }) { Text("취소") } },
        )
    }

    // 내부 소리 통역은 화면을 떠나도 다른 앱 위에서 계속
    DisposableEffect(Unit) {
        onDispose {
            // 화면을 닫으면 멈춤 (다른 앱 위 자막 창을 켠 내부 소리 통역만 계속)
            if (!(InternalAudio.running && AppSettings.floatingWindow)) m.stop()
            view.keepScreenOn = false
        }
    }
    val projectionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val data = res.data
        if (res.resultCode == android.app.Activity.RESULT_OK && data != null) {
            // 마이크로 듣던 중이면 줄은 두고 듣기만 바꿈
            if (m.isRunning && !m.internalMode) m.stopHearingOnly()
            m.internalMode = true
            InternalAudio.start(context, res.resultCode, data)
            m.startInternal(context)
        } else {
            m.internalDenied = true
            toast(context, "내부 소리 듣기를 허용하지 않았습니다 · 마이크로 들어요")
            if (!m.isRunning) { m.internalMode = false; withMic { PackManager.ensure(AppSettings.theirLang, AppSettings.myLang) { m.start(context) } } }
            else m.internalMode = false
        }
    }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    var askOverlay by remember { mutableStateOf(false) }
    fun startInternal(skipAsk: Boolean = false) {
        if (Build.VERSION.SDK_INT < 29) { toast(context, "내부 소리 통역은 안드로이드 10 이상에서 됩니다"); return }
        // 화면 분할이 아니면 유튜브로 가는 순간 화면이 가려지므로 자막 창을 쓸지 물어봄
        val split = (context as? android.app.Activity)?.isInMultiWindowMode == true

        if (AppSettings.floatingWindow && !Settings.canDrawOverlays(context)) {
            toast(context, "'다른 앱 위에 표시'를 허용한 뒤 다시 눌러 주세요")
            context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        if (Build.VERSION.SDK_INT >= 33) notifLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        withMic {
            PackManager.ensure(AppSettings.theirLang, AppSettings.myLang) {
                val mpm = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                // 안드로이드 14+: 앱 고르기 목록 없이 '전체 화면'으로 바로 묻기
                val intent = if (Build.VERSION.SDK_INT >= 34)
                    mpm.createScreenCaptureIntent(android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay())
                else mpm.createScreenCaptureIntent()
                projectionLauncher.launch(intent)
            }
        }
    }
    // 통역 중 영상 소리가 나오면 내부 소리 허용 창 띄우기
    LaunchedEffect(m.requestInternal) {
        if (m.requestInternal) { m.requestInternal = false; startInternal(skipAsk = true) }
    }
    LaunchedEffect(Unit) {
        m.load(context)
        if (!m.isRunning) m.internalMode = false   // 들어올 때는 항상 Ex(외부 소리)로 시작
    }
    // 다른 앱에서 가져온 글: 입력 카드로 넣고 번역·답변 추천
    LaunchedEffect(com.inkas001.morago.importText) {
        val t = com.inkas001.morago.importText ?: return@LaunchedEffect
        com.inkas001.morago.importText = null
        if (t.isBlank()) return@LaunchedEffect   // 입력 번역 없앰: 다른 앱에서 가져온 글은 받지 않음
    }
    if (askOverlay) {
        AlertDialog(
            onDismissRequest = { askOverlay = false },
            title = { Text("자막 창을 띄울까요?") },
            text = {
                Text("지금은 화면 분할 상태가 아닙니다.\n유튜브·영화 앱으로 가면 이 화면이 가려지므로, 다른 앱 위에 자막 창을 띄워 번역을 보여 드립니다.\n\n화면 분할을 쓰려면: 최근 앱 → Morago 아이콘 → '분할 화면으로 열기'",
                    fontSize = 14.sp)
            },
            confirmButton = {
                TextButton(onClick = {
                    askOverlay = false
                    AppSettings.updateFloatingWindow(true)
                    startInternal(skipAsk = true)
                }) { Text("자막 창 띄우기", color = MColors.purple, fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = {
                TextButton(onClick = { askOverlay = false }) { Text("취소") }
            },
        )
    }
    LaunchedEffect(m.isRunning) {
        view.keepScreenOn = m.isRunning
        if (!m.isRunning) controlsVisible = true
    }
    // 통역 중에 버튼 줄이 보이면 잠시 뒤 다시 숨김
    LaunchedEffect(controlsVisible, m.isRunning) {
        if (m.isRunning && controlsVisible) { delay(if (m.lines.isEmpty()) 2000 else 3500); if (m.isRunning) controlsVisible = false }
    }
    LineTap.onTap = { if (m.isRunning) controlsVisible = !controlsVisible else controlsVisible = true }

    fun startStop() {
        if (TypeInput.open) TypeInput.close()
        if (m.isRunning) { m.stop(); return }
        // 새로 시작: 위·아래 화면의 지난 통역을 지우고 시작 (입력 카드는 그대로 보관)
        m.clear(); m.internalDenied = false; m.notice = null
        // 번역 버튼 하나: 다른 앱에서 영상 소리가 나오면 내부 소리, 아니면 마이크 (직접 고른 것이 있으면 그대로)
        val (media, comm) = m.otherSound(context)
        val useInternal = when (m.sourcePref) { 1 -> false; 2 -> true; else -> media && !comm }
        m.internalMode = useInternal
        if (useInternal) startInternal()
        else withMic { PackManager.ensure(AppSettings.theirLang, AppSettings.myLang) { m.start(context) } }
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(Color.White)
            .pointerInput(Unit) {
                // 화면 아무 곳(가운데 포함)이나 누르면 숨은 버튼 줄 보이기/숨기기
                detectTapGestures { if (m.isRunning) controlsVisible = !controlsVisible else controlsVisible = true }
            },
    ) {
        val landscape = maxWidth > maxHeight
        // 구분선을 끌어서 위/아래(가로: 왼쪽/오른쪽) 칸 크기 조절. 칸 안의 글은 자동으로 맞춰지고 최신 줄로 스크롤됨
        var split by remember(landscape) { mutableFloatStateOf(AppSettings.splitRatio(landscape)) }
        val density = androidx.compose.ui.platform.LocalDensity.current
        val totalPx = with(density) { if (landscape) maxWidth.toPx() else maxHeight.toPx() }
        val dividerDrag = Modifier.pointerInput(landscape) {
            detectDragGestures(onDragEnd = { AppSettings.saveSplitRatio(landscape, split) }) { change, drag ->
                change.consume()
                val d = if (landscape) drag.x else drag.y
                split = (split + d / totalPx).coerceIn(0.2f, 0.8f)
            }
        }
        if (landscape) {
            Row(Modifier.fillMaxSize()) {
                Pane(original = true, modifier = Modifier.weight(split).fillMaxHeight().background(Color.White), topPad = true, landscape = true)
                Box(Modifier.width(22.dp).fillMaxHeight().then(dividerDrag), contentAlignment = Alignment.Center) {
                    Box(Modifier.width(3.dp).fillMaxHeight().background(
                        Brush.verticalGradient(listOf(Color.Transparent, MColors.purple.copy(alpha = 0.5f), Color.Transparent))))
                    Box(Modifier.size(width = 6.dp, height = 44.dp).clip(RoundedCornerShape(50)).background(MColors.purple.copy(alpha = 0.6f)))
                }
                Pane(original = false, modifier = Modifier.weight(1f - split).fillMaxHeight(), topPad = true, landscape = true)
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                Pane(original = true, modifier = Modifier.fillMaxWidth().weight(split).background(Color.White), topPad = true)
                Box(Modifier.fillMaxWidth().height(22.dp).then(dividerDrag), contentAlignment = Alignment.Center) {
                    Box(Modifier.fillMaxWidth().height(3.dp).background(
                        Brush.horizontalGradient(listOf(Color.Transparent, MColors.purple.copy(alpha = 0.5f), Color.Transparent))))
                    Box(Modifier.size(width = 44.dp, height = 6.dp).clip(RoundedCornerShape(50)).background(MColors.purple.copy(alpha = 0.6f)))
                }
                Pane(original = false, modifier = Modifier.fillMaxWidth().weight(1f - split), topPad = false)
            }
        }

        // 위쪽 막대
        AnimatedVisibility(controlsVisible, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter)) {
            Row(
                Modifier.fillMaxWidth().background(Color.White.copy(alpha = 0.96f)).statusBarsPadding().height(54.dp).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { m.stop(); onBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBackIos, "뒤로") }
                Spacer(Modifier.weight(1f))
                LangChip(AppSettings.theirLangId, {
                    if (it != AppSettings.theirLangId) { AppSettings.updateTheirLang(it); m.clear(); m.restartIfRunning(context) }
                }, filled = false)
                IconButton(onClick = {
                    val t = AppSettings.theirLangId
                    AppSettings.updateTheirLang(AppSettings.myLangId); AppSettings.updateMyLang(t)
                    m.clear()
                    m.restartIfRunning(context)
                }) { Icon(Icons.Filled.SwapHoriz, "바꾸기", tint = MColors.purple) }
                LangChip(AppSettings.myLangId, {
                    if (it != AppSettings.myLangId) { AppSettings.updateMyLang(it); m.clear() }
                }, filled = false)
                Spacer(Modifier.weight(1f))
                InterpreterAIChip()
                // 설정 (AI 버튼과 같은 높이의 둥근 버튼). 통역 중에는 흐리게
                Box(
                    Modifier.padding(start = 2.dp, end = 4.dp).alpha(if (m.isRunning) 0.35f else 1f)
                        .clip(RoundedCornerShape(50)).background(Color(0xFFE5E5EA))
                        .clickable(enabled = !m.isRunning) { openSettings() }
                        .padding(horizontal = 7.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Filled.Settings, "설정", tint = Color(0xFF3A3A3C), modifier = Modifier.size(16.dp)) }
            }
        }

        // 새로 복사한 글: 번역·답변 추천할지 물어봄
        if (false) com.inkas001.morago.clipOffer?.let { clip ->   // 복사한 글 배너 없앰
            if (!m.isRunning && !m.selecting) Row(
                Modifier.align(Alignment.TopCenter).padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 56.dp)
                    .padding(horizontal = 12.dp).widthIn(max = 600.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFFF5F3FF)).padding(start = 12.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.ContentPaste, null, tint = MColors.purple, modifier = Modifier.size(18.dp))
                Text("  복사한 글: $clip", fontSize = 13.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f))
                TextButton(onClick = { com.inkas001.morago.clipOffer = null; com.inkas001.morago.importText = clip }) {
                    Text("번역·답변", color = MColors.purple, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                }
                IconButton(onClick = { com.inkas001.morago.clipOffer = null }) { Icon(Icons.Filled.Close, "닫기", modifier = Modifier.size(18.dp)) }
            }
        }
        // 선택해서 지우기
        if (m.selecting) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.White)) {
            DeleteBar(
                allSelected = m.selected.size == m.lines.size && m.lines.isNotEmpty(),
                hasSelection = m.selected.isNotEmpty(),
                onExit = { m.selecting = false; m.selected.clear() },
                onAll = { if (m.selected.size == m.lines.size) m.selected.clear() else { m.selected.clear(); m.selected.addAll(m.lines.map { it.id }) } },
                onDelete = { m.deleteSelected() })
        }
        // 아래쪽 버튼
        AnimatedVisibility(controlsVisible && !m.selecting, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
            Column(Modifier.fillMaxWidth()
                // 버튼 뒤로 글자가 비치지 않게 흰 배경 (위쪽은 부드럽게)
                .background(androidx.compose.ui.graphics.Brush.verticalGradient(
                    0f to Color.White.copy(alpha = 0f), 0.25f to Color.White, 1f to Color.White))
                .padding(top = 18.dp).navigationBarsPadding().padding(bottom = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                (m.errorMessage ?: Speaker.problem)?.let { Text(it, color = Color.Red, fontSize = 12.sp, modifier = Modifier.padding(8.dp)) }
                m.notice?.let { Text(it, color = Color(0xFFFF9500), fontSize = 12.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 6.dp)) }
                if (m.isRunning && m.engineLabel.isNotEmpty()) Text(m.engineLabel, color = MColors.secondaryText, fontSize = 11.sp,
                    modifier = Modifier.padding(bottom = 6.dp))
                // AI 번역이 안 되고 있으면 이유를 계속 보여 줌
                val aiProblem = if (AppSettings.aiRefine) (TranslationService.aiUnavailableReason() ?: TranslationService.lastAIError) else null
                if (m.isRunning && aiProblem != null) Text("AI 번역 안 됨 · $aiProblem", color = Color(0xFFFF3B30), fontSize = 11.sp,
                    maxLines = 2, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 6.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(26.dp)) {
                    // 사진 번역 (홈의 사진 번역 화면). 통역 중에는 흐리게, 못 누름
                    Box(Modifier.alpha(if (m.isRunning) 0.35f else 1f)) {
                        CircleIcon(Icons.Filled.CameraAlt, 38, Color(0xFFF2F2F2), MColors.purple, onClick = {
                            if (!m.isRunning) {
                                // 동시통역 언어를 그대로 넘김
                                AppSettings.updatePhotoSourceLang(AppSettings.theirLangId)
                                AppSettings.updatePhotoTargetLang(AppSettings.myLangId)
                                openPhoto()
                            }
                        })
                    }
                    CircleIcon(
                        if (m.speakOut) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff, 38,
                        Color(0xFFF2F2F2), if (m.speakOut) MColors.purple else MColors.secondaryText,
                        onClick = { m.speakOut = !m.speakOut; if (!m.speakOut) Speaker.stop() },
                    )
                    // 누르기: 시작/멈춤 · 길게 누르기: 소리 고르기 (자동 · 마이크 · 내부)
                    TranslateButton(running = m.isRunning, onClick = { startStop() })
                    Box {
                        CircleIcon(Icons.Filled.MoreHoriz, 38, Color(0xFFF2F2F2), MColors.purple, onClick = { menuOpen = true })
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Column {
                                    Text("다 듣고 번역")
                                    Text("말이 멈출 때까지 듣고 한 문장씩", fontSize = 11.sp, color = MColors.secondaryText)
                                } },
                                leadingIcon = { Icon(if (AppSettings.waitFull) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked, null,
                                    tint = if (AppSettings.waitFull) MColors.purple else MColors.secondaryText) },
                                onClick = { AppSettings.updateWaitFull(!AppSettings.waitFull) },
                            )
                            HorizontalDivider()
                            DropdownMenuItem(text = { Text("원문 복사") }, leadingIcon = { Icon(Icons.Filled.ContentCopy, null) }, onClick = {
                                menuOpen = false
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("Morago", m.originalText()))
                                toast(context, "원문을 복사했습니다")
                            })
                            DropdownMenuItem(text = { Text("대본으로 저장 (.txt)") }, leadingIcon = { Icon(Icons.Filled.Save, null) }, onClick = {
                                menuOpen = false
                                if (m.hasReplies) exportAsk = "save" else doSave()
                            })
                            DropdownMenuItem(text = { Text("내보내기") }, leadingIcon = { Icon(Icons.Filled.Share, null) }, onClick = {
                                menuOpen = false
                                if (m.hasReplies) exportAsk = "share" else doShare()
                            })
                        }
                    }
                    // 대화 번역 (통역 중에는 흐리게, 못 누름)
                    Box(Modifier.alpha(if (m.isRunning) 0.35f else 1f)) {
                        CircleIcon(Icons.Filled.People, 38, Color(0xFFF2F2F2), MColors.purple, onClick = {
                            if (!m.isRunning) {
                                // 동시통역 언어를 그대로 넘김 (상대 = 왼쪽, 나 = 오른쪽)
                                AppSettings.updateConvTheirLang(AppSettings.theirLangId)
                                AppSettings.updateConvMyLang(AppSettings.myLangId)
                                openConversation()
                            }
                        })
                    }
                }
            }
        }
    }
}

@Composable
private fun Pane(original: Boolean, modifier: Modifier, topPad: Boolean, landscape: Boolean = false) {
    // 위쪽 막대(상태 표시줄 + 언어 막대) 아래부터 글자가 보이게
    val barTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 62.dp
    val top = if (topPad) barTop else 14.dp
    PaneLines(original, modifier, top, landscape)
}

@Composable
private fun PaneLines(original: Boolean, modifier: Modifier, top: androidx.compose.ui.unit.Dp, landscape: Boolean = false) {
    val m = InterpreterModel
    val state = rememberLazyListState()
    // 위 칸: 음성 자막 / 아래 칸: 음성 번역. 입력한 문장 카드는 입력을 열었을 때만 (PreviewBox)
    val ordered = m.lines.filter { !it.typed }
    // 아래(번역) 칸은 새 번역이 맨 위, 이전 번역은 아래로 밀려 내려감
    // 가로: 왼쪽 원문·오른쪽 번역 모두 최신 줄이 아래 (같은 높이에 나란히)
    val newestBottom = original || landscape
    val lines = if (newestBottom) ordered else ordered.asReversed()
    val lastVoiceId = m.lines.lastOrNull { !it.typed }?.id
    LaunchedEffect(ordered.size, ordered.lastOrNull()?.original, ordered.lastOrNull()?.translated) {
        if (lines.isNotEmpty()) state.animateScrollToItem(if (newestBottom) lines.size - 1 else 0)
    }
    Box(modifier) {
        if (lines.isEmpty()) {
            Text(
                if (original) AppSettings.theirLang.name + if (!m.isRunning) "\n(눌러서 입력)" else "" else AppSettings.myLang.name,
                color = MColors.secondaryText, fontSize = 15.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.align(Alignment.Center),
            )
        }
        LazyColumn(
            state = state,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = top,
                bottom = if (landscape) 40.dp else if (original) 14.dp else 130.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(lines, key = { it.id }) { line ->
                if (line.typed && !original) TypedCard(line)
                else VoiceLine(line, original, current = line.id == lastVoiceId)
            }
        }
    }
}

/** 줄을 눌렀을 때 버튼 줄 보이기/숨기기 */
object LineTap { var onTap: () -> Unit = {} }

/** 선택 모드의 동그라미 */
@Composable
private fun SelectMark(id: String) {
    val m = InterpreterModel
    Icon(if (id in m.selected) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked, null,
        tint = if (id in m.selected) MColors.purple else MColors.secondaryText,
        modifier = Modifier.padding(end = 8.dp).size(20.dp))
}

/** 길게 누르면 나오는 메뉴: 원문 복사 · 번역 복사 · 삭제 */
@Composable
private fun LineMenu(line: Line, open: Boolean, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    DropdownMenu(expanded = open, onDismissRequest = onDismiss) {
        DropdownMenuItem(text = { Text("원문 복사") }, leadingIcon = { Icon(Icons.Filled.ContentCopy, null, tint = MColors.purple) }, onClick = {
            onDismiss(); cm.setPrimaryClip(ClipData.newPlainText("Morago", line.original)); toast(context, "원문을 복사했습니다")
        })
        DropdownMenuItem(text = { Text("번역 복사") }, leadingIcon = { Icon(Icons.Filled.FileCopy, null, tint = MColors.purple) }, onClick = {
            onDismiss(); cm.setPrimaryClip(ClipData.newPlainText("Morago", line.translated)); toast(context, "번역을 복사했습니다")
        })
        if (line.typed && line.translated.isNotBlank()) DropdownMenuItem(text = { Text("번역 보내기") }, leadingIcon = { Icon(Icons.Filled.Share, null, tint = MColors.purple) }, onClick = {
            onDismiss()
            context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, line.translated), "보내기"))
        })
        if (line.typed) DropdownMenuItem(text = { Text("답변 다시 만들기") }, leadingIcon = { Icon(Icons.Filled.Refresh, null, tint = MColors.purple) }, onClick = {
            onDismiss(); InterpreterModel.makeReplies(line.id); if (line.id !in InterpreterModel.repliesOpen) InterpreterModel.toggleReplies(line.id)
        })
        DropdownMenuItem(text = { Text("삭제", color = Color(0xFFFF3B30)) }, leadingIcon = { Icon(Icons.Filled.DeleteOutline, null, tint = MColors.purple) }, onClick = {
            onDismiss(); InterpreterModel.deleteLine(line.id)
        })
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun VoiceLine(line: Line, original: Boolean, current: Boolean) {
    val m = InterpreterModel
    val text = if (original) line.original else if (line.noise) "· · ·" else line.translated
    if (text.isBlank()) return
    var menu by remember { mutableStateOf(false) }
    val speaking = Speaker.speakingId == line.id
    val prefix = if (!original && line.skipped) "⏭ " else if (!original && line.aiLate) "✨ " else ""
    val needsPack = !original && line.translated.startsWith("⚠️")
    Box(if (current) Modifier.padding(top = 6.dp, bottom = 24.dp) else Modifier) {   // 지금 줄 아래는 한 줄 띄움
        Row(
            Modifier.fillMaxWidth()
                .then(if (current) Modifier.clip(RoundedCornerShape(12.dp)).background(Color(0xFFEFE7FF)).padding(horizontal = 10.dp, vertical = 8.dp) else Modifier)
                .combinedClickable(
                onClick = {
                    when {
                        m.selecting -> if (line.id in m.selected) m.selected.remove(line.id) else m.selected.add(line.id)
                        needsPack -> m.retry(line)
                        else -> LineTap.onTap()
                    }
                },
                onLongClick = { if (!m.selecting) menu = true },
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (m.selecting) SelectMark(line.id)
            Text(
                prefix + text,
                // 지금 줄: 원문·번역 같은 크기로 크게·굵게
                fontSize = if (current) 21.sp else 14.sp,
                fontWeight = if (current) FontWeight.Bold else FontWeight.Normal,
                color = when {
                    speaking -> MColors.blue
                    current -> Color(0xFF1C1C1E)
                    else -> MColors.secondaryText
                },
                lineHeight = if (current) 29.sp else 20.sp,
            )
        }
        LineMenu(line, menu) { menu = false }
    }
}

/** 입력한 문장: 아래 칸에 카드로 (원문 · 번역 · 다시 듣기) */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun TypedCard(line: Line) {
    val m = InterpreterModel
    var menu by remember { mutableStateOf(false) }
    val speaking = Speaker.speakingId == line.id
    val needsPack = line.translated.startsWith("⚠️")
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (m.selecting) SelectMark(line.id)
        Box(Modifier.weight(1f)) {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Color.White)
                    .combinedClickable(
                        onClick = {
                            when {
                                m.selecting -> if (line.id in m.selected) m.selected.remove(line.id) else m.selected.add(line.id)
                                needsPack -> m.retry(line)
                            }
                        },
                        onLongClick = { if (!m.selecting) menu = true },
                    )
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                WaveText(line.original, speaking = Speaker.speakingId == "o-${line.id}",
                    onWave = if (m.selecting) null else ({ m.replayOriginal(line) }))
                HorizontalDivider(Modifier.padding(vertical = 8.dp), color = Color(0xFFE5E5EA))
                WaveText(line.translated.ifBlank { "번역 중…" }, speaking = speaking,
                    onWave = if (m.selecting || needsPack || line.translated.isBlank()) null else ({ m.replay(line) }),
                    color = if (needsPack) Color(0xFFFF3B30) else Color(0xFF1C1C1E))
                if (line.replies.isNotEmpty() || line.replyPending) TypedReplies(line)
            }
            LineMenu(line, menu) { menu = false }
        }
    }
}

/** 입력 카드 안 추천 답변: 처음엔 접혀 있고, 누르면 펼침 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun TypedReplies(line: Line) {
    val m = InterpreterModel
    val open = line.id in m.repliesOpen
    val heard = if (line.fromId.isNotEmpty()) Lang.find(line.fromId) else AppSettings.theirLang
    val right = if (line.toId.isNotEmpty()) Lang.find(line.toId) else AppSettings.myLang
    val replyLang = ReplySuggester.replyLanguage(heard, right)
    val meaningLang = if (replyLang.id == heard.id) right else heard
    HorizontalDivider(Modifier.padding(top = 10.dp), color = Color(0xFFE5E5EA))
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(enabled = !m.selecting) { m.toggleReplies(line.id) }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.ChatBubbleOutline, null, tint = MColors.purple, modifier = Modifier.size(16.dp))
        Text(" 답변 추천", fontSize = 14.sp, color = MColors.purple, fontWeight = FontWeight.SemiBold)
        if (line.replyPending) Text("  ✨AI 답변 만드는 중…", fontSize = 11.sp, color = MColors.secondaryText)
        Spacer(Modifier.weight(1f))
        Icon(if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, if (open) "접기" else "펼치기",
            tint = MColors.secondaryText)
    }
    if (!open) return
    if (line.replies.isEmpty()) {
        Text("답변을 만드는 중입니다…", fontSize = 13.sp, color = MColors.secondaryText, modifier = Modifier.padding(bottom = 4.dp))
        return
    }
    line.replies.forEachIndexed { i, r ->
        Row(
            Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFFF5F3FF))
                .combinedClickable(onClick = {}, onLongClick = { if (!m.selecting) m.speakReply(line.id, i, r, replyLang, slow = true) })
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Text("${i + 1}.", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = MColors.purple)
            Column(Modifier.weight(1f).padding(start = 8.dp)) {
                WaveText(r.text, speaking = Speaker.speakingId == "tr-${line.id}-$i", fontSize = 16.sp,
                    onWave = if (m.selecting) null else ({ m.speakReply(line.id, i, r, replyLang) }))
                if (r.meaning.isNotBlank()) WaveText(r.meaning, speaking = Speaker.speakingId == "tm-${line.id}-$i", fontSize = 14.sp,
                    color = MColors.secondaryText, onWave = if (m.selecting) null else ({ m.speakMeaning(line.id, i, r, meaningLang) }))
                if (r.reading.isNotBlank()) Text(r.reading, fontSize = 14.sp, color = MColors.purple.copy(alpha = 0.85f))
            }
            // 이 답변을 채팅방으로 보내기
            val ctx = LocalContext.current
            Icon(Icons.Filled.Share, "보내기", tint = MColors.purple, modifier = Modifier.padding(start = 6.dp).size(30.dp)
                .clip(RoundedCornerShape(50)).clickable(enabled = !m.selecting) {
                    ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, r.text), "보내기"))
                }.padding(5.dp))
        }
    }
}

/** "A 文" 말풍선 두 개 + 아래 "번역" 글자 버튼 (통역 중에는 빨간색 "멈춤") */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TranslateButton(running: Boolean, onClick: () -> Unit) {
    val m = InterpreterModel
    val context = LocalContext.current
    val color = if (running) Color(0xFFFF3B30) else MColors.purple
    var menu by remember { mutableStateOf(false) }
    // 지금 듣는 곳 (통역 중) / 고른 방식 (멈춤)
    val badge = if (running) (if (m.internalMode) "🎧" else "🎤") else when (m.sourcePref) { 1 -> "🎤"; 2 -> "🎧"; else -> "A" }
    fun choose(pref: Int) {
        menu = false
        m.sourcePref = pref
        if (!running) return
        when {
            pref == 1 && m.internalMode -> m.switchToMic(context, "마이크로 들어요")
            pref == 2 && !m.internalMode -> { m.internalDenied = false; m.requestInternal = true }
        }
    }
    Box {
    Column(
        Modifier.size(38.dp).clip(RoundedCornerShape(10.dp)).combinedClickable(
            onClick = {
                // 처음 한 번: 길게 누르면 소리를 고를 수 있다고 알려 줌
                val pr = context.getSharedPreferences("hints", 0)
                if (!pr.getBoolean("sourceLongPress", false)) {
                    pr.edit().putBoolean("sourceLongPress", true).apply()
                    android.widget.Toast.makeText(context, "번역 버튼을 길게 누르면 소리를 고를 수 있어요 (자동 · 마이크 · 내부)", android.widget.Toast.LENGTH_LONG).show()
                }
                onClick()
            },
            onLongClick = { menu = true },
        ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        // 옆의 둥근 아이콘(38dp)과 비슷한 크기
        Box(Modifier.size(width = 26.dp, height = 20.dp)) {
            Bubble("A", color, tailLeft = true, modifier = Modifier.align(Alignment.TopStart))
            Bubble("文", color, tailLeft = false, modifier = Modifier.align(Alignment.BottomEnd))
        }
        Text(if (running) "멈춤" else "번역", fontSize = 8.sp, lineHeight = 9.sp, fontWeight = FontWeight.SemiBold, color = color)
    }
    // 버튼 안 작은 표시: A(자동) · 🎤 마이크 · 🎧 내부
    Box(
        Modifier.align(Alignment.TopEnd).offset(x = 6.dp, y = (-4).dp).size(16.dp).clip(CircleShape)
            .background(Color.White).border(1.dp, color.copy(alpha = 0.5f), CircleShape),
        contentAlignment = Alignment.Center,
    ) { Text(badge, fontSize = if (badge == "A") 8.sp else 9.sp, fontWeight = FontWeight.Bold, color = color, lineHeight = 10.sp) }
    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
        listOf(0 to "자동 (영상 소리면 내부, 아니면 마이크)", 1 to "🎤 마이크", 2 to "🎧 내부 소리 (다른 앱 소리)").forEach { (p, label) ->
            DropdownMenuItem(
                text = { Text(label, fontWeight = if (m.sourcePref == p) FontWeight.Bold else FontWeight.Normal) },
                leadingIcon = { if (m.sourcePref == p) Text("✓", color = MColors.purple) },
                onClick = { choose(p) },
            )
        }
    }
    }
}

@Composable
private fun Bubble(text: String, color: Color, tailLeft: Boolean, modifier: Modifier) {
    Box(modifier.size(width = 15.dp, height = 15.dp)) {
        androidx.compose.foundation.Canvas(Modifier.matchParentSize()) {
            val r = 4.dp.toPx()
            val h = size.height * 0.80f
            // 말풍선 몸통 (흰 테두리로 겹친 부분을 나눔)
            drawRoundRect(Color.White, size = androidx.compose.ui.geometry.Size(size.width, h),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(r + 2f))
            drawRoundRect(color, topLeft = androidx.compose.ui.geometry.Offset(2f, 2f),
                size = androidx.compose.ui.geometry.Size(size.width - 4f, h - 4f),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(r))
            // 꼬리
            val p = androidx.compose.ui.graphics.Path()
            if (tailLeft) {
                p.moveTo(size.width * 0.18f, h - 3f); p.lineTo(size.width * 0.16f, size.height); p.lineTo(size.width * 0.42f, h - 3f)
            } else {
                p.moveTo(size.width * 0.58f, h - 3f); p.lineTo(size.width * 0.84f, size.height); p.lineTo(size.width * 0.82f, h - 3f)
            }
            p.close()
            drawPath(p, color)
        }
        Text(text, color = Color.White, fontSize = 7.sp, fontWeight = FontWeight.Bold, lineHeight = 8.sp,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 2.dp))
    }
}

/** 소리 선택: Ex(외부, 마이크) / In(내부, 다른 앱 소리) */
@Composable
private fun SourceToggle() {
    val m = InterpreterModel
    val context = LocalContext.current
    // 통역 중: 지금 듣는 곳 (눌러서 바꾸기) / 멈춤: 자동 · 마이크 · 내부 중 고르기
    val label = if (m.isRunning) (if (m.internalMode) "🎧 내부" else "🎤 마이크")
        else when (m.sourcePref) { 1 -> "🎤 마이크"; 2 -> "🎧 내부"; else -> "자동" }
    Box(
        Modifier.padding(horizontal = 4.dp).clip(RoundedCornerShape(50)).background(Color(0xFFEFEFF4))
            .clickable {
                if (m.isRunning) {
                    if (m.internalMode) { m.sourcePref = 1; m.switchToMic(context, "마이크로 들어요") }
                    else { m.sourcePref = 2; m.internalDenied = false; m.requestInternal = true }
                } else m.sourcePref = (m.sourcePref + 1) % 3
            }
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) { Text(label, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color(0xFF3A3A3C)) }
}

// MARK: - 입력칸 (번역 중이 아닐 때 위 칸을 누르면: 키보드 · 말로 입력 · 붙여넣기 · 글자 찍기)

object TypeInput {
    var open by mutableStateOf(false)
    var text by mutableStateOf("")
    var preview by mutableStateOf("")
    var listening by mutableStateOf(false); private set
    var needPack by mutableStateOf(false)
    private var listener: SpeechListener? = null
    private var before = ""

    private var pcm: Hearing? = null
    private var appCtx: Context? = null
    private var silenceJob: kotlinx.coroutines.Job? = null

    private fun join(heard: String) = if (before.isEmpty()) heard else "$before $heard"

    /** 🎤 외부(Ex): 마이크로 한 문장 받기 */
    fun toggleMic(context: Context) {
        if (listening) { if (pcm != null) stopMic() else listener?.finishNow(); return }
        val l = listener ?: SpeechListener(context.applicationContext).also { listener = it }
        before = text.trimEnd()
        l.onPartial = { text = join(it) }
        l.onFinal = { text = join(it) }
        l.onError = { toast(context, it) }
        l.onEnd = { listening = false }
        listening = true
        Speaker.stop()
        l.start(AppSettings.theirLang, continuous = false)
    }

    /** 🎤 내부(In): 허용을 받은 뒤 다른 앱 소리에서 한 문장 받기 */
    fun startInternal(context: Context, code: Int, data: Intent) {
        appCtx = context.applicationContext
        before = text.trimEnd()
        listening = true
        Speaker.stop()
        InternalAudio.forInput = true
        InternalAudio.start(context, code, data)
        val app = context.applicationContext
        appScope.launch {
            val list: List<() -> Hearing> = listOf({ MlKitPcmHearing() }, { VoskPcmHearing(app) })
            var started: Hearing? = null
            for (make in list) {
                val h = make()
                if (try { h.prepare(AppSettings.theirLang) } catch (e: Throwable) { false }) { started = h; break } else h.stop()
            }
            val h = started
            if (h == null || !listening) {
                h?.stop()
                if (h == null) toast(context, "내부 소리 듣기에는 기기 안 인식 또는 Vosk 언어 데이터가 필요합니다 (설정 → 오프라인 데이터)")
                stopMic(); return@launch
            }
            pcm = h
            h.onPartial = { if (listening) { text = join(it); restartSilenceTimer() } }
            // 한 문장이 끝나면 자동으로 멈춤
            h.onFinal = { if (listening) { text = join(it); stopMic() } }
            h.onFail = { stopMic() }
            h.start()
            restartSilenceTimer(12_000)
        }
    }

    /** 말이 끊긴 채 시간이 지나면 자동으로 멈춤 */
    private fun restartSilenceTimer(ms: Long = 3_000) {
        silenceJob?.cancel()
        silenceJob = appScope.launch { delay(ms); if (listening) stopMic() }
    }

    fun stopMic() {
        silenceJob?.cancel()
        listener?.stop()
        pcm?.stop(); pcm = null
        if (InternalAudio.forInput) {
            appCtx?.let { if (InternalAudio.running) InternalAudio.stop(it) }
            InternalAudio.forInput = false
        }
        listening = false
    }

    fun close() { stopMic(); open = false; text = ""; preview = "" }

    /** ✓ 완료: 언어팩이 없으면 먼저 받고, 기록에 한 줄 추가하고 번역을 읽어 줌 */
    fun commit() {
        val t = text.trim()
        stopMic()
        if (t.isEmpty()) { close(); return }
        PackManager.ensure(AppSettings.theirLang, AppSettings.myLang) {
            InterpreterModel.addTyped(t)
            // 입력은 열어 둔 채 글자만 비움 → 방금 만든 카드가 아래 칸 맨 위에 보임
            text = ""; preview = ""
        }
    }
}

@Composable
private fun InputBox(modifier: Modifier, top: androidx.compose.ui.unit.Dp) {
    val context = LocalContext.current
    val withMic = rememberWithMic { toast(context, "마이크 권한을 허용해 주세요") }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    var shotUri by remember { mutableStateOf<Uri?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri = shotUri
        if (ok && uri != null) appScope.launch {
            val bmp = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { loadBitmap(context, uri) }
            if (bmp == null) { toast(context, "사진을 읽지 못했습니다"); return@launch }
            val blocks = try { TextScanner.scan(bmp, AppSettings.theirLang.id, sampleColors = false) } catch (e: Exception) { emptyList() }
            val sep = if (AppSettings.theirLang.isCjk) "" else " "
            val found = blocks.joinToString("\n") { it.text }.trim()
            if (found.isEmpty()) toast(context, "글자를 찾지 못했습니다")
            else TypeInput.text = listOf(TypeInput.text.trim(), found).filter { it.isNotEmpty() }.joinToString(sep.ifEmpty { "\n" })
        }
    }
    val inputProjection = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val data = res.data
        if (res.resultCode == android.app.Activity.RESULT_OK && data != null) TypeInput.startInternal(context, res.resultCode, data)
        else toast(context, "내부 소리 듣기를 허용하지 않았습니다")
    }
    LaunchedEffect(Unit) { try { focus.requestFocus() } catch (_: Exception) {} }
    // 언어팩이 없으면 입력칸을 열 때 바로 내려받기 안내
    LaunchedEffect(AppSettings.theirLangId, AppSettings.myLangId) {
        val ready = TranslationService.translationEngine != null || MlTranslate.isReady(AppSettings.theirLang, AppSettings.myLang)
        TypeInput.needPack = !ready
        if (!ready) PackManager.ensure(AppSettings.theirLang, AppSettings.myLang) { TypeInput.needPack = false }
    }
    // 입력하는 동안 아래 칸에 실시간 번역
    LaunchedEffect(TypeInput.text, AppSettings.theirLangId, AppSettings.myLangId) {
        val t = TypeInput.text.trim()
        if (t.isEmpty()) { TypeInput.preview = ""; return@LaunchedEffect }
        delay(350)
        val from = AppSettings.theirLang; val to = AppSettings.myLang
        // 저장해 둔 AI 번역이 있으면 바로
        val mem = try { withContext(Dispatchers.IO) { TranslationMemory.lookup(t, from, to) } } catch (e: Exception) { null }
        if (mem != null) { TypeInput.preview = mem; return@LaunchedEffect }
        // 먼저 기기 번역 (AI 없을 때는 띄어쓰기·말투 다듬기까지)
        TypeInput.preview = try {
            val src = if (from.id == "en") TextPolish.englishBefore(t) else t
            val out = MlTranslate.translate(src, from, to)
            if (to.id == "ko") TextPolish.koreanAfter(out) else out
        } catch (e: Exception) { TypeInput.preview }
        // AI 가 켜져 있으면: 타자를 멈추고 0.8초 뒤 AI 번역으로 바꿈
        val engine = TranslationService.translationEngine ?: return@LaunchedEffect
        delay(800)
        val ai = TranslationService.within(8000) { TranslationService.aiTranslate(t, from, to, emptyList(), engine) }
        if (!ai.isNullOrBlank() && ai.trim() != TranslationService.NOISE && TypeInput.text.trim() == t) TypeInput.preview = ai
    }
    Column(modifier.padding(start = 18.dp, end = 18.dp, top = top, bottom = 8.dp)) {
        Text(AppSettings.theirLang.name, fontSize = 13.sp, color = MColors.secondaryText)
        // 버튼은 위쪽에: 가로 화면에서 키보드가 올라와도 가려지지 않게
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { TypeInput.close() }) { Icon(Icons.Filled.Close, "취소", tint = MColors.secondaryText) }
            // 말로 입력
            IconButton(onClick = {
                when {
                    TypeInput.listening -> TypeInput.stopMic()
                    // In(내부)이 선택되어 있으면 다른 앱 소리를, Ex(외부)면 마이크를 들음
                    InterpreterModel.internalMode -> {
                        if (Build.VERSION.SDK_INT < 29) toast(context, "내부 소리는 안드로이드 10 이상에서 됩니다")
                        else withMic {
                            val mpm = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                            val intent = if (Build.VERSION.SDK_INT >= 34)
                                mpm.createScreenCaptureIntent(android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay())
                            else mpm.createScreenCaptureIntent()
                            inputProjection.launch(intent)
                        }
                    }
                    else -> withMic { TypeInput.toggleMic(context) }
                }
            }) {
                Icon(if (TypeInput.listening) Icons.Filled.Stop else Icons.Filled.Mic, "말로 입력",
                    tint = if (TypeInput.listening) Color(0xFFFF3B30) else MColors.purple)
            }
            IconButton(onClick = {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                if (clip.isBlank()) toast(context, "붙여 넣을 글이 없습니다")
                else TypeInput.text = (TypeInput.text.trimEnd() + " " + clip).trim()
            }) { Icon(Icons.Filled.ContentPaste, "붙여넣기", tint = MColors.purple) }
            IconButton(onClick = {
                val dir = java.io.File(context.cacheDir, "shots").apply { mkdirs() }
                val f = java.io.File(dir, "input.jpg")
                val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", f)
                shotUri = uri
                camera.launch(uri)
            }) { Icon(Icons.Filled.CameraAlt, "글자 찍기", tint = MColors.purple) }
            Spacer(Modifier.weight(1f))
            Button(onClick = { TypeInput.commit() }, enabled = TypeInput.text.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = MColors.purple)) { Text("✓ 완료") }
        }
        Box(Modifier.weight(1f).fillMaxWidth().padding(top = 4.dp)) {
            androidx.compose.foundation.text.BasicTextField(
                value = TypeInput.text,
                onValueChange = { TypeInput.text = it },
                textStyle = androidx.compose.ui.text.TextStyle(fontSize = 21.sp, color = Color(0xFF1C1C1E)),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(MColors.purple),
                modifier = Modifier.fillMaxSize().focusRequester(focus),
            )
            if (TypeInput.text.isEmpty()) {
                Text(if (TypeInput.listening) (if (InterpreterModel.internalMode) "내부 소리 듣는 중…" else "듣는 중…") else "${AppSettings.theirLang.name} 입력",
                    fontSize = 21.sp, color = Color(0xFFC7C7CC))
            }
        }

    }
}

@Composable
private fun PreviewBox(modifier: Modifier, top: androidx.compose.ui.unit.Dp) {
    val m = InterpreterModel
    // 입력한 문장 카드: 새 카드가 맨 위
    val cards = m.lines.filter { it.typed }.asReversed()
    val state = rememberLazyListState()
    LaunchedEffect(cards.size) { if (cards.isNotEmpty()) state.scrollToItem(0) }
    Column(modifier.padding(top = top)) {
        Column(Modifier.padding(start = 18.dp, end = 18.dp, bottom = 6.dp)) {
            Text(AppSettings.myLang.name, fontSize = 13.sp, color = MColors.purple)
            if (TypeInput.needPack && PackManager.downloading == null) Text(
                "${AppSettings.theirLang.name} → ${AppSettings.myLang.name} 언어팩이 없습니다 · 눌러서 받기",
                fontSize = 14.sp, color = Color(0xFFFF3B30),
                modifier = Modifier.padding(top = 6.dp).clickable {
                    PackManager.ensure(AppSettings.theirLang, AppSettings.myLang) { TypeInput.needPack = false }
                })
            if (PackManager.downloading != null) Text("언어팩 받는 중…", fontSize = 14.sp, color = MColors.secondaryText,
                modifier = Modifier.padding(top = 6.dp))
            // 입력 중인 문장의 미리보기
            if (TypeInput.text.isNotBlank()) Text(TypeInput.preview.ifBlank { "…" }, fontSize = 21.sp, color = Color(0xFF1C1C1E),
                modifier = Modifier.padding(top = 4.dp).heightIn(max = 160.dp).verticalScroll(rememberScrollState()))
        }
        LazyColumn(
            state = state,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 120.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(cards, key = { it.id }) { TypedCard(it) }
        }
    }
}

/** 동시통역 전용 ✨AI 버튼: 누르면 [AI 끄기 / AI 자세히 / AI 짧게] 메뉴 */
@Composable
private fun InterpreterAIChip() {
    val context = LocalContext.current
    val s = AppSettings
    @Suppress("UNUSED_VARIABLE") val v = s.keyVersion
    val on = s.aiRefine
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.padding(horizontal = 4.dp).clip(RoundedCornerShape(50))
                .background(if (on) MColors.purple else Color(0xFFE5E5EA))
                .clickable { open = true }
                .padding(horizontal = 9.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.AutoAwesome, null, tint = if (on) Color.White else MColors.secondaryText, modifier = Modifier.size(12.dp))
            Text(when (s.aiMode) { 2 -> " AI·짧게"; 3 -> " AI·자동"; else -> " AI" }, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                color = if (on) Color.White else MColors.secondaryText)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            fun choose(k: Int) {
                open = false
                if (k != 0 && !s.hasKey(s.refineEngine)) { toast(context, "설정 → AI 번역에서 ${s.refineEngine.title} API 키를 넣어 주세요"); return }
                s.setAiMode(k)
            }
            val mode = s.aiMode
            listOf(
                Triple("AI 끄기", "기기 번역만 (무료)", 0),
                Triple("AI 자세히", "빠짐없이 자연스럽게", 1),
                Triple("AI 짧게", "핵심만 짧게 의역 · 바로 들을 수 있게", 2),
                Triple("AI 자동 (추천)", "평소엔 자세히, 읽기가 밀리면 짧게", 3),
            ).forEach { (title, sub, k) ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(title, fontWeight = if (mode == k) FontWeight.Bold else FontWeight.Normal,
                                color = if (mode == k) MColors.purple else Color(0xFF1C1C1E))
                            Text(sub, fontSize = 12.sp, color = MColors.secondaryText)
                        }
                    },
                    leadingIcon = {
                        Icon(if (mode == k) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked, null,
                            tint = if (mode == k) MColors.purple else MColors.secondaryText)
                    },
                    onClick = { choose(k) },
                )
            }
        }
    }
}
