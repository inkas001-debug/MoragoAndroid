package com.inkas001.morago.core

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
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
import android.os.ParcelFileDescriptor
import android.os.Process
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.CloseFullscreen
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.google.mlkit.genai.common.audio.AudioSource
import com.google.mlkit.genai.speechrecognition.SpeechRecognizer
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerResponse
import com.google.mlkit.genai.speechrecognition.speechRecognizerRequest
import com.inkas001.morago.MainActivity
import com.inkas001.morago.ui.InterpreterModel
import com.inkas001.morago.ui.TypeInput
import kotlinx.coroutines.*
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.OutputStream

/**
 * 내부 소리 통역: 다른 앱(유튜브 등)에서 나오는 소리를 직접 받아서 듣기.
 * MediaProjection + AudioPlaybackCapture (안드로이드 10 이상), 다른 앱 위에 자막 창 표시.
 */
object InternalAudio {
    const val SAMPLE_RATE = 16000
    /** 받은 소리를 넘겨줄 곳 (음성인식 엔진) */
    @Volatile var sink: ((ByteArray, Int) -> Unit)? = null
    var running by mutableStateOf(false)
    /** 입력칸 🎤용 짧은 내부 녹음이면 자막 창을 띄우지 않음 */
    @Volatile var forInput = false
    /** 자막 창의 ⏸: 소리 연결은 유지한 채 듣기만 쉼 */
    var paused by mutableStateOf(false)
    /** Morago 화면이 보이는 동안 자막 창 숨기기 */
    var overlayVisibility: ((Boolean) -> Unit)? = null
    fun setAppVisible(visible: Boolean) { overlayVisibility?.invoke(!visible) }
    var overlayLarge by mutableStateOf(false)
    /** Smart Talk 내부 소리: 바로 번역하지 않고 최근 15초만 들고 있다가 버튼으로 가져옴 */
    var clipMode by mutableStateOf(false)

    fun start(context: Context, resultCode: Int, data: Intent, clip: Boolean = false) {
        // 다른 용도로 이미 돌고 있으면 먼저 끄고 새로 시작
        if (running) context.stopService(Intent(context, CaptureService::class.java))
        clipMode = clip
        if (clip) ClipGrabber.reset()
        val i = Intent(context, CaptureService::class.java)
            .putExtra("code", resultCode).putExtra("data", data)
        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i) else context.startService(i)
    }

    fun stop(context: Context) {
        context.stopService(Intent(context, CaptureService::class.java))
        running = false
    }
}

class CaptureService : Service(), LifecycleOwner, SavedStateRegistryOwner {
    private var projection: MediaProjection? = null
    private var record: AudioRecord? = null
    private var thread: Thread? = null
    @Volatile private var capturing = false
    private var overlay: ComposeView? = null
    private val main = Handler(Looper.getMainLooper())

