package com.inkas001.morago.ui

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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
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
    /** 소리로 다 읽음 */
    val spoken: Boolean = false,
    /** 다 읽은 시각 (자막 창에서 조금 더 보여 준 뒤 지움) */
    val spokenAt: Long = 0L,
)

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

    /** 내부 소리 통역 시작 (CaptureService 가 소리를 넘겨줌) */
    fun startInternal(context: Context) {
        appContext = context.applicationContext
        errorMessage = null
        isRunning = true
        preparing = true
        engineLabel = "내부 소리 음성인식 준비 중…"
        val app = context.applicationContext
        val list: List<() -> Hearing> = when (AppSettings.speechEngine) {
            SpeechEngine.VOSK -> listOf({ VoskPcmHearing(app) }, { MlKitPcmHearing() })
            else -> listOf({ MlKitPcmHearing() }, { VoskPcmHearing(app) })
        }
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
        h.onPartial = { partial(it) }
        h.onFinal = { final(it) }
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
        startJob?.cancel()
        if (InternalAudio.running) appContext?.let { InternalAudio.stop(it) }
        hearing?.stop()
        hearing = null
        AudioRelease.resetMode()
        Speaker.stop()
        Speaker.onSpeakingChanged = null
        Speaker.onItemDone = null
        partialJob?.cancel()
        partialBusy = false; partialPending = null; committed = 0
        isRunning = false
        preparing = false
        // 끝나지 않은 줄 정리
        val i = lines.indexOfLast { !it.final }
        if (i >= 0) {
            if (lines[i].original.isBlank()) lines.removeAt(i) else finalize(lines[i].original)
        }
    }

    fun restartIfRunning(context: Context) {
        if (isRunning) { stop(); start(context) }
    }

    fun clear() { Speaker.stop(); lines.clear() }

    private fun liveIndex(): Int {
        val i = lines.indexOfLast { !it.final }
        if (i >= 0) return i
        lines.add(Line(original = ""))
        return lines.size - 1
    }

    /** 지금 인식 구간에서 이미 줄로 확정한 글자 수 (긴 말이 끝나지 않을 때 문장 단위로 끊기) */
    private var committed = 0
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

    private fun partial(text: String) {
        if (text.length < committed) committed = 0   // 인식기가 앞부분을 고쳤으면 처음부터
        var rest = text.substring(committed)
        // 끝난 문장은 바로 한 줄로 확정해서 번역·읽기 (말이 계속 이어져도 멈추지 않게)
        while (true) {
            val cut = cutPoint(rest)
            if (cut <= 0) break
            val sentence = rest.substring(0, cut).trim()
            if (sentence.isNotEmpty()) finalize(sentence)
            committed += cut
            rest = rest.substring(cut)
        }
        val live = rest.trim()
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
            val t = try { MlTranslate.translate(text, their, my) } catch (e: Exception) { null }
            if (t != null) update(id) { if (!it.final) it.copy(translated = t) else it }
            partialBusy = false
            partialPending?.let { (pid, ptext) -> partialPending = null; translatePartial(pid, ptext) }
        }
    }

    /** 인식기가 문장(구간)을 끝냈을 때: 아직 줄로 만들지 않은 나머지만 확정 */
    private fun final(text: String) {
        val rest = if (text.length >= committed) text.substring(committed).trim() else text.trim()
        committed = 0
        if (rest.isNotEmpty()) finalize(rest)
        else {
            val i = lines.indexOfLast { !it.final }
            if (i >= 0 && lines[i].original.isBlank()) lines.removeAt(i)
        }
    }

    private fun finalize(text: String) {
        partialJob?.cancel()
        val i = liveIndex()
        val line = lines[i].copy(original = text, final = true)
        lines[i] = line
        val id = line.id
        val from = their; val to = my
        val context = lines.filter { it.final && it.id != id }.takeLast(3).map { it.original }
        appScope.launch {
            val ml = try { MlTranslate.translate(text, from, to) } catch (e: Exception) { null }
            val engine = TranslationService.translationEngine
            if (engine != null) {
                if (ml != null) update(id) { it.copy(translated = ml) }
                val ai = async { TranslationService.within(12000) { TranslationService.aiTranslate(text, from, to, context, engine) } }
                val fast = withTimeoutOrNull(3000) { ai.await() }
                if (!fast.isNullOrBlank()) {
                    update(id) { it.copy(translated = fast) }
                    speak(id, fast)
                } else {
                    if (ml != null) speak(id, ml)
                    val late = ai.await()
                    if (!late.isNullOrBlank()) update(id) { it.copy(translated = late, aiLate = true) }
                    else if (ml == null) update(id) { it.copy(translated = "⚠️ 번역하지 못했습니다") }
                }
            } else {
                if (ml != null) {
                    update(id) { it.copy(translated = ml) }
                    speak(id, ml)
                } else update(id) { it.copy(translated = "⚠️ 언어팩이 없어 번역하지 못했습니다") }
            }
        }
    }

    private fun speak(id: String, text: String) {
        if (!speakOut) return
        Speaker.enqueue(text, my, id, adaptive = true) { update(id) { it.copy(skipped = true) } }
    }

    private fun update(id: String, change: (Line) -> Line) {
        val i = lines.indexOfFirst { it.id == id }
        if (i >= 0) lines[i] = change(lines[i])
    }

    fun originalText() = lines.filter { it.original.isNotBlank() }.joinToString("\n") { it.original }
    fun exportText() = lines.filter { it.original.isNotBlank() }.joinToString("\n\n") { "${it.original}\n${it.translated}" }
}

