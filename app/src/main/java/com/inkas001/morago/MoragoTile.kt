package com.inkas001.morago

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.TileService

/**
 * 빠른 설정(화면 위에서 내리는 곳)의 'Morago 번역' 타일.
 * 채팅 앱에서 글을 '복사' → 화면을 내려 타일을 누르면 복사한 글을 번역 · 답변 추천.
 */
class MoragoTile : TileService() {
    override fun onClick() {
        super.onClick()
        val i = Intent(this, ProcessTextActivity::class.java).setAction(ProcessTextActivity.ACTION_CLIPBOARD)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        } else {
            @Suppress("DEPRECATION") startActivityAndCollapse(i)
        }
    }
}
