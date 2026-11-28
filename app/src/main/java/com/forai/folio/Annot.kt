package com.forai.folio

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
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

enum class Kind { INK, HIGHLIGHT, UNDERLINE, STRIKE, RECT, OVAL, LINE, ARROW, TEXT, NOTE }

private object Shared {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val path = Path()
    val text = TextPaint(Paint.ANTI_ALIAS_FLAG)
}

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
    var rects = ArrayList<RectF>()
    var text = ""
    var fontSize = 14f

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
        fontSize = o.fontSize
        strokes = ArrayList(o.strokes.map { s -> ArrayList(s.map { PointF(it.x, it.y) }) })
        rects = ArrayList(o.rects.map { RectF(it) })
    }

    val isLinear get() = kind == Kind.INK || kind == Kind.LINE || kind == Kind.ARROW
    val canResize get() = kind != Kind.NOTE && kind != Kind.HIGHLIGHT && kind != Kind.UNDERLINE && kind != Kind.STRIKE

    fun bounds(): RectF {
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
        val pad = if (isLinear || kind == Kind.RECT || kind == Kind.OVAL) width / 2 else 0f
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
                val inner = RectF(r).apply { inset(reach, reach) }
                return outer.contains(x, y) && !inner.contains(x, y)
            }
            Kind.OVAL -> {
                val r = rects.firstOrNull() ?: return false
                val rx = max(r.width() / 2, 0.5f)
                val ry = max(r.height() / 2, 0.5f)
                val d = hypot((x - r.centerX()) / rx, (y - r.centerY()) / ry)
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

    fun transform(fn: (PointF) -> PointF) {
        for (s in strokes) for (i in s.indices) s[i] = fn(s[i])
        for (r in rects) {
            val p = fn(PointF(r.left, r.top))
            val q = fn(PointF(r.right, r.bottom))
            r.set(min(p.x, q.x), min(p.y, q.y), max(p.x, q.x), max(p.y, q.y))
        }
    }

    // ---- text boxes ----

    fun layout(): StaticLayout {
        val tp = Shared.text
        tp.reset()
        tp.isAntiAlias = true
        tp.color = color
        tp.textSize = fontSize
        tp.typeface = Typeface.SANS_SERIF
        val w = max(((rects.firstOrNull()?.width() ?: 120f) - 4f).toInt(), 12)
        val t = if (text.isEmpty()) " " else text
        return StaticLayout.Builder.obtain(t, 0, t.length, tp, w)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false).build()
    }

    /** Wrapped lines as they are drawn, with the baseline of each one relative to the box top. */
    fun textLines(): List<Pair<String, Float>> {
        val l = layout()
        val out = ArrayList<Pair<String, Float>>()
        for (i in 0 until l.lineCount) {
            var line = text.substring(min(l.getLineStart(i), text.length), min(l.getLineEnd(i), text.length))
            line = line.trimEnd('\n', '\r')
            out.add(Pair(line, 2f + l.getLineBaseline(i)))
        }
        return out
    }

    fun fit() {
        val r = rects.firstOrNull() ?: return
        r.bottom = r.top + layout().height + 4f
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
                for (s in strokes) {
                    if (s.isEmpty()) continue
                    if (s.size == 1) {
                        p.style = Paint.Style.FILL
                        c.drawCircle(s[0].x, s[0].y, width / 2, p)
                        p.style = Paint.Style.STROKE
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
                p.style = Paint.Style.STROKE
                p.color = withAlpha(color, alpha)
                p.strokeWidth = width
                p.strokeJoin = Paint.Join.MITER
                if (kind == Kind.RECT) c.drawRect(r, p) else c.drawOval(r, p)
            }
            Kind.LINE, Kind.ARROW -> {
                val s = strokes.firstOrNull() ?: return
                if (s.size < 2) return
                p.style = Paint.Style.STROKE
                p.color = withAlpha(color, alpha)
                p.strokeWidth = width
                p.strokeCap = Paint.Cap.ROUND
                val a = s.first()
                val b = s.last()
                c.drawLine(a.x, a.y, b.x, b.y, p)
                if (kind == Kind.ARROW) {
                    val (h1, h2) = arrowHead(a, b)
                    c.drawLine(b.x, b.y, h1.x, h1.y, p)
                    c.drawLine(b.x, b.y, h2.x, h2.y, p)
                }
            }
            Kind.TEXT -> {
                val r = rects.firstOrNull() ?: return
                c.save()
                c.translate(r.left + 2f, r.top + 2f)
                layout().draw(c)
                c.restore()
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
            a.fontSize = o.optDouble("font", 14.0).toFloat()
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
    class Cmd(val undo: () -> Unit, val redo: () -> Unit)

    val list = ArrayList<Annot>()
    private val undoStack = ArrayList<Cmd>()
    private val redoStack = ArrayList<Cmd>()
    var onChange: (() -> Unit)? = null
    var dirty = false

    val canUndo get() = undoStack.isNotEmpty()
    val canRedo get() = redoStack.isNotEmpty()

    private fun push(c: Cmd) {
        undoStack.add(c)
        redoStack.clear()
        dirty = true
        onChange?.invoke()
    }

    fun add(a: Annot) {
        list.add(a)
        push(Cmd({ list.remove(a) }, { list.add(a) }))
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
        if (undoStack.isEmpty()) return
        val c = undoStack.removeAt(undoStack.lastIndex)
        c.undo()
        redoStack.add(c)
        dirty = true
        onChange?.invoke()
    }

    fun redo() {
        if (redoStack.isEmpty()) return
        val c = redoStack.removeAt(redoStack.lastIndex)
        c.redo()
        undoStack.add(c)
        dirty = true
        onChange?.invoke()
    }

    fun clearHistory() {
        undoStack.clear()
        redoStack.clear()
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
        clearHistory()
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
