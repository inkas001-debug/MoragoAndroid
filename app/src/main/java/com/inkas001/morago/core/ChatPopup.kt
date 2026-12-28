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

    val isShowing get() = root != null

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
    private fun present(card: LinearLayout, focusable: Boolean, edit: EditText? = null) {
        // 크기는 기억해 둔 값 (오른쪽 아래 ◢를 끌어서 바꿈)
        var maxH = prefs.getInt("popupH2", (screenH() * 0.45f).toInt()).coerceIn(dp(140), screenH() - dp(60))
        val width = prefs.getInt("popupW2", minOf((screenW() * 0.85f).toInt(), dp(480))).coerceIn(dp(220), screenW())
        val frame = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.WHITE, 20); elevation = dp(12).toFloat()
        }
        // 손잡이 + ✕
        val handle = FrameLayout(ctx).apply { setPadding(dp(12), dp(8), dp(8), dp(2)) }
        handle.addView(TextView(ctx).apply {
            text = "━━━"; gravity = Gravity.CENTER; setTextColor(Color.parseColor("#C7C7CC")); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        }, FrameLayout.LayoutParams(-1, dp(28)))
        handle.addView(TextView(ctx).apply {
            text = "✕"; gravity = Gravity.CENTER; setTextColor(Color.parseColor("#8E8E93")); setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setOnClickListener { close() }
        }, FrameLayout.LayoutParams(dp(36), dp(28), Gravity.END))
        val fontRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        fun fontBtn(label: String, step: Float) = TextView(ctx).apply {
            text = label; gravity = Gravity.CENTER; setTextColor(purple); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            background = rounded(Color.parseColor("#F2F2F7"), 8)
            setOnClickListener {
                val old = fontScale; val nw = (old + step).coerceIn(0.6f, 1.5f)
                if (nw != old) { fontScale = nw; scaleTexts(card, nw / old) }
            }
        }
        fontRow.addView(fontBtn("가−", -0.1f), LinearLayout.LayoutParams(dp(40), dp(26)))
        fontRow.addView(fontBtn("가+", 0.1f), LinearLayout.LayoutParams(dp(40), dp(26)).apply { leftMargin = dp(6) })
        handle.addView(fontRow, FrameLayout.LayoutParams(-2, dp(28), Gravity.START))
        frame.addView(handle)
        val scroll = object : ScrollView(ctx) {
            override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST))
        }
        card.background = null
        card.setPadding(dp(14), 0, dp(14), dp(4))
        scaleTexts(card, fontScale)
        scroll.addView(card)
        scroll.isVerticalScrollBarEnabled = false
        // 오른쪽 세로 스크롤 막대 (끌거나 눌러서 이동)
        val body = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        body.addView(scroll, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val track = FrameLayout(ctx).apply {
            background = rounded(Color.parseColor("#F2F2F7"), 6)
        }
        val thumb = View(ctx).apply { background = rounded(Color.parseColor("#B8A2F0"), 6) }
        track.addView(thumb, FrameLayout.LayoutParams(-1, dp(40)))
        body.addView(track, LinearLayout.LayoutParams(dp(12), ViewGroup.LayoutParams.MATCH_PARENT).apply {
            rightMargin = dp(6); topMargin = dp(2); bottomMargin = dp(2)
        })
        frame.addView(body)
        fun updateThumb() {
            val content = card.height; val view = scroll.height; val th = track.height
            if (content <= view || th == 0) { track.visibility = View.INVISIBLE; return }
            track.visibility = View.VISIBLE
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
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, flags, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt("popupX", (screenW() - width) / 2).coerceIn(0, (screenW() - dp(120)).coerceAtLeast(0))
            y = prefs.getInt("popupY", dp(60)).coerceIn(dp(24), (screenH() - dp(200)).coerceAtLeast(dp(24)))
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
                    prefs.edit().putInt("popupX", lp.x).putInt("popupY", lp.y).apply(); true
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
                    prefs.edit().putInt("popupW2", lp.width).putInt("popupH2", maxH).apply(); true
                }
                else -> false
            }
        }
        // 입력칸을 누르면 키보드 위로 보이게 위쪽으로
        edit?.setOnFocusChangeListener { _, has -> if (has && lp.y > dp(40)) moveTo(lp.x, dp(30)) }
        try { wm.addView(frame, lp); root = frame }
        catch (e: Exception) { Toast.makeText(ctx, "팝업을 띄우지 못했습니다", Toast.LENGTH_SHORT).show() }
    }

    fun close() {
        job?.cancel(); extraJobs.forEach { it.cancel() }; extraJobs.clear()
        root?.let { v ->
            (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(v.windowToken, 0)
            try { wm.removeView(v) } catch (_: Exception) {}
        }
        val was = root != null
        root = null
        if (was) onClosed?.invoke()
    }

    /** 💬 누르기: 화면의 최근 메시지 목록에서 고르기 (복사한 글도 맨 위에) */
    fun showPicker(messages: List<String>, clip: String?, onPick: (String) -> Unit) {
        close()
        val card = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; isClickable = true }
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
    }

    fun show(text: String) {
        close()
        val replyOnly = text.isBlank()
        var from = ChatAssist.replyTarget()     // 왼쪽 = 상대 언어
        val to = ChatAssist.mine()              // 오른쪽 = 한국어

        val card = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; isClickable = true }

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
        bottom.addView(textBtn("닫기", Color.parseColor("#8E8E93")) { close() })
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
        close()
        onInsert(t)
    }
}