    // 자막 창(Compose)을 서비스에서 그리기 위한 수명 주기
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedState = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedState.savedStateRegistry

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        savedState.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 알림의 버튼 (Smart Talk 내부 소리)
        when (intent?.action) {
            ACT_GRAB -> { ClipGrabber.grabRecent(this); return START_NOT_STICKY }
            ACT_REC -> { ClipGrabber.toggleRecording(this); return START_NOT_STICKY }
            ACT_STOP -> { stopSelf(); return START_NOT_STICKY }
        }
        startAsForeground()
        val code = intent?.getIntExtra("code", 0) ?: 0
        @Suppress("DEPRECATION") val data: Intent? = intent?.getParcelableExtra("data")
        if (data == null || projection != null) return START_NOT_STICKY
        try {
            val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val mp = mpm.getMediaProjection(code, data) ?: run { stopSelf(); return START_NOT_STICKY }
            mp.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { main.post { InterpreterModel.stopFromService(); TypeInput.stopMic(); stopSelf() } }
            }, main)
            projection = mp
            startCapture(mp)
            if (InternalAudio.clipMode) showClipBar() else showOverlay()
            InternalAudio.running = true
        } catch (e: Exception) {
            InterpreterModel.errorMessage = "내부 소리를 받지 못했습니다: ${e.message}"
            stopSelf()
        }
        return START_NOT_STICKY
    }

    companion object {
        const val ACT_GRAB = "morago.grab"
        const val ACT_REC = "morago.rec"
        const val ACT_STOP = "morago.stop"
    }

    private fun action(act: String, req: Int) = PendingIntent.getService(this, req,
        Intent(this, CaptureService::class.java).setAction(act), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun buildNotification(): Notification {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel("capture", "내부 소리 통역", NotificationManager.IMPORTANCE_LOW))
        }
        val openIntent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (InternalAudio.clipMode) openIntent.putExtra("open", "smarttalk")
        val open = PendingIntent.getActivity(this, 0, openIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = NotificationCompat.Builder(this, "capture")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (InternalAudio.clipMode) {
            val text = when {
                ClipGrabber.busy -> "가져오는 중…"
                ClipGrabber.recording -> "● 녹음 중… 끝나면 [■ 녹음 끝]"
                ClipGrabber.lastText.isNotBlank() -> "가져옴: ${ClipGrabber.lastText}  (눌러서 보기)"
                else -> "영상을 보다가 [방금 ${ClipGrabber.SECONDS}초 가져오기]를 누르세요"
            }
            b.setContentTitle("Morago Smart Talk · 영상 소리 듣는 중")
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .addAction(0, "방금 ${ClipGrabber.SECONDS}초 가져오기", action(ACT_GRAB, 1))
                .addAction(0, if (ClipGrabber.recording) "■ 녹음 끝" else "● 녹음", action(ACT_REC, 2))
                .addAction(0, "끄기", action(ACT_STOP, 3))
        } else {
            b.setContentTitle("Morago 내부 소리 통역 중").setContentText("다른 앱의 소리를 듣고 번역하고 있습니다")
        }
        return b.build()
    }

    private fun startAsForeground() {
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0
        ServiceCompat.startForeground(this, 7, buildNotification(), type)
        if (InternalAudio.clipMode) ClipGrabber.onStateChanged = {
            main.post {
                if (projection != null) try {
                    (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(7, buildNotification())
                } catch (_: Exception) {}
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startCapture(mp: MediaProjection) {
        if (Build.VERSION.SDK_INT < 29) throw IllegalStateException("안드로이드 10 이상에서만 됩니다")
        val config = AudioPlaybackCaptureConfiguration.Builder(mp)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .excludeUid(Process.myUid())   // Morago 자신의 번역 음성은 제외
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(InternalAudio.SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()
        val minBuf = AudioRecord.getMinBufferSize(InternalAudio.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val r = AudioRecord.Builder().setAudioFormat(format).setBufferSizeInBytes(maxOf(minBuf * 2, 8192))
            .setAudioPlaybackCaptureConfig(config).build()
        record = r
        r.startRecording()
        capturing = true
        thread = Thread {
            val buf = ByteArray(3200)   // 0.1초
            while (capturing) {
                val n = r.read(buf, 0, buf.size)
                if (n <= 0) continue
                if (InternalAudio.clipMode) ClipGrabber.feed(buf, n)
                else if (!InternalAudio.paused) InternalAudio.sink?.invoke(buf, n)
            }
        }.also { it.start() }
    }

    private fun showOverlay() {
        if (!AppSettings.floatingWindow || InternalAudio.forInput || InternalAudio.clipMode) return
        if (Build.VERSION.SDK_INT >= 23 && !android.provider.Settings.canDrawOverlays(this)) return
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val dm = resources.displayMetrics
        val (savedW, savedH) = AppSettings.overlaySize()
        val minW = (200 * dm.density).toInt(); val minH = (110 * dm.density).toInt()
        val params = WindowManager.LayoutParams(
            if (savedW > 0) savedW else (dm.widthPixels * 0.94f).toInt(),
            if (savedH > 0) savedH else (220 * dm.density).toInt(),
            if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START; x = (dm.widthPixels * 0.03f).toInt(); y = 200 }
        val view = ComposeView(this)
        view.setViewTreeLifecycleOwner(this)
        view.setViewTreeSavedStateRegistryOwner(this)
        view.setContent {
            OverlayPanel(
                onDrag = { dx, dy ->
                    params.x += dx.toInt(); params.y += dy.toInt()
                    try { wm.updateViewLayout(view, params) } catch (_: Exception) {}
                },
                onResize = { dx, dy ->
                    // 오른쪽 아래 모서리를 끌어 가로·세로 크기 조절
                    params.width = (params.width + dx.toInt()).coerceIn(minW, dm.widthPixels)
                    params.height = (params.height + dy.toInt()).coerceIn(minH, dm.heightPixels)
                    try { wm.updateViewLayout(view, params) } catch (_: Exception) {}
                },
                onResizeEnd = { AppSettings.saveOverlaySize(params.width, params.height) },
                // ✕: 통역을 멈추고 자막 창을 닫은 뒤 Morago 동시통역 화면으로 돌아감
                onClose = {
                    InterpreterModel.stop()
                    startActivity(Intent(this, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                    stopSelf()
                },
                onOpenApp = {
                    startActivity(Intent(this, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                },
            )
        }
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        wm.addView(view, params)
        overlay = view
        InternalAudio.overlayVisibility = { show -> main.post { view.visibility = if (show) android.view.View.VISIBLE else android.view.View.GONE } }
        // 지금 Morago 화면이 보이면 숨긴 채로 시작
        view.visibility = android.view.View.GONE
    }

    /** Smart Talk 영상 소리: 모든 앱 위에 [⏪15초] [● 녹음] [✕] 작은 막대 */
    private fun showClipBar() {
        if (Build.VERSION.SDK_INT >= 23 && !android.provider.Settings.canDrawOverlays(this)) return
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val dm = resources.displayMetrics
        val (sx, sy) = AppSettings.clipBarPos()
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (sx >= 0) sx else (dm.widthPixels * 0.5f - 90 * dm.density).toInt()
            y = if (sy >= 0) sy else (dm.heightPixels * 0.62f).toInt()
        }
        val view = ComposeView(this)
        view.setViewTreeLifecycleOwner(this)
        view.setViewTreeSavedStateRegistryOwner(this)
        view.setContent {
            ClipBar(
                onDrag = { dx, dy ->
                    params.x = (params.x + dx.toInt()).coerceIn(0, dm.widthPixels - 60)
                    params.y = (params.y + dy.toInt()).coerceIn(0, dm.heightPixels - 60)
                    try { wm.updateViewLayout(view, params) } catch (_: Exception) {}
                },
                onDragEnd = { AppSettings.saveClipBarPos(params.x, params.y) },
                onGrab = { ClipGrabber.grabRecent(this) },
                onRecord = { ClipGrabber.toggleRecording(this) },
                // ✕: 듣기만 끄고 영상은 그대로
                onClose = { stopSelf() },
                onOpen = {
                    startActivity(Intent(this, MainActivity::class.java).putExtra("open", "smarttalk")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                },
            )
        }
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        wm.addView(view, params)
        overlay = view
        InternalAudio.overlayVisibility = { show -> main.post { view.visibility = if (show) android.view.View.VISIBLE else android.view.View.GONE } }
        view.visibility = android.view.View.GONE   // 지금은 Morago 화면이 보이므로 숨김
    }

    /** 최근 앱 목록에서 Morago를 밀어서 닫으면 소리 받기도 끔 */
    override fun onTaskRemoved(rootIntent: Intent?) {
        main.post { InterpreterModel.stopFromService(); TypeInput.stopMic() }
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        capturing = false
        try { record?.stop() } catch (_: Exception) {}
        try { record?.release() } catch (_: Exception) {}
        record = null
        try { projection?.stop() } catch (_: Exception) {}
        projection = null
        InternalAudio.overlayVisibility = null
        InternalAudio.paused = false
        overlay?.let { v -> try { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(v) } catch (_: Exception) {} }
        overlay = null
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        InternalAudio.running = false
        if (InternalAudio.clipMode) { ClipGrabber.onStateChanged = null; ClipGrabber.reset(); InternalAudio.clipMode = false }
        super.onDestroy()
    }
}

/** 다른 앱 위에 뜨는 통역 창 (위: 원문 · 아래: 번역). 위 막대로 이동, 오른쪽 아래 ◢ 로 크기 조절 */
@Composable
private fun OverlayPanel(
    onDrag: (Float, Float) -> Unit,
    onResize: (Float, Float) -> Unit,
    onResizeEnd: () -> Unit,
    onClose: () -> Unit,
    onOpenApp: () -> Unit,
) {
    val lines = InterpreterModel.lines
    // 소리로 다 읽은 줄(원문·번역)은 창에서 빼고, 읽는 중인 줄은 파란색. 읽기를 끈 경우에는 최근 줄을 그대로 보여 줌
    // 다 읽은 줄은 3초 더 보여 준 뒤 지움
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(500); now = System.currentTimeMillis() } }
    val visible = lines.filter { it.original.isNotBlank() }
    val recent = (if (InterpreterModel.speakOut)
        visible.filter { !it.skipped && (!it.spoken || now - it.spokenAt < 3000) } else visible).takeLast(6)
    val context = androidx.compose.ui.platform.LocalContext.current
    val blue = Color(0xFF6FB6FF)
    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(16.dp)).background(Color(0xEE1C1C1E))) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().pointerInput(Unit) {
                    detectDragGestures { change, drag -> change.consume(); onDrag(drag.x, drag.y) }
                }.padding(horizontal = 8.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.DragIndicator, null, tint = Color.White.copy(alpha = 0.6f), modifier = Modifier.size(18.dp))
                // 언어 표시: 누르면 ⇄ 바꾸기
                Text(" ${AppSettings.theirLang.name} ⇄ ${AppSettings.myLang.name}", color = Color.White.copy(alpha = 0.85f),
                    fontSize = 11.sp, maxLines = 1, modifier = Modifier.weight(1f).clickable { InterpreterModel.swapLanguagesInternal(context) })
                // ⏸ / ▶ 잠깐 멈춤
                val paused = InternalAudio.paused
                Icon(if (paused) Icons.Filled.PlayArrow else Icons.Filled.Pause, if (paused) "다시 듣기" else "잠깐 멈춤",
                    tint = Color.White, modifier = Modifier.size(30.dp).clickable {
                        InternalAudio.paused = !paused
                        if (!paused) Speaker.stop()
                    }.padding(6.dp))
                // AI 켜기/끄기
                val aiOn = AppSettings.aiRefine
                Text(if (aiOn && AppSettings.aiShort) "✨짧게" else "✨AI", fontSize = 11.sp, fontWeight = FontWeight.Bold,
                    color = if (aiOn) Color.White else Color.White.copy(alpha = 0.5f),
                    modifier = Modifier.padding(horizontal = 2.dp).clip(RoundedCornerShape(50))
                        .background(if (aiOn) Color(0xFF8E44EC) else Color.White.copy(alpha = 0.12f))
                        .clickable {
                            // 누를 때마다: 끄기 → 자세히 → 짧게 → 끄기
                            val toast = { t: String -> android.widget.Toast.makeText(context, t, android.widget.Toast.LENGTH_SHORT).show() }
                            when {
                                aiOn && AppSettings.aiShort -> { AppSettings.updateAiRefine(false); toast("AI 끔") }
                                aiOn -> { AppSettings.updateAiShort(true); toast("AI 짧게 (핵심만 의역)") }
                                !AppSettings.hasKey(AppSettings.refineEngine) -> toast("설정 → AI 번역에서 API 키를 넣어 주세요")
                                else -> { AppSettings.updateAiShort(false); AppSettings.updateAiRefine(true); toast("AI 자세히") }
                            }
                        }.padding(horizontal = 8.dp, vertical = 3.dp))
                // 번역 읽기(스피커) 켜기/끄기
                val speak = InterpreterModel.speakOut
                Icon(if (speak) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff, "읽기",
                    tint = if (speak) Color.White else Color.White.copy(alpha = 0.5f),
                    modifier = Modifier.size(30.dp).clickable {
                        InterpreterModel.speakOut = !speak
                        if (speak) Speaker.stop()
                    }.padding(6.dp))
                Icon(Icons.Filled.Close, "끄기", tint = Color.White,
                    modifier = Modifier.size(30.dp).clickable { onClose() }.padding(6.dp))
            }
            // 원문 (최신 줄이 아래에 보이도록)
            Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp), contentAlignment = Alignment.BottomStart) {
                Column {
                    if (recent.isEmpty()) Text(if (InterpreterModel.preparing) "음성인식 준비 중…" else "듣는 중…",
                        color = Color.White.copy(alpha = 0.6f), fontSize = 13.sp)
                    recent.forEachIndexed { i, l ->
                        val current = i == recent.size - 1
                        val speaking = Speaker.speakingId == l.id
                        Text(l.original, color = if (speaking) blue else if (current) Color.White else Color.White.copy(alpha = 0.55f),
                            fontSize = if (current) 15.sp else 12.sp)
                    }
                }
            }
            // 번역
            Box(Modifier.weight(1.2f).fillMaxWidth().background(Color(0xFF3B2A5C)).padding(horizontal = 12.dp, vertical = 4.dp),
                contentAlignment = Alignment.BottomStart) {
                Column {
                    recent.forEachIndexed { i, l ->
                        val current = i == recent.size - 1
                        val speaking = Speaker.speakingId == l.id
                        if (l.translated.isNotBlank()) Text(l.translated,
                            color = if (speaking) blue else if (current) Color.White else Color.White.copy(alpha = 0.6f),
                            fontSize = if (current) 17.sp else 13.sp, fontWeight = if (current) FontWeight.Medium else FontWeight.Normal)
                    }
                }
            }
        }
        // 크기 조절 손잡이 (오른쪽 아래)
        Box(
            Modifier.align(Alignment.BottomEnd).size(30.dp).pointerInput(Unit) {
                detectDragGestures(onDragEnd = { onResizeEnd() }) { change, drag -> change.consume(); onResize(drag.x, drag.y) }
            },
            contentAlignment = Alignment.BottomEnd,
        ) { Text("◢", color = Color.White.copy(alpha = 0.7f), fontSize = 16.sp, modifier = Modifier.padding(end = 4.dp, bottom = 2.dp)) }
    }
}

