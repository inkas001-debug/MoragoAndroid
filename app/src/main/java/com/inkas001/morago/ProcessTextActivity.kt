package com.inkas001.morago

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
        val t = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
        if (t.isEmpty()) {
            Toast.makeText(this, "복사한 글이 없습니다. 채팅에서 글을 '복사'한 뒤 다시 눌러 주세요", Toast.LENGTH_LONG).show()
            finish()
        } else clipText = t
    }

    @Composable
    private fun MorTranslateCard(text: String, editable: Boolean) {
        val context = this
        val my = AppSettings.myLang
        val their = AppSettings.theirLang
        var from by remember { mutableStateOf<Lang?>(null) }
        var to by remember { mutableStateOf<Lang?>(null) }
        var result by remember { mutableStateOf<String?>(null) }
        var failed by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            // 내 언어(한국어)로 쓴 글이면 상대 언어로, 아니면 내 언어로
            val detected = LangDetect.detect(text)
            val f = when {
                detected?.id == my.id || (detected != null && detected.mlKitCode == my.mlKitCode) -> my
                detected != null && detected.id != my.id -> if (detected.mlKitCode == their.mlKitCode) their else detected
                else -> their
            }
            val t = if (f.id == my.id) their else my
            from = f; to = t
            val out = try { TranslationService.translate(text, f, t, 8000) } catch (e: Exception) { null }
            if (out.isNullOrBlank()) failed = true else result = out
        }
        Box(Modifier.fillMaxSize().clickable(onClick = { finish() }, indication = null,
            interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }),
            contentAlignment = Alignment.Center) {
            Column(
                Modifier.padding(24.dp).widthIn(max = 520.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp))
                    .background(Color.White).clickable(enabled = false) {}.padding(20.dp),
            ) {
                Text("Morago 번역" + (if (from != null) " · ${from!!.name} → ${to!!.name}" else ""),
                    fontSize = 13.sp, color = MColors.purple, fontWeight = FontWeight.SemiBold)
                Text(text, fontSize = 14.sp, color = Color(0xFF8E8E93), maxLines = 4,
                    modifier = Modifier.padding(top = 8.dp))
                HorizontalDivider(Modifier.padding(vertical = 10.dp), color = Color(0xFFE5E5EA))
                Box(Modifier.heightIn(min = 40.dp, max = 260.dp).verticalScroll(rememberScrollState())) {
                    when {
                        failed -> Text("번역하지 못했습니다. (언어팩이 없거나 인터넷이 꺼져 있을 수 있어요)", fontSize = 15.sp, color = Color(0xFFFF3B30))
                        result == null -> Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MColors.purple)
                            Text("  번역 중…", fontSize = 15.sp, color = MColors.secondaryText)
                        }
                        else -> Text(result!!, fontSize = 20.sp, color = Color(0xFF1C1C1E))
                    }
                }
                val r = result
                Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { finish() }) { Text("닫기", color = MColors.secondaryText) }
                    if (r != null) {
                        TextButton(onClick = {
                            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                                .setPrimaryClip(ClipData.newPlainText("Morago", r))
                            Toast.makeText(context, "복사했습니다", Toast.LENGTH_SHORT).show(); finish()
                        }) { Text("복사", color = MColors.purple) }
                        if (!editable) {
                            TextButton(onClick = {
                                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                                    .putExtra(Intent.EXTRA_TEXT, r), "보내기"))
                                finish()
                            }) { Text("보내기", color = MColors.purple) }
                        }
                        // 받은 메시지는 Morago 에 카드로 넣어 답변 추천까지
                        if (!editable && from?.id != my.id) {
                            TextButton(onClick = {
                                startActivity(Intent(context, MainActivity::class.java).putExtra("importText", text)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                                finish()
                            }) { Text("답변 추천", color = MColors.purple, fontWeight = FontWeight.SemiBold) }
                        }
                        // 내가 쓰는 입력칸이면 그 자리에 번역으로 바꿔 넣기
                        if (editable) {
                            Button(onClick = {
                                setResult(RESULT_OK, Intent().putExtra(Intent.EXTRA_PROCESS_TEXT, r))
                                finish()
                            }, colors = ButtonDefaults.buttonColors(containerColor = MColors.purple)) { Text("바꿔 넣기") }
                        }
                    }
                }
            }
        }
    }
}
