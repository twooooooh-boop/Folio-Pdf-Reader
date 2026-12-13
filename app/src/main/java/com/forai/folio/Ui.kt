package com.forai.folio

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** Colours and small view factories. Everything is built in code so there are no layout files to keep in sync. */
class Ui(val ctx: Context, themeId: String = Prefs.theme) {
    val density = ctx.resources.displayMetrics.density
    private val night = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    private val pal = Themes.resolve(themeId, night)
    val dark = pal.dark

    fun dp(v: Int) = (v * density + 0.5f).toInt()
    fun dpf(v: Float) = v * density

    val bg = pal.bg
    val bg2 = pal.bg2
    val bar = pal.bar
    val text = pal.text
    val sub = pal.sub
    val accent = pal.accent
    val accent2 = pal.accent2
    val line = pal.line
    val chip = pal.chip

    fun rounded(color: Int, radius: Int, stroke: Int = 0, strokeColor: Int = 0): GradientDrawable {
        val g = GradientDrawable()
        g.setColor(color)
        g.cornerRadius = dpf(radius.toFloat())
        if (stroke > 0) g.setStroke(dp(stroke), strokeColor)
        return g
    }

    fun ripple(content: Drawable?): Drawable =
        RippleDrawable(ColorStateList.valueOf(0x33808080), content, ColorDrawable(Color.WHITE))

    fun icon(ic: Ic, color: Int = text, size: Int = 44, onClick: (() -> Unit)? = null): ImageView {
        val v = ImageView(ctx)
        v.setImageDrawable(IconDrawable(ic, color))
        val pad = dp(10)
        v.setPadding(pad, pad, pad, pad)
        val side = if (Prefs.bigTargets) size + 8 else size
        v.layoutParams = LinearLayout.LayoutParams(dp(side), dp(side))
        v.contentDescription = describe(ic)
        v.background = ripple(null)
        if (onClick != null) v.setOnClickListener { onClick() }
        return v
    }

    /** Spoken name of an icon for screen readers. */
    fun describe(ic: Ic): String = when (ic) {
        Ic.UP -> "Previous"
        Ic.DOWN -> "Next"
        Ic.LIST -> "Contents and lists"
        Ic.MORE -> "More"
        Ic.MOON -> "Night mode"
        Ic.PAGES -> "Pages"
        Ic.SCROLL -> "Switch to book view"
        Ic.BOOK -> "Switch to scroll view"
        Ic.WAND -> "Magic clean"
        Ic.ALIGN_L -> "Align left"
        Ic.ALIGN_C -> "Align centre"
        Ic.ALIGN_R -> "Align right"
        Ic.OPEN -> "Open"
        Ic.SELECT -> "Select tool"
        else -> ic.name.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }
    }

    fun label(t: String, size: Float = 14f, color: Int = text, bold: Boolean = false): TextView {
        val v = TextView(ctx)
        v.text = t
        v.textSize = size
        v.setTextColor(color)
        if (bold) v.setTypeface(v.typeface, android.graphics.Typeface.BOLD)
        return v
    }

    fun button(t: String, filled: Boolean = false, onClick: () -> Unit): TextView {
        val v = label(t, 14f, if (filled) Color.WHITE else accent, true)
        v.gravity = Gravity.CENTER
        v.setPadding(dp(16), dp(10), dp(16), dp(10))
        v.background = ripple(if (filled) rounded(accent, 20) else rounded(0, 20, 1, accent))
        v.setOnClickListener { onClick() }
        return v
    }

    fun setTint(v: ImageView, color: Int) {
        (v.drawable as? IconDrawable)?.let {
            it.color = color
            it.invalidateSelf()
        }
    }
}

