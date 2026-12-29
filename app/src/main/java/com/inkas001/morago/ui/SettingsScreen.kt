package com.inkas001.morago.ui

import androidx.compose.runtime.DisposableEffect
import kotlinx.coroutines.launch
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
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.size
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
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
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
                        ToggleRow("다 듣고 번역 (동시통역)", "말이 멈출 때까지 듣고 한 문장씩 번역합니다. 더 자연스럽지만 조금 늦습니다.",
                            s.waitFull) { s.updateWaitFull(it) }
                    }
                }
                item { OtherAppsSection() }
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
        ToggleRow("AI 사용", "켜면 번역과 추천 답변에 AI를 씁니다. 끄면 기기 번역과 기본 답변만 씁니다. (API 키 필요)",
            s.aiRefine) { on ->
            if (on && !s.hasKey(engine)) {
                Toast.makeText(context, "먼저 ${engine.title} API 키를 저장해 주세요", Toast.LENGTH_SHORT).show()
            } else {
                s.updateAiRefine(on)
            }
        }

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
            var testResult by remember { mutableStateOf<String?>(null) }
            var testing by remember { mutableStateOf(false) }
            OutlinedButton(onClick = {
                testing = true; testResult = null
                com.inkas001.morago.ui.appScope.launch {
                    testResult = com.inkas001.morago.core.TranslationService.testAI(); testing = false
                }
            }, enabled = !testing, modifier = Modifier.padding(top = 8.dp)) { Text(if (testing) "시험 중…" else "AI 연결 시험") }
            testResult?.let {
                Text(it, fontSize = 13.sp, color = if (it.startsWith("✓")) MColors.purple else Color(0xFFFF3B30),
                    modifier = Modifier.padding(top = 6.dp))
            }
        }
        Divider()
        val limits = listOf(0, 20_000, 50_000, 100_000, 300_000)
        PickerRow(
            "하루 사용 한도",
            limitLabel(s.aiDailyLimit),
            limits.map { limitLabel(it) },
        ) { i -> s.updateAiDailyLimit(limits[i]) }
        Divider()
        Column(Modifier.padding(vertical = 8.dp)) {
            Text("저장된 AI 번역", fontSize = 15.sp)
            Text("문장 %,d개 · 이름·용어 %,d개 — 같은(비슷한) 문장은 저장된 번역을 먼저 씁니다. 오프라인에서도 쓰입니다."
                .format(com.inkas001.morago.core.TranslationMemory.sentenceCount, com.inkas001.morago.core.TranslationMemory.termCount),
                fontSize = 12.sp, color = MColors.secondaryText, modifier = Modifier.padding(top = 2.dp))
            OutlinedButton(onClick = {
                com.inkas001.morago.core.TranslationMemory.clearAll()
                Toast.makeText(context, "저장된 AI 번역을 모두 지웠습니다", Toast.LENGTH_SHORT).show()
            }, modifier = Modifier.padding(top = 6.dp)) { Text("모두 지우기") }
        }
        Divider()
        Text("오늘 사용: %,d자 · 전체: %,d자".format(com.inkas001.morago.core.AIUsage.todayChars(), com.inkas001.morago.core.AIUsage.totalChars()),
            fontSize = 12.sp, color = MColors.secondaryText, modifier = Modifier.padding(bottom = 6.dp))
    }
}

private fun limitLabel(v: Int) = if (v == 0) "제한 없음" else "%,d자".format(v)

