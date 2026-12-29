package com.inkas001.morago.core

import android.content.Context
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
import android.widget.TextView
import kotlin.math.abs

/**
 * 화면 가장자리의 💬 떠 있는 버튼.
 * - 누르기: 지금 채팅 화면의 최근 메시지 목록 → 골라서 번역
 * - 끌어서 메시지 위에 놓기: 그 메시지를 바로 번역 (끄는 동안 어떤 메시지인지 테두리 표시)
 */
class FloatBubble(
    private val svc: Context,
    private val wm: WindowManager,
    private val onTap: () -> Unit,
    /** 놓은 자리 (화면 좌표): 그 자리의 글자를 읽어서 번역 */
    private val onDropAt: (Int, Int) -> Unit,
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
        val p = WindowManager.LayoutParams(size, size, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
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
        val p = WindowManager.LayoutParams(size, size, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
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
                        if (near) clearMark()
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
                            clearMark()
                            val x = e.rawX.toInt(); val y = e.rawY.toInt()
                            snapToEdge()
                            onDropAt(x, y)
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

    private fun clearMark() { highlight?.let { try { wm.removeView(it) } catch (_: Exception) {} }; highlight = null }
}