enum class Ic {
    SELECT, PEN, MARKER, ERASER, RECT, OVAL, LINE, ARROW, TEXT, NOTE, SIGN, UNDO, REDO, SEARCH, PAGES, LIST,
    MORE, SAVE, CLOSE, UP, DOWN, OPEN, MOON, COPY, TRASH, ROTATE, EXTRACT, PLUS, CHECK, UNDERLINE, STRIKE, EDIT,
    IMAGE, STYLE, PALETTE, ALIGN_L, ALIGN_C, ALIGN_R, BOOK, SCROLL, STAMP, SCAN, CAMERA, CROP, WAND, REDACT, BOOKMARK, SETTINGS
}

/** Simple geometric icons drawn on a 24x24 grid. */
class IconDrawable(val ic: Ic, var color: Int) : Drawable() {
    var badge = false
    var filled = false
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    override fun draw(c: Canvas) {
        val b = bounds
        c.save()
        c.translate(b.left.toFloat(), b.top.toFloat())
        c.scale(b.width() / 24f, b.height() / 24f)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 2f
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND
        p.color = color
        paintIcon(c)
        if (badge) {
            p.style = Paint.Style.FILL
            p.color = 0xFFFF5252.toInt()
            c.drawCircle(19.5f, 4.5f, 3.6f, p)
        }
        c.restore()
    }

    private fun line(c: Canvas, a: Float, b: Float, x: Float, y: Float) = c.drawLine(a, b, x, y, p)

    private fun poly(c: Canvas, close: Boolean, vararg v: Float) {
        path.reset()
        path.moveTo(v[0], v[1])
        var i = 2
        while (i + 1 < v.size) {
            path.lineTo(v[i], v[i + 1])
            i += 2
        }
        if (close) path.close()
        c.drawPath(path, p)
    }

    private fun dot(c: Canvas, x: Float, y: Float, r: Float = 1.6f) {
        p.style = Paint.Style.FILL
        c.drawCircle(x, y, r, p)
        p.style = Paint.Style.STROKE
    }

