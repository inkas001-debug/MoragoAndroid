package com.inkas001.morago.core

import android.annotation.SuppressLint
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

/** 영상 자막용: 휴대폰 안의 소리를 계속 받아 문장(말 → 0.7초 조용, 최대 8초) 단위로 LiveSubs에 넘김 */
class SubsService : Service() {
    private var projection: MediaProjection? = null
    private var record: AudioRecord? = null
    @Volatile private var capturing = false
    private val main = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("subs", "영상 자막", NotificationManager.IMPORTANCE_LOW))
        val n = NotificationCompat.Builder(this, "subs").setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Morago 영상 자막 중").setContentText("채팅 도우미 창에 자막을 보여 주고 있습니다").setOngoing(true).build()
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0
        ServiceCompat.startForeground(this, 11, n, type)
        val code = intent?.getIntExtra("code", 0) ?: 0
        @Suppress("DEPRECATION") val data: Intent? = intent?.getParcelableExtra("data")
        if (data == null || projection != null) return START_NOT_STICKY
        try {
            if (Build.VERSION.SDK_INT < 29) throw IllegalStateException("안드로이드 10 이상에서만 됩니다")
            val mp = (getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager).getMediaProjection(code, data)
                ?: throw IllegalStateException("허용을 받지 못했습니다")
            mp.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { main.post { LiveSubs.stoppedBySystem("자막 꺼짐 (녹화가 멈췄습니다)"); stopSelf() } }
            }, main)
            projection = mp
            capture(mp)
        } catch (e: Exception) {
            LiveSubs.stoppedBySystem("자막을 시작하지 못했습니다: ${e.message}")
            stopSelf()
        }
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun capture(mp: MediaProjection) {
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
        record = r
        r.startRecording()
        capturing = true
        Thread {
            val buf = ShortArray(1600)    // 0.1초
            val bytes = ByteArray(3200)
            var cur = ByteArrayOutputStream()
            var heard = false; var quietMs = 0; var lenMs = 0; var ep = 0
            while (capturing) {
                val n = r.read(buf, 0, buf.size)
                if (n <= 0) continue
                var peak = 0
                for (i in 0 until n) {
                    val v = abs(buf[i].toInt()); if (v > peak) peak = v
                    bytes[i * 2] = (buf[i].toInt() and 0xff).toByte(); bytes[i * 2 + 1] = (buf[i].toInt() shr 8 and 0xff).toByte()
                }
                val ms = n * 1000 / rate
                if (peak > 700) {
                    if (!heard) { ep = LiveSubs.epoch; LiveSubs.setHearing(true) }
                    heard = true; quietMs = 0
                } else quietMs += ms
                if (heard) { cur.write(bytes, 0, n * 2); lenMs += ms }
                // 문장 끝: 말한 뒤 0.7초 조용 / 너무 길면 8초에서 자름
                if (heard && (quietMs >= 700 || lenMs >= 8000)) {
                    if (lenMs - quietMs >= 500) LiveSubs.feed(cur.toByteArray(), ep)
                    cur = ByteArrayOutputStream(); heard = false; quietMs = 0; lenMs = 0
                    LiveSubs.setHearing(false)
                }
            }
        }.start()
    }

    override fun onDestroy() {
        capturing = false
        try { record?.stop(); record?.release() } catch (_: Exception) {}
        record = null
        try { projection?.stop() } catch (_: Exception) {}
        projection = null
        super.onDestroy()
    }
}
