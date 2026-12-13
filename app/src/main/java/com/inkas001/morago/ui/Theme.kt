package com.inkas001.morago.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object MColors {
    val purple = Color(0xFF8E44EC)
    val page = Color(0xFFF2F2F7)
    val card = Color.White
    val translationFill = Color(0xFFF3ECFB)
    val bubble = Color(0xFFECE7FE)
    val secondaryText = Color(0xFF8A8A8E)
    val teal = Color(0xFF30B0C7)
    val pink = Color(0xFFFF2D55)
    val orange = Color(0xFFFF9500)
    val blue = Color(0xFF007AFF)
    val gray = Color(0xFF8E8E93)
}

/** 항상 밝은 화면 */
@Composable
fun MoragoTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = MColors.purple,
            secondary = MColors.purple,
            background = MColors.page,
            surface = Color.White,
        ),
        content = content,
    )
}
