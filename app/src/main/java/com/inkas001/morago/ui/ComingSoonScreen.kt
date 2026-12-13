package com.inkas001.morago.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Construction
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 아직 만들지 않은 화면 */
@Composable
fun ComingSoonScreen(title: String, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize().background(MColors.page)) {
        TopBar(title = title, onBack = onBack)
        Column(
            Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(Icons.Filled.Construction, contentDescription = null, tint = MColors.secondaryText, modifier = Modifier.size(48.dp))
            Text(
                "$title 화면은 다음 단계에서 만듭니다.",
                fontSize = 15.sp, color = MColors.secondaryText, textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 12.dp),
            )
        }
    }
}