@Composable
private fun VoiceSection() {
    val s = AppSettings
    val lang = Lang.find(s.voiceLangId)
    val engines = remember(Speaker.ready) { Speaker.engines() }
    val voices = remember(lang.id, Speaker.ready, s.ttsEngine) { Speaker.voices(lang) }
    var chosen by remember(lang.id, s.ttsEngine) { mutableStateOf(s.voiceName(lang.id)) }
    var filter by remember { mutableStateOf("전체") }
    // 읽어 주는 목소리: 폰 음성 / AI 음성 중 하나 (하나의 묶음으로)
    val ctx = LocalContext.current
    Section("읽어 주는 목소리") {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp).clip(RoundedCornerShape(50)).background(MColors.page).padding(3.dp)) {
            listOf(false to "폰 음성 (무료·오프라인)", true to "AI 음성 (자연스러움)").forEach { (ai, label) ->
                val sel = s.aiVoice == ai
                Text(label, fontSize = 13.sp, fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                    color = if (sel) Color.White else MColors.purple, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.weight(1f).clip(RoundedCornerShape(50)).background(if (sel) MColors.purple else Color.Transparent)
                        .clickable {
                            if (ai && com.inkas001.morago.core.AiVoice.ttsEngines.none { s.hasKey(it) })
                                Toast.makeText(ctx, "AI 음성은 Gemini·DeepSeek·ChatGPT 중 하나의 키가 필요합니다 (Claude는 음성이 없어요)", Toast.LENGTH_LONG).show()
                            else s.updateAiVoice(ai)
                        }.padding(vertical = 9.dp))
            }
        }
        if (s.aiVoice) {
            val cur = com.inkas001.morago.core.AiVoice.currentEngine
            Text("지금 고른 번역 AI의 목소리로 읽습니다" + (cur?.let { " · 지금: ${it.title} 음성" } ?: "") +
                ". 음성이 없는 AI(Claude)이거나 한도·오류가 나면 키가 있는 다른 AI 음성, 그다음 폰 음성으로 읽습니다.",
                fontSize = 12.sp, color = MColors.secondaryText)
            Divider()
            if (cur != null) {
                val names = com.inkas001.morago.core.AiVoice.voicesFor(cur)
                val v = s.voiceFor(cur)
                PickerRow("목소리 (${cur.title})", names.firstOrNull { it.first == v }?.let { "${it.first} (${it.second})" } ?: v,
                    names.map { "${it.first} (${it.second})" }) { i -> s.updateVoiceFor(cur, names[i].first) }
            }
            Divider()
            ToggleRow("동시통역에도 AI 음성", "실시간 통역도 AI 목소리로 읽습니다. 문장마다 늦어져 밀릴 수 있어요. 끄면 동시통역은 폰 음성.",
                s.aiVoiceLive) { s.updateAiVoiceLive(it) }
            Divider()
            var test by remember { mutableStateOf<String?>(null) }
            var testing by remember { mutableStateOf(false) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = {
                    testing = true; test = null
                    com.inkas001.morago.ui.appScope.launch {
                        val t0 = System.currentTimeMillis()
                        val a = com.inkas001.morago.core.AiVoice.synth(Speaker.sample(s.myLang) + " " + System.currentTimeMillis() % 10)
                        val ms = System.currentTimeMillis() - t0
                        testing = false
                        test = if (a == null) "✗ " + (com.inkas001.morago.core.AiVoice.lastError ?: "응답 없음")
                        else {
                            Speaker.speak(Speaker.sample(s.myLang), s.myLang, id = "ai-sample")
                            com.inkas001.morago.core.AiVoice.lastEngine.let { e ->
                                "✓ %.1f초 · %s · %s".format(ms / 1000f, e?.title ?: "", e?.let { s.voiceFor(it) } ?: "") }
                        }
                    }
                }, enabled = !testing) { Text(if (testing) "시험 중…" else "들어보기 · 연결 시험") }
            }
            test?.let { Text(it, fontSize = 12.sp, color = if (it.startsWith("✓")) MColors.purple else Color(0xFFFF3B30), modifier = Modifier.padding(top = 4.dp)) }
            Divider()
            SliderRow("속도", s.speechRate, 0.5f..1.6f) { s.updateSpeechRate(it) }
        }
    }
    if (s.aiVoice) {
        // AI 음성일 때도 폰 음성은 대신 읽을 때 쓰이므로 접어서 둠
        var showPhone by remember { mutableStateOf(false) }
        TextButton(onClick = { showPhone = !showPhone }) {
            Text(if (showPhone) "폰 음성 설정 접기 ▴" else "폰 음성 설정 (대신 읽을 때·동시통역) ▾", color = MColors.secondaryText, fontSize = 13.sp)
        }
        if (!showPhone) return
    }
    Section(if (s.aiVoice) "폰 음성" else "폰 음성 설정") {
        if (engines.size > 1) {
            val names = listOf("폰 기본") + engines.map { it.label }
            val current = engines.firstOrNull { it.name == s.ttsEngine }?.label ?: "폰 기본"
            PickerRow("음성 엔진", current, names) { i ->
                val pkg = if (i == 0) null else engines[i - 1].name
                s.updateTtsEngine(pkg)
                Speaker.switchEngine(pkg)
            }
            Divider()
        }
        PickerRow("언어", lang.name, Lang.all.map { it.name }) { i -> s.updateVoiceLang(Lang.all[i].id) }
        Divider()
        // 남성 / 여성 거르기
        Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("전체", "남성", "여성").forEach { f ->
                val sel = filter == f
                Text(f, fontSize = 13.sp, color = if (sel) Color.White else MColors.purple,
                    modifier = Modifier.clip(RoundedCornerShape(50)).background(if (sel) MColors.purple else MColors.page)
                        .clickable { filter = f }.padding(horizontal = 14.dp, vertical = 6.dp))
            }
        }
        // 자동
        VoiceRow("자동 (가장 좋은 목소리)", selected = chosen == null, onSelect = { chosen = null; s.setVoiceName(lang.id, null) }, onPlay = {
            Speaker.speak(Speaker.sample(lang), lang)
        })
        voices.forEachIndexed { i, v ->
            val g = Speaker.gender(v)
            if (filter == "전체" || g == filter) {
                VoiceRow(Speaker.voiceLabel(v, i), selected = chosen == v.name,
                    onSelect = { chosen = v.name; s.setVoiceName(lang.id, v.name) },
                    onPlay = { Speaker.preview(v, lang) })
            }
        }
        if (voices.isEmpty()) {
            Text("이 언어 목소리가 없습니다. 폰 설정 → 일반 → 텍스트 음성 변환에서 음성 데이터를 내려받으세요.",
                fontSize = 12.sp, color = MColors.secondaryText)
        } else if (filter != "전체" && voices.none { Speaker.gender(it) == filter }) {
            Text("이름으로 성별을 알 수 있는 $filter 목소리가 없습니다. '전체'에서 ▶로 들어보고 고르세요.",
                fontSize = 12.sp, color = MColors.secondaryText)
        }
        Text("성별은 목소리 이름으로 짐작한 것이라 일부 틀릴 수 있습니다. ▶로 들어보고 고르세요.",
            fontSize = 11.sp, color = MColors.secondaryText, modifier = Modifier.padding(top = 4.dp))
        Divider()
        SliderRow("속도", s.speechRate, 0.5f..1.6f) { s.updateSpeechRate(it) }
    }
}

