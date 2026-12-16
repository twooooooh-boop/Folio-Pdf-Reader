package com.forai.folio

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

enum class Kind { INK, HIGHLIGHT, UNDERLINE, STRIKE, RECT, OVAL, LINE, ARROW, TEXT, NOTE, IMAGE, SYMBOL, REDACT }

/** Drawing scratch objects, one set per thread so marks can be painted from background threads (previews, image export). */
private object Shared {
    private val p = ThreadLocal.withInitial { Paint(Paint.ANTI_ALIAS_FLAG) }
    private val pa = ThreadLocal.withInitial { Path() }
    private val t = ThreadLocal.withInitial { TextPaint(Paint.ANTI_ALIAS_FLAG) }
    val paint: Paint get() = p.get()!!
    val path: Path get() = pa.get()!!
    val text: TextPaint get() = t.get()!!
}

/** Stroke width for a pen pressed with [p] (0..1): half pressure gives the nominal width, full pressure about 1.7 times it. */
fun pressureWidth(base: Float, p: Float): Float = base * (0.3f + 1.4f * p.coerceIn(0f, 1f))

const val PRESSURE_MAX_FACTOR = 1.7f

fun withAlpha(color: Int, a: Float): Int =
    Color.argb((a.coerceIn(0f, 1f) * 255).toInt(), Color.red(color), Color.green(color), Color.blue(color))

/**
 * One editable mark on a page. All coordinates are in page points, origin top-left, in the page as it is
 * displayed (so page rotation is already applied). AnnotPdf converts to and from PDF user space.
 */
class Annot(var page: Int, val kind: Kind) {
    var id: String = UUID.randomUUID().toString()
    var color = Color.RED
    var width = 2f
    var alpha = 1f
    var marker = false
    var strokes = ArrayList<ArrayList<PointF>>()

    /** Pen pressure (0..1) for every point of every stroke, same shape as [strokes]; empty when the pen was not pressure sensitive. */
    var pressures = ArrayList<ArrayList<Float>>()
    var rects = ArrayList<RectF>()
    var text = ""
    var fontSize = 14f

    // who made the mark, when, and the replies written under it
    var author: String = Prefs.author
    var date: Long = System.currentTimeMillis()
    var replies = ArrayList<Reply>()

    // styling that stays editable after the mark was created
    var fill = 0              // 0 = no fill, otherwise a colour (alpha comes from fillAlpha)
    var fillAlpha = 1f
    var dash = 0              // 0 solid, 1 dashed, 2 dotted
    var radius = 0f           // corner radius (rectangles and text boxes)
    var ends = if (kind == Kind.ARROW) 1 else 0   // lines: 0 none, 1 arrow at end, 2 arrows at both ends
    var family = 0            // text: 0 sans, 1 serif, 2 mono
    var bold = false
    var italic = false
    var align = 0             // text: 0 left, 1 centre, 2 right
    var border = 0f           // text box outline width
    var borderColor = Color.BLACK
    var symbol = 0            // SYMBOL: 0 check, 1 cross, 2 dot, 3 ring
    var stamp = false         // text stamp: resizing scales the whole stamp, text included
    var image: ByteArray? = null
    private var bmp: Bitmap? = null

    fun copy(): Annot {
        val a = Annot(page, kind)
        a.assign(this)
        a.id = id
        return a
    }

    fun assign(o: Annot) {
        page = o.page
        color = o.color
        width = o.width
        alpha = o.alpha
        marker = o.marker
        text = o.text
        author = o.author
        date = o.date
        replies = ArrayList(o.replies)
        fontSize = o.fontSize
        fill = o.fill
        fillAlpha = o.fillAlpha
        dash = o.dash
        radius = o.radius
        ends = o.ends
        family = o.family
        bold = o.bold
        italic = o.italic
        align = o.align
        border = o.border
        symbol = o.symbol
        stamp = o.stamp
        borderColor = o.borderColor
        if (image !== o.image) bmp = null
        image = o.image
        strokes = ArrayList(o.strokes.map { s -> ArrayList(s.map { PointF(it.x, it.y) }) })
        rects = ArrayList(o.rects.map { RectF(it) })
        pressures = ArrayList(o.pressures.map { ArrayList(it) })
    }

    val hasPressure: Boolean
        get() = kind == Kind.INK && strokes.isNotEmpty() && pressures.size == strokes.size &&
            strokes.indices.all { pressures[it].size == strokes[it].size }

