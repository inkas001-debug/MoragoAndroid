package com.inkas001.morago.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.inkas001.morago.core.AppSettings
import com.inkas001.morago.core.ChatApp
import com.inkas001.morago.core.Engine
import com.inkas001.morago.core.Lang
import com.inkas001.morago.core.MicMode
import com.inkas001.morago.core.Speaker

@Composable
fun SettingsScreen(onBack: () -> Unit, openSetup: () -> Unit = {}) {
    val s = AppSettings
    Column(Modifier.fillMaxSize().background(MColors.page)) {
        TopBar(title = "설정", onBack = { Speaker.stop(); onBack() })
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                item { AiSection() }
                item { VoiceSection() }
                item {
                    Section("오프라인 데이터") {
                        Row(Modifier.fillMaxWidth().clickable { openSetup() }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("언어 데이터 관리", fontSize = 15.sp)
                                Text("번역 언어팩 · 기기 안 음성인식 · Vosk 내려받기", fontSize = 12.sp, color = MColors.secondaryText)
                            }
                            Icon(Icons.Filled.ArrowDropDown, null, tint = MColors.purple)
                        }
                    }
                }
                item {
                    Section("듣기") {
                        PickerRow("동시통역 음성인식", s.speechEngine.title, com.inkas001.morago.core.SpeechEngine.entries.map { it.title }) { i ->
                            s.updateSpeechEngine(com.inkas001.morago.core.SpeechEngine.entries[i])
                        }
                        Divider()
                        PickerRow("마이크", s.micMode.title, MicMode.entries.map { it.title }) { i ->
                            s.updateMicMode(MicMode.entries[i])
                        }
                        Divider()
                        ToggleRow("읽어 주는 동안 듣기 멈춤", "스피커로 들을 때 번역 음성이 다시 마이크로 들어가지 않게 합니다.",
                            s.pauseWhileSpeaking) { s.updatePauseWhileSpeaking(it) }
                        Divider()
                        ToggleRow("긴 문장 빨리 나누기 (영어)", "and·but·쉼표 같은 안전한 곳에서 먼저 번역합니다.",
                            s.smartSplit) { s.updateSmartSplit(it) }
                    }
                }
                item {
                    Section("My AI 앱") {
                        PickerRow("열어 줄 앱", s.chatApp.title, ChatApp.entries.map { it.title }) { i ->
                            s.updateChatApp(ChatApp.entries[i])
                        }
                        Text("메인 화면의 My AI 카드를 누르면 이 앱이 열립니다. 앱이 없으면 웹으로 엽니다.",
                            fontSize = 12.sp, color = MColors.secondaryText, modifier = Modifier.padding(top = 6.dp))
                    }
                }
                item { VersionSection() }
                item { Spacer(Modifier.navigationBarsPadding()) }
            }
        }
    }
}

@Composable
private fun AiSection() {
    val s = AppSettings
    val context = LocalContext.current
    val engine = s.refineEngine
    // 키가 저장되면 다시 그리기
    @Suppress("UNUSED_VARIABLE") val v = s.keyVersion
    var keyText by remember(engine) { mutableStateOf(s.apiKey(engine)) }
    Section("AI 번역") {
        ToggleRow("AI로 번역 다듬기", "구글 번역을 먼저 보여 주고, AI 번역이 오면 바꿉니다. (유료 API 키 필요)",
            s.aiRefine) { on ->
            if (on && !s.hasKey(engine)) {
                Toast.makeText(context, "먼저 ${engine.title} API 키를 저장해 주세요", Toast.LENGTH_SHORT).show()
            } else {
                s.updateAiRefine(on)
            }
        }
        Divider()
        ToggleRow("AI는 Smart Talk 추천 답변에만 사용", "켜면 동시통역·대화·사진 번역은 무료 구글 기기 번역만 씁니다. (무료 한도 절약)",
            s.aiRepliesOnly) { s.updateAiRepliesOnly(it) }
        Divider()
        PickerRow("AI 엔진", engine.title, Engine.entries.map { it.title }) { i -> s.updateRefineEngine(Engine.entries[i]) }
        Divider()
        Column(Modifier.padding(vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${engine.title} API 키", fontSize = 15.sp)
                Spacer(Modifier.weight(1f))
                if (s.hasKey(engine)) {
                    Icon(Icons.Filled.Check, contentDescription = null, tint = MColors.purple)
                    Text("저장됨", fontSize = 12.sp, color = MColors.purple)
                }
            }
            OutlinedTextField(
                value = keyText,
                onValueChange = { keyText = it },
                singleLine = true,
                placeholder = { Text("키를 붙여 넣으세요", fontSize = 14.sp) },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            )
            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { s.setApiKey(engine, keyText) }) { Text("저장") }
                OutlinedButton(onClick = {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(engine.keyUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }) { Text("키 발급 사이트") }
            }
            Text("키는 이 태블릿 안에만 암호화해서 저장됩니다.", fontSize = 12.sp, color = MColors.secondaryText,
                modifier = Modifier.padding(top = 6.dp))
        }
        Divider()
        val limits = listOf(0, 20_000, 50_000, 100_000, 300_000)
        PickerRow(
            "하루 사용 한도",
            limitLabel(s.aiDailyLimit),
            limits.map { limitLabel(it) },
        ) { i -> s.updateAiDailyLimit(limits[i]) }
        Text("오늘 사용: %,d자 · 전체: %,d자".format(com.inkas001.morago.core.AIUsage.todayChars(), com.inkas001.morago.core.AIUsage.totalChars()),
            fontSize = 12.sp, color = MColors.secondaryText, modifier = Modifier.padding(bottom = 6.dp))
    }
}

