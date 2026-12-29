package com.inkas001.morago

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import com.inkas001.morago.core.ReplyButtonService

/** 화면·소리 받기 허용 창만 띄우고 바로 닫힘 (채팅 도우미: 글자 읽기·영상 자막·음성 메시지) */
class VoiceGrabActivity : Activity() {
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
        val svc = ReplyButtonService.instance
        if (resultCode == RESULT_OK && data != null) svc?.onProjection(resultCode, data) else svc?.onProjectionDenied()
        finish()
        overridePendingTransition(0, 0)
    }
}
