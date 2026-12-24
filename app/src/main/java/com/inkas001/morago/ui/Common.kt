package com.inkas001.morago.ui

import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.foundation.text.appendInlineContent
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBackIos
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.inkas001.morago.core.AppSettings
import com.inkas001.morago.core.Lang
import com.inkas001.morago.core.MlTranslate
import com.inkas001.morago.core.TranslationService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin

/** 화면 밖에서도 계속 돌아가는 작업용 */
val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

fun toast(context: Context, text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

/** 위쪽 막대: ‹ 뒤로 + 가운데 제목 + 오른쪽 버튼들 */
@Composable
fun TopBar(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}) {
    Box(
        Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .height(52.dp)
            .padding(horizontal = 6.dp),
    ) {
        IconButton(onClick = onBack, modifier = Modifier.align(Alignment.CenterStart)) {
            Icon(Icons.AutoMirrored.Filled.ArrowBackIos, contentDescription = "뒤로")
        }
        Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.align(Alignment.Center))
        Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically) { actions() }
    }
}

/** 언어 고르기 칩 (▾) */
@Composable
fun LangChip(
    selectedId: String,
    onPick: (String) -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    includeAuto: Boolean = false,
    autoLabel: String = "자동 감지",
    filled: Boolean = true,
) {
    var open by remember { mutableStateOf(false) }
    val name = if (selectedId == "auto") autoLabel else Lang.find(selectedId).name
    Box(modifier) {
        Row(
            Modifier
                .clip(RoundedCornerShape(50))
                .background(if (filled) Color.White else Color.Transparent)
                .clickable(enabled = enabled) { open = true }
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = MColors.purple, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
            }
            Text(name, fontSize = 14.sp, maxLines = 1)
            Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (includeAuto) DropdownMenuItem(text = { Text("자동 감지") }, onClick = { open = false; onPick("auto") })
            Lang.all.forEach { l ->
                DropdownMenuItem(text = { Text(l.name) }, onClick = { open = false; onPick(l.id) })
            }
        }
    }
}

/** ✨AI 켜기/끄기 칩 */
@Composable
fun AIChip() {
    val context = LocalContext.current
    val s = AppSettings
    @Suppress("UNUSED_VARIABLE") val v = s.keyVersion
    val on = s.aiRefine
    Row(
        Modifier
            .padding(horizontal = 4.dp)
            .clip(RoundedCornerShape(50))
            .background(if (on) MColors.purple else Color(0xFFE5E5EA))
            .clickable {
                when {
                    on -> { s.updateAiRefine(false); toast(context, "AI 끔 · 구글 기기 번역 (무료)") }
                    !s.hasKey(s.refineEngine) -> toast(context, "설정 → AI 번역에서 ${s.refineEngine.title} API 키를 넣어 주세요")
                    else -> { s.updateAiRefine(true); toast(context, "AI 켬 · ${s.refineEngine.title}") }
                }
            }
            .padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.AutoAwesome, contentDescription = null, tint = if (on) Color.White else MColors.secondaryText,
            modifier = Modifier.size(12.dp))
        Text(" AI", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = if (on) Color.White else MColors.secondaryText)
    }
}

/** 말하는 소리에 맞춰 움직이는 보라색 물결 */
@Composable
fun VoiceWaves(level: Float, modifier: Modifier = Modifier) {
    val t = rememberInfiniteTransition(label = "waves")
    val phase by t.animateFloat(0f, (2 * PI).toFloat(), infiniteRepeatable(tween(1400, easing = LinearEasing)), label = "phase")
    Canvas(modifier) {
        val mid = size.height / 2
        val amp = size.height * 0.42f * (0.15f + 0.85f * level.coerceIn(0f, 1f))
        for (k in 0 until 3) {
            val path = Path()
            val a = amp * (1f - k * 0.28f)
            var x = 0f
            while (x <= size.width) {
                val edge = sin(PI * x / size.width).toFloat()
                val y = mid + a * edge * sin(x / size.width * 4 * PI.toFloat() + phase + k * 1.3f)
                if (x == 0f) path.moveTo(x, y) else path.lineTo(x, y)
                x += 4f
            }
            drawPath(path, MColors.purple.copy(alpha = 0.85f - k * 0.25f), style = Stroke(width = 3f - k * 0.6f))
        }
        drawLine(MColors.purple.copy(alpha = 0.15f), Offset(0f, mid), Offset(size.width, mid))
    }
}

/** 마이크 권한을 받은 뒤 실행 */
@Composable
fun rememberWithMic(onDenied: () -> Unit = {}): ((() -> Unit) -> Unit) {
    val context = LocalContext.current
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) pending?.invoke() else {
            onDenied()
            // 두 번 거부하면 안드로이드가 다시 묻지 않음 → 앱 권한 화면을 바로 열어 줌
            val act = context as? android.app.Activity
            if (act != null && !androidx.core.app.ActivityCompat.shouldShowRequestPermissionRationale(act, Manifest.permission.RECORD_AUDIO)) {
                android.widget.Toast.makeText(context, "권한 → 마이크 → '앱 사용 중에만 허용'을 눌러 주세요", android.widget.Toast.LENGTH_LONG).show()
                context.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:${context.packageName}")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
        pending = null
    }
    return { action ->
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) action()
        else { pending = action; launcher.launch(Manifest.permission.RECORD_AUDIO) }
    }
}