    fun pressureToJson(): JSONArray {
        val out = JSONArray()
        for (s in pressures) {
            val l = JSONArray()
            for (v in s) l.put((v.coerceIn(0f, 1f) * 100f).toInt())
            out.put(l)
        }
        return out
    }

    fun pressureFromJson(a: JSONArray?) {
        pressures = ArrayList()
        if (a == null) return
        for (i in 0 until a.length()) {
            val l = a.optJSONArray(i) ?: continue
            val s = ArrayList<Float>()
            for (j in 0 until l.length()) s.add(l.optInt(j, 50) / 100f)
            pressures.add(s)
        }
    }

    val isLinear get() = kind == Kind.INK || kind == Kind.LINE || kind == Kind.ARROW
    val canResize get() = kind != Kind.NOTE && kind != Kind.HIGHLIGHT && kind != Kind.UNDERLINE && kind != Kind.STRIKE && !(kind == Kind.REDACT && rects.size > 1)
    val isShape get() = kind == Kind.RECT || kind == Kind.OVAL || kind == Kind.LINE || kind == Kind.ARROW

    fun bounds(padded: Boolean = true): RectF {
        val b = RectF()
        var first = true
        fun add(x: Float, y: Float) {
            if (first) {
                b.set(x, y, x, y)
                first = false
            } else b.union(x, y)
        }
        for (s in strokes) for (p in s) add(p.x, p.y)
        for (r in rects) {
            add(r.left, r.top)
            add(r.right, r.bottom)
        }
        if (first) return b
        val pad = if (padded && (isLinear || kind == Kind.RECT || kind == Kind.OVAL || kind == Kind.SYMBOL)) width / 2 * (if (hasPressure) PRESSURE_MAX_FACTOR else 1f) else 0f
        b.inset(-pad, -pad)
        return b
    }

    private fun distToSegment(px: Float, py: Float, a: PointF, b: PointF): Float {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val l2 = dx * dx + dy * dy
        if (l2 == 0f) return hypot(px - a.x, py - a.y)
        val t = (((px - a.x) * dx + (py - a.y) * dy) / l2).coerceIn(0f, 1f)
        return hypot(px - (a.x + t * dx), py - (a.y + t * dy))
    }

    fun hit(x: Float, y: Float, tol: Float): Boolean {
        val reach = tol + width / 2
        when (kind) {
            Kind.INK, Kind.LINE, Kind.ARROW -> {
                for (s in strokes) {
                    if (s.size == 1 && hypot(x - s[0].x, y - s[0].y) <= reach) return true
                    for (i in 1 until s.size) if (distToSegment(x, y, s[i - 1], s[i]) <= reach) return true
                }
                return false
            }
            Kind.RECT -> {
                val r = rects.firstOrNull() ?: return false
                val outer = RectF(r).apply { inset(-reach, -reach) }
                if (fill != 0 && fillAlpha > 0.05f) return outer.contains(x, y)
                val inner = RectF(r).apply { inset(reach, reach) }
                return outer.contains(x, y) && !inner.contains(x, y)
            }
            Kind.OVAL -> {
                val r = rects.firstOrNull() ?: return false
                val rx = max(r.width() / 2, 0.5f)
                val ry = max(r.height() / 2, 0.5f)
                val d = hypot((x - r.centerX()) / rx, (y - r.centerY()) / ry)
                if (fill != 0 && fillAlpha > 0.05f) return d <= 1f + reach / min(rx, ry)
                return abs(d - 1f) <= reach / min(rx, ry)
            }
            else -> {
                for (r in rects) if (RectF(r).apply { inset(-tol, -tol) }.contains(x, y)) return true
                return false
            }
        }
    }

    fun move(dx: Float, dy: Float) {
        for (s in strokes) for (p in s) p.offset(dx, dy)
        for (r in rects) r.offset(dx, dy)
    }

    /** Maps this annotation from the old bounding box into the new one (used by resize handles). */
    fun scaleTo(old: RectF, new: RectF) {
        val sx = if (old.width() > 0.01f) new.width() / old.width() else 1f
        val sy = if (old.height() > 0.01f) new.height() / old.height() else 1f
        fun mx(x: Float) = new.left + (x - old.left) * sx
        fun my(y: Float) = new.top + (y - old.top) * sy
        for (s in strokes) for (p in s) p.set(mx(p.x), my(p.y))
        for (r in rects) {
            val l = mx(r.left)
            val t = my(r.top)
            val rr = mx(r.right)
            val b = my(r.bottom)
            r.set(min(l, rr), min(t, b), max(l, rr), max(t, b))
        }
        if (kind == Kind.TEXT) fit()
    }

