package com.forai.folio

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.AnimationUtils
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.min

/**
 * One in-app message bar for every short message. Falls back to the system Toast when no Folio window is showing.
 * Windows that cover the main screen (full-screen dialogs) register themselves with [track] so the bar shows on top of them.
 */
object UndoToast {
    enum class Kind { SUCCESS, ERROR, INFO }

    /** Wording used to guess the kind when the caller does not say. Easy to extend for other languages. */
    private val ERROR_WORDS = listOf("fail", "could not", "couldn't", "error", "invalid", "wrong", "no file picker", "no folder picker")
    private val SUCCESS_WORDS = listOf("saved", "restored", "copied", "exported", "moved", "cleared", "deleted", "updated", "removed", "added")

    private val hosts = ArrayList<FrameLayout>()
    private var rootHost: FrameLayout? = null
    private var card: View? = null
    private var cardHost: FrameLayout? = null
    private val hideRun = Runnable { dismiss() }

    /** The main screen's container. Call again whenever the main screen is rebuilt. */
    fun setRoot(h: FrameLayout) {
        rootHost = h
    }

    /** Lets a dialog's container show messages while that dialog is open. */
    fun track(h: FrameLayout) {
        h.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                if (!hosts.contains(h)) hosts.add(h)
            }

            override fun onViewDetachedFromWindow(v: View) {
                hosts.remove(h)
                if (cardHost === h) {
                    Bg.ui.removeCallbacks(hideRun)
                    card = null
                    cardHost = null
                }
            }
        })
    }

    fun guess(message: String): Kind {
        val m = message.lowercase()
        if (ERROR_WORDS.any { m.contains(it) }) return Kind.ERROR
        if (SUCCESS_WORDS.any { m.contains(it) }) return Kind.SUCCESS
        return Kind.INFO
    }

    fun toast(ctx: Context, message: String, kind: Kind? = null) = show(ctx, message, kind, null, null)

    /** A message with one action button, for example Undo. */
    fun show(ctx: Context, message: String, kind: Kind? = null, actionLabel: String? = null, onAction: (() -> Unit)? = null) {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            Bg.ui.post { show(ctx, message, kind, actionLabel, onAction) }
            return
        }
        val host = hosts.lastOrNull { it.isAttachedToWindow } ?: rootHost?.takeIf { it.isAttachedToWindow }
        if (host == null) {
            android.widget.Toast.makeText(ctx.applicationContext, message, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        removeNow()
        val k = kind ?: guess(message)
        val ui = Ui(host.context)
        val view = build(host, ui, message, k, actionLabel, onAction)
        val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        lp.bottomMargin = ui.dp(if (host === rootHost) 96 else 24)
        lp.leftMargin = ui.dp(16)
        lp.rightMargin = ui.dp(16)
        view.alpha = 0f
        view.translationY = ui.dpf(24f)
        host.addView(view, lp)
        card = view
        cardHost = host
        view.animate().alpha(1f).translationY(0f).setDuration(200)
            .setInterpolator(AnimationUtils.loadInterpolator(host.context, android.R.interpolator.fast_out_slow_in)).start()
        schedule(if (actionLabel != null) 6000L else 3500L)
    }

    private fun schedule(ms: Long) {
        Bg.ui.removeCallbacks(hideRun)
        Bg.ui.postDelayed(hideRun, ms)
    }

    fun dismiss() {
        Bg.ui.removeCallbacks(hideRun)
        val v = card ?: return
        val h = cardHost
        card = null
        cardHost = null
        v.animate().alpha(0f).translationY(v.height * 0.3f).setDuration(160).setListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(a: Animator) {
                h?.removeView(v)
            }
        }).start()
    }

    private fun removeNow() {
        Bg.ui.removeCallbacks(hideRun)
        val v = card ?: return
        v.animate().cancel()
        cardHost?.removeView(v)
        card = null
        cardHost = null
    }

    private fun mix(a: Int, b: Int, t: Float): Int {
        fun ch(s: Int) = ((a shr s and 0xFF) * (1 - t) + (b shr s and 0xFF) * t).toInt()
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    private fun build(host: FrameLayout, ui: Ui, message: String, kind: Kind, actionLabel: String?, onAction: (() -> Unit)?): View {
        val solid = if (ui.dark) 0xFFE6E1E5.toInt() else 0xFF313033.toInt()
        val onSolid = if (ui.dark) 0xFF313033.toInt() else 0xFFF4EFF4.toInt()
        val bgCol = (0xE0 shl 24) or (solid and 0xFFFFFF)
        val tint = when (kind) {
            Kind.SUCCESS -> 0xFF2E9E5B.toInt()
            Kind.ERROR -> 0xFFE5534B.toInt()
            Kind.INFO -> if (ui.dark) ui.accent else mix(ui.accent, 0xFFFFFFFF.toInt(), 0.45f)
        }
        val row = LinearLayout(host.context)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.minimumHeight = ui.dp(48)
        row.setPadding(ui.dp(14), ui.dp(6), ui.dp(if (actionLabel != null) 6 else 16), ui.dp(6))
        row.background = ui.rounded(bgCol, 16)
        row.elevation = ui.dpf(4f)

        val icon = ImageView(host.context)
        icon.setImageDrawable(ToastIcon(kind, tint, solid))
        row.addView(icon, LinearLayout.LayoutParams(ui.dp(20), ui.dp(20)))

        val maxCard = min(ui.dp(420), (if (host.width > 0) host.width else ui.dp(360)) - ui.dp(32))
        val t = TextView(host.context)
        t.text = message
        t.textSize = 14f
        t.setTextColor(onSolid)
        t.maxLines = 3
        t.ellipsize = android.text.TextUtils.TruncateAt.END
        t.maxWidth = maxCard - ui.dp(14 + 16 + 20 + 10) - (if (actionLabel != null) ui.dp(96) else 0)
        val tlp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        tlp.leftMargin = ui.dp(10)
        row.addView(t, tlp)

        if (actionLabel != null) {
            val b = TextView(host.context)
            b.text = actionLabel
            b.textSize = 14f
            b.setTypeface(b.typeface, android.graphics.Typeface.BOLD)
            b.setTextColor(if (ui.dark) ui.accent else mix(ui.accent, 0xFFFFFFFF.toInt(), 0.55f))
            b.gravity = Gravity.CENTER
            b.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10))
            b.background = ui.ripple(null)
            b.setOnClickListener {
                dismiss()
                onAction?.invoke()
            }
            val blp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            blp.leftMargin = ui.dp(6)
            row.addView(b, blp)
        }

        val slop = ViewConfiguration.get(host.context).scaledTouchSlop
        row.setOnTouchListener(object : View.OnTouchListener {
            var downX = 0f
            var dx = 0f
            var dragging = false

            override fun onTouch(v: View, e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = e.rawX
                        dx = 0f
                        dragging = false
                        Bg.ui.removeCallbacks(hideRun)
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        dx = e.rawX - downX
                        if (!dragging && abs(dx) > slop) {
                            dragging = true
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                        }
                        if (dragging) {
                            v.translationX = dx
                            v.alpha = (1f - abs(dx) / v.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (dragging && abs(dx) > v.width / 3f && e.actionMasked == MotionEvent.ACTION_UP) {
                            Bg.ui.removeCallbacks(hideRun)
                            card = null
                            val h = cardHost
                            cardHost = null
                            v.animate().translationX(if (dx > 0) v.width.toFloat() else -v.width.toFloat()).alpha(0f).setDuration(140)
                                .setListener(object : AnimatorListenerAdapter() {
                                    override fun onAnimationEnd(a: Animator) {
                                        h?.removeView(v)
                                    }
                                }).start()
                        } else {
                            v.animate().translationX(0f).alpha(1f).setDuration(160).setListener(null).start()
                            schedule(3000L)
                        }
                        return true
                    }
                }
                return false
            }
        })
        return row
    }
}

