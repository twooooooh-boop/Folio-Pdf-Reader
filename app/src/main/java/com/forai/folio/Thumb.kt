package com.forai.folio

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.AbsListView
import android.widget.FrameLayout
import android.widget.ScrollView
import kotlin.math.max

/** Wraps a ScrollView, ListView or GridView with a thin draggable scroller on its end edge. */
fun thumbed(ctx: Context, ui: Ui, v: View): View = ThumbHost(ctx, ui, v)

class ThumbHost(ctx: Context, private val ui: Ui, private val target: View) : FrameLayout(ctx) {
    private var alphaNow = 0f
    private var fader: ValueAnimator? = null
    private var dragging = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hideRun = Runnable { fadeTo(0f, 900) }
    private val onScroll = ViewTreeObserver.OnScrollChangedListener {
        if (metrics() != null) {
            fadeTo(1f, 150)
            removeCallbacks(hideRun)
            if (!dragging) postDelayed(hideRun, 700)
        }
    }

    private val overlay = object : View(ctx) {
        override fun onDraw(c: Canvas) {
            if (alphaNow <= 0.01f) return
            val m = metrics() ?: return
            val h = height.toFloat()
            val th = max(ui.dpf(32f), m[1] * h).coerceAtMost(h)
            val y = m[0].coerceIn(0f, 1f) * (h - th)
            val w = ui.dpf(4f)
            val edge = ui.dpf(3f)
            val x = if (layoutDirection == View.LAYOUT_DIRECTION_RTL) edge else width - edge - w
            paint.color = ((0x61 * alphaNow).toInt() shl 24) or (ui.text and 0xFFFFFF)
            c.drawRoundRect(x, y, x + w, y + th, w / 2, w / 2, paint)
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (alphaNow < 0.3f || metrics() == null) return false
                    val zone = ui.dpf(36f)
                    val inZone = if (layoutDirection == View.LAYOUT_DIRECTION_RTL) e.x <= zone else e.x >= width - zone
                    if (!inZone) return false
                    dragging = true
                    this@ThumbHost.removeCallbacks(hideRun)
                    parent?.requestDisallowInterceptTouchEvent(true)
                    jump(e.y)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging) return false
                    jump(e.y)
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!dragging) return false
                    dragging = false
                    this@ThumbHost.postDelayed(hideRun, 700)
                    return true
                }
            }
            return false
        }
    }

    init {
        addView(target, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(overlay, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        target.viewTreeObserver.addOnScrollChangedListener(onScroll)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        if (target.viewTreeObserver.isAlive) target.viewTreeObserver.removeOnScrollChangedListener(onScroll)
        removeCallbacks(hideRun)
        fader?.cancel()
    }

    private fun fadeTo(to: Float, ms: Long) {
        fader?.cancel()
        val a = ValueAnimator.ofFloat(alphaNow, to)
        a.duration = ms
        a.addUpdateListener {
            alphaNow = it.animatedValue as Float
            overlay.invalidate()
        }
        a.start()
        fader = a
    }

    /** [position 0..1, visible share 0..1], or null when the content does not scroll. */
    private fun metrics(): FloatArray? {
        val t = target
        if (t.height <= 0) return null
        if (t is ScrollView) {
            val c = t.getChildAt(0) ?: return null
            val range = c.height + t.paddingTop + t.paddingBottom
            val ext = t.height
            if (range <= ext) return null
            return floatArrayOf(t.scrollY.toFloat() / (range - ext), ext.toFloat() / range)
        }
        if (t is AbsListView) {
            val n = t.adapter?.count ?: 0
            val vis = t.childCount
            if (n == 0 || vis == 0) return null
            if (!t.canScrollVertically(1) && !t.canScrollVertically(-1)) return null
            val c0 = t.getChildAt(0)
            val frac = (-c0.top.toFloat() / max(c0.height, 1)).coerceIn(0f, 1f)
            val pos = t.firstVisiblePosition + frac
            val maxPos = max(n - vis, 1).toFloat()
            return floatArrayOf((pos / maxPos).coerceIn(0f, 1f), (vis.toFloat() / n).coerceIn(0.02f, 1f))
        }
        return null
    }

    private fun jump(y: Float) {
        val f = (y / max(height, 1)).coerceIn(0f, 1f)
        val t = target
        if (t is ScrollView) {
            val c = t.getChildAt(0) ?: return
            val range = c.height + t.paddingTop + t.paddingBottom
            t.scrollTo(0, (f * (range - t.height)).toInt().coerceAtLeast(0))
        } else if (t is AbsListView) {
            val n = t.adapter?.count ?: return
            if (n > 0) t.setSelection((f * (n - 1)).toInt())
        }
        removeCallbacks(hideRun)
        fadeTo(1f, 150)
    }
}
