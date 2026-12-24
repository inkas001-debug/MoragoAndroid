package com.inkas001.morago

import kotlinx.coroutines.launch
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.inkas001.morago.core.*
import com.inkas001.morago.ui.MColors

/**
 * 다른 앱(카톡·왓츠앱 등)에서 글을 선택 → 'Morago 번역', 또는 공유하기 → Morago.
 * - 받은 메시지(읽기 전용): 번역을 보여 주고, Morago 에 카드로 넣기(답변 추천)·복사·보내기
 * - 내가 쓰는 입력칸(고칠 수 있는 글): 번역해서 그 자리에 '바꿔 넣기'
 */
class ProcessTextActivity : ComponentActivity() {
    /** 빠른 설정 타일·알림에서: 복사해 둔 글을 번역 */
    companion object { const val ACTION_CLIPBOARD = "com.inkas001.morago.CLIPBOARD" }

    private var clipText by mutableStateOf<String?>(null)
    private var fromClipboard = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            AppSettings.init(this)
            TranslationMemory.init(this)
            fromClipboard = intent?.action == ACTION_CLIPBOARD
            val text = (intent?.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)
                ?: intent?.getCharSequenceExtra(Intent.EXTRA_TEXT))?.toString()?.trim().orEmpty()
            val editable = intent?.action == Intent.ACTION_PROCESS_TEXT &&
                !intent.getBooleanExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, false)
            if (!fromClipboard && text.isEmpty()) {
                Toast.makeText(this, "가져온 글이 없습니다. 복사한 뒤 Morago를 열어 주세요", Toast.LENGTH_LONG).show()
                finish(); return
            }
            if (!fromClipboard) clipText = text
            setContent {
                val t = clipText
                if (t != null) MorTranslateCard(t, editable)
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Morago 번역 오류: ${e.message}", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    // 클립보드는 창이 앞에 나와 포커스를 받은 뒤에만 읽을 수 있음 (안드로이드 10+)
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || !fromClipboard || clipText != null) return
        val clip = (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
        val t = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()?.trim()
            ?.takeIf { it.isNotEmpty() } ?: intent?.getStringExtra("fallback")?.trim().orEmpty()
        if (t.isEmpty()) {
            Toast.makeText(this, "복사한 글이 없습니다. 채팅에서 글을 '복사'한 뒤 다시 눌러 주세요", Toast.LENGTH_LONG).show()
            finish()
        } else {
            // 답장 번역 버튼이 켜져 있으면: 이 창을 닫고 채팅 앱 위에 바로 팝업 (고르면 채팅 입력칸에 바로)
            val svc = ReplyButtonService.instance
            if (svc != null) { finish(); window.decorView.postDelayed({ svc.showPopup(t) }, 250) }
            else clipText = t
        }
    }

    @Composable
    private fun MorTranslateCard(text: String, editable: Boolean) {
        val context = this
        val my = ChatAssist.mine()          // 한국어 쪽
        val foreign = ChatAssist.replyTarget()  // 외국어 쪽 (팝업에서 바꾼 언어를 기억)
        var from by remember { mutableStateOf<Lang?>(null) }
        var to by remember { mutableStateOf<Lang?>(null) }
        var result by remember { mutableStateOf<String?>(null) }
        var failed by remember { mutableStateOf(false) }
        var replies by remember { mutableStateOf<List<SmartReply>>(emptyList()) }
        var repliesBusy by remember { mutableStateOf(false) }
        var options by remember { mutableStateOf<List<ChatAssist.Option>>(emptyList()) }
        var round by remember { mutableIntStateOf(0) }   // 언어를 바꾸면 다시 번역
        LaunchedEffect(round) {
            result = null; failed = false; replies = emptyList(); options = emptyList()
            if (from == null) {
                // 짐작하지 않음: 받은 글(읽기 전용·복사)은 왼쪽 → 오른쪽, 내가 쓰는 입력칸은 오른쪽 → 왼쪽
                // 받은 글은 외국어 → 한국어, 내가 쓰는 입력칸은 한국어 → 외국어
                from = if (editable) my else foreign
                to = if (editable) foreign else my
            }
            val f = from!!; val t = to!!
            val mine = f.id == my.id
            val out = try {
                if (mine) ChatAssist.translateReply(text, t)   // 내 답장: 채팅 말투로
                else TranslationService.translate(text, f, t, 8000)
            } catch (e: Exception) { null }
            if (out.isNullOrBlank()) { failed = true; return@LaunchedEffect }
            result = out
            if (!mine) {
                // 받은 메시지: 기억 + 추천 답변 (기본 답변 → AI 답변)
                ChatAssist.recordIncoming(text, f)
                // 답변은 이 글의 언어(왼쪽)로, 뜻은 오른쪽 언어로
                replies = PhraseBank.replies(text, f).take(4)
                if (TranslationService.activeAIEngine != null) {
                    repliesBusy = true
                    try { ReplySuggester.suggest(text, emptyList(), f, t).takeIf { it.isNotEmpty() }?.let { replies = it } } catch (_: Exception) {}
                    repliesBusy = false
                }
            } else if (TranslationService.activeAIEngine != null) {
                // 내 답장: 다른 표현도 2~3가지
                options = try { ChatAssist.replyOptions(text, t).filter { it.text != out }.take(2) } catch (e: Exception) { emptyList() }
            }
        }
        fun copy(t: String) {
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Morago", t))
            Toast.makeText(context, "복사했습니다 · 채팅 입력칸에 붙여넣기 하세요", Toast.LENGTH_SHORT).show()
        }
        Box(Modifier.fillMaxSize().clickable(onClick = { finish() }, indication = null,
            interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }),
            contentAlignment = Alignment.Center) {
            Column(
                Modifier.padding(20.dp).widthIn(max = 560.dp).fillMaxWidth().heightIn(max = 640.dp).clip(RoundedCornerShape(20.dp))
                    .background(Color.White).clickable(enabled = false) {}.padding(18.dp),
            ) {
                // 언어: 눌러서 바꾸기
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Morago 번역  ", fontSize = 13.sp, color = MColors.purple, fontWeight = FontWeight.SemiBold)
                    LangPick(from) { from = it; if (!editable) ChatAssist.setReplyTarget(it); round++ }
                    Text(" → ", fontSize = 13.sp, color = MColors.secondaryText)
                    LangPick(to) { to = it; if (editable) ChatAssist.setReplyTarget(it); round++ }
                }
                Text(text, fontSize = 14.sp, color = Color(0xFF8E8E93), maxLines = 3, modifier = Modifier.padding(top = 8.dp))
                HorizontalDivider(Modifier.padding(vertical = 10.dp), color = Color(0xFFE5E5EA))
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    when {
                        failed -> Text("번역하지 못했습니다. (언어팩이 없거나 인터넷이 꺼져 있을 수 있어요)", fontSize = 15.sp, color = Color(0xFFFF3B30))
                        result == null -> Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MColors.purple)
                            Text("  번역 중…", fontSize = 15.sp, color = MColors.secondaryText)
                        }
                        else -> Text(result!!, fontSize = 20.sp, color = Color(0xFF1C1C1E))
                    }
                    // 내 답장: 다른 표현
                    options.forEach { o ->
                        OptionRow(o.style, o.text, o.meaning, editable, onCopy = { ChatAssist.remember(text, o.text); insertToChat(o.text) },
                            onReplace = { ChatAssist.remember(text, o.text); setResult(RESULT_OK, Intent().putExtra(Intent.EXTRA_PROCESS_TEXT, o.text)); finish() })
                    }
                    // 받은 메시지: 추천 답변 + 복사
                    if (replies.isNotEmpty() || repliesBusy) {
                        Text("💬 답변 추천" + if (repliesBusy) "  ✨AI 답변 만드는 중…" else "", fontSize = 13.sp, color = MColors.purple,
                            fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
                        replies.forEach { r ->
                            OptionRow(null, r.text, listOf(r.meaning, r.reading).filter { it.isNotBlank() }.joinToString(" · "), false,
                                onCopy = { insertToChat(r.text) }, onReplace = {})
                        }
                    }
                }
                // 한국어로 답장 쓰기 → 외국어로 번역해서 채팅 입력칸에 바로 넣기
                if (!editable) {
                    var mineText by remember { mutableStateOf("") }
                    var sending by remember { mutableStateOf(false) }
                    val scope = rememberCoroutineScope()
                    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = mineText, onValueChange = { mineText = it },
                            placeholder = { Text("${to?.name ?: ChatAssist.mine().name}로 답장 쓰기", fontSize = 14.sp) },
                            modifier = Modifier.weight(1f), maxLines = 3, textStyle = androidx.compose.ui.text.TextStyle(fontSize = 15.sp),
                        )
                        Button(
                            onClick = {
                                val src = mineText.trim(); if (src.isEmpty()) return@Button
                                sending = true
                                scope.launch {
                                    val target = from ?: ChatAssist.replyTarget()   // 팝업 왼쪽 언어로
                                    val out = try { ChatAssist.translateReply(src, target) } catch (e: Exception) { null }
                                    sending = false
                                    if (out.isNullOrBlank()) Toast.makeText(context, "번역하지 못했습니다", Toast.LENGTH_SHORT).show()
                                    else insertToChat(out)
                                }
                            },
                            enabled = !sending && mineText.isNotBlank(),
                            modifier = Modifier.padding(start = 8.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = MColors.purple),
                        ) { Text(if (sending) "…" else "${(from ?: ChatAssist.replyTarget()).name}로 넣기", fontSize = 13.sp) }
                    }
                }
                val r = result
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { finish() }) { Text("닫기", color = MColors.secondaryText) }
                    if (r != null) {
                        TextButton(onClick = { insertToChat(r) }) { Text("번역 넣기", color = MColors.purple) }
                        if (editable) Button(onClick = {
                            setResult(RESULT_OK, Intent().putExtra(Intent.EXTRA_PROCESS_TEXT, r)); finish()
                        }, colors = ButtonDefaults.buttonColors(containerColor = MColors.purple)) { Text("바꿔 넣기") }
                    }
                }
            }
        }
    }

    /**
     * 고른 문장을 채팅 입력칸에 바로 넣기.
     * 답장 번역 버튼(접근성)이 켜져 있으면 창을 닫고 채팅 앱 입력칸에 직접 넣고,
     * 아니면 복사해 두고 붙여넣기 안내.
     */
    private fun insertToChat(t: String) {
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Morago", t))
        val svc = ReplyButtonService.instance
        finish()
        if (svc != null) svc.insertLater(t)
        else Toast.makeText(this, "복사했습니다 · 입력칸을 길게 눌러 붙여넣기 하세요\n(접근성에서 'Morago 채팅 도우미'를 켜면 바로 들어갑니다)", Toast.LENGTH_LONG).show()
    }

    /** 언어 고르기 (누르면 목록) */
    @Composable
    private fun LangPick(lang: Lang?, onPick: (Lang) -> Unit) {
        var open by remember { mutableStateOf(false) }
        Box {
            Text((lang?.name ?: "…") + " ▾", fontSize = 13.sp, color = Color(0xFF1C1C1E), fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(Color(0xFFF2F2F7)).clickable { open = true }
                    .padding(horizontal = 8.dp, vertical = 4.dp))
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                Lang.all.forEach { l -> DropdownMenuItem(text = { Text(l.name) }, onClick = { open = false; onPick(l) }) }
            }
        }
    }

    /** 답장 후보 한 줄: 문장 · 뜻 · [복사] (고칠 수 있는 입력칸이면 [넣기]) */
    @Composable
    private fun OptionRow(style: String?, text: String, sub: String, editable: Boolean, onCopy: () -> Unit, onReplace: () -> Unit) {
        Row(Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFFF5F3FF))
            .clickable { if (editable) onReplace() else onCopy() }
            .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                if (style != null) Text(style, fontSize = 11.sp, color = MColors.purple)
                Text(text, fontSize = 16.sp, color = Color(0xFF1C1C1E))
                if (sub.isNotBlank()) Text(sub, fontSize = 12.sp, color = MColors.secondaryText)
            }
            Text("넣기", color = MColors.purple, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 12.dp))
        }
    }
}
