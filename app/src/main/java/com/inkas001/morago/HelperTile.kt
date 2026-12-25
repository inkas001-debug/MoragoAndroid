package com.inkas001.morago

import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.inkas001.morago.core.AppSettings
import com.inkas001.morago.core.ReplyButtonService

/** 빠른 설정의 '채팅 도우미' 타일: 누르면 지금 채팅 화면 위에 번역 도우미 창이 뜸 */
class HelperTile : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        AppSettings.init(this)
        refresh()
    }

    override fun onClick() {
        super.onClick()
        AppSettings.init(this)
        val svc = ReplyButtonService.instance
        if (svc != null) { svc.openFromTile(); return }
        // 접근성이 꺼져 있으면 Morago 설정으로 안내
        Toast.makeText(this, "접근성에서 'Morago 채팅 도우미'를 켜 주세요", Toast.LENGTH_LONG).show()
        val i = Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (android.os.Build.VERSION.SDK_INT >= 34)
            startActivityAndCollapse(android.app.PendingIntent.getActivity(this, 1, i, android.app.PendingIntent.FLAG_IMMUTABLE))
        else @Suppress("DEPRECATION") startActivityAndCollapse(i)
    }

    private fun refresh() {
        val t = qsTile ?: return
        val ready = ReplyButtonService.instance != null
        t.state = if (ready) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.label = "채팅 도우미"
        if (android.os.Build.VERSION.SDK_INT >= 29) t.subtitle = if (ready) "눌러서 번역" else "접근성 꺼짐"
        t.updateTile()
    }
}
