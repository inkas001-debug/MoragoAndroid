package com.inkas001.morago.core

import android.accessibilityservice.AccessibilityService
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.*

/**
 * 떠 있는 🌐 번역 버튼.
 * 채팅 입력칸에 내 언어(한국어)로 쓰면 입력칸 위에 작은 버튼이 뜨고,
 * - 누르면: 채팅 말투로 자연스럽게 번역해서 입력칸 글을 바꿔 넣음 (전송은 직접)
 * - 길게 누르면: 2~3가지 표현을 보여 주고 골라서 넣기
 * 버튼을 눌렀을 때만 그 입력칸 글을 읽음.
 */
class ReplyButtonService : AccessibilityService() {
    private var guardInstalled = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main +
        kotlinx.coroutines.CoroutineExceptionHandler { _, t -> noteError(t) })

    /** 오류가 나도 서비스가 죽지 않게: 기록만 남김 (서비스가 죽으면 안드로이드가 접근성을 꺼 버림) */
    private fun noteError(t: Throwable) {
        try {
            android.util.Log.e("Morago", "chat helper error", t)
            getSharedPreferences("bubble", 0).edit()
                .putString("lastError", "${java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.KOREA).format(java.util.Date())} " +
                    "${t.javaClass.simpleName}: ${t.message ?: ""} @ ${t.stackTrace.firstOrNull { it.className.contains("morago") } ?: ""}")
                .apply()
        } catch (_: Throwable) {}
    }
    private var wm: WindowManager? = null
    private var button: TextView? = null
    private var panel: View? = null
    private var target: AccessibilityNodeInfo? = null
    private var busy = false

    private var chatInput: AccessibilityNodeInfo? = null
    private var chatPackage: String? = null

    /** 채팅 앱의 입력칸 찾기: 메뉴·팝업이 떠 있어도 모든 창을 뒤져서 그 앱 창에서 */
    private fun findChatInput(): AccessibilityNodeInfo? {
        rootInActiveWindow?.takeIf { it.packageName?.toString() != packageName }?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?.takeIf { it.isEditable && !it.isPassword }?.let { return it }
        val roots = try { windows.mapNotNull { it.root } } catch (e: Exception) { emptyList() }
        val pkg = chatPackage
        val mine = roots.filter { it.packageName?.toString() != packageName && (pkg == null || it.packageName?.toString() == pkg) }
        for (r in mine + listOfNotNull(rootInActiveWindow)) findEditable(r)?.let { return it }
        return null
    }

    /** 입력칸에 글 넣기: 바로 넣기 → 안 되면 붙여넣기(클립보드에 이미 있음) */
    private fun putInto(n: AccessibilityNodeInfo, t: String): Boolean {
        n.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        n.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, t) }
        if (n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            n.refresh()
            if (n.text?.toString()?.contains(t.take(10)) != false) return true
        }
        // 일부 앱(직접 만든 입력칸)은 바로 넣기가 안 됨 → 붙여넣기
        if (n.performAction(AccessibilityNodeInfo.ACTION_PASTE)) return true
        return false
    }
    private var popup: ChatPopup? = null

    private fun readClip(): String? = try {
        (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).primaryClip
            ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()?.trim()
    } catch (e: Exception) { null }

    /** 채팅 도우미를 껐을 때 떠 있는 것 모두 닫기 */
    fun stopAll() { LiveSubs.stop(this); popup?.close(); hideAll(); bubble?.hide() }

    private fun makePopup(): ChatPopup? {
        popup?.let { return it }
        val p = ChatPopup(this, wm ?: return null, scope) { t -> insertNow(t) }
        p.onSubsSmall = { _ -> updateBubble() }
        popup = p
        return p
    }

    /** 채팅 앱 위에 번역 팝업 (앱을 바꾸지 않음) */
    fun showPopup(text: String) {
        if (chatInput == null) chatInput = findChatInput()
        val p = makePopup() ?: return
        p.onClosed = { updateBubble() }
        hideButton()
        bubble?.hide()
        p.show(text)
    }

    /** 고른 문장을 기억해 둔 채팅 입력칸에 바로 넣기 */
    private fun insertNow(t: String) {
        scope.launch {
            repeat(8) { i ->
                delay(if (i == 0) 200 else 250)
                val n = chatInput?.takeIf { it.refresh() && it.isEditable } ?: findChatInput()
                if (n != null && putInto(n, t)) { toast("입력칸에 넣었습니다 · 전송을 누르세요"); return@launch }
                chatInput = null
            }
            toast("입력칸에 넣지 못해 복사해 두었습니다 · 입력칸을 길게 눌러 붙여넣기 하세요")
        }
    }

    companion object {
        /** 켜져 있을 때만 (번역창에서 고른 답장을 채팅 입력칸에 넣을 때 씀) */
        @Volatile var instance: ReplyButtonService? = null
    }

    /** 번역창이 닫히고 채팅 앱이 다시 보이면 입력칸에 넣기 */
    fun insertLater(t: String) {
        scope.launch {
            repeat(6) {
                delay(250)
                val root = rootInActiveWindow
                if (root != null && root.packageName?.toString() != packageName) {
                    val node = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }
                        ?: findEditable(root)
                    if (node != null && putInto(node, t)) { toast("입력칸에 넣었습니다 · 전송을 누르세요"); return@launch }
                }
            }
            toast("입력칸을 찾지 못해 복사해 두었습니다 · 붙여넣기 하세요")
        }
    }

    /** 화면에서 글을 쓸 수 있는 칸 찾기 (아래쪽에 있는 것 우선 = 채팅 입력칸) */
    private fun findEditable(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var best: AccessibilityNodeInfo? = null; var bestY = -1
        fun walk(x: AccessibilityNodeInfo?, depth: Int) {
            if (x == null || depth > 40) return
            if (x.isEditable && !x.isPassword) {
                val r = Rect(); x.getBoundsInScreen(r)
                if (r.bottom > bestY) { bestY = r.bottom; best = x }
            }
            for (i in 0 until x.childCount) walk(x.getChild(i), depth + 1)
        }
        walk(n, 0)
        return best
    }

    /** 💬·팝업(우리 화면 조각)에서 난 오류는 앱을 죽이지 않고 삼킴 → 접근성이 꺼지지 않음 */
    private fun installCrashGuard() {
        if (guardInstalled) return
        guardInstalled = true
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            while (true) {
                try { android.os.Looper.loop() }
                catch (t: Throwable) {
                    val ours = t.stackTrace.any { s -> listOf("ReplyButtonService", "FloatBubble", "ChatPopup", "ChatAssist").any { s.className.contains(it) } }
                    if (!ours) throw t
                    noteError(t)
                    try { popup?.close(); bubble?.let { it.remove(); updateBubble(currentPkg) } } catch (_: Throwable) {}
                }
            }
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // 가로/세로가 바뀌면 💬를 새 화면 안으로 옮김
        scope.launch { delay(300); bubble?.fitToScreen() }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        installCrashGuard()
        instance = this
        AppSettings.init(this)
        TranslationMemory.init(this)
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        bubble = FloatBubble(this, wm!!, onTap = { bubbleTap() }, onDrop = { t -> startPopupFrom(t) },
            onDropVoice = { x, y -> startVoiceGrab(x, y) },
            onDropVideo = { startSubs() },
            onDropNothing = { toast("여기서는 번역할 글·음성·영상을 찾지 못했어요") },
            onDismiss = { dismissed = true; manualOn = false; toast("💬 닫음") })
        appSession = com.inkas001.morago.moragoOpen
        scope.launch { delay(600); refreshBubble() }
        // 안드로이드 접근성 버튼(네모 버튼)을 누르면 💬 보이기/닫기
        try {
            accessibilityButtonController.registerAccessibilityButtonCallback(
                object : android.accessibilityservice.AccessibilityButtonController.AccessibilityButtonCallback() {
                    override fun onClicked(controller: android.accessibilityservice.AccessibilityButtonController) { toggleByButton() }
                })
        } catch (_: Throwable) {}
        // 실시간 통역을 켜고 끌 때 💬·🌐 숨기기/다시 보이기
        scope.launch {
            androidx.compose.runtime.snapshotFlow { liveNow() }.collect { live ->
                if (live) { hideAll(); closePopupIfAny() }
                updateBubble()
            }
        }
        // Morago 화면이 보이면 숨기고, 다른 앱으로 가면 다시 보이기
        ReplyButtonServiceHook.onAppVisible = { v -> scope.launch { if (!v) forced = false; updateBubble() } }
    }

    // ---- 💬 떠 있는 버튼 ----
    private var bubble: FloatBubble? = null
    private var currentPkg: String? = null

    /** 진단: 지금 💬 상태를 글로 */
    fun bubbleStatus(): String {
        val b = bubble ?: return "💬 준비 안 됨"
        return when {
            b.lastError != null -> b.lastError!!
            b.visible -> "💬 표시 중 (앱: ${currentPkg ?: "?"})"
            !AppSettings.chatHelperOn -> "💬 숨김: 채팅 도우미 꺼짐"
            AppSettings.bubbleMode == 0 && !appSession -> "💬 숨김: Morago가 닫혀 있음 (Morago를 열면 보임)"
            AppSettings.bubbleMode == 3 -> "💬 숨김: '접근성 버튼으로만'으로 설정됨"
            moragoActive() -> "💬 숨김: Morago 화면에서는 숨김 (다른 앱으로 가면 보임)"
            else -> "💬 숨김 (앱: ${currentPkg ?: "?"})"
        }
    }

    /** 테스트: 지금 바로 💬 띄우기 (Morago 화면 위에도) */
    private var forced = false
    fun forceBubble(): String { forced = true; bubble?.show(); return bubbleStatus() }

    /** 지금 화면의 앱을 다시 보고 💬 보이기/숨기기 (설정을 바꿨을 때 등) */
    fun refreshBubble() {
        val p = try { rootInActiveWindow?.packageName?.toString() } catch (e: Exception) { null }
        if (p != null && p != "com.android.systemui" && p != packageName) currentPkg = p
        updateBubble(currentPkg)
    }

    /** 지금 앱에 맞게 💬 보이기/숨기기 */
    fun updateBubble(pkg: String? = currentPkg) {
        val b = bubble ?: return
        val inMorago = moragoActive()
        val subsSmall = popup?.mode == ChatPopup.Mode.SUBS_SMALL
        bubble?.setIcon(if (LiveSubs.running) "📺" else "💬")
        val show = forced || (subsSmall && !inMorago) ||
            (manualOn && AppSettings.chatHelperOn && popup?.isShowing != true && !inMorago) ||
            (!dismissed && AppSettings.chatHelperOn && popup?.isShowing != true && !inMorago && !liveNow() &&
            pkg != "com.android.systemui" && when (AppSettings.bubbleMode) {
                0 -> appSession      // Morago를 켜 둔 동안만
                1 -> typing          // 답장을 입력할 때만 (입력칸이 열려 있을 때)
                2 -> true
                else -> false        // 접근성 버튼으로만
            })
        if (show) b.show() else b.hide()
    }

    private fun closePopupIfAny() { try { if (popup?.isShowing == true) popup?.close() } catch (_: Exception) {} }

    /** Morago가 지금 '쓰고 있는' 창인지. 분할화면에서 Morago가 반쪽에 보이기만 할 때는 아님 */
    private fun moragoActive(): Boolean {
        if (!InternalAudio.moragoOnScreen) return false
        val active = try {
            windows.firstOrNull { it.isFocused && it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
                ?.root?.packageName?.toString() ?: rootInActiveWindow?.packageName?.toString()
        } catch (_: Exception) { null }
        return active == null || active == packageName
    }

    /** 실시간 통역 중이면 💬·🌐 모두 숨김 */
    private fun liveNow() = InternalAudio.running || com.inkas001.morago.ui.InterpreterModel.isRunning

    /** 지금 다른 앱에서 입력칸이 열려 있는지 (깜빡이지 않게 닫힘은 늦게 반영) */
    private var typing = false
    /** ✕로 닫았음 → 입력칸을 새로 열거나 앱이 바뀌면 다시 보임 */
    private var dismissed = false
    private var typingOffJob: kotlinx.coroutines.Job? = null
    private fun setTyping(on: Boolean) {
        if (on) {
            typingOffJob?.cancel(); typingOffJob = null
            if (!typing) { typing = true; updateBubble() }
        } else if (typing && typingOffJob?.isActive != true) {
            typingOffJob = scope.launch { delay(1200); typing = false; dismissed = false; updateBubble() }
        }
    }

    private fun startPopupFrom(text: String) {
        chatPackage = currentPkg
        chatPackage?.let { AppSettings.addChatApp(it) }
        chatInput = findChatInput()
        showPopup(text)
    }

    /** 빠른 설정의 '채팅 도우미' 타일을 눌렀을 때: 내림 창을 닫고 지금 채팅 화면에서 도우미 창 열기 */
    fun openFromTile() {
        if (android.os.Build.VERSION.SDK_INT >= 31) performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
        else performGlobalAction(GLOBAL_ACTION_BACK)
        scope.launch {
            delay(450)   // 내림 창이 닫히고 채팅 화면이 앞에 올 때까지
            val p = try { rootInActiveWindow?.packageName?.toString() } catch (_: Exception) { null }
            if (p != null && p != "com.android.systemui" && p != packageName) currentPkg = p
            if (!AppSettings.chatHelperOn) AppSettings.updateChatHelperOn(true)
            bubbleTap()
        }
    }

    // ---------- 음성 메시지: 💬를 놓으면 재생해서 휴대폰 안의 소리를 받아 적고 번역 ----------
    private var voiceX = 0; private var voiceY = 0
    private fun startVoiceGrab(x: Int, y: Int) {
        if (AppSettings.apiKey(Engine.GEMINI).isBlank()) { toast("음성 메시지는 AI(Gemini) 키가 있어야 받아 적을 수 있습니다"); return }
        voiceX = x; voiceY = y
        chatPackage = currentPkg; chatInput = findChatInput()
        bubble?.hide()
        toast("🎙 음성 메시지 듣기 · '휴대폰 소리 녹음 허용'에서 [시작]을 눌러 주세요 (전체 화면 선택)")
        startActivity(android.content.Intent(this, com.inkas001.morago.VoiceGrabActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION))
    }

    /** 녹음 준비가 되면: 그 음성 메시지 자리를 눌러 재생 */
    fun tapVoiceMessage() {
        val path = android.graphics.Path().apply { moveTo(voiceX.toFloat(), voiceY.toFloat()) }
        val g = android.accessibilityservice.GestureDescription.Builder()
            .addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, 60)).build()
        try { dispatchGesture(g, null, null) } catch (_: Exception) {}
    }

    /** 다 받았을 때 */
    fun onVoiceGrabbed(pcm: ByteArray?, error: String?) {
        scope.launch {
            if (error != null) { toast(error); updateBubble(); return@launch }
            if (pcm == null || pcm.size < 16000) { toast("소리를 받지 못했습니다 (이 앱은 소리 가져오기를 막았을 수 있어요)"); updateBubble(); return@launch }
            toast("🎙 받아 적는 중…")
            val heard = try { AutoLang.transcribe(pcm, ChatAssist.replyTarget(), ChatAssist.mine()) } catch (e: Exception) { null }
            if (heard == null || heard.text.isBlank()) { toast("말소리를 알아듣지 못했습니다"); updateBubble(); return@launch }
            showPopup("🎙 " + heard.text)
        }
    }

    /** Morago 앱이 열려 있는 동안 (닫으면 💬도 사라짐) */
    private var appSession = false
    fun setAppSession(on: Boolean) {
        if (appSession == on) return
        appSession = on
        if (on) dismissed = false
        updateBubble()
    }

    /** 접근성 버튼으로 켠 💬 (다시 누르거나 ✕로 끌면 닫힘) */
    private var manualOn = false
    private fun toggleByButton() {
        if (!AppSettings.chatHelperOn) AppSettings.updateChatHelperOn(true)
        if (popup?.isShowing == true) { popup?.userClose(); manualOn = false; updateBubble(); return }
        manualOn = !manualOn
        if (manualOn) { dismissed = false; refreshBubble() } else updateBubble()
        toast(if (manualOn) "💬 채팅 도우미 열림" else "💬 채팅 도우미 닫힘")
    }

    // ---------- 영상 자막 ----------
    private var subsPkg: String? = null; private var subsWindow: String? = null
    private var scrollSum = 0; private var scrollAt = 0L
    private val pagerIndex = HashMap<String, Int>()
    /** 다음 영상으로 넘기거나 다른 화면으로 가면 작은 자막 비우기 */
    private fun watchScreenForSubs(e: AccessibilityEvent) {
        val pkg = e.packageName?.toString() ?: return
        if (pkg == packageName || pkg == "com.android.systemui" || isKeyboard(pkg)) return
        when (e.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                val win = e.className?.toString()
                // 다른 앱·다른 화면(액티비티)으로 바뀜. 같은 화면 안의 작은 창(댓글 등)은 무시
                val isActivity = win != null && !win.startsWith("android.widget") && !win.startsWith("android.app.Dialog")
                if (pkg != subsPkg || (isActivity && win != subsWindow && subsWindow != null)) {
                    if (subsPkg != null) LiveSubs.newScreen()
                }
                subsPkg = pkg; if (isActivity) subsWindow = win
            }
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                val h = try { (wm?.currentWindowMetrics?.bounds?.height()) ?: resources.displayMetrics.heightPixels } catch (_: Throwable) { resources.displayMetrics.heightPixels }
                val now = System.currentTimeMillis()
                if (now - scrollAt > 900) scrollSum = 0
                scrollAt = now
                val dy = if (android.os.Build.VERSION.SDK_INT >= 28) e.scrollDeltaY else 0
                if (dy != 0 && dy != -1) {
                    scrollSum += dy
                    // 화면 절반 이상 넘겼으면 다음 영상 (타임라인에서 살짝 움직인 것은 무시)
                    if (kotlin.math.abs(scrollSum) > h / 2) { scrollSum = 0; LiveSubs.newScreen() }
                } else {
                    // 한 장씩 넘기는 화면(쇼츠·틱톡)은 몇 번째 영상인지가 바뀜
                    val key = pkg + "/" + (e.source?.viewIdResourceName ?: e.className)
                    val idx = e.fromIndex
                    if (idx >= 0) { val old = pagerIndex.put(key, idx); if (old != null && old != idx) LiveSubs.newScreen() }
                }
            }
        }
    }
    private fun startSubs() {
        if (LiveSubs.running) { makePopup()?.showSubs(); return }
        if (AppSettings.apiKey(Engine.GEMINI).isBlank()) { toast("영상 자막은 AI(Gemini) 키가 있어야 합니다 (설정에서 넣어 주세요)"); return }
        chatPackage = currentPkg
        bubble?.hide()
        toast("📺 영상 자막 · '녹화/전송 시작' 창에서 [시작]을 눌러 주세요")
        startActivity(android.content.Intent(this, com.inkas001.morago.VoiceGrabActivity::class.java).putExtra("mode", "subs")
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION))
    }
    fun onSubsStarted() {
        scope.launch {
            delay(300)
            val p = makePopup() ?: return@launch
            p.onClosed = { updateBubble() }
            subsPkg = currentPkg; subsWindow = null; pagerIndex.clear()
            p.showSubs(smallView = true)
            toast("📺 자막 시작 · 💬를 누르면 크게 보고, 끄거나 언어를 바꿀 수 있어요")
            updateBubble()
        }
    }
    fun onSubsCancelled() { toast("영상 자막을 취소했습니다"); updateBubble() }

    /** 💬 누르기: 화면의 최근 메시지 중에서 고르기 */
    private fun bubbleTap() {
        // 작은 자막을 보고 있으면 크게
        if (popup?.mode == ChatPopup.Mode.SUBS_SMALL) { popup?.showSubs(); bubble?.hide(); return }
        val msgs = bubble?.recentMessages().orEmpty()
        val p = makePopup() ?: return
        p.onClosed = { updateBubble() }
        bubble?.hide()
        p.showPicker(msgs, readClip(), onPick = { picked -> startPopupFrom(picked) }, onSubs = { startSubs() })
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    /** 내 언어로 쓴 글인지 (한국어면 한글이 들어 있는지) */
    private fun looksMine(t: String): Boolean {
        if (t.isBlank()) return false
        return if (AppSettings.myLangId == "ko") t.any { it in '\uAC00'..'\uD7A3' || it in '\u3131'..'\u318E' } else true
    }

    private var lastLongText: String? = null
    private var lastPopupAt = 0L
    private val copyWords = setOf("복사", "복사하기", "텍스트 복사", "copy", "copy text", "コピー", "复制", "複製")

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        try { handleEvent(e) } catch (t: Throwable) { noteError(t) }
    }

    private fun handleEvent(e: AccessibilityEvent?) {
        if (e == null) return
        // 채팅 도우미를 꺼 두면 아무것도 하지 않음
        if (!AppSettings.chatHelperOn) { hideAll(); bubble?.hide(); return }
        if (LiveSubs.running) watchScreenForSubs(e)
        // 앱이 바뀌면 💬 보이기/숨기기
        // (우리 💬·팝업 창이 생길 때 오는 Morago 이름의 알림은 무시: 그래서 💬가 바로 사라졌음)
        if (e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val p = e.packageName?.toString()
            if (p != null && p != "com.android.systemui" && p != packageName) {
                if (p != currentPkg) dismissed = false
                currentPkg = p; forced = false; updateBubble(p)
            }
        }
        // 분할화면에서 다른 쪽 창을 누르면: 지금 쓰는 앱 다시 확인
        if (e.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            if (!moragoActive()) hideJob?.cancel()
            refreshBubble(); return
        }
        if (popup?.isShowing == true) return   // 팝업이 떠 있는 동안은 무시
        // 🌐·💬 자신이 그려질 때도 Morago 이름으로 알림이 옴 → 숨기면 깜빡임. 무시만 함
        if (e.packageName?.toString() == packageName) return
        if (moragoActive() || liveNow()) { hideAll(); return }
        // 채팅에서 메시지를 길게 누르면 그 글을 기억, '복사'를 누르면 번역 창을 띄움
        when (e.eventType) {
            AccessibilityEvent.TYPE_VIEW_LONG_CLICKED -> {
                lastLongText = (e.source?.text?.toString() ?: e.text.joinToString(" ")).trim().takeIf { it.isNotEmpty() }
                return
            }
            AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                val label = (e.text.joinToString(" ") + " " + (e.contentDescription ?: "")).trim().lowercase()
                if (AppSettings.popupOnCopy && label in copyWords && System.currentTimeMillis() - lastPopupAt > 1500) {
                    lastPopupAt = System.currentTimeMillis()
                    val fallback = lastLongText
                    // 지금 채팅 앱의 입력칸을 기억해 둠 (팝업에서 고르면 여기에 넣음)
                    chatPackage = e.packageName?.toString()
                    chatPackage?.let { AppSettings.addChatApp(it) }   // 이 앱에서는 🌐 버튼도 보이게
                    chatInput = findChatInput()
                    scope.launch {
                        delay(350)   // 복사가 끝날 때까지
                        val clip = readClip()
                        val t = clip?.takeIf { it.isNotBlank() } ?: fallback
                        if (t.isNullOrBlank()) toast("복사한 글을 읽지 못했습니다. 화면을 내려 'Morago 번역' 타일을 눌러 주세요")
                        else showPopup(t)
                    }
                    return
                }
            }
        }
        if (busy) return
        // 키보드·상단바 등 다른 창에서 오는 알림은 무시 (이것 때문에 🌐가 깜빡였음)
        val pkg = e.packageName?.toString().orEmpty()
        if (pkg.isEmpty() || pkg == "com.android.systemui" || isKeyboard(pkg)) return
        if (e.eventType != AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED && e.eventType != AccessibilityEvent.TYPE_VIEW_FOCUSED &&
            e.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val node = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (node == null || !node.isEditable || node.isPassword) { setTyping(false); hideButtonSoon(); return }
        setTyping(true)   // 💬는 입력칸이 열리면 어느 앱이든 나타남
        return            // 🌐 입력칸 버튼은 없앴음 (💬 하나로 통일)
        val text = node.text?.toString().orEmpty()
        // 입력칸이 비어 있을 때 보이는 안내 문구(힌트)는 제외
        val hint = node.hintText?.toString()
        if (text == hint || !looksMine(text)) { hideButtonSoon(); return }
        target = node
        hideJob?.cancel(); hideJob = null
        showButton(node)
    }

    private var hideJob: kotlinx.coroutines.Job? = null
    /** 바로 숨기지 않고 잠깐 기다렸다가 숨김 → 깜빡임 방지 */
    private fun hideButtonSoon(ms: Long = 500) {
        if (button?.visibility != View.VISIBLE) return
        if (ms == 0L) { hideButton(); return }
        if (hideJob?.isActive == true) return
        hideJob = scope.launch { delay(ms); hideButton() }
    }

    private val keyboards by lazy {
        try {
            (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                .inputMethodList.map { it.packageName }.toSet()
        } catch (_: Exception) { emptySet() }
    }
    private fun isKeyboard(pkg: String) = pkg in keyboards || pkg.contains("inputmethod") || pkg.contains("honeyboard")

    private fun showButton(node: AccessibilityNodeInfo) {
        val r = Rect(); node.getBoundsInScreen(r)
        val size = dp(44)
        val lp = (button?.layoutParams as? WindowManager.LayoutParams) ?: WindowManager.LayoutParams(
            size, size, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.START }
        lp.x = (r.right - size - dp(4)).coerceAtLeast(0)
        lp.y = if (r.top - size - dp(6) > dp(24)) r.top - size - dp(6) else r.bottom + dp(6)
        val b = button ?: TextView(this).apply {
            text = "🌐"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setLineSpacing(0f, 0.85f)
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#8E44EC")) }
            elevation = dp(4).toFloat()
            setOnClickListener { translateNow() }
            setOnLongClickListener { showOptions(); true }
            button = this
            try { wm?.addView(this, lp) } catch (_: Exception) { button = null }
        }
        if (!busy) b.text = label()
        if (b.parent != null) try { wm?.updateViewLayout(b, lp) } catch (_: Exception) {}
        b.visibility = View.VISIBLE
    }

    /** 버튼에 '어느 언어로 바꾸는지' 표시: 🌐 + EN */
    private fun label(): String = "🌐\n" + ChatAssist.replyTarget().id.uppercase().take(2)

    private fun hideButton() { if (!busy) button?.visibility = View.GONE }
    private fun hideAll() { hideButton(); closePanel() }

    private fun currentText(): String? {
        val n = target ?: return null
        n.refresh()
        return n.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun putText(t: String): Boolean {
        val n = target ?: return false
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, t) }
        return n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    /** 누르면: 가장 자연스러운 번역으로 바꿔 넣기 */
    private fun translateNow() {
        val original = currentText() ?: return
        busy = true; button?.text = "⋯"
        scope.launch {
            val out = try { ChatAssist.translateReply(original) } catch (e: Exception) { null }
            busy = false; button?.text = label()
            if (out.isNullOrBlank()) { toast("번역하지 못했습니다 (인터넷·언어팩 확인)"); return@launch }
            if (!putText(out)) toast("이 입력칸에는 넣을 수 없어 복사했습니다. 붙여넣기 하세요").also { copy(out) }
            else hideButton()
        }
    }

    /** 길게 누르면: 2~3가지 표현 중 고르기 */
    private fun showOptions() {
        val original = currentText() ?: return
        closePanel()
        busy = true; button?.text = "⋯"
        scope.launch {
            val opts = try { ChatAssist.replyOptions(original) } catch (e: Exception) { emptyList() }
            busy = false; button?.text = label()
            if (opts.isEmpty()) { toast("표현을 만들지 못했습니다"); return@launch }
            val box = LinearLayout(this@ReplyButtonService).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(Color.WHITE) }
                elevation = dp(8).toFloat()
            }
            box.addView(TextView(this@ReplyButtonService).apply {
                text = "골라서 넣기 · ${ChatAssist.replyTarget().name} ▾ (눌러서 언어 바꾸기)"
                setTextColor(Color.parseColor("#8E44EC")); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(0, dp(4), 0, dp(4))
                setOnClickListener { v ->
                    val pm = android.widget.PopupMenu(this@ReplyButtonService, v)
                    val langs = Lang.all.filter { it.id != ChatAssist.mine().id }
                    langs.forEachIndexed { i, l -> pm.menu.add(0, i, i, l.name) }
                    pm.setOnMenuItemClickListener { item ->
                        ChatAssist.setReplyTarget(langs[item.itemId]); button?.text = label(); showOptions(); true
                    }
                    pm.show()
                }
            })
            opts.forEach { o ->
                box.addView(TextView(this@ReplyButtonService).apply {
                    text = "${o.style}\n${o.text}" + if (o.meaning.isNotBlank()) "\n${o.meaning}" else ""
                    setTextColor(Color.parseColor("#1C1C1E")); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    setPadding(dp(10), dp(10), dp(10), dp(10))
                    background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(Color.parseColor("#F5F3FF")) }
                    setOnClickListener {
                        ChatAssist.remember(original, o.text)
                        if (!this@ReplyButtonService.putText(o.text)) { copy(o.text); toast("복사했습니다. 붙여넣기 하세요") }
                        closePanel(); hideButton()
                    }
                }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            }
            box.addView(TextView(this@ReplyButtonService).apply {
                text = "닫기"; gravity = Gravity.END
                setTextColor(Color.parseColor("#8E8E93")); setPadding(dp(8), dp(10), dp(8), dp(2))
                setOnClickListener { closePanel() }
            })
            val sv = ScrollView(this@ReplyButtonService).apply { addView(box) }
            val lp = WindowManager.LayoutParams(
                resources.displayMetrics.widthPixels - dp(32), WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                PixelFormat.TRANSLUCENT).apply { gravity = Gravity.CENTER }
            try { wm?.addView(sv, lp); panel = sv } catch (_: Exception) {}
        }
    }

    private fun closePanel() { panel?.let { try { wm?.removeView(it) } catch (_: Exception) {} }; panel = null }

    private fun copy(t: String) {
        (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
            .setPrimaryClip(android.content.ClipData.newPlainText("Morago", t))
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()

    override fun onInterrupt() {}

    override fun onUnbind(intent: android.content.Intent?): Boolean { instance = null; return super.onUnbind(intent) }

    override fun onDestroy() {
        instance = null
        popup?.close()
        bubble?.remove()
        hideAll()
        button?.let { try { wm?.removeView(it) } catch (_: Exception) {} }
        button = null
        scope.cancel()
        super.onDestroy()
    }
}
