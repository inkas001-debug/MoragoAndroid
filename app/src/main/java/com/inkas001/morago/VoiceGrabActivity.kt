package com.inkas001.morago

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import com.inkas001.morago.core.LiveSubs
import com.inkas001.morago.core.ReplyButtonService
import com.inkas001.morago.core.VoiceGrabService

/** 휴대폰 소리 받기 허용 창만 띄우고 바로 닫힘. mode = "voice"(음성 메시지) / "subs"(영상 자막) */
class VoiceGrabActivity : Activity() {
    private val mode get() = intent?.getStringExtra("mode") ?: "voice"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        // 안드로이드 14+: '한 앱만' 고르기 없이 전체 화면으로 묻기
        val i = if (Build.VERSION.SDK_INT >= 34)
            mpm.createScreenCaptureIntent(android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay())
        else mpm.createScreenCaptureIntent()
        @Suppress("DEPRECATION") startActivityForResult(i, 1)
    }

    @Deprecated("old api")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val ok = resultCode == RESULT_OK && data != null
        if (mode == "subs") {
            if (ok) { LiveSubs.start(applicationContext, resultCode, data!!); ReplyButtonService.instance?.onSubsStarted() }
            else ReplyButtonService.instance?.onSubsCancelled()
        } else if (ok) {
            val s = Intent(this, VoiceGrabService::class.java).putExtra("code", resultCode).putExtra("data", data)
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(s) else startService(s)
        } else ReplyButtonService.instance?.onVoiceGrabbed(null, "음성 듣기를 취소했습니다")
        finish()
        overridePendingTransition(0, 0)
    }
}
