package com.inkas001.morago.ui

import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.rotate
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.FileCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.inkas001.morago.core.*
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

// MARK: - 대화 번역 로직

data class ConvMessage(
    val id: String = UUID.randomUUID().toString(),
    val mine: Boolean,
    val original: String,
    val translated: String,
    val fromId: String,
    val toId: String,
)

object ConversationModel {
    val messages = mutableStateListOf<ConvMessage>()
    var listeningSide by mutableStateOf<Boolean?>(null); private set   // true: 내 언어, false: 상대 언어
    var partial by mutableStateOf("")
    var level by mutableFloatStateOf(0f)
    var errorMessage by mutableStateOf<String?>(null)
    var selecting by mutableStateOf(false)
    val selected = mutableStateListOf<String>()
    var speakingId by mutableStateOf<String?>(null)

    private var listener: SpeechListener? = null
    private var file: File? = null
    private var heard = ""

    fun load(context: Context) {
        if (file != null) return
        file = File(context.filesDir, "conversation.json")
        try {
            val arr = JSONArray(file!!.readText())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                messages.add(ConvMessage(o.getString("id"), o.getBoolean("mine"), o.getString("original"),
                    o.getString("translated"), o.getString("fromId"), o.getString("toId")))
            }
        } catch (_: Exception) {}
    }

    private fun save() {
        val arr = JSONArray()
        messages.forEach {
            arr.put(JSONObject().put("id", it.id).put("mine", it.mine).put("original", it.original)
                .put("translated", it.translated).put("fromId", it.fromId).put("toId", it.toId))
        }
        try { file?.writeText(arr.toString()) } catch (_: Exception) {}
    }

    fun toggle(context: Context, mine: Boolean) {
        if (listeningSide != null) { finish(); return }
        val from = if (mine) Lang.find(AppSettings.convMyLangId) else Lang.find(AppSettings.convTheirLangId)
        val to = if (mine) Lang.find(AppSettings.convTheirLangId) else Lang.find(AppSettings.convMyLangId)
        PackManager.ensure(from, to) { start(context, mine, from, to) }
    }

    private fun start(context: Context, mine: Boolean, from: Lang, to: Lang) {
        Speaker.stop(); speakingId = null
        errorMessage = null
        val l = listener ?: SpeechListener(context.applicationContext).also { listener = it }
        heard = ""; partial = ""
        l.onPartial = { partial = it }
        l.onFinal = { heard = it; partial = it }
        l.onRms = { level = ((it + 2f) / 12f).coerceIn(0f, 1f) }
        l.onError = { errorMessage = it }
        l.onEnd = {
            val text = heard.ifBlank { partial }.trim()
            listeningSide = null; partial = ""; level = 0f
            if (text.isNotEmpty()) add(text, mine, from, to)
        }
        listeningSide = mine
        l.start(from, continuous = false)
    }

    fun finish() { listener?.finishNow() }

    // ---- 자동: 켜 두면 듣고 언어로 누구 말인지 구분 ----
    var autoOn by mutableStateOf(false); private set
    private var autoJob: kotlinx.coroutines.Job? = null

    fun toggleAuto(context: Context) {
        if (autoOn) { stopAuto(); return }
        val method = AutoLang.method(context)
        if (method == null) {
            errorMessage = "자동 구분은 AI(Gemini 키)를 켜거나, 안드로이드 14 이상 기기에서 쓸 수 있습니다"
            return
        }
        val my = Lang.find(AppSettings.convMyLangId); val their = Lang.find(AppSettings.convTheirLangId)
        PackManager.ensure(their, my) { runAuto(context.applicationContext, method) }
    }

    private fun runAuto(context: Context, method: String) {
        cancel(); Speaker.stop(); errorMessage = null
        autoOn = true
        autoJob = appScope.launch {
            while (autoOn) {
                val my = Lang.find(AppSettings.convMyLangId); val their = Lang.find(AppSettings.convTheirLangId)
                // 읽어 주는 동안은 기다림
                while (autoOn && Speaker.busy) kotlinx.coroutines.delay(150)
                if (!autoOn) break
                partial = ""
                val heard = try {
                    if (method == "ai") {
                        val pcm = AutoLang.recordUtterance({ autoOn }) { level = it } ?: continue
                        partial = "알아듣는 중…"
                        AutoLang.transcribe(pcm, my, their)
                    } else AutoLang.listenDevice(context, my, their, { partial = it }) { level = it }
                } catch (e: kotlinx.coroutines.CancellationException) { throw e
                } catch (e: Exception) { errorMessage = e.message; kotlinx.coroutines.delay(1500); null }
                partial = ""
                if (!autoOn || heard == null) continue
                val mine = heard.lang.id == my.id
                val id = add(heard.text, mine, heard.lang, if (mine) their else my)
                // 번역이 끝나고 읽기 시작할 때까지 잠깐 기다림 (읽는 소리를 다시 듣지 않게)
                var w = 0
                while (autoOn && w < 100 && messages.firstOrNull { it.id == id }?.translated == "번역 중…") { kotlinx.coroutines.delay(100); w++ }
                kotlinx.coroutines.delay(300)
            }
        }
    }

    fun stopAuto() {
        autoOn = false
        autoJob?.cancel(); autoJob = null
        partial = ""; level = 0f
    }

    fun cancel() {
        if (autoOn) stopAuto()
        listener?.stop()
        listeningSide = null; partial = ""; level = 0f
    }

    private fun add(text: String, mine: Boolean, from: Lang, to: Lang): String {
        val msg = ConvMessage(mine = mine, original = text, translated = "번역 중…", fromId = from.id, toId = to.id)
        messages.add(msg); save()
        val context = messages.takeLast(4).dropLast(1).map { it.original }
        appScope.launch {
            val t = TranslationService.translate(text, from, to, 6000, context)
            update(msg.id) { it.copy(translated = t ?: "⚠️ 번역하지 못했습니다") }
            if (t != null) messages.firstOrNull { it.id == msg.id }?.let { speak(it) }
        }
        return msg.id
    }

    fun speak(m: ConvMessage) {
        if (m.translated.startsWith("⚠️") || m.translated == "번역 중…") return
        if (Speaker.speakingId == m.id) { Speaker.stop(); speakingId = null; return }
        speakingId = m.id
        Speaker.speak(m.translated, Lang.find(m.toId), id = m.id)
    }

    /** 원문 듣기 */
    fun speakOriginal(m: ConvMessage) {
        val key = "o-${m.id}"
        if (Speaker.speakingId == key) { Speaker.stop(); return }
        Speaker.speak(m.original, Lang.find(m.fromId), id = key)
    }

    private fun update(id: String, change: (ConvMessage) -> ConvMessage) {
        val i = messages.indexOfFirst { it.id == id }
        if (i >= 0) { messages[i] = change(messages[i]); save() }
    }

    fun delete(id: String) { messages.removeAll { it.id == id }; save() }

    fun deleteSelected() {
        messages.removeAll { it.id in selected }
        selected.clear(); save()
        if (messages.isEmpty()) selecting = false
    }
}

