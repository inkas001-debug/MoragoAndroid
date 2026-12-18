package com.inkas001.morago.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.VolumeUp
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

// MARK: - Smart Talk 로직

data class SmartMessage(
    val id: String = UUID.randomUUID().toString(),
    val original: String,
    val translated: String,
    val theirLangId: String,
    val myLangId: String,
    val replyLangId: String,
    val replies: List<SmartReply> = emptyList(),
    /** 안내 문구 (없으면 "") */
    val replyNote: String? = "",
    /** "basic": 미리 만든 답변 / "ai": AI 답변 */
    val replySource: String = "",
    /** AI 답변을 기다리는 중 */
    val aiPending: Boolean = false,
)

object SmartTalkModel {
    val messages = mutableStateListOf<SmartMessage>()
    var listening by mutableStateOf(false); private set
    var partial by mutableStateOf("")
    var level by mutableFloatStateOf(0f)
    var errorMessage by mutableStateOf<String?>(null)
    val expanded = mutableStateListOf<String>()
    var selecting by mutableStateOf(false)
    val selected = mutableStateListOf<String>()
    /** In: 영상(다른 앱) 소리에서 가져오기 */
    var internal by mutableStateOf(false)

    private var listener: SpeechListener? = null
    private var file: File? = null
    private var heard = ""

