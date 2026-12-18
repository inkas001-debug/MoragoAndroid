package com.inkas001.morago.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.RadioButtonUnchecked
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

/** 처음 설정: 오프라인으로 쓸 언어 데이터 (번역 언어팩 · 기기 안 음성인식 · Vosk) 내려받기 */
object SetupModel {
    val selected = mutableStateListOf("ko", "en", "ja")
    var withVosk by mutableStateOf(true)
    var running by mutableStateOf(false); private set
    var finished by mutableStateOf(false)
    /** 언어별 진행 상태 문구 */
    val status = mutableStateMapOf<String, String>()

    fun estimateMb(): Int = selected.sumOf { id ->
        val l = Lang.find(id)
        (if (id == "en") 0 else 30) + (if (withVosk) (VoskModels.sizesMb[l.id] ?: 0) else 0)
    }

    fun start(context: Context) {
        if (running) return
        running = true; finished = false
        appScope.launch {
            for (id in selected.toList()) {
                val l = Lang.find(id)
                status[id] = "번역 언어팩 받는 중…"
                val tr = MlTranslate.downloadLanguage(l)
                status[id] = "음성인식(기기 안) 확인 중…"
                val ml = MlKitSpeech.ensure(l, download = true) { bytes -> status[id] = "음성인식(기기 안) 받는 중… ${bytes / 1_000_000}MB" }
                var vosk = VoskModels.isInstalled(context, l)
                if (withVosk && !vosk && VoskModels.supported(l)) {
                    vosk = VoskModels.download(context, l) { p -> status[id] = "예비 음성인식(Vosk) 받는 중… ${(p * 100).toInt()}%" }
                }
                status[id] = listOf(
                    "번역 " + if (tr) "✓" else "✗",
                    "기기 안 인식 " + if (ml) "✓" else "지원 안 함",
                    "Vosk " + when { vosk -> "✓"; !VoskModels.supported(l) -> "지원 안 함"; !withVosk -> "건너뜀"; else -> "✗" },
                ).joinToString(" · ")
            }
            running = false; finished = true
            AppSettings.markSetupDone()
        }
    }
}

@Composable
fun SetupScreen(onDone: () -> Unit) {
    val context = LocalContext.current
    val m = SetupModel
    LaunchedEffect(Unit) {
        // 다시 들어오면 [내려받기] 버튼부터
        if (!m.running) m.finished = false
        // 이미 받아 둔 언어 표시
        for (l in Lang.all) {
            val parts = mutableListOf<String>()
            if (l.id != "en" && MlTranslate.isLanguageReady(l)) parts.add("번역 ✓")
            if (VoskModels.isInstalled(context, l)) parts.add("Vosk ✓")
            if (parts.isNotEmpty() && m.status[l.id] == null) m.status[l.id] = "받아 둠: " + parts.joinToString(" · ")
        }
    }
    Column(Modifier.fillMaxSize().background(MColors.page)) {
        TopBar("오프라인 언어 데이터", onBack = { if (!m.running) { AppSettings.markSetupDone(); onDone() } })
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(Modifier.widthIn(max = 720.dp).fillMaxSize(), contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Text("인터넷 없이도 통역하려면 쓸 언어의 데이터를 한 번 받아 두세요.", fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Text("• 번역 언어팩: 글자를 번역 (언어당 약 30MB)\n• 기기 안 음성인식(ML Kit): 정확한 오프라인 듣기 (기기에 따라 지원)\n• 예비 음성인식(Vosk): 절대 멈추지 않는 오프라인 듣기 (언어당 약 40~80MB)\n\n와이파이에서 받는 것을 권장합니다.",
                        fontSize = 13.sp, color = MColors.secondaryText, modifier = Modifier.padding(top = 6.dp, bottom = 6.dp))
                }
                items(Lang.all, key = { it.id }) { l ->
                    val on = l.id in m.selected
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color.White)
                            .clickable(enabled = !m.running) {
                                if (on) m.selected.remove(l.id) else m.selected.add(l.id)
                                m.finished = false   // 언어를 고치면 다시 [내려받기] 버튼으로
                            }
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(if (on) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked, null,
                            tint = if (on) MColors.purple else MColors.secondaryText)
                        Column(Modifier.padding(start = 10.dp).weight(1f)) {
                            Text(l.name, fontSize = 15.sp)
                            m.status[l.id]?.let { Text(it, fontSize = 12.sp, color = MColors.secondaryText) }
                        }
                    }
                }
                item {
                    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("예비 음성인식(Vosk)도 받기", fontSize = 15.sp, modifier = Modifier.weight(1f))
                        Switch(checked = m.withVosk, onCheckedChange = { m.withVosk = it; m.finished = false }, enabled = !m.running)
                    }
                }
            }
        }
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (m.running) {
                LinearProgressIndicator(Modifier.fillMaxWidth().widthIn(max = 600.dp))
                Text("받는 중입니다. 화면을 켜 둔 채로 기다려 주세요.", fontSize = 12.sp, color = MColors.secondaryText, modifier = Modifier.padding(top = 6.dp))
            } else if (m.finished) {
                Button(onClick = onDone, modifier = Modifier.fillMaxWidth().widthIn(max = 600.dp).height(50.dp)) { Text("완료") }
            } else {
                Button(onClick = { m.start(context) }, enabled = m.selected.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth().widthIn(max = 600.dp).height(50.dp)) {
                    Text("내려받기 시작 (약 ${m.estimateMb()}MB)")
                }
                TextButton(onClick = { AppSettings.markSetupDone(); onDone() }) { Text("나중에 하기", color = MColors.secondaryText) }
            }
        }
    }
}
