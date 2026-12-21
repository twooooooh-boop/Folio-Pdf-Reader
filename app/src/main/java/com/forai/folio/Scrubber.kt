package com.forai.folio

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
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
    const val REDACT = 64

    val bits = intArrayOf(DRAW, MARKUP, TEXT, NOTE, PICTURE, SHAPE, REDACT)
    val colors = intArrayOf(0xFF3D7BFF.toInt(), 0xFFFFB300.toInt(), 0xFF43A047.toInt(), 0xFFFB8C00.toInt(), 0xFF8E24AA.toInt(), 0xFFE53935.toInt(), 0xFF212121.toInt())
    val names = arrayOf("Drawing", "Markup", "Text", "Note", "Picture", "Shape", "Redaction")

    fun bitOf(k: Kind) = when (k) {
        Kind.INK -> DRAW
        Kind.HIGHLIGHT, Kind.UNDERLINE, Kind.STRIKE -> MARKUP
        Kind.TEXT -> TEXT
        Kind.NOTE -> NOTE
        Kind.IMAGE -> PICTURE
        Kind.REDACT -> REDACT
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
        Kind.SYMBOL -> "Stamp"
        Kind.REDACT -> "Redaction"
    }

    fun nameOf(a: Annot) = if (a.kind == Kind.SYMBOL) arrayOf("Check mark", "Cross", "Dot", "Circle")[a.symbol.coerceIn(0, 3)] else nameOf(a.kind)

    fun summarize(list: List<Annot>): Map<Int, Int> {
        val m = HashMap<Int, Int>()
        for (a in list) m[a.page] = (m[a.page] ?: 0) or bitOf(a.kind)
        return m
    }
}

/**
 * A page slider for quick travel. Pages that hold marks get coloured dots above the track
 * (one colour per kind of mark). Tapping a dot asks for that page's marks; dragging the track moves between pages.
 * Pinch (or double-tap) to zoom the slider so long documents can be scrubbed page by page; two fingers pan it,
 * and dragging the thumb to either end scrolls it.
 */
class PageScrubber(ctx: Context, private val ui: Ui) : View(ctx) {
    var count = 0
        set(v) {
            field = v
            // A one-page document has nothing to slide through. INVISIBLE keeps the buttons beside it in place.
            visibility = if (v <= 1) INVISIBLE else VISIBLE
            clampWindow()
            invalidate()
        }
    var current = 0
        set(v) {
            field = v
            if (mode == 0) ensureVisible()
            invalidate()
        }
    var marks: Map<Int, Int> = emptyMap()
        set(v) {
            field = v
            invalidate()
        }
    var bookmarks: Set<Int> = emptySet()
        set(v) {
            field = v
            invalidate()
        }
    var onSeek: ((Int) -> Unit)? = null
    var onMarkTap: ((Int) -> Unit)? = null

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val markH = ui.dpf(26f)
    private val sidePad = ui.dpf(18f)
    private var mode = 0 // 0 idle, 1 maybe-tap on a dot, 2 scrubbing, 3 pinching
    private var tapPage = -1
    private var downX = 0f
    private var downT = 0L
    private var lastX = 0f
    private var lastTapT = 0L
    private var lastTapX = 0f
    private var lastFx = 0f
    private var bubble = false

    private var zoom = 1f
    private var winStart = 0f

    private fun visible() = max(count / zoom, 1f)
    private fun maxZoom() = max(1f, min(count / 5f, 60f))
    private fun trackW() = max(width - 2 * sidePad, 1f)
    private fun trackY() = markH + (height - markH) / 2f - ui.dpf(3f)

    private fun clampWindow() {
        zoom = zoom.coerceIn(1f, maxZoom())
        winStart = winStart.coerceIn(0f, max(count - visible(), 0f))
    }

    private fun ensureVisible() {
        if (zoom <= 1.001f) return
        val vis = visible()
        if (current < winStart + 0.5f || current > winStart + vis - 1.5f) {
            winStart = current - vis / 2f + 0.5f
            clampWindow()
        }
    }

    private fun xFor(page: Int): Float {
        if (count <= 1) return sidePad + trackW() / 2f
        return sidePad + ((page + 0.5f - winStart) / visible()) * trackW()
    }

    private fun pageFor(x: Float) =
        floor(winStart + (x - sidePad) / trackW() * visible()).toInt().coerceIn(0, max(count - 1, 0))