// MARK: 받은 소리(PCM)로 듣는 엔진

private val pcmScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

/** ML Kit 기기 안 인식에 소리를 파이프로 흘려보내기 */
class MlKitPcmHearing : Hearing {
    override val label = "기기 안 인식 (ML Kit) · 내부 소리"
    override var onPartial: (String) -> Unit = {}
    override var onFinal: (String) -> Unit = {}
    override var onLevel: (Float) -> Unit = {}
    override var onFail: (String) -> Unit = {}
    private var client: SpeechRecognizer? = null
    private var out: OutputStream? = null
    private var job: Job? = null
    private var running = false
    private var failures = 0

    override suspend fun prepare(lang: Lang): Boolean {
        if (!MlKitSpeech.ensure(lang, download = true)) return false
        client = MlKitSpeech.client(lang)
        return client != null
    }

    override fun start() {
        running = true
        InternalAudio.sink = { b, n -> try { out?.write(b, 0, n) } catch (_: Exception) {} }
        session()
    }

    private fun session() {
        val c = client ?: return
        job?.cancel()
        try { out?.close() } catch (_: Exception) {}
        val pipe = ParcelFileDescriptor.createPipe()
        out = ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])
        val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(InternalAudio.SAMPLE_RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
        job = pcmScope.launch {
            try {
                val src = AudioSource.fromPfd(pipe[0], AudioSource.Mode.STREAMING, format)
                c.startRecognition(speechRecognizerRequest { audioSource = src }).collect { r ->
                    when (r) {
                        is SpeechRecognizerResponse.PartialTextResponse -> if (r.text.isNotBlank()) onPartial(r.text.trim())
                        is SpeechRecognizerResponse.FinalTextResponse -> { failures = 0; if (r.text.isNotBlank()) onFinal(r.text.trim()) }
                        is SpeechRecognizerResponse.ErrorResponse -> throw r.e
                        else -> {}
                    }
                }
                if (running) session()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                failures++
                if (!running) return@launch
                if (failures >= 3) { running = false; onFail(e.message ?: "ML Kit 오류") }
                else { delay(500); if (running) session() }
            }
        }
    }

    override fun stop() {
        running = false
        InternalAudio.sink = null
        val c = client
        client = null
        try { out?.close() } catch (_: Exception) {}
        pcmScope.launch(NonCancellable) {
            try { c?.stopRecognition() } catch (_: Throwable) {}
            job?.cancel()
            try { c?.close() } catch (_: Throwable) {}
        }
    }
    override fun pause() {}
    override fun resume() {}
}