    /**
     * Scales about (ax, ay). A negative factor mirrors the mark, so dragging a handle past the opposite side
     * flips it over that side instead of dragging the far edge along.
     */
    fun resizeAbout(ax: Float, ay: Float, sx: Float, sy: Float) {
        if (kind == Kind.TEXT && sy != 1f && !(stamp && sx == 1f)) {
            // corners and top/bottom scale the whole box with its text; only the side handles change the width
            resizeText(ax, ay, max(abs(sx), abs(sy)))
            return
        }
        for (s in strokes) for (p in s) p.set(ax + (p.x - ax) * sx, ay + (p.y - ay) * sy)
        for (r in rects) {
            val l = ax + (r.left - ax) * sx
            val rr = ax + (r.right - ax) * sx
            val t = ay + (r.top - ay) * sy
            val b = ay + (r.bottom - ay) * sy
            r.set(min(l, rr), min(t, b), max(l, rr), max(t, b))
        }
        if (kind == Kind.TEXT) {
            if (stamp) {
                // a stamp can be made wider than its text, never narrower
                val r = rects.firstOrNull()
                val nw = stampWidth()
                if (r != null && r.width() < nw) {
                    if (abs(ax - r.left) < 0.5f) r.right = r.left + nw else r.left = r.right - nw
                }
                // ...and never shorter than its text
                val need = minTextHeight()
                if (r != null && r.height() < need) {
                    if (abs(ay - r.top) < 0.5f) r.bottom = r.top + need else r.top = r.bottom - need
                }
            }
            fit()
        }
    }

    /** Width of a one-line-per-paragraph stamp, so the text never wraps whatever the font size. */
    fun stampWidth(): Float {
        val tp = Paint(Paint.ANTI_ALIAS_FLAG)
        tp.typeface = typeface()
        tp.textSize = fontSize
        var w = 0f
        for (line in text.split("\n")) w = max(w, tp.measureText(line))
        return w + 2 * PAD + 0.9f * fontSize
    }

    /** Scales a text box or stamp (font, outline, corners and box) by [f] about the fixed point (ax, ay). */
    private fun resizeText(ax: Float, ay: Float, f: Float) {
        val r = rects.firstOrNull() ?: return
        val old = RectF(r)
        val nf = (fontSize * f).coerceIn(4f, 300f)
        val k = nf / fontSize
        fontSize = nf
        border *= k
        radius *= k
        val nw = if (stamp) stampWidth() else old.width() * k
        if (stamp) r.bottom = r.top + old.height() * k
        val midX = abs(ax - old.centerX()) < 0.5f
        if (midX) {
            r.left = old.centerX() - nw / 2
            r.right = old.centerX() + nw / 2
        } else if (ax >= old.centerX()) r.left = r.right - nw else r.right = r.left + nw
        fit()
        val midY = abs(ay - old.centerY()) < 0.5f
        if (midY) r.offset(0f, old.centerY() - r.centerY())
        else if (ay >= old.centerY()) r.offset(0f, old.bottom - r.bottom)
    }

    fun transform(fn: (PointF) -> PointF) {
        for (s in strokes) for (i in s.indices) s[i] = fn(s[i])
        for (r in rects) {
            val p = fn(PointF(r.left, r.top))
            val q = fn(PointF(r.right, r.bottom))
            r.set(min(p.x, q.x), min(p.y, q.y), max(p.x, q.x), max(p.y, q.y))
        }
    }

    // ---- text boxes ----

    private fun typeface(): Typeface {
        val base = when (family) {
            1 -> Typeface.SERIF
            2 -> Typeface.MONOSPACE
            else -> Typeface.SANS_SERIF
        }
        val style = when {
            bold && italic -> Typeface.BOLD_ITALIC
            bold -> Typeface.BOLD
            italic -> Typeface.ITALIC
            else -> Typeface.NORMAL
        }
        return Typeface.create(base, style)
    }

