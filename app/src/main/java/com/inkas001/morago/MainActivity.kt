package com.inkas001.morago

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.inkas001.morago.core.AppSettings
import com.inkas001.morago.core.JapaneseReading
import com.inkas001.morago.core.Speaker
import com.inkas001.morago.ui.*

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppSettings.init(this)
        com.inkas001.morago.core.AudioRelease.appContext = applicationContext
        Speaker.init(this)
        com.inkas001.morago.core.TranslationMemory.init(this)
        moragoOpen = true
        com.inkas001.morago.core.ReplyButtonService.instance?.setAppSession(true)
        com.inkas001.morago.core.ReplyButtonService.startIfAllowed(this)
        JapaneseReading.warmUp()
        intent?.getStringExtra("open")?.let { openRoute = it }
        intent?.getStringExtra("importText")?.let { importText = it }
        enableEdgeToEdge()
        setContent { MoragoTheme { MoragoApp() } }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra("open")?.let { openRoute = it }
        intent.getStringExtra("importText")?.let { importText = it }
    }

    // 앱이 앞에 나와 포커스를 받으면: 새로 복사한 글이 있으면 번역할지 물어봄
    override fun onResume() {
        super.onResume()
        // '다른 앱 위에 표시'를 막 허용하고 돌아왔을 때도 켜지게
        com.inkas001.morago.core.ReplyButtonService.startIfAllowed(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        try {
            val clip = (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).primaryClip ?: return
            if (clip.itemCount == 0) return
            // Morago가 넣어 준 글(채팅 도우미·복사 메뉴)은 다시 가져오지 않음
            if (clip.description?.label?.toString() == "Morago") return
            val t = clip.getItemAt(0).coerceToText(this)?.toString()?.trim().orEmpty()
            if (t.isEmpty() || t.length > 1500) return
            val p = getSharedPreferences("clipseen", MODE_PRIVATE)
            if (p.getString("last", null) == t) return
            p.edit().putString("last", t).apply()
            // Morago 안에서 복사한 글(입력 카드 복사 등)은 묻지 않음
            if (com.inkas001.morago.ui.InterpreterModel.lines.any { it.original == t || it.translated == t }) return
            if (false) clipOffer = t   // 복사한 글 배너 없앰
        } catch (_: Exception) {}
    }

    override fun onStart() {
        super.onStart()
        // Morago 화면이 보이면 자막 창은 숨김
        com.inkas001.morago.core.InternalAudio.setAppVisible(true)
    }

    override fun onDestroy() {
        // 뒤로 가기로 끝내거나 최근 앱에서 밀어서 닫으면 💬도 사라짐 (화면 회전 등은 제외)
        if (!isChangingConfigurations) {
            moragoOpen = false
            com.inkas001.morago.core.ReplyButtonService.instance?.setAppSession(false)
            // Morago를 닫으면 채팅 도우미(💬·화면 받기)도 끔
            if (isFinishing) com.inkas001.morago.core.ReplyButtonService.stop(this)
        }
        // 뒤로 가기로 앱을 완전히 닫으면 내부 소리 받기도 끔
        if (isFinishing && com.inkas001.morago.core.InternalAudio.running) {
            InterpreterModel.stop()
            com.inkas001.morago.core.InternalAudio.stop(this)
        }
        super.onDestroy()
    }

    override fun onStop() {
        com.inkas001.morago.core.InternalAudio.setAppVisible(false)
        super.onStop()
        // 앱을 닫거나 다른 앱으로 가면 마이크와 읽기를 모두 멈춤
        // 내부 소리 통역은 다른 앱 위에서 계속 돌아야 하므로 멈추지 않음
        val keep = com.inkas001.morago.core.InternalAudio.running && AppSettings.floatingWindow
        TypeInput.stopMic()
        if (!keep) InterpreterModel.stop()
        ConversationModel.cancel()
        if (!keep) Speaker.stop()
    }
}

/** Morago 를 열었을 때 새로 복사해 둔 글 (번역할지 물어봄) */
var clipOffer by androidx.compose.runtime.mutableStateOf<String?>(null)

/** 다른 앱에서 가져온 글 (동시통역 입력 카드로) */
/** Morago 화면이 열려 있는지 (채팅 도우미가 💬를 보일지 정할 때) */
@Volatile var moragoOpen = false

var importText by androidx.compose.runtime.mutableStateOf<String?>(null)

/** 알림에서 열 화면 */
var openRoute by androidx.compose.runtime.mutableStateOf<String?>(null)

@Composable
fun MoragoApp() {
    val nav = rememberNavController()
    val appCtx = androidx.compose.ui.platform.LocalContext.current
    androidx.compose.runtime.LaunchedEffect(importText) {
        if (importText != null && AppSettings.setupDone && nav.currentDestination?.route != Route.INTERPRETER.path)
            nav.navigate(Route.INTERPRETER.path) { popUpTo(Route.INTERPRETER.path) { inclusive = false }; launchSingleTop = true }
    }
    androidx.compose.runtime.LaunchedEffect(openRoute) {
        val r = openRoute ?: return@LaunchedEffect
        openRoute = null
        if (AppSettings.setupDone && nav.currentDestination?.route != r) nav.navigate(r) { launchSingleTop = true }
    }
    PackDialogs()
    // 메인 화면 없이 바로 동시통역 (대화·사진·설정은 동시통역 안의 버튼으로)
    val start = remember { if (AppSettings.setupDone) Route.INTERPRETER.path else "setup" }
    NavHost(navController = nav, startDestination = start) {
        composable("setup") {
            SetupScreen(onDone = {
                if (!nav.popBackStack()) nav.navigate(Route.INTERPRETER.path) { popUpTo("setup") { inclusive = true } }
            })
        }
        composable(Route.SETTINGS.path) { SettingsScreen(onBack = { nav.popBackStack() }, openSetup = { nav.navigate("setup") }) }
        composable(Route.INTERPRETER.path) { InterpreterScreen(onBack = { if (!nav.popBackStack()) (appCtx as? android.app.Activity)?.finish() }, openPhoto = { nav.navigate(Route.PHOTO.path) },
            openConversation = { nav.navigate(Route.CONVERSATION.path) },
            openSettings = { nav.navigate(Route.SETTINGS.path) }) }
        composable(Route.CONVERSATION.path) { ConversationScreen(onBack = { nav.popBackStack() }) }
        composable(Route.PHOTO.path) { PhotoScreen(onBack = { nav.popBackStack() }) }
    }
}