private fun limitLabel(v: Int) = if (v == 0) "제한 없음" else "%,d자".format(v)

@Composable
private fun VoiceSection() {
    val s = AppSettings
    val lang = Lang.find(s.voiceLangId)
    val voices = remember(lang.id, Speaker.ready) { Speaker.voices(lang) }
    var chosen by remember(lang.id) { mutableStateOf(s.voiceName(lang.id)) }
    Section("번역 음성") {
        PickerRow("언어", lang.name, Lang.all.map { it.name }) { i -> s.updateVoiceLang(Lang.all[i].id) }
        Divider()
        val currentIndex = voices.indexOfFirst { it.name == chosen }
        val labels = listOf("자동 (가장 좋은 목소리)") + voices.mapIndexed { i, v -> Speaker.voiceLabel(v, i) }
        PickerRow(
            "목소리",
            if (currentIndex >= 0) Speaker.voiceLabel(voices[currentIndex], currentIndex) else labels[0],
            labels,
        ) { i ->
            val name = if (i == 0) null else voices[i - 1].name
            chosen = name
            s.setVoiceName(lang.id, name)
        }
        if (voices.isEmpty()) {
            Text("이 언어 목소리가 없습니다. 태블릿 설정 → 일반 → 텍스트 음성 변환 → Google 음성 데이터를 내려받으세요.",
                fontSize = 12.sp, color = MColors.secondaryText)
        }
        Divider()
        SliderRow("속도", s.speechRate, 0.5f..1.6f) { s.updateSpeechRate(it) }
        SliderRow("높낮이", s.speechPitch, 0.6f..1.5f) { s.updateSpeechPitch(it) }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = { Speaker.speak(Speaker.sample(lang), lang) }) { Text("▶ 들어보기") }
        }
    }
}

@Composable
private fun VersionSection() {
    val context = LocalContext.current
    val info = remember {
        try { context.packageManager.getPackageInfo(context.packageName, 0) } catch (e: Exception) { null }
    }
    Section("앱 버전") {
        Row {
            Text("Morago", fontSize = 15.sp)
            Spacer(Modifier.weight(1f))
            @Suppress("DEPRECATION")
            Text("${info?.versionName ?: "-"} (빌드 ${info?.versionCode ?: "-"})", fontSize = 15.sp, color = MColors.secondaryText)
        }
    }
}

// MARK: 공통 부품

@Composable
fun Section(title: String, content: @Composable () -> Unit) {
    Column {
        Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MColors.secondaryText,
            modifier = Modifier.padding(start = 6.dp, bottom = 6.dp))
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(MColors.card)
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) { content() }
    }
}

@Composable
private fun Divider() = HorizontalDivider(color = MColors.page)

@Composable
private fun ToggleRow(title: String, detail: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp)
            if (detail != null) Text(detail, fontSize = 12.sp, color = MColors.secondaryText)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun PickerRow(title: String, value: String, options: List<String>, onPick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clickable { open = true }.padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, fontSize = 15.sp)
        Spacer(Modifier.weight(1f))
        Box {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(value, fontSize = 14.sp, color = MColors.purple, maxLines = 1)
                Icon(Icons.Filled.ArrowDropDown, contentDescription = null, tint = MColors.purple)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                options.forEachIndexed { i, label ->
                    DropdownMenuItem(text = { Text(label) }, onClick = { open = false; onPick(i) })
                }
            }
        }
    }
}

@Composable
private fun SliderRow(title: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Column(Modifier.padding(top = 6.dp)) {
        Row {
            Text(title, fontSize = 15.sp)
            Spacer(Modifier.weight(1f))
            Text("%.2f".format(value), fontSize = 13.sp, color = MColors.secondaryText)
        }
        Slider(value = value, onValueChange = onChange, valueRange = range)
    }
}