    fun layout(): StaticLayout {
        val tp = Shared.text
        tp.reset()
        tp.isAntiAlias = true
        tp.color = color
        tp.textSize = fontSize
        tp.typeface = typeface()
        val w = max(((rects.firstOrNull()?.width() ?: 120f) - 2 * PAD).toInt(), 12)
        val t = if (text.isEmpty()) " " else text
        val al = when (align) {
            1 -> Layout.Alignment.ALIGN_CENTER
            2 -> Layout.Alignment.ALIGN_OPPOSITE
            else -> Layout.Alignment.ALIGN_NORMAL
        }
        return StaticLayout.Builder.obtain(t, 0, t.length, tp, w).setAlignment(al).setIncludePad(false).build()
    }

    /** Wrapped lines as they are drawn, with the baseline of each one relative to the box top. */
    fun textLines(): List<Pair<String, Float>> {
        val l = layout()
        val out = ArrayList<Pair<String, Float>>()
        for (i in 0 until l.lineCount) {
            var line = text.substring(min(l.getLineStart(i), text.length), min(l.getLineEnd(i), text.length))
            line = line.trimEnd('\n', '\r')
            out.add(Pair(line, PAD + textDy() + l.getLineBaseline(i)))
        }
        return out
    }

    /** Height the text needs. A stamp can be stretched taller than this; its text then sits in the middle. */
    fun minTextHeight() = layout().height + 2 * PAD

    fun textDy(): Float {
        val r = rects.firstOrNull() ?: return 0f
        return if (stamp) max(0f, (r.height() - minTextHeight()) / 2f) else 0f
    }

    fun fit() {
        val r = rects.firstOrNull() ?: return
        val need = minTextHeight()
        r.bottom = r.top + if (stamp) max(r.height(), need) else need
    }

    private fun bitmap(): Bitmap? {
        bmp?.let { return it }
        val b = image ?: return null
        bmp = try {
            BitmapFactory.decodeByteArray(b, 0, b.size)
        } catch (e: Throwable) {
            null
        }
        return bmp
    }

    private fun dashEffect(w: Float): DashPathEffect? = when (dash) {
        1 -> DashPathEffect(floatArrayOf(max(w, 1f) * 4f, max(w, 1f) * 3f), 0f)
        2 -> DashPathEffect(floatArrayOf(0.01f, max(w, 1f) * 2.2f), 0f)
        else -> null
    }

    // ---- drawing ----