// MARK: - 동시통역 화면 (세로: 위 원문 / 아래 번역 · 가로: 왼쪽 원문 / 오른쪽 번역)

@Composable
fun InterpreterScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val m = InterpreterModel
    val withMic = rememberWithMic { m.errorMessage = "마이크 권한을 허용해야 통역할 수 있습니다." }
    var controlsVisible by remember { mutableStateOf(true) }
    var menuOpen by remember { mutableStateOf(false) }
    val view = LocalView.current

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
            InternalAudio.start(context, res.resultCode, data)
            m.startInternal(context)
        } else toast(context, "내부 소리 듣기를 허용하지 않았습니다")
    }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    fun startInternal() {
        if (Build.VERSION.SDK_INT < 29) { toast(context, "내부 소리 통역은 안드로이드 10 이상에서 됩니다"); return }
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
                projectionLauncher.launch(mpm.createScreenCaptureIntent())
            }
        }
    }
    LaunchedEffect(m.isRunning) {
        view.keepScreenOn = m.isRunning
        if (m.isRunning) { delay(2000); if (m.isRunning) controlsVisible = false } else controlsVisible = true
    }

    fun startStop() {
        if (m.isRunning) m.stop()
        else if (m.internalMode) startInternal()
        else withMic { PackManager.ensure(AppSettings.theirLang, AppSettings.myLang) { m.start(context) } }
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(MColors.translationFill)
            .pointerInput(Unit) {
                detectTapGestures { pos ->
                    val edge = size.height * 0.16f
                    if (pos.y < edge || pos.y > size.height - edge) controlsVisible = true
                    else if (m.isRunning) controlsVisible = false
                }
            },
    ) {
        val landscape = maxWidth > maxHeight
        if (landscape) {
            Row(Modifier.fillMaxSize()) {
                Pane(original = true, modifier = Modifier.weight(1f).fillMaxHeight().background(Color.White), topPad = controlsVisible)
                Box(Modifier.width(3.dp).fillMaxHeight().background(
                    Brush.verticalGradient(listOf(Color.Transparent, MColors.purple.copy(alpha = 0.5f), Color.Transparent))))
                Pane(original = false, modifier = Modifier.weight(1f).fillMaxHeight(), topPad = controlsVisible)
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                Pane(original = true, modifier = Modifier.fillMaxWidth().weight(0.47f).background(Color.White), topPad = controlsVisible)
                Box(Modifier.fillMaxWidth().height(3.dp).background(
                    Brush.horizontalGradient(listOf(Color.Transparent, MColors.purple.copy(alpha = 0.5f), Color.Transparent))))
                Pane(original = false, modifier = Modifier.fillMaxWidth().weight(0.53f), topPad = false)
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
                AIChip()
            }
        }

        // 아래쪽 버튼
        AnimatedVisibility(controlsVisible, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                (m.errorMessage ?: Speaker.problem)?.let { Text(it, color = Color.Red, fontSize = 12.sp, modifier = Modifier.padding(8.dp)) }
                // 소리 선택: 외부(마이크) / 내부(다른 앱 소리)
                Row(Modifier.padding(bottom = 10.dp).clip(RoundedCornerShape(50)).background(Color.White).padding(3.dp)) {
                    listOf(false to "Ex", true to "In").forEach { (internal, label) ->
                        val sel = m.internalMode == internal
                        val fg = if (sel) Color.White else Color(0xFF3A3A3C)
                        Row(
                            Modifier.clip(RoundedCornerShape(50)).background(if (sel) MColors.purple else Color.Transparent)
                                .clickable(enabled = !m.isRunning) { m.internalMode = internal }
                                .padding(horizontal = 14.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(label, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = fg)
                            Icon(if (internal) Icons.Filled.SpeakerPhone else Icons.AutoMirrored.Filled.VolumeUp, null,
                                tint = fg, modifier = Modifier.padding(start = 4.dp).size(18.dp))
                        }
                    }
                }
                if (m.internalMode && !m.isRunning) {
                    Text("유튜브 등 다른 앱의 소리를 이 화면에서 바로 번역합니다.\n같이 보려면 화면 분할(유튜브 위 · Morago 아래)을 쓰세요.",
                        color = MColors.secondaryText, fontSize = 11.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        modifier = Modifier.padding(bottom = 4.dp, start = 16.dp, end = 16.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 6.dp)) {
                        Text("다른 앱 위에 작은 자막 창 띄우기", fontSize = 12.sp, color = Color(0xFF3A3A3C))
                        Switch(checked = AppSettings.floatingWindow, onCheckedChange = { AppSettings.updateFloatingWindow(it) },
                            modifier = Modifier.padding(start = 6.dp).scale(0.8f))
                    }
                }
                if (m.isRunning && m.engineLabel.isNotEmpty()) Text(m.engineLabel, color = MColors.secondaryText, fontSize = 11.sp,
                    modifier = Modifier.padding(bottom = 6.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(26.dp)) {
                    CircleIcon(
                        if (m.speakOut) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff, 38,
                        Color.White, if (m.speakOut) MColors.purple else MColors.secondaryText,
                        onClick = { m.speakOut = !m.speakOut; if (!m.speakOut) Speaker.stop() },
                    )
                    TranslateButton(running = m.isRunning, onClick = { startStop() })
                    Box {
                        CircleIcon(Icons.Filled.MoreHoriz, 38, Color.White, MColors.purple, onClick = { menuOpen = true })
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(text = { Text("원문 복사") }, leadingIcon = { Icon(Icons.Filled.ContentCopy, null) }, onClick = {
                                menuOpen = false
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("Morago", m.originalText()))
                                toast(context, "원문을 복사했습니다")
                            })
                            DropdownMenuItem(text = { Text("내보내기") }, leadingIcon = { Icon(Icons.Filled.Share, null) }, onClick = {
                                menuOpen = false
                                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, m.exportText())
                                context.startActivity(Intent.createChooser(send, "통역 내용 보내기"))
                            })
                            DropdownMenuItem(text = { Text("모두 지우기") }, leadingIcon = { Icon(Icons.Filled.DeleteOutline, null) }, onClick = {
                                menuOpen = false; m.clear()
                            })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Pane(original: Boolean, modifier: Modifier, topPad: Boolean) {
    val m = InterpreterModel
    val state = rememberLazyListState()
    val lines = m.lines
    LaunchedEffect(lines.size, lines.lastOrNull()?.original, lines.lastOrNull()?.translated) {
        if (lines.isNotEmpty()) state.animateScrollToItem(lines.size - 1)
    }
    Box(modifier) {
        if (lines.isEmpty()) {
            Text(
                if (original) AppSettings.theirLang.name else AppSettings.myLang.name,
                color = MColors.secondaryText, fontSize = 15.sp, modifier = Modifier.align(Alignment.Center),
            )
        }
        LazyColumn(
            state = state,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = if (original) 70.dp else 14.dp, bottom = if (original) 14.dp else 110.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(lines, key = { _, l -> l.id }) { index, line ->
                val current = index == lines.size - 1
                val text = if (original) line.original else line.translated
                if (text.isNotBlank()) {
                    // 읽고 있는 줄: 원문과 번역 모두 파란색, 다 읽으면 원래 색으로
                    val speaking = Speaker.speakingId == line.id
                    val prefix = if (!original && line.skipped) "⏭ " else if (!original && line.aiLate) "✨ " else ""
                    Text(
                        prefix + text,
                        fontSize = if (current) 19.sp else 14.sp,
                        fontWeight = if (current) FontWeight.Medium else FontWeight.Normal,
                        color = when {
                            speaking -> MColors.blue
                            current -> Color(0xFF1C1C1E)
                            else -> MColors.secondaryText
                        },
                        lineHeight = if (current) 26.sp else 20.sp,
                    )
                }
            }
        }
    }
}

/** "A 文" 말풍선 두 개 + 아래 "번역" 글자 버튼 (통역 중에는 빨간색 "멈춤") */
@Composable
fun TranslateButton(running: Boolean, onClick: () -> Unit) {
    val color = if (running) Color(0xFFFF3B30) else MColors.purple
    Column(
        Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(horizontal = 6.dp, vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // 옆의 둥근 아이콘(38dp)과 비슷한 크기
        Box(Modifier.size(width = 30.dp, height = 23.dp)) {
            Bubble("A", color, tailLeft = true, modifier = Modifier.align(Alignment.TopStart))
            Bubble("文", color, tailLeft = false, modifier = Modifier.align(Alignment.BottomEnd))
        }
        Text(if (running) "멈춤" else "번역", fontSize = 9.sp, fontWeight = FontWeight.SemiBold, color = color)
    }
}

@Composable
private fun Bubble(text: String, color: Color, tailLeft: Boolean, modifier: Modifier) {
    Box(modifier.size(width = 17.dp, height = 17.dp)) {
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
        Text(text, color = Color.White, fontSize = 8.sp, fontWeight = FontWeight.Bold, lineHeight = 9.sp,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 2.dp))
    }
}
