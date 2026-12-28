package com.inkas001.morago.core

import android.accessibilityservice.AccessibilityService
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import kotlin.math.abs

/**
 * 화면 가장자리의 💬 떠 있는 버튼.
 * - 누르기: 지금 채팅 화면의 최근 메시지 목록 → 골라서 번역
 * - 끌어서 메시지 위에 놓기: 그 메시지를 바로 번역 (끄는 동안 어떤 메시지인지 테두리 표시)
 */
class FloatBubble(
    private val svc: AccessibilityService,
    private val wm: WindowManager,
    private val onTap: () -> Unit,
    private val onDrop: (String) -> Unit,
    private val onDropVoice: (Int, Int) -> Unit = { _, _ -> },
    private val onDropVideo: () -> Unit = {},
    private val onDropNothing: () -> Unit = {},
    private val onDismiss: () -> Unit = {},
) {
    /** 끄는 동안 화면 아래에 보이는 ✕ (여기 놓으면 닫기) */
    private var trash: TextView? = null
    private var trashLp: WindowManager.LayoutParams? = null
    private fun showTrash() {
        if (trash != null) return
        val (w, h) = screen(); val size = dp(60)
        val t = TextView(svc).apply {
            text = "✕"; gravity = Gravity.CENTER; setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#99000000")) }
        }
        val p = WindowManager.LayoutParams(size, size, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.START; x = (w - size) / 2; y = h - size - dp(70) }
        try { wm.addView(t, p); trash = t; trashLp = p } catch (_: Exception) {}
    }
    private fun hideTrash() { trash?.let { try { wm.removeView(it) } catch (_: Exception) {} }; trash = null }
    /** 손가락이 ✕ 근처인지 */
    private fun overTrash(x: Int, y: Int): Boolean {
        val p = trashLp ?: return false; if (trash == null) return false
        val cx = p.x + p.width / 2; val cy = p.y + p.height / 2; val r = dp(70)
        return (x - cx) * (x - cx) + (y - cy) * (y - cy) < r * r
    }
    private var view: TextView? = null
    private var lp: WindowManager.LayoutParams? = null
    private var highlight: View? = null
    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), svc.resources.displayMetrics).toInt()
    private val prefs get() = svc.getSharedPreferences("bubble", 0)

    /** 지금 화면 크기 (가로/세로 회전 반영) */
    private fun screen(): Pair<Int, Int> {
        return try {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                val b = wm.currentWindowMetrics.bounds; b.width() to b.height()
            } else {
                val pt = android.graphics.Point(); @Suppress("DEPRECATION") wm.defaultDisplay.getRealSize(pt); pt.x to pt.y
            }
        } catch (_: Exception) { svc.resources.displayMetrics.let { it.widthPixels to it.heightPixels } }
    }

    /** 위치는 '왼쪽/오른쪽 + 세로 비율'로 기억 → 화면을 돌려도 화면 안에 */
    private fun place(p: WindowManager.LayoutParams, size: Int) {
        val (w, h) = screen()
        val right = prefs.getBoolean("right", true)
        val ratio = prefs.getFloat("ratio", 0.55f).coerceIn(0f, 1f)
        p.x = if (right) w - size - dp(6) else dp(6)
        val top = dp(40); val bottom = (h - size - dp(60)).coerceAtLeast(top)
        p.y = (top + (bottom - top) * ratio).toInt()
    }

    /** 화면 회전 시 호출 */
    fun fitToScreen() {
        val v = view ?: return; val p = lp ?: return
        place(p, dp(46))
        try { wm.updateViewLayout(v, p) } catch (_: Exception) {}
    }

    fun show() {
        if (view != null) { fitToScreen(); view?.visibility = View.VISIBLE; return }
        val size = dp(46)
        val p = WindowManager.LayoutParams(size, size, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
        }
        place(p, size)
        val v = TextView(svc).apply {
            text = "💬"; gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#E68E44EC")) }
            elevation = dp(6).toFloat()
            alpha = 0.85f
        }
        val slop = ViewConfiguration.get(svc).scaledTouchSlop
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var dragging = false
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; startX = p.x; startY = p.y; dragging = false; true }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) { dragging = true; v.alpha = 1f; showTrash() }
                    if (dragging) {
                        p.x = (startX + dx).toInt(); p.y = (startY + dy).toInt()
                        try { wm.updateViewLayout(v, p) } catch (_: Exception) {}
                        val near = overTrash(e.rawX.toInt(), e.rawY.toInt())
                        trash?.scaleX = if (near) 1.25f else 1f; trash?.scaleY = trash?.scaleX ?: 1f
                        // 버튼 가운데 아래쪽의 메시지에 테두리
                        if (near) clearMark() else markAt(e.rawX.toInt(), e.rawY.toInt())
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.alpha = 0.85f
                    if (dragging) {
                        val dismiss = overTrash(e.rawX.toInt(), e.rawY.toInt())
                        hideTrash()
                        if (dismiss) {
                            clearMark()
                            p.x = startX; p.y = startY; try { wm.updateViewLayout(v, p) } catch (_: Exception) {}
                            hide(); onDismiss()
                        } else {
                            val found = nodeAt(e.rawX.toInt(), e.rawY.toInt())
                            clearMark()
                            snapToEdge()
                            val x = e.rawX.toInt(); val y = e.rawY.toInt()
                            val text = found?.let { textOf(it) }
                            when {
                                // 음성 메시지 (재생 시간·'음성' 표시)
                                text != null && looksVoice(text) -> onDropVoice(x, y)
                                // 영상 앱에서 화면 대부분을 덮는 설명 글은 영상으로 봄
                                text != null && found != null && bigInVideoApp(found) -> onDropVideo()
                                text != null -> onDrop(text)
                                // 영상 화면 → 자막 모드
                                looksVideoAt(x, y) -> onDropVideo()
                                // 글자는 없지만 음성 메시지 재생 칸
                                looksVoiceAt(x, y) -> onDropVoice(x, y)
                                else -> onDropNothing()
                            }
                        }
                    } else onTap()
                    true
                }
                else -> false
            }
        }
        try { wm.addView(v, p); view = v; lp = p; lastError = null }
        catch (e: Exception) { lastError = "💬를 띄우지 못함: ${e.javaClass.simpleName} ${e.message ?: ""}" }
    }

    /** 진단용 */
    var lastError: String? = null
    val visible: Boolean get() = view?.visibility == View.VISIBLE && view?.isAttachedToWindow == true

    fun setIcon(t: String) { view?.let { if (it.text != t) it.text = t } }

    fun hide() { view?.visibility = View.GONE; clearMark(); hideTrash() }

    fun remove() { clearMark(); view?.let { try { wm.removeView(it) } catch (_: Exception) {} }; view = null }

    /** 놓으면 가까운 가장자리에 붙고 위치 기억 */
    private fun snapToEdge() {
        val v = view ?: return; val p = lp ?: return
        val (w, h) = screen()
        val right = p.x + v.width / 2 >= w / 2
        val top = dp(40); val bottom = (h - v.height - dp(60)).coerceAtLeast(top + 1)
        val ratio = ((p.y.coerceIn(top, bottom) - top).toFloat() / (bottom - top)).coerceIn(0f, 1f)
        prefs.edit().putBoolean("right", right).putFloat("ratio", ratio).apply()
        place(p, v.width.takeIf { it > 0 } ?: dp(46))
        try { wm.updateViewLayout(v, p) } catch (_: Exception) {}
    }

    /** 그 자리를 덮는 모든 칸 (작은 것부터) */
    private fun nodesAt(x: Int, y: Int): List<AccessibilityNodeInfo> {
        val roots = try { svc.windows.filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
            .mapNotNull { it.root } } catch (e: Exception) { emptyList() }
        val out = mutableListOf<Pair<Long, AccessibilityNodeInfo>>(); val r = Rect()
        fun walk(n: AccessibilityNodeInfo?, d: Int) {
            if (n == null || d > 50) return
            n.getBoundsInScreen(r); if (!r.contains(x, y)) return
            out += r.width().toLong() * r.height() to n
            for (i in 0 until n.childCount) walk(n.getChild(i), d + 1)
        }
        roots.filter { it.packageName?.toString() != svc.packageName }.forEach { walk(it, 0) }
        return out.sortedBy { it.first }.map { it.second }
    }
    private fun desc(n: AccessibilityNodeInfo) =
        listOfNotNull(n.className?.toString(), n.viewIdResourceName, n.contentDescription?.toString()).joinToString(" ").lowercase()

    private val videoApps = setOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill", "com.ss.android.ugc.aweme",
        "com.google.android.youtube", "com.twitter.android", "com.instagram.android", "com.facebook.katana",
        "com.facebook.lite", "com.snapchat.android", "com.reddit.frontpage", "tv.twitch.android.app", "com.zhiliaoapp.musically.go")
    private fun looksVideoAt(x: Int, y: Int): Boolean {
        val nodes = nodesAt(x, y)
        if (nodes.any { it.packageName?.toString() in videoApps }) return true
        return nodes.any { n -> desc(n).let { d -> listOf("surfaceview", "textureview", "videoview", "player", "video", "동영상", "영상", "reel", "shorts").any { d.contains(it) } } }
    }
    private fun bigInVideoApp(n: AccessibilityNodeInfo): Boolean {
        if (n.packageName?.toString() !in videoApps) return false
        val r = Rect(); n.getBoundsInScreen(r); val (w, h) = screen()
        return r.width().toLong() * r.height() > w.toLong() * h / 4
    }
    private fun looksVoiceAt(x: Int, y: Int): Boolean =
        nodesAt(x, y).take(4).any { n -> desc(n).let { d -> listOf("seekbar", "voice", "audio", "음성", "보이스", "재생", "play").any { d.contains(it) } } }

    private fun looksVoice(t: String): Boolean {
        val s = t.trim().lowercase()
        if (Regex("^\\d{1,2}:\\d{2}(\\s*/\\s*\\d{1,2}:\\d{2})?$").matches(s)) return true
        return s.length < 40 && listOf("음성", "보이스", "voice", "audio", "재생", "play", "ボイス", "音声", "语音", "語音").any { s.contains(it) }
    }

    private fun textOf(n: AccessibilityNodeInfo): String? =
        (n.text?.toString() ?: n.contentDescription?.toString())?.trim()?.takeIf { it.isNotEmpty() }

    /** 그 위치에 있는 글자가 있는 가장 작은 칸 (입력칸 제외, 우리 창 제외) */
    fun nodeAt(x: Int, y: Int): AccessibilityNodeInfo? {
        val roots = try { svc.windows.mapNotNull { it.root } } catch (e: Exception) { emptyList() }
        var best: AccessibilityNodeInfo? = null; var bestArea = Long.MAX_VALUE
        val r = Rect()
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 50) return
            n.getBoundsInScreen(r)
            if (!r.contains(x, y)) return
            if (!n.isEditable && textOf(n) != null) {
                val area = r.width().toLong() * r.height()
                if (area in 1 until bestArea) { bestArea = area; best = n }
            }
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        roots.filter { it.packageName?.toString() != svc.packageName }.forEach { walk(it, 0) }
        return best
    }

    private var markedNode: Rect? = null
    private fun markAt(x: Int, y: Int) {
        val n = nodeAt(x, y)
        if (n == null) { clearMark(); return }
        val r = Rect(); n.getBoundsInScreen(r)
        if (r == markedNode) return
        markedNode = r
        val hp = WindowManager.LayoutParams(r.width() + dp(8), r.height() + dp(8), WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.START; this.x = r.left - dp(4); this.y = r.top - dp(4) }
        val h = highlight ?: View(svc).apply {
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setStroke(dp(3), Color.parseColor("#8E44EC")); setColor(Color.parseColor("#228E44EC")) }
        }
        try { if (highlight == null) { wm.addView(h, hp); highlight = h } else wm.updateViewLayout(h, hp) } catch (_: Exception) {}
    }

    private fun clearMark() { highlight?.let { try { wm.removeView(it) } catch (_: Exception) {} }; highlight = null; markedNode = null }

    /** 지금 화면의 최근 메시지들 (아래쪽이 최근). 위쪽 제목줄·입력칸·짧은 버튼 글자는 뺌 */
    fun recentMessages(max: Int = 6): List<String> {
        val dm = svc.resources.displayMetrics
        val roots = try { svc.windows.mapNotNull { it.root } } catch (e: Exception) { emptyList() }
        val found = mutableListOf<Pair<Int, String>>()
        val r = Rect()
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 50) return
            val t = n.text?.toString()?.trim()
            if (!n.isEditable && !t.isNullOrEmpty() && t.length >= 2 && n.childCount == 0) {
                n.getBoundsInScreen(r)
                val isButton = n.isClickable && t.length <= 6 && !t.contains(' ')
                if (r.top > dm.heightPixels * 0.1 && !isButton && !Regex("^(오전|오후)?\\s?\\d{1,2}:\\d{2}$|^\\d+$").matches(t))
                    found.add(r.top to t)
            }
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        roots.filter { it.packageName?.toString() != svc.packageName }.forEach { walk(it, 0) }
        return found.sortedBy { it.first }.map { it.second }.distinct().takeLast(max)
    }
}
