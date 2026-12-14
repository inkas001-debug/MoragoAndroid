package com.inkas001.morago.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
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
)

object InterpreterModel {
    val lines = mutableStateListOf<Line>()
    var isRunning by mutableStateOf(false); private set
    var errorMessage by mutableStateOf<String?>(null)
    var speakOut by mutableStateOf(true)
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

    private var listener: SpeechListener? = null
    private var partialJob: Job? = null
    private var lastPartialAt = 0L

    private val their get() = AppSettings.theirLang
    private val my get() = AppSettings.myLang

    fun start(context: Context) {
        errorMessage = null
        val l = listener ?: SpeechListener(context.applicationContext).also { listener = it }
        if (!l.available) {
            errorMessage = "이 태블릿에서 음성인식을 쓸 수 없습니다. Google 앱(음성 입력)을 설치·업데이트하세요."
            return
        }
        l.onPartial = { partial(it) }
        l.onFinal = { final(it) }
        l.onError = { msg -> errorMessage = msg; stop() }
        l.onEnd = { if (isRunning && !l.running) stop() }
        // 이어폰이 없으면(폰 스피커) 번역 음성이 다시 마이크로 들어가므로 읽는 동안 자동으로 듣기 멈춤
        val pause = AppSettings.pauseWhileSpeaking || !headsetConnected(context)
        Speaker.onSpeakingChanged = { speaking ->
            if (pause && isRunning) { if (speaking) l.pause() else l.resume() }
        }
        l.start(their, continuous = true)
        isRunning = true
        engineLabel = l.engineLabel + if (pause) " · 읽는 동안 듣기 멈춤" else ""
    }

    fun stop() {
        listener?.stop()
        Speaker.stop()
        Speaker.onSpeakingChanged = null
        partialJob?.cancel()
        isRunning = false
        // 끝나지 않은 줄 정리
        val i = lines.indexOfLast { !it.final }
        if (i >= 0) {
            if (lines[i].original.isBlank()) lines.removeAt(i) else final(lines[i].original)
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

    private fun partial(text: String) {
        val i = liveIndex()
        lines[i] = lines[i].copy(original = text)
        // 0.4초마다 미리 번역 (언어팩이 있을 때만, 무료)
        val now = System.currentTimeMillis()
        if (now - lastPartialAt < 400) return
        lastPartialAt = now
        val id = lines[i].id
        partialJob?.cancel()
        partialJob = appScope.launch {
            val t = try { MlTranslate.translate(text, their, my) } catch (e: Exception) { null } ?: return@launch
            update(id) { if (!it.final) it.copy(translated = t) else it }
        }
    }

    private fun final(text: String) {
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

    DisposableEffect(Unit) { onDispose { m.stop(); view.keepScreenOn = false } }
    LaunchedEffect(m.isRunning) {
        view.keepScreenOn = m.isRunning
        if (m.isRunning) { delay(2000); if (m.isRunning) controlsVisible = false } else controlsVisible = true
    }

    fun startStop() {
        if (m.isRunning) m.stop() else withMic { PackManager.ensure(AppSettings.theirLang, AppSettings.myLang) { m.start(context) } }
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
                LangChip(AppSettings.theirLangId, { AppSettings.updateTheirLang(it); m.restartIfRunning(context) }, filled = false)
                IconButton(onClick = {
                    val t = AppSettings.theirLangId
                    AppSettings.updateTheirLang(AppSettings.myLangId); AppSettings.updateMyLang(t)
                    m.restartIfRunning(context)
                }) { Icon(Icons.Filled.SwapHoriz, "바꾸기", tint = MColors.purple) }
                LangChip(AppSettings.myLangId, { AppSettings.updateMyLang(it) }, filled = false)
                Spacer(Modifier.weight(1f))
                AIChip()
            }
        }

        // 아래쪽 버튼
        AnimatedVisibility(controlsVisible, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                m.errorMessage?.let { Text(it, color = Color.Red, fontSize = 12.sp, modifier = Modifier.padding(8.dp)) }
                if (m.isRunning && m.engineLabel.isNotEmpty()) Text(m.engineLabel, color = MColors.secondaryText, fontSize = 11.sp,
                    modifier = Modifier.padding(bottom = 6.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(26.dp)) {
                    CircleIcon(
                        if (m.speakOut) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff, 38,
                        Color.White, if (m.speakOut) MColors.purple else MColors.secondaryText,
                        onClick = { m.speakOut = !m.speakOut; if (!m.speakOut) Speaker.stop() },
                    )
                    CircleIcon(
                        if (m.isRunning) Icons.Filled.Pause else Icons.Filled.Mic, 52,
                        if (m.isRunning) Color(0xFFFF3B30) else MColors.purple, Color.White, onClick = { startStop() },
                    )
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
                if (original) "${AppSettings.theirLang.name} 자막" else "${AppSettings.myLang.name} 번역",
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
                    val speaking = original && Speaker.speakingId == line.id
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