    fun load(context: Context) {
        if (file != null) return
        file = File(context.filesDir, "smarttalk.json")
        try {
            val arr = JSONArray(file!!.readText())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val ra = o.optJSONArray("replies") ?: JSONArray()
                val replies = (0 until ra.length()).map {
                    val r = ra.getJSONObject(it)
                    SmartReply(r.optString("text"), r.optString("meaning"), r.optString("reading"))
                }
                messages.add(SmartMessage(o.getString("id"), o.getString("original"), o.getString("translated"),
                    o.getString("theirLangId"), o.getString("myLangId"), o.optString("replyLangId", o.getString("theirLangId")),
                    replies, o.optString("replyNote", ""), o.optString("replySource", "ai"), false))
            }
        } catch (_: Exception) {}
    }

    private fun save() {
        val arr = JSONArray()
        messages.forEach { m ->
            val ra = JSONArray()
            m.replies.forEach { ra.put(JSONObject().put("text", it.text).put("meaning", it.meaning).put("reading", it.reading)) }
            val o = JSONObject().put("id", m.id).put("original", m.original).put("translated", m.translated)
                .put("theirLangId", m.theirLangId).put("myLangId", m.myLangId).put("replyLangId", m.replyLangId).put("replies", ra)
                .put("replySource", m.replySource)
            if (m.replyNote != null) o.put("replyNote", m.replyNote)
            arr.put(o)
        }
        try { file?.writeText(arr.toString()) } catch (_: Exception) {}
    }

    fun toggle(context: Context) {
        if (listening) { listener?.finishNow(); return }
        val from = Lang.find(AppSettings.smartTheirLangId)
        val to = Lang.find(AppSettings.smartMyLangId)
        if (from.id == to.id) { errorMessage = "왼쪽과 오른쪽 언어가 같습니다."; return }
        PackManager.ensure(from, to) { start(context, from, to) }
    }

    private fun start(context: Context, from: Lang, to: Lang) {
        Speaker.stop()
        errorMessage = null
        val l = listener ?: SpeechListener(context.applicationContext).also { listener = it }
        heard = ""; partial = ""
        l.onPartial = { partial = it }
        l.onFinal = { heard = it; partial = it }
        l.onRms = { level = ((it + 2f) / 12f).coerceIn(0f, 1f) }
        l.onError = { errorMessage = it }
        l.onEnd = {
            val text = heard.ifBlank { partial }.trim()
            listening = false; partial = ""; level = 0f
            if (text.isNotEmpty()) add(text, from, to)
        }
        listening = true
        l.start(from, continuous = false)
    }

    fun finish() { listener?.finishNow() }

    fun cancel() {
        listener?.stop()
        listening = false; partial = ""; level = 0f
    }

    private fun add(text: String, their: Lang, my: Lang) {
        val msg = SmartMessage(original = text, translated = "번역 중…", theirLangId = their.id, myLangId = my.id,
            replyLangId = ReplySuggester.replyLanguage(their, my).id)
        val context = messages.takeLast(2).map { it.original }
        messages.add(msg); save()
        appScope.launch {
            val t = TranslationService.translate(text, their, my, 6000, context)
            update(msg.id) { it.copy(translated = t ?: "⚠️ 번역하지 못했습니다.") }
        }
        makeReplies(msg.id, text, context, their, my)
    }

    /** 영상 소리(In)에서 가져온 문장 */
    fun addFromClip(text: String, their: Lang, my: Lang) = add(text, their, my)

    fun regenerate(m: SmartMessage) {
        val context = messages.takeWhile { it.id != m.id }.takeLast(2).map { it.original }
        makeReplies(m.id, m.original, context, Lang.find(m.theirLangId), Lang.find(m.myLangId))
    }

    /**
     * 1) 미리 만든 답변 4개를 바로 보여 주고 (오프라인)
     * 2) AI 가 켜져 있으면 동시에 요청해서, 오면 내용에 맞는 답변으로 바꿈
     */
    private fun makeReplies(id: String, text: String, context: List<String>, their: Lang, my: Lang) {
        val replyLang = ReplySuggester.replyLanguage(their, my)
        val meaningLang = if (replyLang.id == their.id) my else their
        var basic = PhraseBank.replies(text, replyLang)
        if (meaningLang.id != "ko") basic = basic.map { it.copy(meaning = "") }
        val aiOn = TranslationService.activeAIEngine != null
        update(id) {
            it.copy(
                replies = basic,
                replySource = if (basic.isNotEmpty()) "basic" else "",
                aiPending = aiOn,
                replyNote = if (!aiOn && basic.isEmpty()) "추천 답변을 보려면 위쪽 ✨AI를 켜 주세요." else "",
            )
        }
        // 뜻이 한국어가 아니면 기기 번역으로 채움
        if (meaningLang.id != "ko" && basic.isNotEmpty()) appScope.launch {
            val filled = basic.map { r -> r.copy(meaning = try { MlTranslate.translate(r.text, replyLang, meaningLang) } catch (e: Exception) { "" }) }
            update(id) { if (it.replySource == "basic") it.copy(replies = filled) else it }
        }
        if (!aiOn) return
        appScope.launch {
            try {
                val r = ReplySuggester.suggest(text, context, their, my)
                update(id) { it.copy(replies = r, replySource = "ai", aiPending = false, replyNote = "") }
            } catch (e: Exception) {
                update(id) {
                    it.copy(aiPending = false,
                        replyNote = if (it.replies.isEmpty()) (e.message ?: "추천 답변을 만들지 못했습니다.") else "AI 답변을 받지 못해 기본 답변을 보여 드립니다.")
                }
            }
        }
    }

    fun isExpanded(m: SmartMessage) = m.id in expanded || m.id == messages.lastOrNull()?.id
    fun toggleExpanded(m: SmartMessage) { if (m.id in expanded) expanded.remove(m.id) else expanded.add(m.id) }

    fun speakOriginal(m: SmartMessage) {
        val key = "msg-${m.id}"
        if (Speaker.speakingId == key) { Speaker.stop(); return }
        Speaker.speak(m.original, Lang.find(m.theirLangId), id = key)
    }

    fun speakTranslated(m: SmartMessage) {
        val key = "t-${m.id}"
        if (Speaker.speakingId == key) { Speaker.stop(); return }
        Speaker.speak(m.translated, Lang.find(m.myLangId), id = key)
    }

    /** 추천 답변의 뜻(내 언어) 듣기 */
    fun speakMeaning(r: SmartReply, langId: String) {
        val key = "m-${r.text}"
        if (Speaker.speakingId == key) { Speaker.stop(); return }
        Speaker.speak(r.meaning, Lang.find(langId), id = key)
    }

    fun speakReply(r: SmartReply, langId: String, slow: Boolean = false) {
        if (!slow && Speaker.speakingId == "r-${r.text}") { Speaker.stop(); return }
        if (listening) return
        Speaker.speak(r.text, Lang.find(langId), rate = AppSettings.speechRate * (if (slow) 0.75f else 1f), id = "r-${r.text}")
    }

    private fun update(id: String, change: (SmartMessage) -> SmartMessage) {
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

// MARK: - Smart Talk 화면

@Composable
fun SmartTalkScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val m = SmartTalkModel
    val withMic = rememberWithMic { m.errorMessage = "마이크 권한을 허용해 주세요." }
    LaunchedEffect(Unit) {
        m.load(context)
        // 들어올 때는 Ex. 영상 소리를 이미 듣고 있으면 In 유지
        m.internal = InternalAudio.running && InternalAudio.clipMode
    }
    val projectionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { res ->
        val data = res.data
        if (res.resultCode == android.app.Activity.RESULT_OK && data != null) {
            InternalAudio.start(context, res.resultCode, data, clip = true)
            toast(context, if (android.provider.Settings.canDrawOverlays(context)) "영상을 보다가 화면 위 [⏪${ClipGrabber.SECONDS}초] 버튼을 누르세요"
                else "영상을 보다가 알림에서 [방금 ${ClipGrabber.SECONDS}초 가져오기]를 누르세요")
        } else toast(context, "영상 소리 듣기를 허용하지 않았습니다")
    }
    val notifLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { }
    var askedOverlay by remember { mutableStateOf(false) }
    fun startClip() {
        if (android.os.Build.VERSION.SDK_INT < 29) { toast(context, "영상 소리 가져오기는 안드로이드 10 이상에서 됩니다"); return }
        if (AppSettings.smartTheirLangId == AppSettings.smartMyLangId) { m.errorMessage = "왼쪽과 오른쪽 언어가 같습니다."; return }
        // 영상 위 버튼을 띄우려면 '다른 앱 위에 표시'. 한 번 물어보고, 허용하지 않으면 알림 버튼으로 진행
        if (!android.provider.Settings.canDrawOverlays(context) && !askedOverlay) {
            askedOverlay = true
            toast(context, "'다른 앱 위에 표시'를 허용하면 영상 위에 버튼이 뜹니다. 허용 후 다시 눌러 주세요")
            context.startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                android.net.Uri.parse("package:${context.packageName}")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        if (android.os.Build.VERSION.SDK_INT >= 33) notifLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        withMic {
            PackManager.ensure(Lang.find(AppSettings.smartTheirLangId), Lang.find(AppSettings.smartMyLangId)) {
                val mpm = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as android.media.projection.MediaProjectionManager
                val intent = if (android.os.Build.VERSION.SDK_INT >= 34)
                    mpm.createScreenCaptureIntent(android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay())
                else mpm.createScreenCaptureIntent()
                projectionLauncher.launch(intent)
            }
        }
    }
    val clipOn = InternalAudio.running && InternalAudio.clipMode
    DisposableEffect(Unit) {
        onDispose {
            m.cancel(); Speaker.stop(); m.selecting = false; m.selected.clear()
            // Smart Talk 화면을 닫으면 영상 소리 듣기도 끔 (화면 회전은 제외)
            val rotating = (context as? android.app.Activity)?.isChangingConfigurations == true
            if (!rotating && InternalAudio.running && InternalAudio.clipMode) InternalAudio.stop(context)
        }
    }
    val listState = rememberLazyListState()
    val last = m.messages.lastOrNull()
    LaunchedEffect(m.messages.size, last?.replies?.size, m.listening) {
        val n = m.messages.size + (if (m.listening) 1 else 0)
        if (n > 0) listState.animateScrollToItem(n - 1)
    }

    Column(Modifier.fillMaxSize().background(MColors.page)) {
        TopBar("Smart Talk", onBack = { m.cancel(); onBack() }) {
            AIChip()
            IconButton(onClick = { if (m.selecting) { m.selecting = false; m.selected.clear() } else { Speaker.stop(); m.selecting = true } },
                enabled = m.messages.isNotEmpty() || m.selecting) { Icon(Icons.Filled.EditNote, "편집") }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            LangChip(AppSettings.smartTheirLangId, { AppSettings.updateSmartTheirLang(it) }, Modifier.weight(1f),
                icon = Icons.Filled.Hearing, enabled = !m.listening)
            IconButton(onClick = {
                val t = AppSettings.smartTheirLangId
                AppSettings.updateSmartTheirLang(AppSettings.smartMyLangId); AppSettings.updateSmartMyLang(t)
            }, enabled = !m.listening) { Icon(Icons.Filled.SwapHoriz, "바꾸기", tint = MColors.purple) }
            LangChip(AppSettings.smartMyLangId, { AppSettings.updateSmartMyLang(it) }, Modifier.weight(1f),
                icon = Icons.AutoMirrored.Filled.Chat, enabled = !m.listening)
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            if (m.messages.isEmpty() && !m.listening) {
                Text("아래 버튼을 누르고 상대의 ${Lang.find(AppSettings.smartTheirLangId).name}를 들려주세요.\n번역과 함께 대답할 말 4가지를 추천해 드립니다.",
                    color = MColors.secondaryText, fontSize = 14.sp, modifier = Modifier.padding(top = 80.dp, start = 24.dp, end = 24.dp))
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.widthIn(max = 760.dp).fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(m.messages, key = { it.id }) { msg -> SmartRow(msg) }
                if (m.listening) item {
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color.White).padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text("  " + m.partial.ifBlank { "듣는 중…" }, fontSize = 16.sp, color = MColors.secondaryText)
                    }
                }
            }
        }
        when {
            m.listening -> ListeningPanel(Lang.find(AppSettings.smartTheirLangId), "", m.level) { m.finish() }
            m.selecting -> DeleteBar(
                allSelected = m.selected.size == m.messages.size && m.messages.isNotEmpty(),
                hasSelection = m.selected.isNotEmpty(),
                onExit = { m.selecting = false; m.selected.clear() },
                onAll = { if (m.selected.size == m.messages.size) m.selected.clear() else { m.selected.clear(); m.selected.addAll(m.messages.map { it.id }) } },
                onDelete = { m.deleteSelected() })
            else -> Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 22.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                (m.errorMessage ?: Speaker.problem)?.let { Text(it, color = Color.Red, fontSize = 12.sp, modifier = Modifier.padding(bottom = 6.dp)) }
                if (m.internal && clipOn) ClipPanel()
                Row(Modifier.widthIn(max = 600.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (!m.internal) {
                        MicButton(Lang.find(AppSettings.smartTheirLangId).name, Color.Black, Color.White, Modifier.weight(1f)) {
                            withMic { m.toggle(context) }
                        }
                    } else if (!clipOn) {
                        MicButton("영상 소리 듣기 시작", MColors.purple, Color.White, Modifier.weight(1f)) { startClip() }
                    } else {
                        MicButton("영상 소리 끄기", Color(0xFFFF3B30), Color.White, Modifier.weight(1f)) { InternalAudio.stop(context) }
                    }
                    SmartSourceToggle(m.internal, enabled = !clipOn) { m.internal = it }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SmartRow(msg: SmartMessage) {
    val context = LocalContext.current
    val m = SmartTalkModel
    var menu by remember { mutableStateOf(false) }
    val isLast = msg.id == m.messages.lastOrNull()?.id
    val open = m.isExpanded(msg)
    Row(verticalAlignment = Alignment.Top) {
        if (m.selecting) {
            Icon(if (msg.id in m.selected) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked, null,
                tint = if (msg.id in m.selected) MColors.purple else MColors.secondaryText,
                modifier = Modifier.padding(top = 12.dp, end = 8.dp).clickable {
                    if (msg.id in m.selected) m.selected.remove(msg.id) else m.selected.add(msg.id)
                })
        }
        Box(Modifier.weight(1f)) {
            Column(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(MColors.bubble)
                    .combinedClickable(
                        onClick = { if (m.selecting) { if (msg.id in m.selected) m.selected.remove(msg.id) else m.selected.add(msg.id) } },
                        onLongClick = { if (!m.selecting) menu = true },
                    )
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                WaveText(msg.original, speaking = Speaker.speakingId == "msg-${msg.id}", fontSize = 16.sp,
                    onWave = if (m.selecting) null else ({ m.speakOriginal(msg) }))
                HorizontalDivider(color = Color.White)
                val bad = msg.translated.startsWith("⚠️") || msg.translated == "번역 중…"
                WaveText(msg.translated, speaking = Speaker.speakingId == "t-${msg.id}", fontSize = 15.sp, fontWeight = FontWeight.Medium,
                    color = if (msg.translated.startsWith("⚠️")) Color.Red else Color(0xFF1C1C1E),
                    onWave = if (m.selecting || bad) null else ({ m.speakTranslated(msg) }))
                // 추천 답변
                Row(
                    Modifier.clickable(enabled = !isLast && !m.selecting) { m.toggleExpanded(msg) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(if (msg.replySource == "ai") Icons.Filled.AutoAwesome else Icons.AutoMirrored.Filled.Chat, null,
                        tint = if (msg.replySource == "ai") MColors.purple else MColors.secondaryText, modifier = Modifier.size(14.dp))
                    val label = when (msg.replySource) {
                        "ai" -> "  AI 답변 ${msg.replies.size}개"
                        "basic" -> "  기본 답변"
                        else -> "  추천 답변"
                    }
                    Text(label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        color = if (msg.replySource == "ai") MColors.purple else MColors.secondaryText)
                    if (msg.aiPending) {
                        Spacer(Modifier.width(8.dp))
                        CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp)
                        Text("  AI 답변 만드는 중", fontSize = 11.sp, color = MColors.secondaryText)
                    }
                    if (!isLast) Icon(if (open) Icons.Filled.ExpandLess else Icons.Filled.ChevronRight, null,
                        tint = MColors.secondaryText, modifier = Modifier.size(16.dp))
                }
                if (open) {
                    msg.replies.forEachIndexed { i, r ->
                        ReplyRow(r, i + 1, msg.replyLangId, if (msg.replyLangId == msg.theirLangId) msg.myLangId else msg.theirLangId)
                    }
                    val note = msg.replyNote ?: ""
                    if (note.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(note, fontSize = 12.sp, color = MColors.secondaryText, modifier = Modifier.weight(1f))
                        IconButton(onClick = { m.regenerate(msg) }) { Icon(Icons.Filled.Refresh, "다시", tint = MColors.purple) }
                    }
                }
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                DropdownMenuItem(text = { Text("원문 복사") }, onClick = { menu = false; cm.setPrimaryClip(ClipData.newPlainText("Morago", msg.original)) })
                DropdownMenuItem(text = { Text("번역 복사") }, onClick = { menu = false; cm.setPrimaryClip(ClipData.newPlainText("Morago", msg.translated)) })
                DropdownMenuItem(text = { Text("추천 답변 다시 만들기") }, onClick = { menu = false; m.regenerate(msg) })
                DropdownMenuItem(text = { Text("삭제", color = Color.Red) }, onClick = { menu = false; m.delete(msg.id) })
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ReplyRow(r: SmartReply, number: Int, langId: String, meaningLangId: String) {
    val m = SmartTalkModel
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Color.White)
            .combinedClickable(
                onClick = {},
                onLongClick = { if (!m.selecting) m.speakReply(r, langId, slow = true) },
            )
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text("$number.", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = MColors.purple)
        Column(Modifier.weight(1f).padding(start = 8.dp)) {
            // 답변(상대 언어) · 뜻(내 언어) 모두 문장 끝에 웨이브
            WaveText(r.text, speaking = Speaker.speakingId == "r-${r.text}", fontSize = 18.sp,
                onWave = if (m.selecting) null else ({ m.speakReply(r, langId) }))
            if (r.meaning.isNotBlank()) WaveText(r.meaning, speaking = Speaker.speakingId == "m-${r.text}", fontSize = 15.sp,
                color = MColors.secondaryText, onWave = if (m.selecting) null else ({ m.speakMeaning(r, meaningLangId) }))
            if (r.reading.isNotBlank()) Text(r.reading, fontSize = 15.sp, color = MColors.purple.copy(alpha = 0.85f))
        }
    }
}

/** Ex(마이크) / In(영상 등 다른 앱 소리) */
@Composable
private fun SmartSourceToggle(internal: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.padding(start = 10.dp).clip(RoundedCornerShape(50)).background(Color(0xFFE5E5EA)).padding(3.dp)) {
        listOf(false to "Ex", true to "In").forEach { (v, label) ->
            val sel = internal == v
            val fg = if (sel) Color.White else Color(0xFF3A3A3C)
            Row(
                Modifier.clip(RoundedCornerShape(50)).background(if (sel) MColors.purple else Color.Transparent)
                    .clickable(enabled = enabled) { onChange(v) }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(label, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = fg)
                Icon(if (v) Icons.Filled.SpeakerPhone else Icons.AutoMirrored.Filled.VolumeUp, null,
                    tint = fg, modifier = Modifier.padding(start = 2.dp).size(15.dp))
            }
        }
    }
}

/** 영상 소리를 듣는 동안: 안내 + 가져오기·녹음 버튼 (알림에도 같은 버튼이 있음) */
@Composable
private fun ClipPanel() {
    val context = LocalContext.current
    Column(Modifier.widthIn(max = 600.dp).fillMaxWidth().padding(bottom = 10.dp).clip(RoundedCornerShape(14.dp))
        .background(Color.White).padding(12.dp)) {
        Text(
            when {
                ClipGrabber.busy -> "가져오는 중…"
                ClipGrabber.recording -> "● 녹음 중… 끝나면 [■ 녹음 끝]을 누르세요"
                else -> "유튜브·인스타·X 등에서 영상을 보다가 화면 위 [⏪${ClipGrabber.SECONDS}초] 또는 [●] 버튼을 누르세요. (알림에도 같은 버튼이 있어요)"
            },
            fontSize = 13.sp, color = if (ClipGrabber.recording) Color(0xFFFF3B30) else MColors.secondaryText,
        )
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { ClipGrabber.grabRecent(context) }, enabled = !ClipGrabber.busy, modifier = Modifier.weight(1f)) {
                Text("방금 ${ClipGrabber.SECONDS}초 가져오기", fontSize = 13.sp)
            }
            OutlinedButton(onClick = { ClipGrabber.toggleRecording(context) }, enabled = !ClipGrabber.busy) {
                Text(if (ClipGrabber.recording) "■ 녹음 끝" else "● 녹음", fontSize = 13.sp,
                    color = if (ClipGrabber.recording) Color(0xFFFF3B30) else MColors.purple)
            }
        }
    }
}