// MARK: - 대화 번역 화면

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ConversationScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val m = ConversationModel
    val withMic = rememberWithMic { m.errorMessage = "마이크 권한을 허용해 주세요." }
    LaunchedEffect(Unit) { m.load(context) }
    DisposableEffect(Unit) { onDispose { m.cancel(); Speaker.stop(); m.selecting = false; m.selected.clear() } }
    val listState = rememberLazyListState()
    LaunchedEffect(m.messages.size) { if (m.messages.isNotEmpty()) listState.animateScrollToItem(m.messages.size - 1) }

    if (AppSettings.convFace) { FaceToFace(withMic); return }
    var viewMenu by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().background(MColors.page)) {
        TopBar("대화 번역", onBack = { m.cancel(); onBack() }) {
            AIChip()
            Box {
                IconButton(onClick = { viewMenu = true }) { Icon(Icons.Filled.MoreHoriz, "보기") }
                ViewModeMenu(viewMenu) { viewMenu = false }
            }
            IconButton(onClick = { if (m.selecting) { m.selecting = false; m.selected.clear() } else { Speaker.stop(); m.selecting = true } },
                enabled = m.messages.isNotEmpty() || m.selecting) { Icon(Icons.Filled.EditNote, "편집") }
        }
        // 언어 두 개를 가운데에 붙여서 (가운데 ⇄)
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center) {
            LangChip(AppSettings.convTheirLangId, { AppSettings.updateConvTheirLang(it) }, enabled = m.listeningSide == null)
            IconButton(onClick = {
                val t = AppSettings.convTheirLangId
                AppSettings.updateConvTheirLang(AppSettings.convMyLangId); AppSettings.updateConvMyLang(t)
            }, enabled = m.listeningSide == null) { Icon(Icons.Filled.SwapHoriz, "바꾸기", tint = MColors.purple) }
            LangChip(AppSettings.convMyLangId, { AppSettings.updateConvMyLang(it) }, enabled = m.listeningSide == null)
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            if (m.messages.isEmpty() && m.listeningSide == null) {
                Text("아래 버튼을 누르고 말하세요.\n번역해서 소리 내어 읽어 드립니다.", color = MColors.secondaryText, fontSize = 14.sp,
                    modifier = Modifier.padding(top = 80.dp))
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.widthIn(max = 760.dp).fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(m.messages, key = { it.id }) { msg ->
                    var menu by remember { mutableStateOf(false) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (m.selecting) {
                            Icon(if (msg.id in m.selected) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked, null,
                                tint = if (msg.id in m.selected) MColors.purple else MColors.secondaryText,
                                modifier = Modifier.padding(end = 8.dp).clickable {
                                    if (msg.id in m.selected) m.selected.remove(msg.id) else m.selected.add(msg.id)
                                })
                        }
                        if (msg.mine) Spacer(Modifier.weight(0.12f))
                        Column(
                            Modifier.weight(0.88f)
                                .clip(RoundedCornerShape(16.dp))
                                .background(if (msg.mine) MColors.bubble else Color.White)
                                .combinedClickable(
                                    onClick = {
                                        if (m.selecting) { if (msg.id in m.selected) m.selected.remove(msg.id) else m.selected.add(msg.id) }
                                    },
                                    onLongClick = { if (!m.selecting) menu = true },
                                )
                                .padding(12.dp),
                        ) {
                            WaveText(msg.original, speaking = Speaker.speakingId == "o-${msg.id}", fontSize = 15.sp,
                                onWave = if (m.selecting) null else ({ m.speakOriginal(msg) }))
                            HorizontalDivider(Modifier.padding(vertical = 6.dp), color = MColors.page)
                            val bad = msg.translated.startsWith("⚠️") || msg.translated == "번역 중…"
                            WaveText(msg.translated, speaking = Speaker.speakingId == msg.id, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                                color = if (msg.translated.startsWith("⚠️")) Color.Red else Color(0xFF1C1C1E),
                                onWave = if (m.selecting || bad) null else ({ m.speak(msg) }))
                            ConvMenu(msg, menu) { menu = false }
                        }
                        if (!msg.mine) Spacer(Modifier.weight(0.12f))
                    }
                }
            }
        }
        when {
            m.autoOn -> AutoPanel()
            m.listeningSide != null -> ListeningPanel(
                lang = if (m.listeningSide == true) Lang.find(AppSettings.convMyLangId) else Lang.find(AppSettings.convTheirLangId),
                partial = m.partial, level = m.level, onTap = { m.finish() })
            m.selecting -> DeleteBar(
                allSelected = m.selected.size == m.messages.size && m.messages.isNotEmpty(),
                hasSelection = m.selected.isNotEmpty(),
                onExit = { m.selecting = false; m.selected.clear() },
                onAll = { if (m.selected.size == m.messages.size) m.selected.clear() else { m.selected.clear(); m.selected.addAll(m.messages.map { it.id }) } },
                onDelete = { m.deleteSelected() })
            else -> Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                (m.errorMessage ?: Speaker.problem)?.let { Text(it, color = Color.Red, fontSize = 12.sp, modifier = Modifier.padding(bottom = 6.dp)) }
                Row(Modifier.widthIn(max = 600.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    MicButton(Lang.find(AppSettings.convTheirLangId).name, Color.White, Color(0xFF1C1C1E), Modifier.weight(1f)) {
                        withMic { m.toggle(context, mine = false) }
                    }
                    MicButton(Lang.find(AppSettings.convMyLangId).name, MColors.purple, Color.White, Modifier.weight(1f)) {
                        withMic { m.toggle(context, mine = true) }
                    }
                }
                // 자동: 버튼 하나로, 언어를 듣고 누구 말인지 알아서
                TextButton(onClick = { withMic { m.toggleAuto(context) } }, modifier = Modifier.padding(top = 4.dp)) {
                    Icon(Icons.Filled.Hearing, null, tint = MColors.purple, modifier = Modifier.size(18.dp))
                    Text("  자동 (언어로 알아서 구분)", color = MColors.purple, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
fun MicButton(label: String, bg: Color, fg: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(
        modifier.height(56.dp).clip(RoundedCornerShape(28.dp)).background(bg).clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        Icon(Icons.Filled.Mic, null, tint = fg)
        Text("  $label", color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun ListeningPanel(lang: Lang, partial: String, level: Float, onTap: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(Color(0xFFEFEFF4)).clickable(onClick = onTap).navigationBarsPadding().padding(vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("말하세요: ${lang.name}", fontSize = 15.sp)
        if (partial.isNotBlank()) Text(partial, fontSize = 14.sp, color = MColors.secondaryText, maxLines = 2,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp))
        VoiceWaves(level, Modifier.fillMaxWidth().height(50.dp).padding(horizontal = 30.dp))
        Text("말하기 중지 클릭", fontSize = 12.sp, color = MColors.secondaryText)
    }
}

@Composable
fun DeleteBar(allSelected: Boolean, hasSelection: Boolean, onExit: () -> Unit, onAll: () -> Unit, onDelete: () -> Unit) {
    Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(vertical = 16.dp), horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = onExit) { Icon(Icons.AutoMirrored.Filled.Undo, null); Text(" 나가기", color = MColors.secondaryText) }
        TextButton(onClick = onAll) {
            Icon(if (allSelected) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked, null,
                tint = if (allSelected) MColors.purple else MColors.secondaryText)
            Text(" 전체 선택", color = Color(0xFF1C1C1E))
        }
        TextButton(onClick = onDelete, enabled = hasSelection) {
            Icon(Icons.Filled.Delete, null, tint = if (hasSelection) Color.Red else MColors.secondaryText)
            Text(" 삭제", color = if (hasSelection) Color.Red else MColors.secondaryText)
        }
    }
}

@Composable
private fun ConvMenu(msg: ConvMessage, open: Boolean, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
    DropdownMenu(expanded = open, onDismissRequest = onDismiss) {
        DropdownMenuItem(text = { Text("원문 복사") }, leadingIcon = { Icon(Icons.Filled.ContentCopy, null, tint = MColors.purple) }, onClick = {
            onDismiss(); cm.setPrimaryClip(android.content.ClipData.newPlainText("Morago", msg.original)); toast(context, "원문을 복사했습니다")
        })
        DropdownMenuItem(text = { Text("번역 복사") }, leadingIcon = { Icon(Icons.Filled.FileCopy, null, tint = MColors.purple) }, onClick = {
            onDismiss(); cm.setPrimaryClip(android.content.ClipData.newPlainText("Morago", msg.translated)); toast(context, "번역을 복사했습니다")
        })
        DropdownMenuItem(text = { Text("모두 복사") }, leadingIcon = { Icon(Icons.Filled.ContentCopy, null, tint = MColors.purple) }, onClick = {
            onDismiss(); cm.setPrimaryClip(android.content.ClipData.newPlainText("Morago", msg.original + "\n" + msg.translated)); toast(context, "복사했습니다")
        })
        DropdownMenuItem(text = { Text("삭제", color = Color(0xFFFF3B30)) }, leadingIcon = { Icon(Icons.Filled.DeleteOutline, null, tint = MColors.purple) }, onClick = {
            onDismiss(); ConversationModel.delete(msg.id)
        })
    }
}

/** 보기 방식: 대면 / 옆으로 나란히 */
@Composable
private fun ViewModeMenu(open: Boolean, onDismiss: () -> Unit) {
    DropdownMenu(expanded = open, onDismissRequest = onDismiss) {
        listOf(true to "대면", false to "옆으로 나란히").forEach { (face, label) ->
            DropdownMenuItem(
                text = { Text(label, fontWeight = if (AppSettings.convFace == face) FontWeight.Bold else FontWeight.Normal) },
                leadingIcon = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Check, null, tint = if (AppSettings.convFace == face) MColors.purple else Color.Transparent,
                            modifier = Modifier.size(18.dp))
                        Icon(if (face) Icons.Filled.StayCurrentPortrait else Icons.Filled.StayCurrentLandscape, null,
                            modifier = Modifier.padding(start = 6.dp).size(20.dp))
                    }
                },
                onClick = { onDismiss(); Speaker.stop(); AppSettings.updateConvFace(face) },
            )
        }
    }
}

/**
 * 대면: 테이블에 놓고 마주 앉아 씀. 위쪽 절반은 180° 뒤집어 상대가 읽고, 아래쪽은 나.
 * 각 절반은 자기 언어로: 최근 말이 맨 위에 크고 두껍게, 그 아래로 이전 말이 스크롤.
 */
@Composable
private fun FaceToFace(withMic: (() -> Unit) -> Unit) {
    val context = LocalContext.current
    val m = ConversationModel
    val view = androidx.compose.ui.platform.LocalView.current
    // 세로 고정 + 화면 꺼짐 방지 (태블릿도 위아래로)
    DisposableEffect(Unit) {
        val act = context as? android.app.Activity
        val before = act?.requestedOrientation
        act?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        view.keepScreenOn = true
        onDispose {
            view.keepScreenOn = false
            act?.requestedOrientation = before ?: android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(MColors.page).systemBarsPadding()) {
        // 위쪽: 상대 (뒤집힘)
        Box(Modifier.weight(1f).fillMaxWidth().rotate(180f)) {
            FaceHalf(mine = false, withMic = withMic)
        }
        // 가운데 선 + 언어 바꾸기
        Box(Modifier.fillMaxWidth().height(44.dp), contentAlignment = Alignment.Center) {
            HorizontalDivider(Modifier.padding(horizontal = 24.dp), color = Color(0xFFD1D1D6))
            Box(Modifier.size(40.dp).clip(CircleShape).background(Color.White)
                .clickable(enabled = m.listeningSide == null) {
                    val t = AppSettings.convTheirLangId
                    AppSettings.updateConvTheirLang(AppSettings.convMyLangId); AppSettings.updateConvMyLang(t)
                }, contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.SwapVert, "언어 바꾸기", tint = Color(0xFF1C1C1E))
            }
        }
        // 아래쪽: 나
        Box(Modifier.weight(1f).fillMaxWidth()) { FaceHalf(mine = true, withMic = withMic) }
        // ⋯ / ✕
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box {
                Box(Modifier.size(44.dp).clip(CircleShape).background(Color.White).clickable { menu = true },
                    contentAlignment = Alignment.Center) { Icon(Icons.Filled.MoreHoriz, "메뉴") }
                ViewModeMenu(menu) { menu = false }
            }
            Spacer(Modifier.weight(1f))
            // 자동 (언어로 알아서 구분)
            Row(Modifier.clip(RoundedCornerShape(50)).background(if (m.autoOn) Color(0xFFFF3B30) else Color.White)
                .clickable { if (m.autoOn) m.stopAuto() else withMic { m.toggleAuto(context) } }
                .padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Hearing, null, tint = if (m.autoOn) Color.White else MColors.purple, modifier = Modifier.size(18.dp))
                Text(if (m.autoOn) "  자동 끄기" else "  자동", color = if (m.autoOn) Color.White else MColors.purple, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.weight(1f))
            Box(Modifier.size(44.dp).clip(CircleShape).background(Color.White)
                .clickable { m.cancel(); Speaker.stop(); AppSettings.updateConvFace(false) },
                contentAlignment = Alignment.Center) { Icon(Icons.Filled.Close, "대면 닫기") }
        }
    }
}

