package com.inkas001.morago.core

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.*
import kotlinx.coroutines.*

/**
 * 채팅 앱 위에 바로 뜨는 번역 팝업 (앱 화면을 바꾸지 않음 → 고르면 채팅 입력칸에 바로 들어감).
 * 원문 · 한국어 번역 · 추천 답변(누르면 넣기) · 한국어로 쓰고 [외국어로 넣기]
 */
class ChatPopup(
    private val ctx: Context,
    private val wm: WindowManager,
    private val scope: CoroutineScope,
    private val onInsert: (String) -> Unit,
) {
    /** 팝업이 닫힐 때 (💬 다시 보이기) */
    var onClosed: (() -> Unit)? = null
    private var root: View? = null
    private var job: Job? = null
    private val extraJobs = mutableListOf<Job>()
    private val purple = Color.parseColor("#8E44EC")
    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics).toInt()
    private fun rounded(color: Int, r: Int) = GradientDrawable().apply { cornerRadius = dp(r).toFloat(); setColor(color) }

    val isShowing get() = root != null || small != null

    private val prefs get() = ctx.getSharedPreferences("bubble", 0)
    /** 글자 크기 배율 (가−/가+) */
    private var fontScale: Float
        get() = prefs.getFloat("popupFont", 0.85f)
        set(v) { prefs.edit().putFloat("popupFont", v).apply() }
    private fun scaleTexts(v: View, ratio: Float) {
        if (v is TextView) v.setTextSize(TypedValue.COMPLEX_UNIT_PX, v.textSize * ratio)
        if (v is ViewGroup) for (i in 0 until v.childCount) scaleTexts(v.getChildAt(i), ratio)
    }
    private fun hideKeyboard(v: View) {
        (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(v.windowToken, 0)
    }
    private fun screenH(): Int = try {
        if (android.os.Build.VERSION.SDK_INT >= 30) wm.currentWindowMetrics.bounds.height() else ctx.resources.displayMetrics.heightPixels
    } catch (_: Exception) { ctx.resources.displayMetrics.heightPixels }
    private fun screenW(): Int = try {
        if (android.os.Build.VERSION.SDK_INT >= 30) wm.currentWindowMetrics.bounds.width() else ctx.resources.displayMetrics.widthPixels
    } catch (_: Exception) { ctx.resources.displayMetrics.widthPixels }

    /**
     * 카드를 '움직일 수 있는 창'으로 띄움.
     * - 화면 전체를 덮지 않음 → 뒤의 채팅 화면도 보이고 만질 수 있음
     * - 위쪽 손잡이(━)를 끌어서 위아래로 옮김, 위치 기억
     * - 입력칸을 누르면 키보드에 가리지 않게 화면 위쪽으로 올라감
     */
    private var curScroll: ScrollView? = null

    private fun present(card: LinearLayout, focusable: Boolean, edit: EditText? = null,
                        key: String = "", topBar: View? = null, onX: (() -> Unit)? = null, fixedHeight: Boolean = false,
                        defW: Float = 0.85f, defH: Float = 0.45f) {
        // 크기·위치는 모드별로 기억 (오른쪽 아래 ◢를 끌어서 바꿈)
        var maxH = prefs.getInt("popupH2$key", (screenH() * defH).toInt()).coerceIn(dp(140), screenH() - dp(60))
        val width = prefs.getInt("popupW2$key", minOf((screenW() * defW).toInt(), dp(480))).coerceIn(dp(220), screenW())
        val frame = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.WHITE, 20); elevation = dp(12).toFloat()
        }
        // 손잡이 + ✕
        val handle = FrameLayout(ctx).apply { setPadding(dp(12), dp(8), dp(8), dp(2)) }
        handle.addView(TextView(ctx).apply {
            text = "⠿ 끌어서 이동"; gravity = Gravity.CENTER; setTextColor(Color.parseColor("#AEAEB2")); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        }, FrameLayout.LayoutParams(-1, dp(28)))
        handle.addView(TextView(ctx).apply {
            text = "✕"; gravity = Gravity.CENTER; setTextColor(Color.parseColor("#8E8E93")); setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setOnClickListener { (onX ?: { userClose() }).invoke() }
        }, FrameLayout.LayoutParams(dp(36), dp(28), Gravity.END))
        val fontRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        fun fontBtn(label: String, step: Float) = TextView(ctx).apply {
            text = label; gravity = Gravity.CENTER; setTextColor(purple); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            background = rounded(Color.parseColor("#F2F2F7"), 8)
            setOnClickListener {
                val old = fontScale; val nw = (old + step).coerceIn(0.6f, 1.5f)
                if (nw != old) { fontScale = nw; scaleTexts(card, nw / old); topBar?.let { t -> scaleTexts(t, nw / old) } }
            }
        }
        fontRow.addView(fontBtn("가−", -0.1f), LinearLayout.LayoutParams(dp(40), dp(26)))
        fontRow.addView(fontBtn("가+", 0.1f), LinearLayout.LayoutParams(dp(40), dp(26)).apply { leftMargin = dp(6) })
        handle.addView(fontRow, FrameLayout.LayoutParams(-2, dp(28), Gravity.START))
        frame.addView(handle)
        topBar?.let { scaleTexts(it, fontScale); frame.addView(it) }
        val scroll = object : ScrollView(ctx) {
            // 자막 창은 높이 고정 (안에서 아래로 쌓이고 스크롤), 다른 창은 내용만큼
            override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, MeasureSpec.makeMeasureSpec(maxH,
                if (fixedHeight) MeasureSpec.EXACTLY else MeasureSpec.AT_MOST))
        }
        card.background = null
        card.setPadding(dp(14), 0, dp(14), dp(4))
        scaleTexts(card, fontScale)
        scroll.addView(card)
        curScroll = scroll
        scroll.isVerticalScrollBarEnabled = false
        // 오른쪽 세로 스크롤 막대 (끌거나 눌러서 이동)
        val body = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        body.addView(scroll, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val track = FrameLayout(ctx).apply {
            background = rounded(Color.parseColor("#F2F2F7"), 6)
        }
        val thumb = View(ctx).apply { background = rounded(Color.parseColor("#B8A2F0"), 6) }
        track.addView(thumb, FrameLayout.LayoutParams(-1, dp(40)))
        body.addView(track, LinearLayout.LayoutParams(dp(16), ViewGroup.LayoutParams.MATCH_PARENT).apply {
            rightMargin = dp(6); topMargin = dp(2); bottomMargin = dp(2)
        })
        frame.addView(body)
        fun updateThumb() {
            val content = card.height; val view = scroll.height; val th = track.height
            if (th == 0) return
            // 내용이 적어도 막대 자리는 보이게 (흐리게)
            if (content <= view) {
                thumb.alpha = 0.3f; thumb.translationY = 0f
                val lpT = thumb.layoutParams as FrameLayout.LayoutParams
                if (lpT.height != th) { lpT.height = th; thumb.layoutParams = lpT }
                return
            }
            thumb.alpha = 1f
            val h = (th * view.toFloat() / content).toInt().coerceAtLeast(dp(28))
            val lpT = thumb.layoutParams as FrameLayout.LayoutParams
            if (lpT.height != h) { lpT.height = h; thumb.layoutParams = lpT }
            thumb.translationY = (th - h) * (scroll.scrollY.toFloat() / (content - view)).coerceIn(0f, 1f)
        }
        scroll.setOnScrollChangeListener { _, _, _, _, _ -> updateThumb() }
        card.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> track.post { updateThumb() } }
        track.setOnTouchListener { _, e ->
            val content = card.height; val view = scroll.height
            if (content > view) {
                val h = thumb.height
                val f = ((e.y - h / 2f) / (track.height - h).coerceAtLeast(1)).coerceIn(0f, 1f)
                scroll.scrollTo(0, (f * (content - view)).toInt())
            }
            true
        }
        // 오른쪽 아래 크기 조절 손잡이
        val resize = TextView(ctx).apply {
            text = "◢"; gravity = Gravity.END or Gravity.BOTTOM
            setTextColor(Color.parseColor("#8E44EC")); setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            setPadding(dp(8), 0, dp(10), dp(4))
        }
        frame.addView(resize, LinearLayout.LayoutParams(dp(64), dp(44)).apply { gravity = Gravity.END })

        var flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        if (!focusable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        val lp = WindowManager.LayoutParams(width, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, flags, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt("popupX$key", (screenW() - width) / 2).coerceIn(0, (screenW() - dp(120)).coerceAtLeast(0))
            y = prefs.getInt("popupY$key", dp(60)).coerceIn(dp(24), (screenH() - dp(200)).coerceAtLeast(dp(24)))
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        }
        fun moveTo(x: Int, y: Int) {
            lp.x = x.coerceIn(-(lp.width - dp(80)), (screenW() - dp(80)).coerceAtLeast(0))
            lp.y = y.coerceIn(dp(24), (screenH() - dp(120)).coerceAtLeast(dp(24)))
            try { wm.updateViewLayout(frame, lp) } catch (_: Exception) {}
        }
        // 손잡이(맨 위)를 끌면 상하좌우로 이동
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
        handle.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y; true }
                android.view.MotionEvent.ACTION_MOVE -> { moveTo(startX + (e.rawX - downX).toInt(), startY + (e.rawY - downY).toInt()); true }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    prefs.edit().putInt("popupX$key", lp.x).putInt("popupY$key", lp.y).apply(); true
                }
                else -> false
            }
        }
        // ◢를 끌면 너비·높이 조절
        var startW = 0; var startH = 0
        resize.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; startW = lp.width; startH = maxH; true }
                android.view.MotionEvent.ACTION_MOVE -> {
                    lp.width = (startW + (e.rawX - downX).toInt()).coerceIn(dp(220), screenW() - lp.x.coerceAtLeast(0))
                    maxH = (startH + (e.rawY - downY).toInt()).coerceIn(dp(140), screenH() - lp.y - dp(40))
                    scroll.requestLayout()
                    try { wm.updateViewLayout(frame, lp) } catch (_: Exception) {}
                    true
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    prefs.edit().putInt("popupW2$key", lp.width).putInt("popupH2$key", maxH).apply(); true
                }
                else -> false
            }
        }
        // 입력칸을 누르면 키보드 위로 보이게 위쪽으로
        edit?.setOnFocusChangeListener { _, has -> if (has && lp.y > dp(40)) moveTo(lp.x, dp(30)) }
        try { wm.addView(frame, lp); root = frame }
        catch (e: Exception) { Toast.makeText(ctx, "팝업을 띄우지 못했습니다", Toast.LENGTH_SHORT).show() }
    }

    /** 지금 창 종류 */
    enum class Mode { NONE, PICKER, TEXT, SUBS, SUBS_SMALL }
    var mode = Mode.NONE; private set
    /** 글 모드를 자막에서 열었으면 ✕·돌아가기로 자막으로 */
    private var backToSubs = false
    /** 자막 작게 보기를 누를 때 💬로 크게 돌아오기 위해 (서비스에 알림) */
    var onSubsSmall: ((Boolean) -> Unit)? = null
    private var small: View? = null
    /** 작은 자막의 손잡이(⠿)·크기(◢) 창 */
    private val grips = mutableListOf<View>()
    private fun removeGrips() { grips.forEach { try { wm.removeView(it) } catch (_: Exception) {} }; grips.clear() }

    /** 사용자가 ✕·닫기를 눌렀을 때 */
    fun userClose() {
        if (mode == Mode.TEXT && backToSubs && (LiveSubs.running || LiveSubs.lines.isNotEmpty())) { showSubs(); return }
        if (mode == Mode.SUBS || mode == Mode.SUBS_SMALL) LiveSubs.stop(ctx)
        close()
    }

    /** 창만 바꿀 때 (닫힘 알림 없이) */
    private fun swap() {
        job?.cancel(); extraJobs.forEach { it.cancel() }; extraJobs.clear()
        LiveSubs.listener = null
        root?.let { v -> hideKeyboard(v); try { wm.removeView(v) } catch (_: Exception) {} }
        small?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        removeGrips()
        root = null; small = null; curScroll = null
        if (mode == Mode.SUBS_SMALL) onSubsSmall?.invoke(false)
        mode = Mode.NONE
    }

    fun close() {
        val wasAny = root != null || small != null
        LiveSubs.listener = null
        small?.let { try { wm.removeView(it) } catch (_: Exception) {} }; small = null
        removeGrips()
        if (mode == Mode.SUBS_SMALL) onSubsSmall?.invoke(false)
        mode = Mode.NONE; backToSubs = false
        job?.cancel(); extraJobs.forEach { it.cancel() }; extraJobs.clear()
        root?.let { v ->
            (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(v.windowToken, 0)
            try { wm.removeView(v) } catch (_: Exception) {}
        }
        root = null
        if (wasAny) onClosed?.invoke()
    }

    /** 💬 누르기: 화면의 최근 메시지 목록에서 고르기 (복사한 글도 맨 위에) */
    fun showPicker(messages: List<String>, clip: String?, onPick: (String) -> Unit, onSubs: (() -> Unit)? = null) {
        swap()
        val card = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; isClickable = true }
        // 영상 자막 켜기 (자막이 켜져 있으면 보기)
        if (onSubs != null) card.addView(TextView(ctx).apply {
            text = if (LiveSubs.running) "📺 영상 자막 보기" else "📺 영상 자막 켜기 (틱톡·쇼츠·X 소리 번역)"
            setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            background = rounded(purple, 12); setPadding(dp(12), dp(10), dp(12), dp(10))
            setOnClickListener { if (LiveSubs.running) showSubs() else { close(); onSubs() } }
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        card.addView(TextView(ctx).apply {
            text = "번역할 메시지를 고르세요"; setTextColor(purple); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setPadding(0, 0, 0, dp(6))
        })
        fun item(t: String, label: String?) = TextView(ctx).apply {
            text = if (label != null) "$label\n$t" else t
            setTextColor(Color.parseColor("#1C1C1E")); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            maxLines = 4; ellipsize = TextUtils.TruncateAt.END
            background = rounded(Color.parseColor("#F5F3FF"), 12); setPadding(dp(12), dp(10), dp(12), dp(10))
            setOnClickListener { close(); onPick(t) }
        }
        val lpItem = { LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) } }
        if (!clip.isNullOrBlank() && clip !in messages) card.addView(item(clip, "📋 복사한 글"), lpItem())
        if (messages.isEmpty()) card.addView(TextView(ctx).apply {
            text = "화면에서 메시지를 찾지 못했습니다. 💬를 끌어서 메시지 위에 놓아 보세요."
            setTextColor(Color.parseColor("#8E8E93")); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setPadding(0, dp(8), 0, dp(8))
        })
        messages.forEach { card.addView(item(it, null), lpItem()) }
        // 직접 한국어로 쓰기
        card.addView(TextView(ctx).apply {
            text = "✏️ ${ChatAssist.mine().name}로 답장만 쓰기"; setTextColor(purple); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(4), dp(14), dp(4), dp(6))
            setOnClickListener { close(); onPick("") }
        })
        card.addView(TextView(ctx).apply {
            text = "닫기"; gravity = Gravity.END; setTextColor(Color.parseColor("#8E8E93")); setPadding(dp(8), dp(10), dp(8), dp(4))
            setOnClickListener { close() }
        })
        present(card, focusable = false)
        mode = Mode.PICKER
    }

    fun show(text: String, fromSubs: Boolean = false) {
        val back = fromSubs || mode == Mode.SUBS || mode == Mode.SUBS_SMALL || (backToSubs && mode == Mode.TEXT)
        swap()
        backToSubs = back
        val replyOnly = text.isBlank()
        var from = ChatAssist.replyTarget()     // 왼쪽 = 상대 언어
        val to = ChatAssist.mine()              // 오른쪽 = 한국어

        val card = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; isClickable = true }
        if (backToSubs) card.addView(TextView(ctx).apply {
            this.text = "📺 자막으로 돌아가기" + if (LiveSubs.running) " (계속 받아 적는 중)" else ""
            setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            background = rounded(purple, 10); setPadding(dp(12), dp(7), dp(12), dp(7))
            setOnClickListener { showSubs() }
        }, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(8) })

        // 언어: 왼쪽을 누르면 바꾸기
        val head = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(TextView(ctx).apply { this.text = "Morago  "; setTextColor(purple); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f) })
        val fromBtn = TextView(ctx).apply {
            setTextColor(Color.parseColor("#1C1C1E")); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            background = rounded(Color.parseColor("#F2F2F7"), 8); setPadding(dp(10), dp(5), dp(10), dp(5))
        }
        head.addView(fromBtn)
        head.addView(TextView(ctx).apply { this.text = "  →  ${to.name}"; setTextColor(Color.parseColor("#8E8E93")); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f) })
        card.addView(head)

        card.addView(TextView(ctx).apply {
            this.text = text; setTextColor(Color.parseColor("#8E8E93")); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            maxLines = 3; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(8), 0, dp(8))
        })
        val trans = TextView(ctx).apply { setTextColor(Color.parseColor("#1C1C1E")); setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f) }
        card.addView(trans)
        val repLabel = TextView(ctx).apply {
            setTextColor(purple); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setPadding(0, dp(12), 0, dp(2))
        }
        card.addView(repLabel)
        val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        card.addView(list)

        // 한국어로 쓰고 → 외국어로 넣기
        val inputRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(12), 0, 0) }
        val edit = EditText(ctx).apply {
            hint = "${to.name}로 답장 쓰기"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); maxLines = 3
            background = rounded(Color.parseColor("#F2F2F7"), 12); setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        inputRow.addView(edit, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val sendBtn = TextView(ctx).apply {
            setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); gravity = Gravity.CENTER
            background = rounded(purple, 22); setPadding(dp(14), dp(11), dp(14), dp(11))
        }
        inputRow.addView(sendBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(8) })
        card.addView(inputRow)
        // 한국어로 쓰는 동안 번역 추천 목록 (골라서 넣기)
        val optLabel = TextView(ctx).apply { setTextColor(purple); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setPadding(0, dp(8), 0, 0) }
        val optList = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        card.addView(optLabel); card.addView(optList)

        // 닫기 · 번역 넣기
        val bottom = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END; setPadding(0, dp(10), 0, 0) }
        fun textBtn(label: String, color: Int, click: () -> Unit) = TextView(ctx).apply {
            this.text = label; setTextColor(color); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); setPadding(dp(14), dp(10), dp(14), dp(10))
            setOnClickListener { click() }
        }
        var translated: String? = null
        bottom.addView(textBtn("닫기", Color.parseColor("#8E8E93")) { userClose() })
        bottom.addView(textBtn("번역 넣기", purple) { translated?.let { insert(it) } })
        card.addView(bottom)

        fun row(main: String, sub: String, onClick: () -> Unit) = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = rounded(Color.parseColor("#F5F3FF"), 12); setPadding(dp(12), dp(9), dp(8), dp(9))
            val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            col.addView(TextView(ctx).apply { this.text = main; setTextColor(Color.parseColor("#1C1C1E")); setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f) })
            if (sub.isNotBlank()) col.addView(TextView(ctx).apply { this.text = sub; setTextColor(Color.parseColor("#8E8E93")); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f) })
            addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(ctx).apply { this.text = "넣기"; setTextColor(purple); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setPadding(dp(10), 0, dp(6), 0) })
            setOnClickListener { onClick() }
            scaleTexts(this, fontScale)
        }

        var auto = false
        var onLangChanged: () -> Unit = {}
        fun load() {
            fromBtn.text = "${from.name} ▾" + if (auto) "  (자동)" else ""
            sendBtn.text = "현지 말로 바꾸기"
            if (replyOnly) { trans.text = "${to.name}로 쓰고 [현지 말로 바꾸기]를 누르면 현지 ${from.name} 말투로 골라 넣을 수 있어요"; trans.textSize = 14f * fontScale; return }
            trans.text = "번역 중…"; repLabel.text = ""; list.removeAllViews(); translated = null
            job?.cancel()
            job = scope.launch {
                val out = try { TranslationService.translate(text, from, to, 8000) } catch (e: Exception) { null }
                translated = out
                trans.text = out ?: "번역하지 못했습니다 (언어팩·인터넷 확인)"
                ChatAssist.recordIncoming(text, from)
                fun fill(rs: List<SmartReply>, busy: Boolean) {
                    list.removeAllViews()
                    repLabel.text = "💬 답변 추천 · 누르면 채팅 입력칸에 들어가요" + if (busy) "  (✨AI 만드는 중…)" else ""
                    rs.forEach { r ->
                        list.addView(row(r.text, listOf(r.meaning, r.reading).filter { it.isNotBlank() }.joinToString(" · ")) { insert(r.text) },
                            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
                    }
                }
                val basic = PhraseBank.replies(text, from).take(4)
                val aiOn = TranslationService.activeAIEngine != null
                fill(basic, aiOn)
                if (aiOn) {
                    val ai = try { ReplySuggester.suggest(text, emptyList(), from, to) } catch (e: Exception) { null }
                    fill(if (ai.isNullOrEmpty()) basic else ai, false)
                }
            }
        }
        fromBtn.setOnClickListener {
            val pm = PopupMenu(ctx, fromBtn)
            Lang.all.forEachIndexed { i, l -> pm.menu.add(0, i, i, l.name) }
            pm.setOnMenuItemClickListener { item ->
                from = Lang.all[item.itemId]; auto = false; ChatAssist.setReplyTarget(from); load(); onLangChanged(); true
            }
            pm.show()
        }
        var optJob: Job? = null
        fun suggestFor(src: String) {
            optJob?.cancel()
            if (src.isBlank()) { optLabel.text = ""; optList.removeAllViews(); return }
            optJob = scope.launch {
                optLabel.text = "✍️ 현지 말투로 만드는 중…"; sendBtn.isEnabled = false
                val opts = try { ChatAssist.replyOptions(src, from) } catch (e: Exception) { emptyList() }
                if (!isActive) return@launch
                sendBtn.isEnabled = true
                optList.removeAllViews()
                optLabel.text = if (opts.isEmpty()) "만들지 못했습니다 (인터넷·AI 확인)" else "✍️ 현지 ${from.name} 말투 · 골라서 누르면 채팅 입력칸에 들어가요"
                opts.forEach { o ->
                    optList.addView(row(o.text, listOf(o.style, o.meaning).filter { it.isNotBlank() }.joinToString(" · ")) {
                        ChatAssist.remember(src, o.text); insert(o.text)
                    }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
                }
            }.also { extraJobs.add(it) }
        }
        onLangChanged = { if (optList.childCount > 0) suggestFor(edit.text.toString().trim()) }

        sendBtn.setOnClickListener {
            val src = edit.text.toString().trim()
            if (src.isEmpty()) { Toast.makeText(ctx, "먼저 ${to.name}로 답장을 써 주세요", Toast.LENGTH_SHORT).show(); return@setOnClickListener }
            hideKeyboard(edit)
            suggestFor(src)
        }

        present(card, focusable = true, edit = edit)
        if (root == null) return
        mode = Mode.TEXT
        if (replyOnly) { load(); return }
        // 글자의 언어를 먼저 알아내서 왼쪽 언어로 (답장도 그 언어로)
        fromBtn.text = "언어 확인 중…"; trans.text = "언어 확인 중…"
        scope.launch {
            val found = LangDetect.detect(text)
            if (found != null && found.id != to.id && found.id != from.id) { from = found; auto = true; ChatAssist.setReplyTarget(found) }
            else if (found != null && found.id == from.id) auto = true
            load()
        }
    }

    private fun insert(t: String) {
        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Morago", t))
        val subs = backToSubs && LiveSubs.running
        close()
        onInsert(t)
        // 자막을 보다가 넣었으면 작은 자막으로 돌아감
        if (subs) scope.launch { delay(900); if (!isShowing) showSubs(smallView = true) }
    }

    // ================= 자막 모드 =================

    /** 줄 하나 (원문 작게·회색 + 번역 굵게) */
    /** 큰 창의 자막 한 쌍. now = 지금 자막(조금 크게·굵게·연보라 배경) */
    private fun subRow(s: LiveSubs.Sub, onTap: (() -> Unit)?, now: Boolean = false) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(6), dp(8), dp(6))
        addView(TextView(ctx).apply {
            text = s.text; setTextSize(TypedValue.COMPLEX_UNIT_SP, if (now) 15f else 13f)
            setTextColor(if (now) purple else Color.parseColor("#8E8E93"))
            if (now) setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        addView(TextView(ctx).apply {
            text = s.tr; setTextColor(Color.parseColor("#1C1C1E")); setTextSize(TypedValue.COMPLEX_UNIT_SP, if (now) 18f else 15f)
            if (now) setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        if (now) background = rounded(Color.parseColor("#EFE7FF"), 10)
        if (onTap != null) setOnClickListener { onTap() }
    }

    /** 자막 크게 보기 (지금 창 안에서) */
    fun showSubs(smallView: Boolean = false) {
        if (smallView) { showSubsSmall(); return }
        swap()
        // 위쪽 상태줄 (스크롤되지 않음)
        val bar = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(14), 0, dp(10), dp(4)) }
        val status = TextView(ctx).apply { setTextColor(purple); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f) }
        bar.addView(status, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        fun chip(label: String, click: (TextView) -> Unit) = TextView(ctx).apply {
            text = label; gravity = Gravity.CENTER; setTextColor(Color.parseColor("#1C1C1E")); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            background = rounded(Color.parseColor("#F2F2F7"), 8); setPadding(dp(9), dp(5), dp(9), dp(5))
            setOnClickListener { click(this) }
        }
        val langChip = chip("") { v ->
            val pm = PopupMenu(ctx, v)
            pm.menu.add(0, -1, 0, "자동")
            Lang.all.forEachIndexed { i, l -> pm.menu.add(0, i, i + 1, l.name) }
            pm.setOnMenuItemClickListener { item -> LiveSubs.setLanguage(if (item.itemId < 0) null else Lang.all[item.itemId]); true }
            pm.show()
        }
        val pauseChip = chip("⏸") { v -> LiveSubs.paused = !LiveSubs.paused; v.text = if (LiveSubs.paused) "▶" else "⏸"; LiveSubs.listener?.invoke() }
        val stopChip = chip("⏹") { LiveSubs.stop(ctx) }
        val smallChip = chip("작게") { showSubsSmall() }
        val clearChip = chip("🧹") { LiveSubs.clear() }
        listOf(langChip, pauseChip, stopChip, clearChip, smallChip).forEach {
            bar.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(5) })
        }

        val card = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; isClickable = true }
        val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        card.addView(list)
        val hearingView = TextView(ctx).apply {
            text = "🎙 …"; setTextColor(purple); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); setPadding(dp(4), dp(4), dp(4), dp(4))
            visibility = View.GONE
        }
        card.addView(hearingView)
        blink(hearingView)
        val empty = TextView(ctx).apply {
            text = "영상 소리를 기다리는 중… 말소리가 나오면 여기에 자막이 생겨요.\n줄을 누르면 그 문장에 답글을 쓸 수 있어요."
            setTextColor(Color.parseColor("#8E8E93")); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setPadding(dp(4), dp(10), dp(4), dp(10))
        }
        card.addView(empty)
        card.addView(TextView(ctx).apply {
            text = "✏️ 한국어로 댓글 쓰기 → 현지 말로"; setTextColor(purple); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(4), dp(12), dp(4), dp(4))
            setOnClickListener { show("", fromSubs = true) }
        })
        present(card, focusable = false, key = "S2", topBar = bar, fixedHeight = true, defW = 0.75f, defH = 0.30f)
        if (root == null) return
        mode = Mode.SUBS
        var shown = -1
        fun refresh() {
            val lang = LiveSubs.fixed?.name ?: ("자동" + (LiveSubs.detected?.let { "(${it.name})" } ?: ""))
            langChip.text = "🌐 $lang ▾"
            status.text = (if (LiveSubs.running) "📺 " else "⏹ ") + LiveSubs.status
            pauseChip.visibility = if (LiveSubs.running) View.VISIBLE else View.GONE
            stopChip.visibility = pauseChip.visibility
            val sc = curScroll
            val atBottom = sc == null || sc.scrollY + sc.height >= card.height - dp(40)
            val all = LiveSubs.lines
            // 줄이 늘거나 번역이 채워지면 다시 그림
            if (LiveSubs.version != shown) {
                list.removeAllViews()
                val newest = all.lastOrNull { !it.divider && it.epoch == LiveSubs.epoch }
                all.forEach { s ->
                    if (s.divider) {
                        list.addView(TextView(ctx).apply {
                            text = "──────  다음 영상  ──────"; gravity = Gravity.CENTER
                            setTextColor(Color.parseColor("#B8A2F0")); setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(12) * fontScale)
                            setPadding(0, dp(8), 0, dp(8))
                        })
                    } else {
                        val now = s === newest
                        val row = subRow(s, { show(s.text, fromSubs = true) }, now)
                        scaleTexts(row, fontScale)
                        // 지금 자막 아래는 한 줄 띄움
                        list.addView(row, LinearLayout.LayoutParams(-1, -2).apply { if (now) bottomMargin = dp(18) })
                    }
                }
                shown = LiveSubs.version
            }
            // 말하는 중인 원문 (빠른 인식일 때 바로 보임)
            val p = LiveSubs.partial
            hearingView.text = if (p.isNotBlank()) "🎙 $p" else "🎙 …"
            hearingView.visibility = if (LiveSubs.running && (LiveSubs.hearing || p.isNotBlank())) View.VISIBLE else View.GONE
            empty.visibility = if (all.isEmpty()) View.VISIBLE else View.GONE
            // 맨 아래를 보고 있었으면 새 줄을 따라감 (위로 올려 보면 멈춤)
            if (atBottom) sc?.post { sc.fullScroll(View.FOCUS_DOWN) }
        }
        LiveSubs.listener = { refresh() }
        refresh()
    }

    /** 깜빡이기 (🎙 … 표시) */
    private fun blink(v: View) {
        val a = android.view.animation.AlphaAnimation(1f, 0.25f).apply {
            duration = 600; repeatMode = android.view.animation.Animation.REVERSE; repeatCount = android.view.animation.Animation.INFINITE
        }
        v.startAnimation(a)
    }

    /**
     * 자막 작게: 최근 4쌍(원문+번역). 자막 부분은 손가락이 통과 → 영상을 넘길 수 있음.
     * ⠿(왼쪽 위)를 끌면 이동, ◢(오른쪽 아래)를 끌면 크기 조절. 💬(📺)를 누르면 크게.
     */
    private fun showSubsSmall() {
        swap()
        val key = "SS"
        val box = FrameLayout(ctx).apply { background = rounded(Color.parseColor("#B3000000"), 14) }
        // 지금 영상의 자막을 위에서 아래로 쌓고, 늘 최신 줄이 보이게 아래로 따라감 (오른쪽 막대로 지난 줄 보기)
        val sv = ScrollView(ctx).apply { isVerticalScrollBarEnabled = false; isFillViewport = false }
        val inner = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(10), dp(22), dp(10)) }
        sv.addView(inner)
        box.addView(sv, FrameLayout.LayoutParams(-1, -1))
        var userScrollUntil = 0L
        val w0 = prefs.getInt("popupW2$key", minOf((screenW() * 0.9f).toInt(), dp(520))).coerceIn(dp(200), screenW())
        val h0 = prefs.getInt("popupH2$key", dp(190))
        val lp = WindowManager.LayoutParams(w0, h0.coerceAtLeast(dp(60)),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt("popupX$key", (screenW() - w0) / 2).coerceIn(0, (screenW() - dp(120)).coerceAtLeast(0))
            y = prefs.getInt("popupY$key", dp(60)).coerceIn(dp(24), (screenH() - dp(120)).coerceAtLeast(dp(24)))
        }
        fun tv(t: String, color: Int, sp: Int, bold: Boolean) = TextView(ctx).apply {
            text = t; setTextColor(color); setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(sp) * fontScale)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        fun refresh() {
            inner.removeAllViews()
            val cur = (LiveSubs.lines.filter { !it.divider && it.epoch == LiveSubs.epoch }.takeLast(30) +
                // 말하는 중인 원문을 지금 줄로 (번역은 문장이 끝나면)
                listOfNotNull(LiveSubs.partial.takeIf { it.isNotBlank() }?.let { LiveSubs.Sub(it, "…", null, LiveSubs.epoch) }))
            if (cur.isEmpty()) inner.addView(tv((if (LiveSubs.running) "📺 " else "⏹ ") + LiveSubs.status, Color.WHITE, 13, false))
            cur.forEachIndexed { i, s ->
                val now = i == cur.lastIndex
                if (!now) {
                    // 지난 줄: 원래 크기·흐리게
                    inner.addView(LinearLayout(ctx).apply {
                        orientation = LinearLayout.VERTICAL; tag = "past"; setPadding(0, 0, 0, dp(5))
                        addView(tv(s.text, Color.parseColor("#8A8A8A"), 12, false))
                        addView(tv(s.tr, Color.parseColor("#B0B0B0"), 14, false))
                    })
                } else {
                    // 지금 자막: 원문·번역 둘 다 조금 크게·굵게, 보라 띠 + 왼쪽 세로 줄, 아래 한 줄 띄움
                    val pair = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL; tag = "now"
                        background = rounded(Color.parseColor("#668E44EC"), 8)
                        setPadding(0, dp(4), dp(8), dp(4))
                    }
                    pair.addView(View(ctx).apply { background = rounded(Color.parseColor("#C9B6FF"), 2) },
                        LinearLayout.LayoutParams(dp(4), ViewGroup.LayoutParams.MATCH_PARENT).apply { rightMargin = dp(8) })
                    pair.addView(LinearLayout(ctx).apply {
                        orientation = LinearLayout.VERTICAL
                        addView(tv(s.text, Color.parseColor("#FFE066"), 16, true))
                        addView(tv(s.tr, Color.WHITE, 16, true).apply { setShadowLayer(4f, 0f, 1f, Color.BLACK) })
                    })
                    inner.addView(pair, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) })
                }
            }
            if (!LiveSubs.running && LiveSubs.lines.isNotEmpty()) inner.addView(tv("⏹ 자막 꺼짐", Color.parseColor("#FFB4B4"), 12, false))
            // 지난 줄을 보고 있지 않으면 최신 줄로
            if (System.currentTimeMillis() > userScrollUntil) sv.post { sv.fullScroll(View.FOCUS_DOWN) }
        }
        try { wm.addView(box, lp); small = box } catch (e: Exception) { return }

        // 손잡이·크기 창 (이 작은 부분만 손가락을 받음)
        val g = dp(34)
        fun gripView(label: String) = TextView(ctx).apply {
            text = label; gravity = Gravity.CENTER; setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            background = rounded(Color.parseColor("#CC8E44EC"), 10)
        }
        fun gripLp() = WindowManager.LayoutParams(g, g, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT)
            .apply { gravity = Gravity.TOP or Gravity.START }
        val move = gripView("⠿"); val moveLp = gripLp()
        val size = gripView("◢"); val sizeLp = gripLp()
        // 오른쪽 위 🧹: 바로 지우기
        val clean = gripView("🧹").apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setOnClickListener { LiveSubs.clear() } }
        val cleanLp = gripLp()
        // 오른쪽 스크롤 막대 (이 막대만 손가락을 받음)
        val bar = FrameLayout(ctx).apply { background = rounded(Color.parseColor("#33FFFFFF"), 6) }
        val thumb = View(ctx).apply { background = rounded(Color.parseColor("#CCC9B6FF"), 6) }
        bar.addView(thumb, FrameLayout.LayoutParams(-1, dp(30)))
        val barW = dp(16)
        val barLp = WindowManager.LayoutParams(barW, dp(60), WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT)
            .apply { gravity = Gravity.TOP or Gravity.START }
        fun updateThumb() {
            val content = inner.height; val view = sv.height; val th = bar.height
            if (th == 0 || view == 0) return
            val h = if (content <= view) th else (th * view.toFloat() / content).toInt().coerceAtLeast(dp(20))
            val lpT = thumb.layoutParams as FrameLayout.LayoutParams
            if (lpT.height != h) { lpT.height = h; thumb.layoutParams = lpT }
            thumb.alpha = if (content <= view) 0.3f else 1f
            thumb.translationY = if (content <= view) 0f else (th - h) * (sv.scrollY.toFloat() / (content - view)).coerceIn(0f, 1f)
        }
        sv.setOnScrollChangeListener { _, _, _, _, _ -> updateThumb() }
        inner.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> bar.post { updateThumb() } }
        bar.setOnTouchListener { _, e ->
            val content = inner.height; val view = sv.height
            if (content > view) {
                val h = thumb.height
                val f = ((e.y - h / 2f) / (bar.height - h).coerceAtLeast(1)).coerceIn(0f, 1f)
                sv.scrollTo(0, (f * (content - view)).toInt())
            }
            // 손을 떼고 3초 동안은 지난 줄을 보게 둠
            userScrollUntil = System.currentTimeMillis() + 3000
            if (e.actionMasked == android.view.MotionEvent.ACTION_UP)
                sv.postDelayed({ if (System.currentTimeMillis() >= userScrollUntil) sv.fullScroll(View.FOCUS_DOWN) }, 3050)
            true
        }
        fun placeGrips() {
            val bw = if (box.width > 0) box.width else lp.width
            val bh = if (box.height > 0) box.height else lp.height.coerceAtLeast(dp(80))
            moveLp.x = lp.x - g / 3; moveLp.y = lp.y - g / 3
            sizeLp.x = lp.x + bw - g * 2 / 3; sizeLp.y = lp.y + bh - g * 2 / 3
            cleanLp.x = lp.x + bw - g * 2 / 3; cleanLp.y = lp.y - g / 3
            barLp.x = lp.x + bw - barW - dp(4); barLp.y = lp.y + g * 2 / 3 + dp(4)
            barLp.height = (bh - g * 2 / 3 - g - dp(4)).coerceAtLeast(dp(30))
            try {
                wm.updateViewLayout(move, moveLp); wm.updateViewLayout(size, sizeLp)
                wm.updateViewLayout(bar, barLp); wm.updateViewLayout(clean, cleanLp)
            } catch (_: Exception) {}
        }
        try {
            wm.addView(bar, barLp); grips += bar
            wm.addView(move, moveLp); grips += move; wm.addView(size, sizeLp); grips += size
            wm.addView(clean, cleanLp); grips += clean
        } catch (_: Exception) {}
        box.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> placeGrips() }
        var dx = 0f; var dy = 0f; var sx = 0; var sy = 0; var sw = 0; var sh = 0
        move.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { dx = e.rawX; dy = e.rawY; sx = lp.x; sy = lp.y; true }
                android.view.MotionEvent.ACTION_MOVE -> {
                    lp.x = (sx + (e.rawX - dx).toInt()).coerceIn(-(lp.width - dp(60)), screenW() - dp(60))
                    lp.y = (sy + (e.rawY - dy).toInt()).coerceIn(dp(10), screenH() - dp(60))
                    try { wm.updateViewLayout(box, lp) } catch (_: Exception) {}
                    placeGrips(); true
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    prefs.edit().putInt("popupX$key", lp.x).putInt("popupY$key", lp.y).apply(); true
                }
                else -> false
            }
        }
        size.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { dx = e.rawX; dy = e.rawY; sw = box.width; sh = box.height; true }
                android.view.MotionEvent.ACTION_MOVE -> {
                    lp.width = (sw + (e.rawX - dx).toInt()).coerceIn(dp(200), screenW() - lp.x.coerceAtLeast(0))
                    lp.height = (sh + (e.rawY - dy).toInt()).coerceIn(dp(60), screenH() - lp.y - dp(20))
                    try { wm.updateViewLayout(box, lp) } catch (_: Exception) {}
                    placeGrips(); true
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    prefs.edit().putInt("popupW2$key", lp.width).putInt("popupH2$key", lp.height).apply(); true
                }
                else -> false
            }
        }
        mode = Mode.SUBS_SMALL
        onSubsSmall?.invoke(true)
        LiveSubs.listener = { refresh() }
        refresh()
        box.post { placeGrips() }
    }
}