    fun draw(c: Canvas) {
        val p = Shared.paint
        p.reset()
        p.isAntiAlias = true
        when (kind) {
            Kind.INK -> {
                p.style = Paint.Style.STROKE
                p.color = withAlpha(color, alpha)
                p.strokeWidth = width
                p.strokeCap = if (marker) Paint.Cap.SQUARE else Paint.Cap.ROUND
                p.strokeJoin = Paint.Join.ROUND
                val variable = hasPressure && !marker && alpha >= 0.99f
                for ((si, s) in strokes.withIndex()) {
                    if (s.isEmpty()) continue
                    if (s.size == 1) {
                        val r = if (variable) pressureWidth(width, pressures[si][0]) / 2 else width / 2
                        p.style = Paint.Style.FILL
                        c.drawCircle(s[0].x, s[0].y, r, p)
                        p.style = Paint.Style.STROKE
                        continue
                    }
                    if (variable) {
                        // each piece of the line gets the width of the pressure at that point
                        val pr = pressures[si]
                        val seg = Shared.path
                        for (i in 1 until s.size) {
                            val sx = if (i == 1) s[0].x else (s[i - 1].x + s[i].x) / 2
                            val sy = if (i == 1) s[0].y else (s[i - 1].y + s[i].y) / 2
                            val ex = if (i == s.size - 1) s[i].x else (s[i].x + s[i + 1].x) / 2
                            val ey = if (i == s.size - 1) s[i].y else (s[i].y + s[i + 1].y) / 2
                            seg.reset()
                            seg.moveTo(sx, sy)
                            seg.quadTo(s[i].x, s[i].y, ex, ey)
                            p.strokeWidth = pressureWidth(width, (pr[i - 1] + pr[i]) / 2)
                            c.drawPath(seg, p)
                        }
                        continue
                    }
                    val path = Shared.path
                    path.reset()
                    path.moveTo(s[0].x, s[0].y)
                    for (i in 1 until s.size - 1) {
                        val mx = (s[i].x + s[i + 1].x) / 2
                        val my = (s[i].y + s[i + 1].y) / 2
                        path.quadTo(s[i].x, s[i].y, mx, my)
                    }
                    path.lineTo(s.last().x, s.last().y)
                    c.drawPath(path, p)
                }
            }
            Kind.HIGHLIGHT -> {
                p.style = Paint.Style.FILL
                p.color = withAlpha(color, 0.4f)
                for (r in rects) c.drawRect(r, p)
            }
            Kind.REDACT -> {
                // A preview only: the area is blacked out for good when the redactions are applied.
                for (r in rects) {
                    p.style = Paint.Style.FILL
                    p.color = 0x40D32F2F
                    c.drawRect(r, p)
                    p.style = Paint.Style.STROKE
                    p.color = 0xFFD32F2F.toInt()
                    p.strokeWidth = 1.2f
                    p.pathEffect = DashPathEffect(floatArrayOf(4f, 3f), 0f)
                    c.drawRect(r, p)
                    p.pathEffect = null
                }
            }
            Kind.UNDERLINE, Kind.STRIKE -> {
                p.style = Paint.Style.STROKE
                p.color = color
                for (r in rects) {
                    p.strokeWidth = max(0.8f, r.height() * 0.07f)
                    val y = if (kind == Kind.UNDERLINE) r.bottom - r.height() * 0.08f else r.centerY()
                    c.drawLine(r.left, y, r.right, y, p)
                }
            }
            Kind.RECT, Kind.OVAL -> {
                val r = rects.firstOrNull() ?: return
                if (fill != 0) {
                    p.style = Paint.Style.FILL
                    p.color = withAlpha(fill, fillAlpha)
                    if (kind == Kind.RECT) c.drawRoundRect(r, radius, radius, p) else c.drawOval(r, p)
                }
                if (width > 0f) {
                    p.style = Paint.Style.STROKE
                    p.color = withAlpha(color, alpha)
                    p.strokeWidth = width
                    p.strokeJoin = Paint.Join.MITER
                    p.strokeCap = if (dash == 2) Paint.Cap.ROUND else Paint.Cap.BUTT
                    p.pathEffect = dashEffect(width)
                    if (kind == Kind.RECT) c.drawRoundRect(r, radius, radius, p) else c.drawOval(r, p)
                    p.pathEffect = null
                }
            }
            Kind.LINE, Kind.ARROW -> {
                val s = strokes.firstOrNull() ?: return
                if (s.size < 2) return
                p.style = Paint.Style.STROKE
                p.color = withAlpha(color, alpha)
                p.strokeWidth = width
                p.strokeCap = Paint.Cap.ROUND
                p.pathEffect = dashEffect(width)
                val a = s.first()
                val b = s.last()
                c.drawLine(a.x, a.y, b.x, b.y, p)
                p.pathEffect = null
                val len = headLength(width)
                if (ends >= 1) {
                    val (h1, h2) = arrowHead(a, b, len)
                    c.drawLine(b.x, b.y, h1.x, h1.y, p)
                    c.drawLine(b.x, b.y, h2.x, h2.y, p)
                }
                if (ends >= 2) {
                    val (h1, h2) = arrowHead(b, a, len)
                    c.drawLine(a.x, a.y, h1.x, h1.y, p)
                    c.drawLine(a.x, a.y, h2.x, h2.y, p)
                }
            }
            Kind.TEXT -> {
                val r = rects.firstOrNull() ?: return
                if (fill != 0) {
                    p.style = Paint.Style.FILL
                    p.color = withAlpha(fill, fillAlpha)
                    c.drawRoundRect(r, radius, radius, p)
                }
                if (border > 0f) {
                    p.style = Paint.Style.STROKE
                    p.color = borderColor
                    p.strokeWidth = border
                    val h = border / 2
                    c.drawRoundRect(RectF(r.left + h, r.top + h, r.right - h, r.bottom - h), radius, radius, p)
                }
                c.save()
                c.translate(r.left + PAD, r.top + PAD + textDy())
                layout().draw(c)
                c.restore()
            }
            Kind.SYMBOL -> {
                val r = rects.firstOrNull() ?: return
                p.style = Paint.Style.STROKE
                p.color = color
                p.strokeWidth = width
                p.strokeCap = Paint.Cap.ROUND
                p.strokeJoin = Paint.Join.ROUND
                val w = r.width()
                val h = r.height()
                when (symbol) {
                    0 -> {
                        val path = Shared.path
                        path.reset()
                        path.moveTo(r.left + 0.16f * w, r.top + 0.54f * h)
                        path.lineTo(r.left + 0.40f * w, r.top + 0.80f * h)
                        path.lineTo(r.left + 0.86f * w, r.top + 0.22f * h)
                        c.drawPath(path, p)
                    }
                    1 -> {
                        c.drawLine(r.left + 0.2f * w, r.top + 0.2f * h, r.left + 0.8f * w, r.top + 0.8f * h, p)
                        c.drawLine(r.left + 0.8f * w, r.top + 0.2f * h, r.left + 0.2f * w, r.top + 0.8f * h, p)
                    }
                    2 -> {
                        p.style = Paint.Style.FILL
                        c.drawOval(RectF(r.left + 0.12f * w, r.top + 0.12f * h, r.right - 0.12f * w, r.bottom - 0.12f * h), p)
                    }
                    else -> c.drawOval(RectF(r.left + width / 2 + 0.06f * w, r.top + width / 2 + 0.06f * h, r.right - width / 2 - 0.06f * w, r.bottom - width / 2 - 0.06f * h), p)
                }
            }
            Kind.IMAGE -> {
                val r = rects.firstOrNull() ?: return
                val b = bitmap()
                if (b != null) {
                    p.isFilterBitmap = true
                    p.alpha = (alpha.coerceIn(0f, 1f) * 255).toInt()
                    c.drawBitmap(b, null, r, p)
                } else {
                    p.style = Paint.Style.STROKE
                    p.color = Color.GRAY
                    c.drawRect(r, p)
                }
            }
            Kind.NOTE -> {
                val r = rects.firstOrNull() ?: return
                p.style = Paint.Style.FILL
                p.color = color
                c.drawRoundRect(r, 3f, 3f, p)
                p.style = Paint.Style.STROKE
                p.color = Color.argb(160, 0, 0, 0)
                p.strokeWidth = 1f
                c.drawRoundRect(r, 3f, 3f, p)
                for (i in 0..2) {
                    val y = r.top + r.height() * (0.3f + 0.2f * i)
                    c.drawLine(r.left + 4f, y, r.right - (if (i == 2) 9f else 4f), y, p)
                }
            }
        }
    }