/** 대면의 한쪽 절반: 언어 · 말 목록(최근 말 위, 크고 두껍게) · 마이크 */
@Composable
private fun FaceHalf(mine: Boolean, withMic: (() -> Unit) -> Unit) {
    val context = LocalContext.current
    val m = ConversationModel
    val langId = if (mine) AppSettings.convMyLangId else AppSettings.convTheirLangId
    val lang = Lang.find(langId)
    val listening = m.listeningSide == mine
    // 최근 말이 맨 위
    val items = m.messages.asReversed()
    val listState = rememberLazyListState()
    LaunchedEffect(m.messages.size) { listState.scrollToItem(0) }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
        // 언어는 가운데 선 쪽
        LangChip(langId, { if (mine) AppSettings.updateConvMyLang(it) else AppSettings.updateConvTheirLang(it) },
            enabled = m.listeningSide == null)
        LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (listening || (m.autoOn && mine)) item {
                Text(m.partial.ifBlank { if (m.autoOn) "자동 듣는 중… 말씀하세요" else "듣고 있어요…" }, fontSize = 22.sp, color = MColors.secondaryText)
            }
            if (items.isEmpty() && !listening) item {
                Text(if (mine) "마이크를 눌러 말하세요" else "Tap the mic to speak", fontSize = 22.sp, color = Color(0xFFC7C7CC),
                    fontWeight = FontWeight.SemiBold)
            }
            itemsIndexed(items, key = { _, it -> it.id }) { i, msg ->
                // 이 절반의 언어로: 이 언어로 말한 말이면 원문, 아니면 번역
                val isOriginal = msg.fromId == langId
                val text = if (isOriginal) msg.original else msg.translated
                val key = if (isOriginal) "o-${msg.id}" else msg.id
                val latest = i == 0
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                    .background(if (latest) Color.White else Color.Transparent).padding(horizontal = 12.dp, vertical = if (latest) 12.dp else 4.dp)) {
                    WaveText(text, speaking = Speaker.speakingId == key,
                        fontSize = if (latest) 26.sp else 17.sp,
                        fontWeight = if (latest) FontWeight.Bold else FontWeight.Normal,
                        color = if (latest) Color(0xFF1C1C1E) else Color(0xFF6C6C70),
                        onWave = if (text.isBlank() || text.startsWith("⚠️")) null else ({ if (isOriginal) m.speakOriginal(msg) else m.speak(msg) }))
                }
            }
        }
        // 마이크: 화면 가장자리 가운데 (위쪽 절반은 뒤집혀 있어 화면 맨 위 가운데)
        Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) {
            Box(
                Modifier.size(64.dp).clip(CircleShape).background(if (listening) Color(0xFFFF3B30) else MColors.purple)
                    .clickable(enabled = (m.listeningSide == null || listening) && !m.autoOn) {
                        if (listening) m.finish() else withMic { m.toggle(context, mine = mine) }
                    },
                contentAlignment = Alignment.Center,
            ) { Icon(if (listening) Icons.Filled.Stop else Icons.Filled.Mic, "말하기", tint = Color.White, modifier = Modifier.size(30.dp)) }
        }
    }
}

