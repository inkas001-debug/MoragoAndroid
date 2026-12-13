package com.inkas001.morago.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.inkas001.morago.R
import com.inkas001.morago.core.AppSettings
import com.inkas001.morago.core.ChatApp

enum class Route(val path: String, val title: String) {
    INTERPRETER("interpreter", "동시통역"),
    CONVERSATION("conversation", "대화 번역"),
    SMART_TALK("smarttalk", "Smart Talk"),
    PHOTO("photo", "사진 번역"),
    SETTINGS("settings", "설정"),
}

/** 메인 화면: 세로는 2칸, 가로·큰 화면은 3~4칸 */
@Composable
fun HomeScreen(open: (Route) -> Unit) {
    val context = LocalContext.current
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 170.dp),
        modifier = Modifier
            .fillMaxSize()
            .background(MColors.page)
            .statusBarsPadding(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(20.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) { Header() }
        item { FeatureCard("동시통역", "들리는 말을 실시간 자막과 번역으로", Icons.Filled.GraphicEq, MColors.purple) { open(Route.INTERPRETER) } }
        item { FeatureCard("대화 번역", "마주 보고 번갈아 말하며 번역", Icons.Filled.Forum, MColors.teal) { open(Route.CONVERSATION) } }
        item { FeatureCard("Smart Talk", "듣고 번역 + 대답할 말 추천", Icons.Filled.AutoAwesome, MColors.pink) { open(Route.SMART_TALK) } }
        item {
            val app = AppSettings.chatApp
            FeatureCard("My AI", "${app.title} 앱 열기", Icons.Filled.Chat, MColors.blue, trailing = true) {
                openChatApp(context, app)
            }
        }
        item { FeatureCard("사진 번역", "메뉴판·표지판을 찍어서 번역", Icons.Filled.CameraAlt, MColors.orange) { open(Route.PHOTO) } }
        item { FeatureCard("설정", "번역 엔진, API 키, 음성", Icons.Filled.Settings, MColors.gray) { open(Route.SETTINGS) } }
        item(span = { GridItemSpan(maxLineSpan) }) { Summary() }
    }
}

@Composable
private fun Header() {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 12.dp, bottom = 8.dp)) {
        Image(
            painter = painterResource(R.drawable.logo),
            contentDescription = null,
            modifier = Modifier.size(56.dp).clip(RoundedCornerShape(13.dp)),
        )
        Column(Modifier.padding(start = 14.dp)) {
            Text("Morago", fontSize = 28.sp, fontWeight = FontWeight.Bold)
            Text("동시통역 · 사진 번역 · My AI", fontSize = 15.sp, color = MColors.secondaryText)
        }
    }
}

@Composable
private fun FeatureCard(
    title: String,
    detail: String,
    icon: ImageVector,
    color: Color,
    trailing: Boolean = false,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 160.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(MColors.card)
            .clickable(onClick = onClick)
            .padding(16.dp),
    ) {
        Box(
            modifier = Modifier
                .size(50.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Brush.verticalGradient(listOf(color.copy(alpha = 0.85f), color))),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(28.dp))
        }
        Spacer(Modifier.height(30.dp))
        Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(detail, fontSize = 12.sp, color = MColors.secondaryText, maxLines = 2)
            if (trailing) {
                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null,
                    tint = MColors.secondaryText, modifier = Modifier.padding(start = 3.dp).size(12.dp))
            }
        }
    }
}

@Composable
private fun Summary() {
    val s = AppSettings
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
        Icon(Icons.Filled.Language, contentDescription = null, tint = MColors.secondaryText, modifier = Modifier.size(16.dp))
        Text("  ${s.theirLang.name} → ${s.myLang.name}", fontSize = 13.sp, color = MColors.secondaryText)
        Spacer(Modifier.weight(1f))
        val engine = if (s.aiRefine) "구글+" + s.refineEngine.title else "구글(무료)"
        Text("번역: $engine  ·  My AI: ${s.chatApp.title}", fontSize = 13.sp, color = MColors.secondaryText)
    }
    Spacer(Modifier.height(8.dp))
}

/** 설정에서 고른 AI 앱 열기 (없으면 웹으로) */
fun openChatApp(context: Context, app: ChatApp) {
    val launch = context.packageManager.getLaunchIntentForPackage(app.packageName)
    val intent = launch ?: Intent(Intent.ACTION_VIEW, Uri.parse(app.webUrl))
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try { context.startActivity(intent) } catch (e: Exception) { }
}