    companion object {
        const val PAD = 4f

        fun headLength(w: Float) = max(10f, w * 4.5f)

        fun arrowHead(a: PointF, b: PointF, lenIn: Float = 0f): Pair<PointF, PointF> {
            val ang = atan2(b.y - a.y, b.x - a.x)
            val len = if (lenIn > 0) lenIn else 10f
            val spread = 0.45f
            return Pair(
                PointF(b.x - len * cos(ang - spread), b.y - len * sin(ang - spread)),
                PointF(b.x - len * cos(ang + spread), b.y - len * sin(ang + spread))
            )
        }

        fun fromJson(o: JSONObject): Annot {
            val a = Annot(o.getInt("page"), Kind.valueOf(o.getString("kind")))
            a.id = o.getString("id")
            a.color = o.getInt("color")
            a.width = o.getDouble("width").toFloat()
            a.alpha = o.getDouble("alpha").toFloat()
            a.marker = o.optBoolean("marker")
            a.text = o.optString("text")
            a.author = o.optString("author", "")
            a.date = o.optLong("date", 0L)
            a.replies = repliesFromJson(o.optJSONArray("replies"))
            a.fontSize = o.optDouble("font", 14.0).toFloat()
            a.fill = o.optInt("fill", 0)
            a.fillAlpha = o.optDouble("fillA", 1.0).toFloat()
            a.dash = o.optInt("dash", 0)
            a.radius = o.optDouble("radius", 0.0).toFloat()
            a.ends = o.optInt("ends", a.ends)
            a.family = o.optInt("family", 0)
            a.bold = o.optBoolean("bold")
            a.italic = o.optBoolean("italic")
            a.align = o.optInt("align", 0)
            a.border = o.optDouble("border", 0.0).toFloat()
            a.symbol = o.optInt("symbol", 0)
            a.stamp = o.optBoolean("stamp")
            a.borderColor = o.optInt("borderColor", Color.BLACK)
            val img = o.optString("img", "")
            if (img.isNotEmpty()) a.image = Base64.decode(img, Base64.NO_WRAP)
            a.pressureFromJson(o.optJSONArray("pr"))
            val ss = o.getJSONArray("strokes")
            for (i in 0 until ss.length()) {
                val s = ss.getJSONArray(i)
                val l = ArrayList<PointF>()
                var j = 0
                while (j + 1 < s.length()) {
                    l.add(PointF(s.getDouble(j).toFloat(), s.getDouble(j + 1).toFloat()))
                    j += 2
                }
                a.strokes.add(l)
            }
            val rs = o.getJSONArray("rects")
            for (i in 0 until rs.length()) {
                val r = rs.getJSONArray(i)
                a.rects.add(RectF(r.getDouble(0).toFloat(), r.getDouble(1).toFloat(), r.getDouble(2).toFloat(), r.getDouble(3).toFloat()))
            }
            return a
        }
    }

    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("page", page).put("kind", kind.name).put("id", id).put("color", color)
        o.put("width", width.toDouble()).put("alpha", alpha.toDouble()).put("marker", marker)
        o.put("text", text).put("font", fontSize.toDouble())
        o.put("author", author).put("date", date)
        if (replies.isNotEmpty()) o.put("replies", repliesToJson(replies))
        o.put("fill", fill).put("fillA", fillAlpha.toDouble()).put("dash", dash).put("radius", radius.toDouble())
        o.put("ends", ends).put("family", family).put("bold", bold).put("italic", italic).put("align", align)
        o.put("border", border.toDouble()).put("borderColor", borderColor).put("symbol", symbol).put("stamp", stamp)
        image?.let { o.put("img", Base64.encodeToString(it, Base64.NO_WRAP)) }
        val ss = JSONArray()
        for (s in strokes) {
            val l = JSONArray()
            for (p in s) {
                l.put(p.x.toDouble())
                l.put(p.y.toDouble())
            }
            ss.put(l)
        }
        o.put("strokes", ss)
        if (hasPressure) o.put("pr", pressureToJson())
        val rs = JSONArray()
        for (r in rects) {
            rs.put(JSONArray().put(r.left.toDouble()).put(r.top.toDouble()).put(r.right.toDouble()).put(r.bottom.toDouble()))
        }
        o.put("rects", rs)
        return o
    }
}