    override fun onDraw(c: Canvas) {
        if (count <= 0) return
        val ty = trackY()
        val left = sidePad
        val right = width - sidePad
        p.style = Paint.Style.FILL
        p.color = ui.line
        c.drawRoundRect(left, ty - ui.dpf(2f), right, ty + ui.dpf(2f), ui.dpf(2f), ui.dpf(2f), p)
        val cx = xFor(current).coerceIn(left, right)
        p.color = ui.accent
        c.drawRoundRect(left, ty - ui.dpf(2f), cx, ty + ui.dpf(2f), ui.dpf(2f), ui.dpf(2f), p)

        // page ticks with numbers once zoomed in
        if (zoom > 1.4f) {
            val per = trackW() / visible()
            var step = 1
            for (cand in intArrayOf(1, 2, 5, 10, 20, 50, 100, 200, 500, 1000, 2000, 5000)) {
                step = cand
                if (cand * per >= ui.dpf(34f)) break
            }
            p.textSize = ui.dpf(9f)
            p.textAlign = Paint.Align.CENTER
            val first = max(floor(winStart).toInt(), 0)
            val last = min(ceil(winStart + visible()).toInt(), count - 1)
            for (pg in first..last) {
                if (pg % step != 0 && pg != 0) continue
                val x = xFor(pg)
                if (x < left - 2f || x > right + 2f) continue
                p.color = ui.sub
                c.drawRect(x - 0.7f, ty + ui.dpf(4f), x + 0.7f, ty + ui.dpf(8f), p)
                c.drawText((pg + 1).toString(), x, height - ui.dpf(3f), p)
            }
            p.textAlign = Paint.Align.LEFT
        }

        // bookmarks: small flags hanging from the top edge
        for (page in bookmarks) {
            if (page < 0 || page >= count) continue
            val x = xFor(page)
            if (x < left - 6f || x > right + 6f) continue
            p.color = ui.accent
            c.drawRect(x - ui.dpf(3.2f), 0f, x + ui.dpf(3.2f), ui.dpf(7f), p)
            val tri = android.graphics.Path()
            tri.moveTo(x - ui.dpf(3.2f), ui.dpf(7f))
            tri.lineTo(x + ui.dpf(3.2f), ui.dpf(7f))
            tri.lineTo(x, ui.dpf(11f))
            tri.close()
            c.drawPath(tri, p)
        }

        // mark dots: stacked upwards from the track, one per kind
        val r = ui.dpf(3.4f)
        for ((page, mask) in marks) {
            if (page < 0 || page >= count) continue
            val x = xFor(page)
            if (x < left - r || x > right + r) continue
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
        c.drawCircle(cx, ty, ui.dpf(10f), p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = ui.dpf(2.5f)
        p.color = ui.accent
        c.drawCircle(cx, ty, ui.dpf(10f), p)
        p.style = Paint.Style.FILL

        if (zoom > 1.05f) {
            val t = "×" + (if (zoom >= 10f) zoom.toInt().toString() else String.format("%.1f", zoom))
            p.textSize = ui.dpf(11f)
            val w = p.measureText(t) + ui.dpf(12f)
            p.color = ui.chip
            c.drawRoundRect(sidePad - ui.dpf(4f), 0f, sidePad - ui.dpf(4f) + w, ui.dpf(17f), ui.dpf(8f), ui.dpf(8f), p)
            p.color = ui.text
            c.drawText(t, sidePad + ui.dpf(2f), ui.dpf(12.5f), p)
        }

        if (bubble) {
            val t = "${current + 1} / $count"
            p.textSize = ui.dpf(12f)
            val w = p.measureText(t) + ui.dpf(20f)
            val x = cx.coerceIn(w / 2, width - w / 2)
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

    private val pinch = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(d: ScaleGestureDetector): Boolean {
            lastFx = d.focusX
            return true
        }

        override fun onScale(d: ScaleGestureDetector): Boolean {
            val fx = d.focusX
            val under = winStart + (fx - sidePad) / trackW() * visible()
            zoom = (zoom * d.scaleFactor).coerceIn(1f, maxZoom())
            val vis = visible()
            winStart = under - (fx - sidePad) / trackW() * vis
            winStart -= (fx - lastFx) / trackW() * vis
            lastFx = fx
            clampWindow()
            invalidate()
            return true
        }
    }).also { it.isQuickScaleEnabled = false }

    private val edgeScroll = object : Runnable {
        override fun run() {
            if (mode != 2 || zoom <= 1.05f) return
            val zone = ui.dpf(24f)
            val dir = if (lastX < sidePad + zone) -1 else if (lastX > width - sidePad - zone) 1 else 0
            if (dir != 0) {
                winStart += dir * visible() * 0.012f
                clampWindow()
                seek(lastX)
                invalidate()
            }
            postOnAnimation(this)
        }
    }

    private fun toggleZoomAt(x: Float) {
        val under = winStart + (x - sidePad) / trackW() * visible()
        zoom = if (zoom > 1.5f) 1f else min(8f, maxZoom())
        winStart = under - (x - sidePad) / trackW() * visible()
        clampWindow()
        invalidate()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (count <= 0) return false
        parent?.requestDisallowInterceptTouchEvent(true)
        pinch.onTouchEvent(e)
        if (e.pointerCount > 1 || pinch.isInProgress) {
            mode = 3
            bubble = false
            invalidate()
            return true
        }
        if (mode == 3) {
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) mode = 0
            return true
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                downT = e.eventTime
                lastX = e.x
                tapPage = if (e.y < markH + ui.dpf(4f)) nearestMark(e.x) else -1
                if (tapPage >= 0) mode = 1 else {
                    mode = 2
                    bubble = true
                    seek(e.x)
                    postOnAnimation(edgeScroll)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                lastX = e.x
                if (mode == 1 && abs(e.x - downX) > ui.dpf(10f)) {
                    mode = 2
                    bubble = true
                    postOnAnimation(edgeScroll)
                }
                if (mode == 2) seek(e.x)
            }
            MotionEvent.ACTION_UP -> {
                if (mode == 1 && tapPage >= 0) onMarkTap?.invoke(tapPage)
                else if (mode == 2 && abs(e.x - downX) < ui.dpf(10f) && e.eventTime - downT < 250) {
                    if (e.eventTime - lastTapT < 320 && abs(e.x - lastTapX) < ui.dpf(40f)) {
                        toggleZoomAt(e.x)
                        lastTapT = 0
                    } else {
                        lastTapT = e.eventTime
                        lastTapX = e.x
                    }
                }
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
        setMeasuredDimension(MeasureSpec.getSize(w), ui.dp(60))
    }
}
