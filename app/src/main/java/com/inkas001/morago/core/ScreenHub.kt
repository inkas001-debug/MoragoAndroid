package com.inkas001.morago.core

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process

/**
 * 화면·소리 받기 (한 번 허용하면 Morago를 켜 둔 동안 계속).
 * - 화면: 💬를 놓은 자리의 글자를 읽기(OCR)
 * - 소리: 영상 자막·음성 메시지 받아 적기
 * 접근성 없이 다른 앱 화면을 읽는 유일한 방법이라, 허용 창은 처음 한 번 뜸.
 */
object ScreenHub {
    @Volatile var projection: MediaProjection? = null; private set
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private val main = Handler(Looper.getMainLooper())
    /** 시스템이나 다른 기능이 녹화를 멈췄을 때 */
    var onStopped: (() -> Unit)? = null

    val active get() = projection != null

    private fun realSize(ctx: Context): Triple<Int, Int, Int> {
        val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager
        val dm = ctx.resources.displayMetrics
        return if (Build.VERSION.SDK_INT >= 30) wm.currentWindowMetrics.bounds.let { Triple(it.width(), it.height(), dm.densityDpi) }
        else { val p = android.graphics.Point(); @Suppress("DEPRECATION") wm.defaultDisplay.getRealSize(p); Triple(p.x, p.y, dm.densityDpi) }
    }

    /** 허용 결과로 시작 (먼저 mediaProjection 종류의 포그라운드 서비스가 돌고 있어야 함) */
    fun start(ctx: Context, code: Int, data: Intent): Boolean {
        stop()
        val mp = (ctx.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager).getMediaProjection(code, data) ?: return false
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { main.post { clear(); onStopped?.invoke() } }
        }, main)
        projection = mp
        try {
            val (w, h, dpi) = realSize(ctx)
            // 화면을 작게 받아도 글자 인식에는 충분 (배터리 절약)
            val scale = if (w > 1440) 0.75f else 1f
            val rw = (w * scale).toInt(); val rh = (h * scale).toInt()
            val r = ImageReader.newInstance(rw, rh, PixelFormat.RGBA_8888, 2)
            reader = r; capScale = scale
            display = mp.createVirtualDisplay("morago-screen", rw, rh, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, main)
        } catch (_: Exception) { }
        return true
    }
    /** 받은 화면이 실제 화면의 몇 배 크기인지 */
    @Volatile var capScale = 1f; private set

    private fun clear() {
        try { display?.release() } catch (_: Exception) {}
        try { reader?.close() } catch (_: Exception) {}
        display = null; reader = null; projection = null
    }

    fun stop() {
        val p = projection
        clear()
        try { p?.stop() } catch (_: Exception) {}
    }

    /** 지금 화면 한 장 (실제 화면 좌표로 쓰려면 capScale로 나누기) */
    fun capture(): Bitmap? {
        val r = reader ?: return null
        val img = try { r.acquireLatestImage() } catch (_: Exception) { null } ?: return null
        return try {
            val plane = img.planes[0]
            val pxStride = plane.pixelStride; val rowStride = plane.rowStride
            val pad = (rowStride - pxStride * img.width) / pxStride
            val bmp = Bitmap.createBitmap(img.width + pad, img.height, Bitmap.Config.ARGB_8888)
            bmp.copyPixelsFromBuffer(plane.buffer)
            if (pad > 0) Bitmap.createBitmap(bmp, 0, 0, img.width, img.height) else bmp
        } catch (_: Exception) { null } finally { img.close() }
    }

    /** 다른 앱이 재생하는 소리 받기 (Morago 자신의 소리는 뺌) */
    @SuppressLint("MissingPermission")
    fun playbackRecorder(rate: Int = 16000): AudioRecord? {
        val mp = projection ?: return null
        if (Build.VERSION.SDK_INT < 29) return null
        val config = AudioPlaybackCaptureConfiguration.Builder(mp)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .excludeUid(Process.myUid())
            .build()
        val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
        val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        return try {
            AudioRecord.Builder().setAudioFormat(format).setBufferSizeInBytes(maxOf(minBuf * 2, 8192))
                .setAudioPlaybackCaptureConfig(config).build()
        } catch (_: Exception) { null }
    }
}
