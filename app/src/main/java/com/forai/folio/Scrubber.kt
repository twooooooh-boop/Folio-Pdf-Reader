package com.forai.folio

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** What kinds of marks a page holds, as bits, plus a colour and a name for each. */
object MarkKinds {
    const val DRAW = 1
    const val MARKUP = 2
    const val TEXT = 4
    const val NOTE = 8
    const val PICTURE = 16
    const val SHAPE = 32

    val bits = intArrayOf(DRAW, MARKUP, TEXT, NOTE, PICTURE, SHAPE)
    val colors = intArrayOf(0xFF3D7BFF.toInt(), 0xFFFFB300.toInt(), 0xFF43A047.toInt(), 0xFFFB8C00.toInt(), 0xFF8E24AA.toInt(), 0xFFE53935.toInt())
    val names = arrayOf("Drawing", "Markup", "Text", "Note", "Picture", "Shape")

    fun bitOf(k: Kind) = when (k) {
        Kind.INK -> DRAW
        Kind.HIGHLIGHT, Kind.UNDERLINE, Kind.STRIKE -> MARKUP
        Kind.TEXT -> TEXT
        Kind.NOTE -> NOTE
        Kind.IMAGE -> PICTURE
        else -> SHAPE
    }

    fun colorOf(k: Kind): Int = colors[bits.indexOf(bitOf(k))]

    fun nameOf(k: Kind) = when (k) {
        Kind.INK -> "Drawing"
        Kind.HIGHLIGHT -> "Highlight"
        Kind.UNDERLINE -> "Underline"
        Kind.STRIKE -> "Strikethrough"
        Kind.RECT -> "Rectangle"
        Kind.OVAL -> "Oval"
        Kind.LINE -> "Line"
        Kind.ARROW -> "Arrow"
        Kind.TEXT -> "Text box"
        Kind.NOTE -> "Note"
        Kind.IMAGE -> "Picture"
    }

    fun summarize(list: List<Annot>): Map<Int, Int> {
        val m = HashMap<Int, Int>()
        for (a in list) m[a.page] = (m[a.page] ?: 0) or bitOf(a.kind)
        return m
    }
}

/**
 * A page slider for quick travel. Pages that hold marks get coloured dots above the track
 * (one colour per kind of mark). Tapping a dot asks for that page's marks; dragging the track moves between pages.
 */
class PageScrubber(ctx: Context, private val ui: Ui) : View(ctx) {
    var count = 0
    var current = 0
        set(v) {
            field = v
            invalidate()
        }
    var marks: Map<Int, Int> = emptyMap()
        set(v) {
            field = v
            invalidate()
        }
    var onSeek: ((Int) -> Unit)? = null
    var onMarkTap: ((Int) -> Unit)? = null

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val markH = ui.dpf(26f)
    private val sidePad = ui.dpf(18f)
    private var mode = 0 // 0 idle, 1 maybe-tap on a dot, 2 scrubbing
    private var tapPage = -1
    private var downX = 0f
    private var bubble = false

    private fun trackW() = max(width - 2 * sidePad, 1f)
    private fun xFor(page: Int) = sidePad + (if (count <= 1) 0.5f else (page + 0.5f) / count) * trackW()
    private fun pageFor(x: Float) = (((x - sidePad) / trackW()) * count).toInt().coerceIn(0, max(count - 1, 0))
    private fun trackY() = markH + (height - markH) / 2f

    override fun onDraw(c: Canvas) {
        if (count <= 0) return
        val ty = trackY()
        p.style = Paint.Style.FILL
        p.color = ui.line
        c.drawRoundRect(sidePad, ty - ui.dpf(2f), width - sidePad, ty + ui.dpf(2f), ui.dpf(2f), ui.dpf(2f), p)
        p.color = ui.accent
        c.drawRoundRect(sidePad, ty - ui.dpf(2f), xFor(current), ty + ui.dpf(2f), ui.dpf(2f), ui.dpf(2f), p)

        // mark dots: stacked upwards from the track, one per kind
        val r = ui.dpf(3.4f)
        for ((page, mask) in marks) {
            if (page < 0 || page >= count) continue
            val x = xFor(page)
            var row = 0
            for (i in MarkKinds.bits.indices) {
                if (mask and MarkKinds.bits[i] == 0) continue
                if (row >= 3) break
                p.color = MarkKinds.colors[i]
                c.drawCircle(x, markH - ui.dpf(5f) - row * ui.dpf(7.6f), r, p)
                row++
            }
        }

        // thumb
        p.color = Color.WHITE
        c.drawCircle(xFor(current), ty, ui.dpf(10f), p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = ui.dpf(2.5f)
        p.color = ui.accent
        c.drawCircle(xFor(current), ty, ui.dpf(10f), p)
        p.style = Paint.Style.FILL

        if (bubble) {
            val t = "${current + 1} / $count"
            p.textSize = ui.dpf(12f)
            val w = p.measureText(t) + ui.dpf(20f)
            val x = xFor(current).coerceIn(w / 2, width - w / 2)
            p.color = 0xE620232B.toInt()
            c.drawRoundRect(x - w / 2, 0f, x + w / 2, ui.dpf(22f), ui.dpf(11f), ui.dpf(11f), p)
            p.color = Color.WHITE
            p.textAlign = Paint.Align.CENTER
            c.drawText(t, x, ui.dpf(15.5f), p)
            p.textAlign = Paint.Align.LEFT
        }
    }

    private fun nearestMark(x: Float): Int {
        var best = -1
        var bd = Float.MAX_VALUE
        for (page in marks.keys) {
            if (page < 0 || page >= count) continue
            val d = abs(xFor(page) - x)
            if (d < bd) {
                bd = d
                best = page
            }
        }
        return if (bd <= ui.dpf(18f)) best else -1
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (count <= 0) return false
        parent?.requestDisallowInterceptTouchEvent(true)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                tapPage = if (e.y < markH + ui.dpf(4f)) nearestMark(e.x) else -1
                if (tapPage >= 0) mode = 1 else {
                    mode = 2
                    bubble = true
                    seek(e.x)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (mode == 1 && abs(e.x - downX) > ui.dpf(10f)) {
                    mode = 2
                    bubble = true
                }
                if (mode == 2) seek(e.x)
            }
            MotionEvent.ACTION_UP -> {
                if (mode == 1 && tapPage >= 0) onMarkTap?.invoke(tapPage)
                mode = 0
                bubble = false
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                mode = 0
                bubble = false
                invalidate()
            }
        }
        return true
    }

    private fun seek(x: Float) {
        val pg = pageFor(x)
        if (pg != current) {
            current = pg
            onSeek?.invoke(pg)
        } else invalidate()
    }

    override fun onMeasure(w: Int, h: Int) {
        setMeasuredDimension(MeasureSpec.getSize(w), ui.dp(54))
    }
}