/** The list of annotations plus undo/redo. */
class AnnotStore {
    /** [page] marks a page-structure step (its undo and redo run in the background); [drop] frees what it holds. */
    class Cmd(val undo: () -> Unit, val redo: () -> Unit, val page: Boolean = false, val drop: (() -> Unit)? = null)

    val list = ArrayList<Annot>()
    private val undoStack = ArrayList<Cmd>()
    private val redoStack = ArrayList<Cmd>()
    var onChange: (() -> Unit)? = null
    var dirty = false

    /** True while a page undo or redo is running, so a second tap can't start another one. */
    var busy = false

    /** When true, the page helpers below keep the undo history instead of clearing it. */
    var keepHistory = false

    val canUndo get() = undoStack.isNotEmpty()
    val canRedo get() = redoStack.isNotEmpty()

    private fun push(c: Cmd) {
        undoStack.add(c)
        dropAll(redoStack)
        redoStack.clear()
        trimPageSteps()
        dirty = true
        onChange?.invoke()
    }

    private fun dropAll(l: List<Cmd>) {
        for (c in l) try {
            c.drop?.invoke()
        } catch (_: Exception) {
        }
    }

    /** Keeps only the newest few page steps, because each one holds a copy of the document. */
    private fun trimPageSteps() {
        val keep = 8
        var extra = undoStack.count { it.page } - keep
        if (extra <= 0) return
        var cut = -1
        for (i in undoStack.indices) {
            if (undoStack[i].page) {
                extra--
                if (extra == 0) {
                    cut = i
                    break
                }
            }
        }
        if (cut < 0) return
        val old = undoStack.subList(0, cut + 1)
        dropAll(old)
        old.clear()
    }

    fun add(a: Annot) {
        list.add(a)
        push(Cmd({ list.remove(a) }, { list.add(a) }))
    }

    /** Adds many marks as one undo step. */
    fun addAll(items: List<Annot>) {
        if (items.isEmpty()) return
        list.addAll(items)
        push(Cmd({ list.removeAll(items.toSet()) }, { list.addAll(items) }))
    }

    /** Removes marks for good (used after redaction burned them in); this cannot be undone. */
    fun removeSilently(items: Collection<Annot>) {
        list.removeAll(items.toSet())
        afterStructure()
    }

    /** A page was cropped: everything on it shifts with the new top-left corner. */
    fun pageCropped(i: Int, dx: Float, dy: Float) {
        for (a in list) if (a.page == i) {
            a.move(-dx, -dy)
            if (a.kind == Kind.TEXT) a.fit()
        }
        afterStructure()
    }