/** Vosk 에 소리를 바로 넣기 */
class VoskPcmHearing(private val context: Context) : Hearing {
    override val label = "Vosk 오프라인 인식 · 내부 소리"
    override var onPartial: (String) -> Unit = {}
    override var onFinal: (String) -> Unit = {}
    override var onLevel: (Float) -> Unit = {}
    override var onFail: (String) -> Unit = {}
    private var lang: Lang = Lang.find("en")
    private var model: Model? = null
    private var rec: Recognizer? = null
    private val main = Handler(Looper.getMainLooper())
    private var lastPartial = ""
    private var lastPartialAt = 0L

    override suspend fun prepare(lang: Lang): Boolean {
        this.lang = lang
        val path = VoskModels.modelPath(context, lang) ?: return false
        return try {
            withContext(Dispatchers.IO) { model = Model(path); rec = Recognizer(model, InternalAudio.SAMPLE_RATE.toFloat()) }
            true
        } catch (e: Throwable) { false }
    }

    private fun clean(s: String) = s.trim().let { if (lang.isCjk) it.replace(" ", "") else it }
        .let { if (lang.id == "zh-Hant") ChineseScript.toHant(it) else it }

    override fun start() {
        val r = rec ?: run { onFail("Vosk 모델이 없습니다"); return }
        InternalAudio.sink = { b, n ->
            try {
                if (r.acceptWaveForm(b, n)) {
                    val t = clean(JSONObject(r.result).optString("text"))
                    lastPartial = ""
                    if (t.isNotEmpty()) main.post { onFinal(t) }
                } else {
                    val now = System.currentTimeMillis()
                    if (now - lastPartialAt > 300) {
                        lastPartialAt = now
                        val t = clean(JSONObject(r.partialResult).optString("partial"))
                        if (t.isNotEmpty() && t != lastPartial) { lastPartial = t; main.post { onPartial(t) } }
                    }
                }
            } catch (_: Throwable) {}
        }
    }