@Composable
private fun VoiceRow(label: String, selected: Boolean, onSelect: () -> Unit, onPlay: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onSelect).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(if (selected) Icons.Filled.Check else Icons.Filled.ArrowDropDown, null,
            tint = if (selected) MColors.purple else Color.Transparent, modifier = Modifier.size(20.dp))
        Text(label, fontSize = 14.sp, modifier = Modifier.weight(1f).padding(start = 6.dp),
            color = if (selected) MColors.purple else Color(0xFF1C1C1E))
        TextButton(onClick = onPlay) { Text("▶") }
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

/** 다른 앱에서 번역: 빠른 설정 타일 추가 */
@Composable
private fun OtherAppsSection() {
    val ctx = LocalContext.current
    Section("다른 앱에서 번역") {
        // 채팅 도우미 전체 켜기/끄기 (접근성은 켜 둔 채로)
        ToggleRow("채팅 도우미", "끄면 복사해도 팝업이 안 뜨고 💬도 안 보입니다. 접근성 설정은 그대로라, 다시 켜면 바로 동작합니다.",
            AppSettings.chatHelperOn) {
            AppSettings.updateChatHelperOn(it)
            val svc = com.inkas001.morago.core.ReplyButtonService.instance
            if (!it) svc?.stopAll() else svc?.refreshBubble()
        }
        OutlinedButton(onClick = {
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                ctx.getSystemService(android.app.StatusBarManager::class.java)?.requestAddTileService(
                    android.content.ComponentName(ctx, com.inkas001.morago.HelperTile::class.java), "채팅 도우미",
                    android.graphics.drawable.Icon.createWithResource(ctx, android.R.drawable.ic_menu_send), ctx.mainExecutor) { }
            } else Toast.makeText(ctx, "화면 위를 두 번 내려 ⋮ → 버튼 편집에서 '채팅 도우미'를 끌어다 놓으세요", Toast.LENGTH_LONG).show()
        }, modifier = Modifier.padding(top = 4.dp, bottom = 8.dp)) { Text("빠른 설정에 '채팅 도우미' 켜기/끄기 추가") }
        Divider()
        Text("채팅 앱에서 글을 '복사' → 화면 위를 내려 'Morago 번역' 타일을 누르면 번역·답변 추천을 봅니다. " +
            "복사한 뒤 Morago를 열어도 번역할지 물어봅니다.", fontSize = 12.sp, color = MColors.secondaryText)
        OutlinedButton(onClick = {
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                val sbm = ctx.getSystemService(android.app.StatusBarManager::class.java)
                sbm?.requestAddTileService(
                    android.content.ComponentName(ctx, com.inkas001.morago.MoragoTile::class.java),
                    "Morago 번역", android.graphics.drawable.Icon.createWithResource(ctx, android.R.drawable.ic_menu_edit),
                    ctx.mainExecutor) { r ->
                    val msg = when (r) {
                        android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> "빠른 설정에 추가했습니다"
                        android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> "이미 추가되어 있습니다"
                        else -> null
                    }
                    msg?.let { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show() }
                }
            } else Toast.makeText(ctx, "화면 위를 두 번 내려 ⋮(또는 연필) → 버튼 편집에서 'Morago 번역'을 끌어다 놓으세요", Toast.LENGTH_LONG).show()
        }, modifier = Modifier.padding(top = 8.dp)) { Text("빠른 설정에 'Morago 번역' 추가") }
        Divider()
        // 채팅 도우미 (접근성)
        val on = remember { mutableStateOf(false) }
        val lifecycle = androidx.compose.ui.platform.LocalLifecycleOwner.current
        DisposableEffect(lifecycle) {
            val obs = androidx.lifecycle.LifecycleEventObserver { _, ev ->
                if (ev == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                    val list = android.provider.Settings.Secure.getString(ctx.contentResolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
                    on.value = list.contains(ctx.packageName + "/") && list.contains("ReplyButtonService")
                }
            }
            lifecycle.lifecycle.addObserver(obs)
            onDispose { lifecycle.lifecycle.removeObserver(obs) }
        }
        Text("접근성 'Morago 채팅 도우미' " + if (on.value) "· 켜짐 ✓" else "· 꺼짐 — 켜야 💬·팝업이 동작합니다",
            fontSize = 15.sp, color = if (on.value) Color(0xFF1C1C1E) else Color(0xFFFF3B30), modifier = Modifier.padding(top = 8.dp))
        // 접근성이 저절로 꺼지지 않게: 배터리 최적화 제외
        val pm = ctx.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
        var batteryFree by remember { mutableStateOf(pm.isIgnoringBatteryOptimizations(ctx.packageName)) }
        if (!batteryFree) {
            Text("접근성이 자꾸 꺼지면: 배터리 최적화에서 Morago를 빼 주세요.", fontSize = 12.sp, color = Color(0xFFFF3B30))
            TextButton(onClick = {
                try {
                    ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        android.net.Uri.parse("package:" + ctx.packageName)))
                } catch (_: Exception) {
                    ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
                batteryFree = true
            }) { Text("🔋 배터리 최적화에서 빼기", color = MColors.purple, fontSize = 13.sp) }
        } else Text("🔋 배터리 최적화 제외됨 ✓", fontSize = 12.sp, color = MColors.secondaryText)
        val lastErr = remember { ctx.getSharedPreferences("bubble", 0).getString("lastError", null) }
        lastErr?.let { Text("최근 막은 오류: $it", fontSize = 11.sp, color = MColors.secondaryText) }
        Text("채팅 입력칸을 열면 💬가 나타납니다. 누르면 메시지를 골라 번역하고 답장을 넣을 수 있습니다. " +
            "답장 언어는 동시통역 화면의 왼쪽 언어입니다. 켜려면 접근성에서 'Morago 채팅 도우미'를 켜 주세요.",
            fontSize = 12.sp, color = MColors.secondaryText)
        if (!on.value && android.os.Build.VERSION.SDK_INT >= 33) {
            // 안드로이드 13+ 직접 설치한 앱: 먼저 앱 정보에서 '제한된 설정 허용'
            Text("① 아래 [접근성 열기]에서 한 번 켜려고 눌러 보세요 (잠금 창이 뜨면 확인)\n② [앱 정보 열기] → 오른쪽 위 ⋮ → '제한된 설정 허용'\n③ 다시 [접근성 열기] → Morago 채팅 도우미 켜기 (바로가기는 끄기)",
                fontSize = 12.sp, color = Color(0xFF3A3A3C), modifier = Modifier.padding(top = 6.dp))
            OutlinedButton(onClick = {
                ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:${ctx.packageName}")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            }, modifier = Modifier.padding(top = 6.dp)) { Text("앱 정보 열기 (제한된 설정 허용)") }
        }
        OutlinedButton(onClick = {
            ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        }, modifier = Modifier.padding(top = 6.dp)) { Text(if (on.value) "접근성 설정 열기" else "접근성 열기 (켜기)") }
        Divider()
        val bmodes = listOf("Morago를 켜 둔 동안만 (추천)", "답장 입력할 때만", "항상", "접근성 버튼으로만")
        PickerRow("💬 떠 있는 버튼", bmodes[AppSettings.bubbleMode.coerceIn(0, 3)], bmodes) { i ->
            AppSettings.updateBubbleMode(i); com.inkas001.morago.core.ReplyButtonService.instance?.updateBubble()
        }
        if (AppSettings.bubbleMode != 3) {
            Text("네모난 접근성 버튼이 화면에 남아 있으면: 접근성 → 설치된 앱 → Morago 채팅 도우미 → '바로가기'를 꺼 주세요. " +
                "💬는 Morago가 직접 띄웁니다.", fontSize = 12.sp, color = Color(0xFFFF9500))
            TextButton(onClick = {
                ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            }) { Text("접근성 바로가기 끄러 가기", color = MColors.purple, fontSize = 13.sp) }
        }
        Text("'Morago를 켜 둔 동안만': Morago를 열면 다른 앱에서 💬가 보이고, Morago를 닫으면(뒤로 가기로 끝내거나 최근 앱에서 밀어서 닫기) 💬도 사라집니다. " +
            "실시간 통역 중과 Morago 화면 안에서는 숨습니다. " +
            "💬를 누르면 화면의 최근 메시지 중에서 골라 번역하고, 끌어서 메시지 위에 놓으면 그 메시지를 바로 번역합니다. 화면 아래 ✕로 끌어다 놓으면 닫힙니다.",
            fontSize = 12.sp, color = MColors.secondaryText)
        // 진단: 접근성 연결 여부와 💬 상태
        var diag by remember { mutableStateOf<String?>(null) }
        TextButton(onClick = {
            val svc = com.inkas001.morago.core.ReplyButtonService.instance
            diag = if (svc == null) "✗ 채팅 도우미(접근성)가 연결되어 있지 않습니다. 접근성에서 'Morago 채팅 도우미'를 켜 주세요. " +
                "(켜져 있는데도 이렇게 나오면 껐다가 다시 켜 주세요)"
            else "✓ 접근성 연결됨 · " + svc.forceBubble()
        }) { Text("💬 상태 확인 (시험으로 잠깐 띄우기)", color = MColors.purple, fontSize = 13.sp) }
        diag?.let { Text(it, fontSize = 12.sp, color = if (it.startsWith("✓")) MColors.purple else Color(0xFFFF3B30)) }
        Divider()
        ToggleRow("복사하면 바로 번역 창", "채팅에서 메시지를 '복사'하면 번역·답변 추천 창이 바로 뜹니다. (접근성 '채팅 도우미'가 켜져 있어야 함)",
            AppSettings.popupOnCopy) { AppSettings.updatePopupOnCopy(it) }
        Divider()
        PickerRow("답장 말투", com.inkas001.morago.core.ChatAssist.tones.firstOrNull { it.first == AppSettings.chatTone }?.second ?: "정중하게",
            com.inkas001.morago.core.ChatAssist.tones.map { it.second }) { i -> AppSettings.updateChatTone(com.inkas001.morago.core.ChatAssist.tones[i].first) }
        val target = com.inkas001.morago.core.ChatAssist.replyTarget()
        Text("답장 언어: ${target.name} (번역 팝업의 왼쪽 언어를 바꾸면 따라 바뀜)", fontSize = 12.sp, color = MColors.secondaryText)
    }
}