/** 언어팩 확인·내려받기 (AI가 켜져 있으면 언어팩 없이도 진행) */
object PackManager {
    var ask by mutableStateOf<Pair<Lang, Lang>?>(null)
    var downloading by mutableStateOf<Pair<Lang, Lang>?>(null)
    private var after: (() -> Unit)? = null

    /** 준비됐으면 바로 action, 아니면 내려받기 안내 후 받은 다음 action */
    fun ensure(from: Lang, to: Lang, action: () -> Unit) {
        if (from.id == to.id || TranslationService.translationEngine != null) { action(); return }
        appScope.launch {
            if (MlTranslate.isReady(from, to)) action() else { after = action; ask = from to to }
        }
    }

    fun confirm(context: Context) {
        val pair = ask ?: return
        ask = null
        downloading = pair
        appScope.launch {
            val ok = MlTranslate.download(pair.first, pair.second)
            downloading = null
            if (ok) {
                toast(context, "${pair.first.name} ↔ ${pair.second.name} 언어팩을 받았습니다")
                after?.invoke()
            } else toast(context, "언어팩을 받지 못했습니다. 인터넷을 확인하세요.")
            after = null
        }
    }

    fun cancel() { ask = null; after = null }
}

@Composable
fun PackDialogs() {
    val context = LocalContext.current
    PackManager.ask?.let { (a, b) ->
        AlertDialog(
            onDismissRequest = { PackManager.cancel() },
            title = { Text("번역 언어팩이 필요합니다") },
            text = { Text("${a.name} → ${b.name} 번역 언어팩(언어당 약 30MB)을 내려받을까요? 한 번 받으면 인터넷 없이도 번역됩니다.") },
            confirmButton = { TextButton(onClick = { PackManager.confirm(context) }) { Text("내려받기") } },
            dismissButton = { TextButton(onClick = { PackManager.cancel() }) { Text("닫기") } },
        )
    }
    PackManager.downloading?.let { (a, b) ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text("언어팩 내려받는 중") },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                    Text("  ${a.name} ↔ ${b.name} …")
                }
            },
            confirmButton = {},
        )
    }
}

/** 둥근 아이콘 버튼 */
@Composable
fun CircleIcon(icon: ImageVector, size: Int, bg: Color, tint: Color, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier.size(size.dp).clip(CircleShape).background(bg).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size((size * 0.48f).dp)) }
}

/**
 * 글 끝에 음성 웨이브 버튼을 붙인 글자. 문장이 길어 줄이 넘어가도 웨이브는 문장이 끝나는 곳에 붙음.
 * onWave 를 누르면 읽기(다시 누르면 멈춤). 읽는 동안 글자·웨이브가 강조색.
 */
@Composable
fun WaveText(
    text: String,
    speaking: Boolean,
    onWave: (() -> Unit)?,
    fontSize: androidx.compose.ui.unit.TextUnit = 16.sp,
    color: Color = Color(0xFF1C1C1E),
    fontWeight: FontWeight? = null,
    modifier: Modifier = Modifier,
) {
    if (onWave == null || text.isBlank()) {
        Text(text, fontSize = fontSize, color = color, fontWeight = fontWeight, modifier = modifier)
        return
    }
    val annotated = androidx.compose.ui.text.buildAnnotatedString {
        append(text)
        append("  ")
        appendInlineContent("wave", "[wave]")
    }
    val size = (fontSize.value * 1.35f).sp
    val inline = mapOf(
        "wave" to androidx.compose.foundation.text.InlineTextContent(
            androidx.compose.ui.text.Placeholder(size, size, androidx.compose.ui.text.PlaceholderVerticalAlign.TextCenter)
        ) {
            Icon(
                if (speaking) Icons.Filled.StopCircle else Icons.Filled.GraphicEq, if (speaking) "멈춤" else "듣기",
                tint = if (speaking) MColors.purple else Color(0xFF3A3A3C),
                modifier = Modifier.fillMaxSize().clip(CircleShape).clickable { onWave() },
            )
        },
    )
    Text(annotated, inlineContent = inline, fontSize = fontSize, fontWeight = fontWeight,
        color = if (speaking) MColors.blue else color, modifier = modifier)
}

/** 듣기 소스 아이콘: Ex = 귀, In = 귀 + 작은 폰 (기기 안 소리) */
@Composable
fun EarIcon(internal: Boolean, tint: Color, size: Int, modifier: Modifier = Modifier) {
    Box(modifier.size(size.dp)) {
        Icon(Icons.Filled.Hearing, if (internal) "내부 소리" else "외부 소리", tint = tint, modifier = Modifier.fillMaxSize())
        if (internal) {
            Box(
                Modifier.align(Alignment.BottomEnd).size((size * 0.55f).dp).clip(RoundedCornerShape(2.dp))
                    .background(if (tint == Color.White) MColors.purple else Color.White),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Filled.PhoneAndroid, null, tint = tint, modifier = Modifier.fillMaxSize()) }
        }
    }
}
