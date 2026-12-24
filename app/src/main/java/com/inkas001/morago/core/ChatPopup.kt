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
    private val purple = Color.parseColor("#8E44EC")
    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics).toInt()
    private fun rounded(color: Int, r: Int) = GradientDrawable().apply { cornerRadius = dp(r).toFloat(); setColor(color) }

    val isShowing get() = root != null

    fun close() {
        job?.cancel()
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
        val dim = FrameLayout(ctx).apply { setBackgroundColor(Color.parseColor("#88000000")); setOnClickListener { close() } }
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; background = rounded(Color.WHITE, 20)
            setPadding(dp(18), dp(16), dp(18), dp(12)); isClickable = true
        }
        val scroll = ScrollView(ctx).apply { addView(card) }
        dim.addView(scroll, FrameLayout.LayoutParams(minOf(ctx.resources.displayMetrics.widthPixels - dp(32), dp(560)),
            ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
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
        val lp = WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT)
        try { wm.addView(dim, lp); root = dim } catch (_: Exception) {}
    }

    fun show(text: String) {
        close()
        val replyOnly = text.isBlank()
        var from = ChatAssist.replyTarget()     // 왼쪽 = 상대 언어
        val to = ChatAssist.mine()              // 오른쪽 = 한국어

        val dim = FrameLayout(ctx).apply { setBackgroundColor(Color.parseColor("#88000000")); setOnClickListener { close() } }
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.WHITE, 20)
            setPadding(dp(18), dp(16), dp(18), dp(12))
            isClickable = true   // 카드 안을 눌러도 닫히지 않게
        }
        val scroll = ScrollView(ctx).apply { addView(card) }
        dim.addView(scroll, FrameLayout.LayoutParams(minOf(ctx.resources.displayMetrics.widthPixels - dp(32), dp(560)),
            ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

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
        }

        fun load() {
            fromBtn.text = "${from.name} ▾"
            sendBtn.text = "${from.name}로 넣기"
            if (replyOnly) { trans.text = "${to.name}로 쓰면 ${from.name}로 번역해서 채팅 입력칸에 넣어요"; trans.textSize = 14f; return }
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
                from = Lang.all[item.itemId]; ChatAssist.setReplyTarget(from); load(); true
            }
            pm.show()
        }
        sendBtn.setOnClickListener {
            val src = edit.text.toString().trim(); if (src.isEmpty()) return@setOnClickListener
            sendBtn.text = "…"
            scope.launch {
                val out = try { ChatAssist.translateReply(src, from) } catch (e: Exception) { null }
                sendBtn.text = "${from.name}로 넣기"
                if (out.isNullOrBlank()) Toast.makeText(ctx, "번역하지 못했습니다", Toast.LENGTH_SHORT).show() else insert(out)
            }
        }

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,   // 글을 쓸 수 있게 포커스 받음
            PixelFormat.TRANSLUCENT,
        ).apply { softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE }
        try { wm.addView(dim, lp); root = dim } catch (e: Exception) { Toast.makeText(ctx, "팝업을 띄우지 못했습니다", Toast.LENGTH_SHORT).show(); return }
        load()
    }

    private fun insert(t: String) {
        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Morago", t))
        close()
        onInsert(t)
    }
}
