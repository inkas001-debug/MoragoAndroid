package com.inkas001.morago

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.inkas001.morago.core.AppSettings
import com.inkas001.morago.core.ReplyButtonService

/** 빠른 설정의 '채팅 도우미' 켜기/끄기 타일 */
class HelperTile : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        AppSettings.init(this)
        refresh()
    }

    override fun onClick() {
        super.onClick()
        AppSettings.init(this)
        val on = !AppSettings.chatHelperOn
        AppSettings.updateChatHelperOn(on)
        if (!on) ReplyButtonService.instance?.stopAll() else ReplyButtonService.instance?.refreshBubble()
        refresh()
        val enabled = ReplyButtonService.instance != null
        Toast.makeText(this, when {
            on && !enabled -> "채팅 도우미를 켰습니다 (접근성의 'Morago 채팅 도우미'도 켜져 있어야 합니다)"
            on -> "채팅 도우미 켜짐"
            else -> "채팅 도우미 꺼짐"
        }, Toast.LENGTH_SHORT).show()
    }

    private fun refresh() {
        val t = qsTile ?: return
        t.state = if (AppSettings.chatHelperOn) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.label = "채팅 도우미"
        if (android.os.Build.VERSION.SDK_INT >= 29) t.subtitle = if (AppSettings.chatHelperOn) "켜짐" else "꺼짐"
        t.updateTile()
    }
}