    override fun stop() {
        InternalAudio.sink = null
        try { rec?.close() } catch (_: Throwable) {}
        try { model?.close() } catch (_: Throwable) {}
        rec = null; model = null
    }
    override fun pause() {}
    override fun resume() {}
}

/** 영상 위 작은 막대: ⠿ 끌기 · ⏪15초 · ● 녹음 · ✕. 가져오면 ✓ 와 문장 한 줄을 잠깐 보여 줌 (누르면 Smart Talk) */
@Composable
private fun ClipBar(
    onDrag: (Float, Float) -> Unit,
    onDragEnd: () -> Unit,
    onGrab: () -> Unit,
    onRecord: () -> Unit,
    onClose: () -> Unit,
    onOpen: () -> Unit,
) {
    val busy = ClipGrabber.busy
    val recording = ClipGrabber.recording
    var showDone by remember { mutableStateOf(false) }
    var doneText by remember { mutableStateOf("") }
    val first = remember { ClipGrabber.doneCount }
    LaunchedEffect(ClipGrabber.doneCount) {
        if (ClipGrabber.doneCount == first) return@LaunchedEffect
        doneText = ClipGrabber.lastText
        showDone = true
        delay(4000)
        showDone = false
    }
    // 녹음 중 ● 깜박임
    var blink by remember { mutableStateOf(true) }
    LaunchedEffect(recording) { while (recording) { delay(500); blink = !blink }; blink = true }

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Row(
            Modifier.clip(RoundedCornerShape(50)).background(Color(0xCC1C1C1E)).padding(horizontal = 4.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(width = 22.dp, height = 34.dp).pointerInput(Unit) {
                    detectDragGestures(onDragEnd = { onDragEnd() }) { change, drag -> change.consume(); onDrag(drag.x, drag.y) }
                },
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Filled.DragIndicator, "옮기기", tint = Color.White.copy(alpha = 0.6f), modifier = Modifier.size(18.dp)) }
            // ⏪15초
            Box(
                Modifier.height(34.dp).clip(RoundedCornerShape(50)).clickable(enabled = !busy) { onGrab() }
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    when { busy -> "⋯"; showDone -> "✓"; else -> "⏪${ClipGrabber.SECONDS}초" },
                    color = if (showDone) Color(0xFF34C759) else Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                )
            }
            // ● 녹음
            Box(
                Modifier.size(34.dp).clip(RoundedCornerShape(50)).clickable(enabled = !busy) { onRecord() },
                contentAlignment = Alignment.Center,
            ) {
                if (recording) Box(Modifier.size(14.dp).clip(RoundedCornerShape(3.dp)).background(Color(0xFFFF3B30).copy(alpha = if (blink) 1f else 0.35f)))
                else Box(Modifier.size(16.dp).clip(RoundedCornerShape(50)).background(Color(0xFFFF3B30)))
            }
            // ✕
            Box(
                Modifier.size(34.dp).clip(RoundedCornerShape(50)).clickable { onClose() },
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Filled.Close, "끄기", tint = Color.White.copy(alpha = 0.85f), modifier = Modifier.size(18.dp)) }
        }
        if (recording) {
            Text("녹음 중 · ■ 누르면 끝", color = Color.White, fontSize = 11.sp,
                modifier = Modifier.padding(top = 3.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xCCFF3B30)).padding(horizontal = 8.dp, vertical = 2.dp))
        } else if (showDone && doneText.isNotBlank()) {
            Text(doneText, color = Color.White, fontSize = 12.sp, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 3.dp).widthIn(max = 260.dp).clip(RoundedCornerShape(8.dp))
                    .background(Color(0xCC5E5CE6)).clickable { onOpen() }.padding(horizontal = 8.dp, vertical = 3.dp))
        }
    }
}
