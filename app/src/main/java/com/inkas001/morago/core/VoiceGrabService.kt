package com.inkas001.morago.core

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.io.ByteArrayOutputStream
import kotlin.math.abs

/**
 * 음성 메시지 한 개 받기: 다른 앱이 재생하는 소리를 휴대폰 안에서 녹음.
 * 소리가 나오다 1.5초 조용하면 끝, 처음 7초 동안 소리가 없으면 포기, 최대 60초.
 */
class VoiceGrabService : Service() {
    private var projection: MediaProjection? = null
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var done = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("voicegrab", "음성 메시지 듣기", NotificationManager.IMPORTANCE_LOW))
        val n: Notification = NotificationCompat.Builder(this, "voicegrab").setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Morago 음성 메시지 듣는 중").setOngoing(true).build()
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0
        ServiceCompat.startForeground(this, 9, n, type)
        val code = intent?.getIntExtra("code", 0) ?: 0
        @Suppress("DEPRECATION") val data: Intent? = intent?.getParcelableExtra("data")
        if (data == null || projection != null) return START_NOT_STICKY
        try {
            if (Build.VERSION.SDK_INT < 29) throw IllegalStateException("안드로이드 10 이상에서만 됩니다")
            val mp = (getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager).getMediaProjection(code, data)
                ?: throw IllegalStateException("허용을 받지 못했습니다")
            mp.registerCallback(object : MediaProjection.Callback() { override fun onStop() { done = true } }, main)
            projection = mp
            record(mp)
        } catch (e: Exception) {
            finish(null, "음성을 받지 못했습니다: ${e.message}")
        }
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun record(mp: MediaProjection) {
        val rate = 16000
        val config = AudioPlaybackCaptureConfiguration.Builder(mp)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .excludeUid(Process.myUid())
            .build()
        val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
        val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val r = AudioRecord.Builder().setAudioFormat(format).setBufferSizeInBytes(maxOf(minBuf * 2, 8192))
            .setAudioPlaybackCaptureConfig(config).build()
        r.startRecording()
        // 녹음이 시작되면 음성 메시지를 눌러 재생
        main.postDelayed({ ReplyButtonService.instance?.tapVoiceMessage() }, 400)
        Thread {
            val out = ByteArrayOutputStream()
            val buf = ShortArray(1600)   // 0.1초
            val bytes = ByteArray(3200)
            var heard = false; var quietMs = 0; var totalMs = 0
            while (!done && totalMs < 60_000) {
                val n = r.read(buf, 0, buf.size)
                if (n <= 0) continue
                var peak = 0
                for (i in 0 until n) { val v = abs(buf[i].toInt()); if (v > peak) peak = v
                    bytes[i * 2] = (buf[i].toInt() and 0xff).toByte(); bytes[i * 2 + 1] = (buf[i].toInt() shr 8 and 0xff).toByte() }
                val ms = n * 1000 / rate; totalMs += ms
                if (peak > 600) { heard = true; quietMs = 0 } else quietMs += ms
                if (heard) out.write(bytes, 0, n * 2)
                if (heard && quietMs > 1500) break
                if (!heard && totalMs > 7000) break
            }
            try { r.stop(); r.release() } catch (_: Exception) {}
            val pcm = out.toByteArray()
            main.post { finish(if (heard) pcm else null, if (heard) null else "소리가 들리지 않았습니다 (재생이 안 됐거나 이 앱이 소리 가져오기를 막았어요)") }
        }.start()
    }

    private fun finish(pcm: ByteArray?, error: String?) {
        try { projection?.stop() } catch (_: Exception) {}
        projection = null
        ReplyButtonService.instance?.onVoiceGrabbed(pcm, error)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }
}