/** Success tick, error triangle or info dot, drawn on a 24 unit grid. */
private class ToastIcon(val kind: UndoToast.Kind, val tint: Int, val glyph: Int) : Drawable() {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun draw(c: Canvas) {
        val b = bounds
        val s = b.width().toFloat() / 24f
        c.save()
        c.translate(b.left.toFloat(), b.top.toFloat())
        c.scale(s, s)
        fill.color = tint
        line.color = glyph
        fill.style = Paint.Style.FILL
        when (kind) {
            UndoToast.Kind.SUCCESS -> {
                c.drawCircle(12f, 12f, 10f, fill)
                val p = Path()
                p.moveTo(7.5f, 12.3f)
                p.lineTo(10.6f, 15.3f)
                p.lineTo(16.5f, 8.8f)
                c.drawPath(p, line)
            }
            UndoToast.Kind.ERROR -> {
                val p = Path()
                p.moveTo(12f, 3f)
                p.lineTo(22f, 20f)
                p.lineTo(2f, 20f)
                p.close()
                c.drawPath(p, fill)
                c.drawLine(12f, 9f, 12f, 14f, line)
                val dot = Paint(fill)
                dot.color = glyph
                c.drawCircle(12f, 17f, 1.2f, dot)
            }
            UndoToast.Kind.INFO -> {
                c.drawCircle(12f, 12f, 10f, fill)
                val dot = Paint(fill)
                dot.color = glyph
                c.drawCircle(12f, 7.8f, 1.3f, dot)
                c.drawLine(12f, 11f, 12f, 16.5f, line)
            }
        }
        c.restore()
    }

    override fun setAlpha(a: Int) {}
    override fun setColorFilter(f: ColorFilter?) {}

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
