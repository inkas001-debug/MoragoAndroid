package com.inkas001.morago

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import com.inkas001.morago.core.ReplyButtonService
import com.inkas001.morago.core.VoiceGrabService

/** 음성 메시지 듣기: 안드로이드의 '소리 녹음 허용' 창만 띄우고 바로 닫힘 */
class VoiceGrabActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        @Suppress("DEPRECATION")
        startActivityForResult(mpm.createScreenCaptureIntent(), 1)
    }

    @Deprecated("old api")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode == RESULT_OK && data != null) {
            val i = Intent(this, VoiceGrabService::class.java).putExtra("code", resultCode).putExtra("data", data)
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
        } else ReplyButtonService.instance?.onVoiceGrabbed(null, "음성 듣기를 취소했습니다")
        finish()
        overridePendingTransition(0, 0)
    }
}