    private fun paintIcon(c: Canvas) {
        when (ic) {
            Ic.SELECT -> poly(c, true, 6f, 4f, 6f, 19f, 10f, 15f, 13f, 21f, 15.5f, 20f, 12.5f, 14f, 18f, 14f)
            Ic.PEN, Ic.EDIT -> {
                poly(c, true, 4f, 20f, 5f, 15f, 16f, 4f, 20f, 8f, 9f, 19f)
                line(c, 13f, 7f, 17f, 11f)
            }
            Ic.MARKER -> {
                poly(c, true, 5f, 15f, 14f, 6f, 18f, 10f, 9f, 19f, 5f, 19f)
                p.strokeWidth = 3f
                line(c, 4f, 22f, 20f, 22f)
            }
            Ic.ERASER -> {
                poly(c, true, 4f, 15f, 13f, 6f, 19f, 12f, 12f, 19f, 8f, 19f)
                line(c, 9f, 10f, 15f, 16f)
                line(c, 12f, 19f, 20f, 19f)
            }
            Ic.RECT -> c.drawRoundRect(RectF(4f, 6f, 20f, 18f), 1.5f, 1.5f, p)
            Ic.OVAL -> c.drawOval(RectF(3f, 6f, 21f, 18f), p)
            Ic.LINE -> line(c, 5f, 19f, 19f, 5f)
            Ic.ARROW -> {
                line(c, 5f, 19f, 19f, 5f)
                poly(c, false, 11f, 5f, 19f, 5f, 19f, 13f)
            }
            Ic.TEXT -> {
                line(c, 5f, 6f, 19f, 6f)
                line(c, 12f, 6f, 12f, 19f)
                line(c, 9f, 19f, 15f, 19f)
            }
            Ic.NOTE -> {
                poly(c, true, 4f, 4f, 20f, 4f, 20f, 16f, 14f, 20f, 4f, 20f)
                line(c, 8f, 9f, 16f, 9f)
                line(c, 8f, 13f, 14f, 13f)
            }
            Ic.SIGN -> {
                path.reset()
                path.moveTo(3f, 16f)
                path.cubicTo(6f, 6f, 9f, 6f, 9f, 13f)
                path.cubicTo(9f, 17f, 12f, 17f, 14f, 10f)
                path.cubicTo(15f, 17f, 18f, 17f, 21f, 12f)
                c.drawPath(path, p)
                line(c, 3f, 21f, 21f, 21f)
            }
            Ic.UNDO -> {
                path.reset()
                path.moveTo(7f, 9f)
                path.lineTo(14f, 9f)
                path.cubicTo(17.5f, 9f, 20f, 11.5f, 20f, 15f)
                path.cubicTo(20f, 18.5f, 17.5f, 20f, 14f, 20f)
                path.lineTo(8f, 20f)
                c.drawPath(path, p)
                poly(c, false, 11f, 5f, 7f, 9f, 11f, 13f)
            }
            Ic.REDO -> {
                path.reset()
                path.moveTo(17f, 9f)
                path.lineTo(10f, 9f)
                path.cubicTo(6.5f, 9f, 4f, 11.5f, 4f, 15f)
                path.cubicTo(4f, 18.5f, 6.5f, 20f, 10f, 20f)
                path.lineTo(16f, 20f)
                c.drawPath(path, p)
                poly(c, false, 13f, 5f, 17f, 9f, 13f, 13f)
            }
            Ic.SEARCH -> {
                c.drawCircle(10f, 10f, 6f, p)
                line(c, 14.5f, 14.5f, 20f, 20f)
            }
            Ic.PAGES -> {
                c.drawRoundRect(RectF(4f, 4f, 10.5f, 10.5f), 1f, 1f, p)
                c.drawRoundRect(RectF(13.5f, 4f, 20f, 10.5f), 1f, 1f, p)
                c.drawRoundRect(RectF(4f, 13.5f, 10.5f, 20f), 1f, 1f, p)
                c.drawRoundRect(RectF(13.5f, 13.5f, 20f, 20f), 1f, 1f, p)
            }
            Ic.LIST -> {
                line(c, 9f, 6f, 20f, 6f)
                line(c, 9f, 12f, 20f, 12f)
                line(c, 9f, 18f, 20f, 18f)
                dot(c, 4.5f, 6f)
                dot(c, 4.5f, 12f)
                dot(c, 4.5f, 18f)
            }
            Ic.MORE -> {
                dot(c, 12f, 5f, 2f)
                dot(c, 12f, 12f, 2f)
                dot(c, 12f, 19f, 2f)
            }
            Ic.SAVE -> {
                poly(c, true, 4f, 4f, 16f, 4f, 20f, 8f, 20f, 20f, 4f, 20f)
                poly(c, false, 8f, 4f, 8f, 9f, 15f, 9f, 15f, 4f)
                poly(c, false, 7f, 20f, 7f, 14f, 17f, 14f, 17f, 20f)
            }
            Ic.CLOSE -> {
                line(c, 6f, 6f, 18f, 18f)
                line(c, 18f, 6f, 6f, 18f)
            }
            Ic.UP -> poly(c, false, 6f, 15f, 12f, 9f, 18f, 15f)
            Ic.DOWN -> poly(c, false, 6f, 9f, 12f, 15f, 18f, 9f)
            Ic.OPEN -> poly(c, true, 3f, 7f, 10f, 7f, 12f, 9f, 21f, 9f, 21f, 19f, 3f, 19f)
            Ic.MOON -> {
                path.reset()
                path.moveTo(16f, 4f)
                path.cubicTo(9f, 5f, 6f, 12f, 9f, 17f)
                path.cubicTo(12f, 21f, 18f, 20f, 20f, 16f)
                path.cubicTo(14f, 18f, 11f, 12f, 16f, 4f)
                c.drawPath(path, p)
            }
            Ic.COPY -> {
                c.drawRoundRect(RectF(9f, 9f, 19f, 20f), 1.5f, 1.5f, p)
                poly(c, false, 5f, 15f, 5f, 5f, 15f, 5f)
            }
            Ic.TRASH -> {
                line(c, 5f, 7f, 19f, 7f)
                poly(c, false, 7f, 7f, 7f, 20f, 17f, 20f, 17f, 7f)
                line(c, 10f, 4f, 14f, 4f)
                line(c, 10f, 11f, 10f, 16f)
                line(c, 14f, 11f, 14f, 16f)
            }
            Ic.ROTATE -> {
                c.drawArc(RectF(5f, 5f, 19f, 19f), -60f, 280f, false, p)
                poly(c, false, 16f, 3f, 19.5f, 6.5f, 15f, 8.5f)
            }
            Ic.EXTRACT -> {
                poly(c, false, 13f, 4f, 5f, 4f, 5f, 20f, 13f, 20f)
                line(c, 10f, 12f, 21f, 12f)
                poly(c, false, 17f, 8f, 21f, 12f, 17f, 16f)
            }
            Ic.PLUS -> {
                line(c, 12f, 5f, 12f, 19f)
                line(c, 5f, 12f, 19f, 12f)
            }
            Ic.CHECK -> poly(c, false, 5f, 13f, 10f, 18f, 19f, 7f)
            Ic.IMAGE -> {
                c.drawRoundRect(RectF(4f, 5f, 20f, 19f), 2f, 2f, p)
                dot(c, 9f, 10f)
                poly(c, false, 4f, 17f, 10f, 12f, 14f, 16f, 17f, 13f, 20f, 16f)
            }
            Ic.PALETTE -> {
                c.drawCircle(12f, 12f, 8.5f, p)
                dot(c, 8f, 10f)
                dot(c, 12f, 7.5f)
                dot(c, 16f, 10f)
                dot(c, 9f, 15f)
            }
            Ic.STYLE -> {
                line(c, 4f, 7f, 20f, 7f)
                line(c, 4f, 12f, 20f, 12f)
                line(c, 4f, 17f, 20f, 17f)
                p.style = Paint.Style.FILL
                p.color = Color.WHITE
                c.drawCircle(9f, 7f, 2.4f, p)
                c.drawCircle(15f, 12f, 2.4f, p)
                c.drawCircle(8f, 17f, 2.4f, p)
                p.style = Paint.Style.STROKE
                p.color = color
                c.drawCircle(9f, 7f, 2.4f, p)
                c.drawCircle(15f, 12f, 2.4f, p)
                c.drawCircle(8f, 17f, 2.4f, p)
            }
            Ic.BOOK -> {
                path.reset()
                path.moveTo(12f, 6f)
                path.cubicTo(9f, 4f, 6f, 4f, 3.5f, 5f)
                path.lineTo(3.5f, 18f)
                path.cubicTo(6f, 17f, 9f, 17f, 12f, 19f)
                path.cubicTo(15f, 17f, 18f, 17f, 20.5f, 18f)
                path.lineTo(20.5f, 5f)
                path.cubicTo(18f, 4f, 15f, 4f, 12f, 6f)
                c.drawPath(path, p)
                line(c, 12f, 6f, 12f, 19f)
            }
            Ic.SCROLL -> {
                c.drawRoundRect(RectF(6f, 3.5f, 18f, 20.5f), 1.5f, 1.5f, p)
                line(c, 9.5f, 8f, 14.5f, 8f)
                line(c, 9.5f, 12f, 14.5f, 12f)
                line(c, 9.5f, 16f, 12.5f, 16f)
            }
            Ic.REDACT -> {
                line(c, 4f, 6.5f, 20f, 6.5f)
                p.style = Paint.Style.FILL
                c.drawRoundRect(RectF(4f, 10.5f, 20f, 15.5f), 1.2f, 1.2f, p)
                p.style = Paint.Style.STROKE
                line(c, 4f, 19.5f, 13f, 19.5f)
            }
            Ic.BOOKMARK -> {
                if (filled) p.style = Paint.Style.FILL_AND_STROKE
                poly(c, true, 7f, 3.5f, 17f, 3.5f, 17f, 20.5f, 12f, 16.5f, 7f, 20.5f)
                p.style = Paint.Style.STROKE
            }
            Ic.SETTINGS -> {
                c.drawCircle(12f, 12f, 6.2f, p)
                c.drawCircle(12f, 12f, 2.6f, p)
                for (k in 0 until 8) {
                    val a = Math.toRadians(k * 45.0)
                    val x1 = 12f + 6.2f * Math.cos(a).toFloat()
                    val y1 = 12f + 6.2f * Math.sin(a).toFloat()
                    val x2 = 12f + 9.4f * Math.cos(a).toFloat()
                    val y2 = 12f + 9.4f * Math.sin(a).toFloat()
                    line(c, x1, y1, x2, y2)
                }
            }
            Ic.STAMP -> {
                poly(c, true, 10f, 3.5f, 14f, 3.5f, 14f, 10f, 17.5f, 10f, 17.5f, 14f, 6.5f, 14f, 6.5f, 10f, 10f, 10f)
                line(c, 5f, 18f, 19f, 18f)
                line(c, 8f, 21f, 16f, 21f)
            }
            Ic.SCAN -> {
                poly(c, false, 4f, 9f, 4f, 4f, 9f, 4f)
                poly(c, false, 15f, 4f, 20f, 4f, 20f, 9f)
                poly(c, false, 20f, 15f, 20f, 20f, 15f, 20f)
                poly(c, false, 9f, 20f, 4f, 20f, 4f, 15f)
                line(c, 7.5f, 12f, 16.5f, 12f)
            }
            Ic.CAMERA -> {
                poly(c, true, 3.5f, 8f, 8f, 8f, 9.5f, 5.5f, 14.5f, 5.5f, 16f, 8f, 20.5f, 8f, 20.5f, 19f, 3.5f, 19f)
                c.drawCircle(12f, 13.2f, 3.4f, p)
            }
            Ic.CROP -> {
                poly(c, false, 6f, 2.5f, 6f, 18f, 21.5f, 18f)
                poly(c, false, 2.5f, 6f, 18f, 6f, 18f, 21.5f)
            }
            Ic.WAND -> {
                line(c, 5f, 19f, 15f, 9f)
                line(c, 14f, 5f, 14f, 8f)
                line(c, 19f, 10f, 16f, 10f)
                line(c, 17.5f, 6.5f, 16f, 8f)
                line(c, 9f, 5f, 9f, 7f)
            }
            Ic.ALIGN_L -> {
                line(c, 4f, 6f, 20f, 6f)
                line(c, 4f, 10f, 14f, 10f)
                line(c, 4f, 14f, 20f, 14f)
                line(c, 4f, 18f, 14f, 18f)
            }
            Ic.ALIGN_C -> {
                line(c, 4f, 6f, 20f, 6f)
                line(c, 7f, 10f, 17f, 10f)
                line(c, 4f, 14f, 20f, 14f)
                line(c, 7f, 18f, 17f, 18f)
            }
            Ic.ALIGN_R -> {
                line(c, 4f, 6f, 20f, 6f)
                line(c, 10f, 10f, 20f, 10f)
                line(c, 4f, 14f, 20f, 14f)
                line(c, 10f, 18f, 20f, 18f)
            }
            Ic.UNDERLINE -> {
                path.reset()
                path.moveTo(7f, 4f)
                path.lineTo(7f, 11f)
                path.cubicTo(7f, 17f, 17f, 17f, 17f, 11f)
                path.lineTo(17f, 4f)
                c.drawPath(path, p)
                line(c, 5f, 21f, 19f, 21f)
            }
            Ic.STRIKE -> {
                path.reset()
                path.moveTo(16f, 7f)
                path.cubicTo(16f, 3f, 8f, 3f, 8f, 8f)
                path.cubicTo(8f, 13f, 16f, 11f, 16f, 16f)
                path.cubicTo(16f, 21f, 7f, 21f, 7f, 17f)
                c.drawPath(path, p)
                line(c, 4f, 12f, 20f, 12f)
            }
        }
    }

    override fun setAlpha(a: Int) {
        p.alpha = a
    }

    override fun setColorFilter(f: ColorFilter?) {
        p.colorFilter = f
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
