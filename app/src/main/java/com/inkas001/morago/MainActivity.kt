package com.inkas001.morago

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.inkas001.morago.core.AppSettings
import com.inkas001.morago.core.Speaker
import com.inkas001.morago.ui.ComingSoonScreen
import com.inkas001.morago.ui.HomeScreen
import com.inkas001.morago.ui.MoragoTheme
import com.inkas001.morago.ui.Route
import com.inkas001.morago.ui.SettingsScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppSettings.init(this)
        Speaker.init(this)
        enableEdgeToEdge()
        setContent { MoragoTheme { MoragoApp() } }
    }

    override fun onStop() {
        super.onStop()
        // 앱을 닫거나 다른 앱으로 가면 읽기 멈춤
        Speaker.stop()
    }
}

@Composable
fun MoragoApp() {
    val nav = rememberNavController()
    NavHost(navController = nav, startDestination = "home") {
        composable("home") { HomeScreen(open = { nav.navigate(it.path) }) }
        composable(Route.SETTINGS.path) { SettingsScreen(onBack = { nav.popBackStack() }) }
        listOf(Route.INTERPRETER, Route.CONVERSATION, Route.SMART_TALK, Route.PHOTO).forEach { r ->
            composable(r.path) { ComingSoonScreen(title = r.title, onBack = { nav.popBackStack() }) }
        }
    }
}
