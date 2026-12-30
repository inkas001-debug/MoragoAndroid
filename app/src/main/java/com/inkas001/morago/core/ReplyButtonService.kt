package com.inkas001.morago.core

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Rect
import android.os.Build
import android.os.IBinder
import android.util.TypedValue
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.*

/**
 * 채팅 도우미 (접근성 없이).
 * - 💬: '다른 앱 위에 표시' 권한으로 띄움. Morago를 켜 둔 동안만 (Morago 화면 안·실시간 통역 중에는 숨김)
 * - 💬를 글 위에 놓기: 화면을 한 장 받아 그 자리의 글자를 읽어서(OCR) 번역 · 화면·소리 받기는 처음 한 번 허용
 * - 💬 누르기: 복사한 글·화면의 최근 글·영상 자막·답장 쓰기 중에서 고르기
 * - 고른 답장은 복사 → 입력칸을 길게 눌러 붙여넣기
 */
class ReplyButtonService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main +
        CoroutineExceptionHandler { _, t -> noteError(t) })
    private var wm: WindowManager? = null
    private var popup: ChatPopup? = null
    private var bubble: FloatBubble? = null
    /** Morago를 켜 둔 동안 (닫으면 💬도 사라짐) */
    private var appSession = false
    /** ✕로 닫음 → Morago를 다시 열면 보임 */
    private var dismissed = false
    private var forced = false
    /** 허용을 받은 뒤 할 일 */
    private var pending: (() -> Unit)? = null

    companion object {
        @Volatile var instance: ReplyButtonService? = null
        private const val NOTIF = 21

        /** Morago를 열 때 켜기 (채팅 도우미 켜짐 + '다른 앱 위에 표시' 허용 시) */
        /** 마지막으로 켜지 못한 이유 (설정 화면 진단용) */
        @Volatile var startError: String? = null

        fun startIfAllowed(ctx: Context): String? {
            AppSettings.init(ctx)
            if (!AppSettings.chatHelperOn) return "채팅 도우미 스위치가 꺼져 있어요"
            if (!android.provider.Settings.canDrawOverlays(ctx)) return "'다른 앱 위에 표시'가 허용되지 않았어요"
            if (instance != null) return null
            val i = Intent(ctx, ReplyButtonService::class.java)
            return try {
                if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i); null
            } catch (e: Exception) { "시작 실패: ${e.javaClass.simpleName} ${e.message ?: ""}".also { startError = it } }
        }
        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, ReplyButtonService::class.java)) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun notifyForeground(withProjection: Boolean) {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("helper", "채팅 도우미", NotificationManager.IMPORTANCE_MIN))
        val n = NotificationCompat.Builder(this, "helper").setSmallIcon(android.R.drawable.ic_menu_edit)
            .setContentTitle("Morago 채팅 도우미")
            .setContentText(if (withProjection) "화면 글자 읽기·영상 자막을 쓸 수 있어요 · Morago를 닫으면 꺼져요" else "💬로 번역 · Morago를 닫으면 꺼져요")
            .setOngoing(true).build()
        val type = when {
            Build.VERSION.SDK_INT >= 34 && withProjection -> ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            Build.VERSION.SDK_INT >= 34 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            Build.VERSION.SDK_INT >= 29 && withProjection -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            else -> 0
        }
        try { ServiceCompat.startForeground(this, NOTIF, n, type) }
        catch (e: Exception) {
            startError = "포그라운드 시작 실패: ${e.javaClass.simpleName} ${e.message ?: ""}"; noteError(e)
            // 종류 없이 다시 시도 (안드로이드 13 이하)
            if (Build.VERSION.SDK_INT < 34) try { startForeground(NOTIF, n) } catch (_: Exception) {}
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        AppSettings.init(this)
        try { notifyForeground(false) } catch (e: Throwable) { startError = "알림 시작 실패: ${e.message}"; noteError(e) }
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        appSession = com.inkas001.morago.moragoOpen
        bubble = FloatBubble(this, wm!!, onTap = { bubbleTap() }, onDropAt = { x, y -> dropAt(x, y) },
            onDismiss = { dismissed = true; toast("💬 닫음 · Morago를 다시 열면 나타나요") })
        ReplyButtonServiceHook.onAppVisible = { scope.launch { updateBubble() } }
        ScreenHub.onStopped = {
            LiveSubs.stoppedBySystem("자막 꺼짐 (화면·소리 받기가 멈췄어요)")
            notifyForeground(false)
        }
        updateBubble()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int { updateBubble(); return START_NOT_STICKY }

    override fun onDestroy() {
        LiveSubs.stop(this)
        ScreenHub.stop()
        try { popup?.close() } catch (_: Exception) {}
        bubble?.remove()
        ReplyButtonServiceHook.onAppVisible = null
        instance = null
        scope.cancel()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        scope.launch { delay(300); bubble?.fitToScreen() }
    }

    private fun noteError(t: Throwable) {
        try {
            android.util.Log.e("Morago", "chat helper error", t)
            getSharedPreferences("bubble", 0).edit().putString("lastError",
                "${java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.KOREA).format(java.util.Date())} ${t.javaClass.simpleName}: ${t.message ?: ""}").apply()
        } catch (_: Throwable) {}
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()
    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun readClip(): String? = try {
        (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).primaryClip
            ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()?.trim()
    } catch (e: Exception) { null }

    // ---------- 💬 보이기 ----------
    private fun liveNow() = InternalAudio.running || com.inkas001.morago.ui.InterpreterModel.isRunning

    fun setAppSession(on: Boolean) {
        if (appSession == on) return
        appSession = on
        if (on) dismissed = false
        updateBubble()
    }

    fun refreshBubble() = updateBubble()

    fun updateBubble() {
        val b = bubble ?: return
        val subsSmall = popup?.mode == ChatPopup.Mode.SUBS_SMALL
        val inMorago = InternalAudio.moragoOnScreen
        b.setIcon(if (LiveSubs.running) "📺" else "💬")
        val show = forced || (subsSmall && !inMorago) ||
            (AppSettings.chatHelperOn && appSession && !dismissed && popup?.isShowing != true && !inMorago && !liveNow())
        if (show) b.show() else b.hide()
    }

    fun bubbleStatus(): String {
        val b = bubble ?: return "💬 준비 안 됨"
        return when {
            b.lastError != null -> b.lastError!!
            b.visible -> "💬 표시 중"
            !AppSettings.chatHelperOn -> "💬 숨김: 채팅 도우미 꺼짐"
            InternalAudio.moragoOnScreen -> "💬 숨김: Morago 화면에서는 숨김 (다른 앱으로 가면 보임)"
            else -> "💬 숨김"
        }
    }
    fun forceBubble(): String { forced = true; bubble?.show(); scope.launch { delay(4000); forced = false; updateBubble() }; return bubbleStatus() }

    fun stopAll() { LiveSubs.stop(this); popup?.close(); bubble?.hide() }

    // ---------- 팝업 ----------
    private fun makePopup(): ChatPopup? {
        popup?.let { return it }
        val p = ChatPopup(this, wm ?: return null, scope) { t -> insertNow(t) }
        p.onSubsSmall = { _ -> updateBubble() }
        popup = p
        return p
    }

    fun showPopup(text: String) {
        val p = makePopup() ?: return
        p.onClosed = { updateBubble() }
        bubble?.hide()
        p.show(text)
    }

    /** 고른 답장: 이미 복사됨 → 붙여넣기 안내 (접근성 없이는 입력칸에 직접 넣을 수 없음) */
    private fun insertNow(t: String) { toast("복사했어요 · 채팅 입력칸을 길게 눌러 '붙여넣기' 하세요") }
    fun insertLater(t: String) = insertNow(t)

    // ---------- 화면·소리 받기 허용 ----------
    /** 허용되어 있으면 바로, 아니면 허용 창을 띄우고 허용되면 실행 */
    private fun withScreen(action: () -> Unit) {
        if (ScreenHub.active) { action(); return }
        pending = action
        toast("처음 한 번: '녹화/전송 시작' 창에서 [시작]을 눌러 주세요 (Morago를 켜 둔 동안 유지)")
        startActivity(Intent(this, com.inkas001.morago.VoiceGrabActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
    }
    fun onProjection(code: Int, data: Intent) {
        notifyForeground(true)
        val ok = try { ScreenHub.start(this, code, data) } catch (e: Exception) { noteError(e); false }
        if (!ok) { toast("화면·소리 받기를 시작하지 못했어요"); pending = null; updateBubble(); return }
        val a = pending; pending = null
        scope.launch { delay(400); a?.invoke() }
    }
    fun onProjectionDenied() { pending = null; toast("허용하지 않아 화면 글자를 읽을 수 없어요"); updateBubble() }

    // ---------- 💬를 놓았을 때: 그 자리의 글자 읽기 ----------
    private fun ocrLang(): String? = ChatAssist.replyTarget().id.takeIf { it == "ja" || it == "zh" || it == "zh-Hant" } ?: "ko"

    /** 화면 한 장 → 글자 덩어리 (실제 화면 좌표) */
    private suspend fun scanScreen(): List<Pair<Rect, String>> {
        // 💬·팝업이 찍히지 않게 잠깐 숨기고 받기
        bubble?.hide()
        delay(260)
        val bmp = withContext(Dispatchers.Default) { ScreenHub.capture() }
        updateBubble()
        if (bmp == null) return emptyList()
        val blocks = try { TextScanner.scan(bmp, ocrLang(), sampleColors = false) } catch (e: Exception) { noteError(e); emptyList() }
        val s = ScreenHub.capScale
        return blocks.map { b ->
            Rect((b.rect.left / s).toInt(), (b.rect.top / s).toInt(), (b.rect.right / s).toInt(), (b.rect.bottom / s).toInt()) to b.text
        }
    }

    /** 음성 메시지 표시: 재생 시간(0:05, 1:12, 00:07 · 글자 인식이 '.'이나 'O'로 읽은 것 포함) 또는 '음성' 같은 말 */
    private fun looksVoice(t: String): Boolean {
        val s = t.trim().lowercase().replace('o', '0').replace('O', '0')
        if (s.length > 24) return false
        // 채팅 보낸 시각(오전 2:03, 14:03 PM 등)은 제외
        if (Regex("오전|오후|am|pm|午前|午後|上午|下午").containsMatchIn(s)) return false
        if (Regex("(^|[^0-9])0?[0-9][:.][0-5][0-9]($|[^0-9])").containsMatchIn(s)) return true
        return listOf("음성", "보이스", "voice", "audio", "ボイス", "音声", "语音", "語音").any { s.contains(it) }
    }

    private fun dropAt(x: Int, y: Int) = withScreen {
        scope.launch {
            toast("🔍 글자 읽는 중…")
            val blocks = scanScreen()
            val pad = dp(14)
            val hit = blocks.filter { (r, _) -> Rect(r.left - pad, r.top - pad, r.right + pad, r.bottom + pad).contains(x, y) }
                .minByOrNull { it.first.width() * it.first.height() }
            // 재생 버튼·파형 위에 놓아도: 같은 줄(위아래 48dp 안)에 재생 시간이 있으면 음성 메시지
            val row = dp(48)
            val voiceNear = blocks.any { (r, t) -> kotlin.math.abs(r.centerY() - y) < row && kotlin.math.abs(r.centerX() - x) < resources.displayMetrics.widthPixels * 0.45 && looksVoice(t) }
            when {
                (hit != null && looksVoice(hit.second)) || ((hit == null || hit.second.length <= 12) && voiceNear) -> startVoiceGrab()
                hit != null -> showPopup(hit.second)
                else -> {
                    // 주변에 글자가 거의 없으면 영상으로 보고 자막 시작
                    val h = resources.displayMetrics.heightPixels
                    val near = blocks.count { (r, _) -> kotlin.math.abs(r.centerY() - y) < h / 5 }
                    if (near <= 1) startSubs()
                    else toast("여기서는 글자를 찾지 못했어요 · 글자 위에 정확히 놓아 주세요")
                }
            }
        }
    }

    // ---------- 💬 누르기: 고르기 ----------
    private fun bubbleTap() {
        if (popup?.mode == ChatPopup.Mode.SUBS_SMALL) { popup?.showSubs(); bubble?.hide(); return }
        val clip = readClip()
        if (ScreenHub.active) {
            scope.launch {
                val dmH = resources.displayMetrics.heightPixels
                val msgs = scanScreen().filter { (r, t) -> r.top > dmH * 0.1 && t.length >= 2 &&
                    !Regex("^(오전|오후)?\\s?\\d{1,2}:\\d{2}$|^\\d+$").matches(t) }
                    .sortedBy { it.first.top }.map { it.second }.distinct().takeLast(6)
                openPicker(msgs, clip)
            }
        } else openPicker(emptyList(), clip)
    }

    private fun openPicker(msgs: List<String>, clip: String?) {
        val p = makePopup() ?: return
        p.onClosed = { updateBubble() }
        bubble?.hide()
        p.showPicker(msgs, clip, onPick = { picked -> if (picked.isBlank()) showPopup("") else showPopup(picked) }, onSubs = { startSubs() })
    }

    // ---------- 영상 자막 ----------
    private fun startSubs() {
        if (LiveSubs.running) { makePopup()?.showSubs(); return }
        if (AppSettings.apiKey(Engine.GEMINI).isBlank()) { toast("영상 자막은 AI(Gemini) 키가 있어야 합니다 (설정에서 넣어 주세요)"); return }
        withScreen {
            if (!LiveSubs.start(this)) { toast("소리를 받지 못했어요"); return@withScreen }
            onSubsStarted()
        }
    }
    fun onSubsStarted() {
        scope.launch {
            delay(200)
            val p = makePopup() ?: return@launch
            p.onClosed = { updateBubble() }
            p.showSubs(smallView = true)
            toast("📺 자막 시작 · 📺를 누르면 크게 보고, 끄거나 언어를 바꿀 수 있어요")
            updateBubble()
        }
    }
    fun onSubsCancelled() { toast("영상 자막을 취소했습니다"); updateBubble() }

    // ---------- 음성 메시지 ----------
    @Volatile private var grabbing = false
    private fun startVoiceGrab() {
        if (AppSettings.apiKey(Engine.GEMINI).isBlank()) { toast("음성 메시지는 AI(Gemini) 키가 있어야 받아 적을 수 있습니다"); return }
        if (grabbing) return
        val r = ScreenHub.playbackRecorder() ?: run { toast("소리를 받지 못했어요"); return }
        grabbing = true
        toast("🎙 음성 메시지 재생 버튼을 눌러 주세요 · 듣고 받아 적어요")
        try { r.startRecording() } catch (_: Exception) { grabbing = false; toast("소리를 받지 못했어요"); return }
        Thread {
            val rate = 16000
            val out = java.io.ByteArrayOutputStream()
            val buf = ShortArray(1600); val bytes = ByteArray(3200)
            var heard = false; var quietMs = 0; var totalMs = 0
            while (totalMs < 75_000) {
                val n = r.read(buf, 0, buf.size)
                if (n <= 0) continue
                var peak = 0
                for (i in 0 until n) { val v = kotlin.math.abs(buf[i].toInt()); if (v > peak) peak = v
                    bytes[i * 2] = (buf[i].toInt() and 0xff).toByte(); bytes[i * 2 + 1] = (buf[i].toInt() shr 8 and 0xff).toByte() }
                val ms = n * 1000 / rate; totalMs += ms
                if (peak > 600) { heard = true; quietMs = 0 } else quietMs += ms
                if (heard) out.write(bytes, 0, n * 2)
                if (heard && quietMs > 1500) break
                if (!heard && totalMs > 15_000) break   // 15초 안에 재생하지 않으면 그만
            }
            try { r.stop(); r.release() } catch (_: Exception) {}
            grabbing = false
            val pcm = out.toByteArray()
            scope.launch { onVoiceGrabbed(if (heard) pcm else null, if (heard) null else "소리가 들리지 않았어요 (재생하지 않았거나 이 앱이 소리 가져오기를 막았어요)") }
        }.start()
    }

    fun onVoiceGrabbed(pcm: ByteArray?, error: String?) {
        scope.launch {
            if (error != null) { toast(error); updateBubble(); return@launch }
            if (pcm == null || pcm.size < 16000) { toast("소리를 받지 못했습니다"); updateBubble(); return@launch }
            toast("🎙 받아 적는 중…")
            val heard = try { AutoLang.transcribe(pcm, ChatAssist.replyTarget(), ChatAssist.mine()) } catch (e: Exception) { null }
            if (heard == null || heard.text.isBlank()) { toast("말소리를 알아듣지 못했습니다"); updateBubble(); return@launch }
            showPopup("🎙 " + heard.text)
        }
    }
}