    fun remove(a: Annot) {
        val i = list.indexOf(a)
        if (i < 0) return
        list.removeAt(i)
        push(Cmd({ list.add(min(i, list.size), a) }, { list.remove(a) }))
    }

    /** Call after changing [a]; [before] is a copy taken before the change. */
    fun modified(a: Annot, before: Annot) {
        val after = a.copy()
        push(Cmd({ a.assign(before) }, { a.assign(after) }))
    }

    fun undo() {
        if (busy || undoStack.isEmpty()) return
        val c = undoStack.removeAt(undoStack.lastIndex)
        c.undo()
        redoStack.add(c)
        dirty = true
        onChange?.invoke()
    }

    fun redo() {
        if (busy || redoStack.isEmpty()) return
        val c = redoStack.removeAt(redoStack.lastIndex)
        c.redo()
        undoStack.add(c)
        dirty = true
        onChange?.invoke()
    }

    fun clearHistory() {
        dropAll(undoStack)
        dropAll(redoStack)
        undoStack.clear()
        redoStack.clear()
    }

    /** Records a page step (delete, move, rotate, crop, redact, watermark, form edit...) in the same history as the marks. */
    fun addPageStep(c: Cmd) = push(c)

    fun snapshotMarks(): List<Pair<Annot, Annot>> = list.map { Pair(it, it.copy()) }

    /** Puts the same mark objects back exactly as they were in [state]. */
    fun restoreMarks(state: List<Pair<Annot, Annot>>) {
        list.clear()
        for ((a, s) in state) {
            a.assign(s)
            list.add(a)
        }
        dirty = true
        onChange?.invoke()
    }

    /** Removes several marks as one undo step. */
    fun removeAll(items: List<Annot>) {
        if (items.isEmpty()) return
        val at = items.map { Pair(list.indexOf(it), it) }.filter { it.first >= 0 }.sortedBy { it.first }
        if (at.isEmpty()) return
        val gone = at.map { it.second }.toSet()
        list.removeAll(gone)
        push(Cmd({ for ((i, a) in at) list.add(min(i, list.size), a) }, { list.removeAll(gone) }))
    }

    /** Call after changing several marks at once; each pair is a mark and a copy taken before the change. */
    fun modifiedAll(items: List<Pair<Annot, Annot>>) {
        if (items.isEmpty()) return
        val after = items.map { it.first.copy() }
        push(Cmd({ for ((a, b) in items) a.assign(b) }, { for (i in items.indices) items[i].first.assign(after[i]) }))
    }

    fun forPage(p: Int) = list.filter { it.page == p }

    fun topAt(page: Int, x: Float, y: Float, tol: Float): Annot? {
        for (i in list.indices.reversed()) {
            val a = list[i]
            if (a.page == page && a.hit(x, y, tol)) return a
        }
        return null
    }

    // Page structure changes keep the marks attached to the right pages.
    fun pageDeleted(i: Int) {
        list.removeAll { it.page == i }
        for (a in list) if (a.page > i) a.page--
        afterStructure()
    }

    fun pageMoved(from: Int, to: Int) {
        for (a in list) {
            val p = a.page
            a.page = when {
                p == from -> to
                from < to && p in (from + 1)..to -> p - 1
                from > to && p in to until from -> p + 1
                else -> p
            }
        }
        afterStructure()
    }

    fun pageInserted(at: Int) {
        for (a in list) if (a.page >= at) a.page++
        afterStructure()
    }

    fun pageRotated(i: Int, delta: Int, oldW: Float, oldH: Float) {
        val d = ((delta % 360) + 360) % 360
        for (a in list) {
            if (a.page != i) continue
            a.transform { p ->
                when (d) {
                    90 -> PointF(oldH - p.y, p.x)
                    180 -> PointF(oldW - p.x, oldH - p.y)
                    270 -> PointF(p.y, oldW - p.x)
                    else -> p
                }
            }
            if (a.kind == Kind.TEXT) a.fit()
        }
        afterStructure()
    }

    private fun afterStructure() {
        if (!keepHistory) clearHistory()
        dirty = true
        onChange?.invoke()
    }

    fun toJson(): String {
        val a = JSONArray()
        for (x in list) a.put(x.toJson())
        return a.toString()
    }

    fun load(json: String) {
        list.clear()
        val a = JSONArray(json)
        for (i in 0 until a.length()) list.add(Annot.fromJson(a.getJSONObject(i)))
        clearHistory()
    }
}