/** 자동 듣는 중: 소리 크기 · 들리는 말 · 끄기 */
@Composable
private fun AutoPanel() {
    val m = ConversationModel
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        (m.errorMessage)?.let { Text(it, color = Color.Red, fontSize = 12.sp, modifier = Modifier.padding(bottom = 6.dp)) }
        Text("자동 듣는 중 · ${Lang.find(AppSettings.convTheirLangId).name} / ${Lang.find(AppSettings.convMyLangId).name} 알아서 구분",
            fontSize = 13.sp, color = MColors.secondaryText)
        Text(m.partial.ifBlank { if (Speaker.busy) "읽어 주는 중…" else "말씀하세요" }, fontSize = 17.sp, color = Color(0xFF1C1C1E),
            maxLines = 3, modifier = Modifier.padding(vertical = 8.dp))
        Box(Modifier.fillMaxWidth(0.6f).height(6.dp).clip(RoundedCornerShape(3.dp)).background(Color(0xFFE5E5EA))) {
            Box(Modifier.fillMaxWidth(m.level.coerceIn(0.03f, 1f)).fillMaxHeight().clip(RoundedCornerShape(3.dp)).background(MColors.purple))
        }
        Button(onClick = { m.stopAuto() }, modifier = Modifier.padding(top = 12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF3B30))) { Text("자동 끄기") }
    }
}
