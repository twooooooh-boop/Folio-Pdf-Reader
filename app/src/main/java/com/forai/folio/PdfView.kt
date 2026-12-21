package com.forai.folio

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.animation.DecelerateInterpolator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.os.Bundle
import android.util.LruCache
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.OverScroller
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

enum class ViewMode { SCROLL, BOOK }

enum class Tool { VIEW, SELECT, PEN, MARKER, ERASER, RECT, OVAL, LINE, ARROW, TEXT, NOTE, SIGN, STAMP, REDACT }

class TextSel(val page: Int, var a: Int, var b: Int, val words: List<Word>) {
    val lo get() = min(a, b)
    val hi get() = max(a, b)

    fun text(): String = words.subList(lo, hi + 1).joinToString(" ") { it.text }

    /** One rectangle per visual line of the selection. */
    fun lineRects(): List<RectF> {
        val out = ArrayList<RectF>()
        var cur: RectF? = null
        for (i in lo..hi) {
            val r = words[i].r
            val c = cur
            if (c != null && r.centerY() > c.top && r.centerY() < c.bottom) c.union(r)
            else {
                cur = RectF(r)
                out.add(cur)
            }
        }
        return out
    }
}

/**
 * Continuous-scroll PDF surface: tiled rendering, pinch zoom, fling, text selection, search highlights,
 * and the touch handling for every annotation tool.
 */
class PdfView(ctx: Context) : View(ctx) {
    interface Host {
        fun onPage(page: Int, count: Int)
        fun onTapEmpty()
        fun onTextSelection(sel: TextSel?)
        fun onAnnotSelected(a: Annot?)
        fun onEditText(a: Annot)
        fun onForm(w: FormWidget)
        fun onLink(l: LinkItem)
        fun onPlace(tool: Tool, page: Int, x: Float, y: Float)
        fun onMessage(m: String)

        /** How many marks are selected together (0 when the group was cleared). */
        fun onGroupChanged(count: Int) {}

        /** Auto-scroll started or stopped (it also stops by itself at the end of the document or when the page is tapped). */
        fun onAutoScroll(on: Boolean) {}
    }

    var host: Host? = null
    var doc: PdfDoc? = null
        private set
    var store: AnnotStore? = null
        private set
    var tool = Tool.VIEW
        set(v) {
            if (field != v) {
                cancelInteraction()
                field = v
                if (v != Tool.SELECT) select(null)
                if (v != Tool.VIEW) clearTextSelection()
                invalidate()
            }
        }
    var curColor = Color.RED
    var curWidth = 2f
    var canvasColor = 0xFFDDE1E8.toInt()

    var night = false
        set(v) {
            field = v
            invalidate()
        }
    var hits: List<SearchHit> = emptyList()
    var hitIndex = -1
    var selected: Annot? = null
        private set

    /** While true, tapping marks adds or removes them from [group] instead of replacing the selection. */
    var multiMode = false
        private set
    private val group = LinkedHashSet<Annot>()
    private var groupBefore: List<Pair<Annot, Annot>>? = null
    var textSel: TextSel? = null
        private set
    var zoom = 1f
        private set
    var currentPage = 0
        private set
    var mode = ViewMode.SCROLL
        private set
    private var insetTop = 0f
    private var insetBottom = 0f

    /** Two-page spread: wanted by the user (book view only) and actually in effect (wide enough screen). */
    private var spreadPref = false
    private var two = false
    private var slotOff = 0

    /** Auto-scroll speed in dp per second; 0 means off. */
    var autoSpeed = 0f
        private set
    private var autoLast = 0L
    private var touching = false
    private var penStroke = false
    private var lastPr = 0.5f
    private var flashAnnot: Annot? = null
    private var flashStart = 0L

    // layout, in page points
    private var pw = FloatArray(0)
    private var ph = FloatArray(0)
    private var docY = FloatArray(0)
    private var dxs = FloatArray(0)
    private var maxW = 1f
    private var maxH = 1f
    private var slotW = 1f
    private var contentW = 1f
    private var totalH = 1f
    private var fit = 1f
    private var panX = 0f
    private var panY = 0f

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density
    private fun docX(i: Int) = dxs[i]
    private val ppp get() = fit * zoom

    // rendering
    private val cache = object : LruCache<String, Bitmap>(max(24 shl 20, (Runtime.getRuntime().maxMemory() / 4).toInt())) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val pending = ConcurrentHashMap.newKeySet<String>()
    @Volatile
    private var wanted: Set<String> = emptySet()
    private val renderExec = Executors.newSingleThreadExecutor()
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val pagePaint = Paint()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val invert = ColorMatrixColorFilter(
        ColorMatrix(floatArrayOf(-1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f))
    )

    // interaction
    private val flinger = OverScroller(ctx)
    private var multi = false
    private var cur: Annot? = null
    private var startPt = PointF()
    private var lastX = 0f
    private var lastY = 0f
    private var lastFx = 0f
    private var lastFy = 0f
    private var selecting = false
    private var anim: ValueAnimator? = null
    private var panAnim: ValueAnimator? = null
    private var flingHandled = false
    private var pendingSettle = false
    private var lastLevel = 0
    private var prevLevel = 0
    private var scrolled = false
    private var thumbUntil = 0L
    private var scrub = false

    private enum class Drag { NONE, MOVE, RESIZE }

    private var drag = Drag.NONE
    private var dragHandle = 0
    private val dragStartP = PointF()
    private var dragBefore: Annot? = null
    private var dragged = false

    private class Req(val key: String, val page: Int, val scale: Float, val ox: Int, val oy: Int, val w: Int, val h: Int)

    private val scaleDetector = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(d: ScaleGestureDetector): Boolean {
            lastFx = d.focusX
            lastFy = d.focusY
            flinger.forceFinished(true)
            return true
        }

        override fun onScale(d: ScaleGestureDetector): Boolean {
            panX += d.focusX - lastFx
            panY += d.focusY - lastFy
            lastFx = d.focusX
            lastFy = d.focusY
            zoomAt(zoom * d.scaleFactor, d.focusX, d.focusY)
            return true
        }
    }).also { it.isQuickScaleEnabled = false }

    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            flinger.forceFinished(true)
            startDragIfAny(e)
            return true
        }

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            if (autoSpeed > 0f) {
                stopAuto()
                return true
            }
            onTap(e.x, e.y)
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            val s = selected
            if (tool == Tool.SELECT && s != null && (s.kind == Kind.TEXT || s.kind == Kind.NOTE)) {
                val pg = pageAt(e.x, e.y)
                if (pg == s.page) {
                    val p = toPage(pg, e.x, e.y)
                    if (s.hit(p.x, p.y, dp(10f) / ppp)) {
                        host?.onEditText(s)
                        return true
                    }
                }
            }
            animateZoom(if (zoom > 1.4f) 1f else 2.5f, e.x, e.y)
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (drag != Drag.NONE) {
                dragAnnot(e2)
                return true
            }
            scrolled = true
            panX -= dx
            panY -= dy
            clamp()
            showThumb()
            invalidate()
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (drag != Drag.NONE) return true
            if (mode == ViewMode.BOOK && zoom <= 1.05f) {
                flingHandled = true
                snapToPage(vx)
                return true
            }
            val cw = contentW * ppp
            val ch = totalH * ppp
            val minX = if (cw <= width) panX.toInt() else (width - cw).toInt()
            val maxX = if (cw <= width) panX.toInt() else 0
            val maxY = insetTop.toInt()
            val minY = min((height - insetBottom - ch).toInt(), maxY)
            if (mode == ViewMode.BOOK && zoom > 1.05f) {
                flingHandled = true
                val r = panRangeX(Math.round(spreadPos(ppp)).coerceIn(0, spreadTotal() - 1))
                val strong = abs(vx) > abs(vy) && abs(vx) > 700f
                val outside = panX < r[0] - 1f || panX > r[1] + 1f
                val atEdge = if (vx < 0f) panX <= r[0] + dp(24f) else panX >= r[1] - dp(24f)
                if (outside || (strong && atEdge)) {
                    settleZoomed(if (strong) (if (vx < 0f) 1 else -1) else 0)
                    return true
                }
                pendingSettle = true
                flinger.fling(panX.toInt(), panY.toInt(), vx.toInt(), vy.toInt(), r[0].toInt(), r[1].toInt(), minY, maxY)
                postInvalidateOnAnimation()
                return true
            }
            flinger.fling(panX.toInt(), panY.toInt(), vx.toInt(), vy.toInt(), minX, maxX, minY, maxY)
            postInvalidateOnAnimation()
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            longPress(e)
        }
    })

    companion object {
        const val GAP = 10f
        const val PADX = 6f
        const val TILE = 512

        /** Set once a stylus has touched the screen, so a resting palm or finger can be ignored while drawing. */
        @Volatile
        var stylusSeen = false
    }

    // ------------------------------------------------------------------ public API

    fun setDocument(d: PdfDoc?, s: AnnotStore?, page: Int) {
        stopAuto()
        cancelInteraction()
        doc = d
        store = s
        selected = null
        textSel = null
        hits = emptyList()
        hitIndex = -1
        cache.evictAll()
        pending.clear()
        zoom = 1f
        panX = 0f
        panY = 0f
        relayout()
        if (d != null) goToPage(page.coerceIn(0, d.pageCount - 1))
        invalidate()
    }

    /** Call after pages were rotated, moved, added or removed. */
    fun structureChanged() {
        val keep = currentPage
        relayout()
        goToPage(min(keep, max((doc?.pageCount ?: 1) - 1, 0)))
        invalidate()
    }

    fun goToPage(p: Int) {
        if (doc == null || p < 0 || p >= docY.size) return
        flinger.forceFinished(true)
        panAnim?.cancel()
        anim?.cancel()
        if (mode == ViewMode.BOOK) panX = width / 2f - centerOf(spreadOf(p)) * ppp
        else panY = insetTop - (docY[p] - GAP / 2) * ppp
        clamp()
        invalidate()
    }

    /**
     * Jump to a mark. Book view at page-fit zoom lands exactly on the page (the whole page is already visible, so the
     * mark is never used to push the page off-centre); in every other case the mark is brought to the middle.
     */
    fun locate(page: Int, r: RectF) {
        if (doc == null || page < 0 || page >= docY.size) return
        goToPage(page)
        if (mode == ViewMode.BOOK && zoom <= 1.05f) return
        showRect(page, r, 1f)
    }

    fun showRect(page: Int, r: RectF, minZoom: Float = 1.5f) {
        if (doc == null || page < 0 || page >= docY.size) return
        if (zoom < 1.3f && minZoom > 1f) zoomAt(minZoom, width / 2f, height / 2f)
        val cy = (docY[page] + r.centerY()) * ppp
        panY = height / 2f - cy
        val cx = (docX(page) + r.centerX()) * ppp
        panX = width / 2f - cx
        clamp()
        invalidate()
    }

    /** Space (px) permanently reserved for the bars that float over the page, so showing or hiding them never moves or resizes the page. */
    fun setInsets(top: Int, bottom: Int) {
        insetTop = top.toFloat()
        insetBottom = bottom.toFloat()
        val keep = currentPage
        relayout()
        if (mode == ViewMode.BOOK) goToPage(keep)
        invalidate()
    }

    fun presetMode(m: ViewMode) {
        mode = m
    }

    fun setMode(m: ViewMode) {
        if (m == mode) return
        val keep = currentPage
        stopAuto()
        cancelInteraction()
        anim?.cancel()
        panAnim?.cancel()
        flinger.forceFinished(true)
        mode = m
        zoom = 1f
        panX = 0f
        panY = 0f
        cache.evictAll()
        pending.clear()
        relayout()
        goToPage(keep)
        invalidate()
    }

    fun flash(a: Annot) {
        flashAnnot = a
        flashStart = System.currentTimeMillis()
        postInvalidateOnAnimation()
    }

    private fun animatePanX(target: Float) {
        panAnim?.cancel()
        val start = panX
        val v = ValueAnimator.ofFloat(0f, 1f)
        v.duration = 220
        v.interpolator = DecelerateInterpolator()
        v.addUpdateListener {
            panX = start + (target - start) * (it.animatedValue as Float)
            clamp()
            invalidate()
        }
        v.start()
        panAnim = v
    }

    /** Book view: settle on a whole page (or spread) after a swipe. */
    private fun snapToPage(vx: Float) {
        val n = docY.size
        if (n == 0) return
        val total = spreadTotal()
        val pos = spreadPos(p = ppp)
        var target = Math.round(pos)
        if (vx < -700f) target = floor(pos.toDouble()).toInt() + 1
        else if (vx > 700f) target = ceil(pos.toDouble()).toInt() - 1
        target = target.coerceIn(0, total - 1)
        animatePanX(width / 2f - centerOf(target) * ppp)
    }

    /** Left and right edge (page units) of the pages that make up spread [k] in book view. */
    private fun spreadBounds(k: Int): FloatArray {
        val n = docY.size
        val a = pageOfSpread(k).coerceIn(0, n - 1)
        val b = if (two && k > 0 && a + 1 < n) a + 1 else a
        return floatArrayOf(dxs[a], dxs[b] + pw[b])
    }

    /**
     * Book view while zoomed in: keep the screen on one page (or spread) instead of resting in the gap between two.
     * [dir] is 1 or -1 after a quick sideways swipe, to move on to the next or previous page at the same zoom.
     */
    /** The left and right limits of panX that keep spread [k] on screen while zoomed. */
    private fun panRangeX(k: Int): FloatArray {
        val b = spreadBounds(k)
        val p = ppp
        if ((b[1] - b[0]) * p <= width) {
            val c = width / 2f - (b[0] + b[1]) / 2f * p
            return floatArrayOf(c, c)
        }
        return floatArrayOf(width - b[1] * p, -b[0] * p)
    }

    private fun settleZoomed(dir: Int) {
        if (mode != ViewMode.BOOK || zoom <= 1.05f || docY.isEmpty()) return
        val total = spreadTotal()
        val p = ppp
        val hw = width / 2f / p
        val cx = (width / 2f - panX) / p
        var k = Math.round(spreadPos(p)).coerceIn(0, total - 1)
        var b = spreadBounds(k)
        val slack = dp(24f) / p
        // Dragged well past the page edge and let go: turn the page. Pages narrower than the screen just centre.
        val wide = b[1] - b[0] > 2 * hw
        val over = width * 0.22f / p
        var tcx: Float
        if (k < total - 1 && ((dir > 0 && cx + hw >= b[1] - slack) || (dir == 0 && wide && cx + hw > b[1] + over))) {
            k += 1
            b = spreadBounds(k)
            tcx = if (b[1] - b[0] <= 2 * hw) (b[0] + b[1]) / 2f else b[0] + hw
        } else if (k > 0 && ((dir < 0 && cx - hw <= b[0] + slack) || (dir == 0 && wide && cx - hw < b[0] - over))) {
            k -= 1
            b = spreadBounds(k)
            tcx = if (b[1] - b[0] <= 2 * hw) (b[0] + b[1]) / 2f else b[1] - hw
        } else {
            tcx = if (b[1] - b[0] <= 2 * hw) (b[0] + b[1]) / 2f else cx.coerceIn(b[0] + hw, b[1] - hw)
        }
        val target = width / 2f - tcx * p
        if (abs(target - panX) > 1f) animatePanX(target)
    }

    fun select(a: Annot?) {
        if (selected === a && group.isEmpty()) return
        group.clear()
        if (a == null) multiMode = false else if (multiMode) group.add(a)
        selected = a
        host?.onAnnotSelected(a)
        host?.onGroupChanged(0)
        invalidate()
    }

    /** Everything that is selected: the whole group in multi mode, otherwise the single mark. */
    fun selection(): List<Annot> = if (multiMode && group.isNotEmpty()) group.toList() else listOfNotNull(selected)

    fun startMulti() {
        val s = selected ?: return
        multiMode = true
        group.clear()
        group.add(s)
        host?.onGroupChanged(1)
        invalidate()
    }

    fun stopMulti() {
        multiMode = false
        group.clear()
        host?.onGroupChanged(0)
        invalidate()
    }

    fun selectGroup(items: List<Annot>) {
        if (items.isEmpty()) {
            select(null)
            return
        }
        multiMode = items.size > 1
        group.clear()
        if (multiMode) group.addAll(items)
        selected = items.last()
        host?.onAnnotSelected(selected)
        host?.onGroupChanged(group.size)
        invalidate()
    }

    fun selectAllOnPage(pg: Int) {
        val items = store?.forPage(pg) ?: return
        if (items.isEmpty()) return
        selectGroup(items)
    }

    private fun toggleGroup(a: Annot?) {
        if (a == null) return
        if (!group.remove(a)) group.add(a)
        selected = group.lastOrNull()
        if (group.isEmpty()) multiMode = false
        host?.onAnnotSelected(selected)
        host?.onGroupChanged(group.size)
        invalidate()
    }

    fun clearTextSelection() {
        if (textSel != null) {
            textSel = null
            host?.onTextSelection(null)
            invalidate()
        }
    }

    fun refresh() = invalidate()

    // A "spread" is what one screen shows in book view: one page, or two facing pages when [two] is on.
    // With two pages up, an empty slot is placed before page 1 so the cover sits alone on the right.

    private fun spreadOf(p: Int) = if (two) (p + 1) / 2 else p

    private fun pageOfSpread(k: Int) = if (two) max(2 * k - 1, 0) else k

    private fun centerOf(k: Int) = if (two) (2 * k + 1) * slotW else (k + 0.5f) * slotW

    private fun spreadTotal() = if (two) (docY.size + 2) / 2 else docY.size

    /** Where the middle of the screen is, counted in spreads (a whole number means exactly on one). */
    private fun spreadPos(p: Float): Float {
        val cx = (width / 2f - panX) / p
        return if (two) (cx / slotW - 1f) / 2f else cx / slotW - 0.5f
    }

    fun setSpread(v: Boolean) {
        if (v == spreadPref) return
        spreadPref = v
        if (mode != ViewMode.BOOK || doc == null) return
        val keep = currentPage
        cancelInteraction()
        anim?.cancel()
        panAnim?.cancel()
        flinger.forceFinished(true)
        zoom = 1f
        panX = 0f
        panY = 0f
        cache.evictAll()
        pending.clear()
        relayout()
        goToPage(keep)
        invalidate()
    }

    fun presetSpread(v: Boolean) {
        spreadPref = v
    }

    /** Whether two pages are on screen at once right now. */
    val spreadActive get() = two

    // ------------------------------------------------------------------ auto-scroll

    private val autoTick = object : Runnable {
        override fun run() {
            if (autoSpeed <= 0f || doc == null) return
            val now = System.nanoTime()
            val dt = ((now - autoLast) / 1_000_000_000f).coerceIn(0f, 0.1f)
            autoLast = now
            if (!touching && flinger.isFinished) {
                val minY = min(height - insetBottom - totalH * ppp, insetTop)
                panY -= autoSpeed * density * dt
                if (panY <= minY + 0.5f) {
                    panY = minY
                    clamp()
                    invalidate()
                    stopAuto()
                    host?.onMessage("End of document")
                    return
                }
                clamp()
                invalidate()
            }
            postOnAnimation(this)
        }
    }

    /** Starts scrolling by itself at [dpPerSecond]. Only scroll view can do this; returns false otherwise. */
    fun startAuto(dpPerSecond: Float): Boolean {
        if (doc == null || mode != ViewMode.SCROLL || dpPerSecond <= 0f) return false
        flinger.forceFinished(true)
        val wasOff = autoSpeed <= 0f
        autoSpeed = dpPerSecond
        autoLast = System.nanoTime()
        if (wasOff) {
            removeCallbacks(autoTick)
            postOnAnimation(autoTick)
            host?.onAutoScroll(true)
        }
        return true
    }

    fun stopAuto() {
        if (autoSpeed <= 0f) return
        autoSpeed = 0f
        removeCallbacks(autoTick)
        host?.onAutoScroll(false)
    }

    fun viewCenterOnPage(pg: Int): PointF {
        val p = toPage(pg, width / 2f, height / 2f)
        clampToPage(pg, p)
        return p
    }

    // ------------------------------------------------------------------ layout

    private fun relayout() {
        val d = doc ?: return
        val n = d.pageCount
        pw = FloatArray(n)
        ph = FloatArray(n)
        docY = FloatArray(n)
        dxs = FloatArray(n)
        var mw = 1f
        var mh = 1f
        for (i in 0 until n) {
            val g = d.geoms[i]
            pw[i] = g.dispW
            ph[i] = g.dispH
            mw = max(mw, pw[i])
            mh = max(mh, ph[i])
        }
        maxW = mw
        maxH = mh
        slotW = mw + 2 * PADX
        two = mode == ViewMode.BOOK && spreadPref && n > 1 && width > height
        slotOff = if (two) 1 else 0
        if (mode == ViewMode.BOOK) {
            for (i in 0 until n) {
                dxs[i] = (i + slotOff) * slotW + PADX + (mw - pw[i]) / 2
                docY[i] = GAP + (mh - ph[i]) / 2
            }
            contentW = if (two) ((n + 2) / 2 * 2) * slotW else n * slotW
            totalH = mh + 2 * GAP
            val across = if (two) 2f * slotW else slotW
            fit = if (width > 0 && height > 0) min(width / across, max(height - insetTop - insetBottom, 1f) / totalH) else 1f
        } else {
            var y = GAP
            for (i in 0 until n) {
                dxs[i] = PADX + (mw - pw[i]) / 2
                docY[i] = y
                y += ph[i] + GAP
            }
            contentW = slotW
            totalH = y
            fit = if (width > 0) width / contentW else 1f
        }
        clamp()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        val oldFit = fit
        val keep = currentPage
        relayout()
        if (oldFit <= 0f || abs(fit - oldFit) > oldFit * 0.002f) {
            cache.evictAll()
            pending.clear()
        }
        if (mode == ViewMode.BOOK) goToPage(keep)
        else {
            if (oldFit > 0f && ow > 0) panY *= fit / oldFit
            clamp()
        }
    }

    private fun clamp() {
        val cw = contentW * ppp
        val ch = totalH * ppp
        panX = if (cw <= width) (width - cw) / 2f else panX.coerceIn(width - cw, 0f)
        val free = height - insetTop - insetBottom
        panY = if (ch <= free) (if (mode == ViewMode.BOOK) insetTop + (free - ch) / 2f else insetTop)
        else panY.coerceIn(height - insetBottom - ch, insetTop)
    }

    private fun zoomAt(nzIn: Float, fx: Float, fy: Float) {
        val nz = nzIn.coerceIn(if (mode == ViewMode.BOOK) 1f else 0.5f, 8f)
        val k = nz / zoom
        panX = fx - (fx - panX) * k
        panY = fy - (fy - panY) * k
        zoom = nz
        clamp()
        invalidate()
    }

    private fun animateZoom(target: Float, fx: Float, fy: Float) {
        anim?.cancel()
        val start = zoom
        // Zooming in book view: keep the tapped page filling the screen as it grows, so nothing slides afterwards.
        val keep = if (mode == ViewMode.BOOK && target > 1.05f && docY.isNotEmpty()) Math.round(spreadPos(ppp)).coerceIn(0, spreadTotal() - 1) else -1
        val a = ValueAnimator.ofFloat(0f, 1f)
        a.duration = 220
        a.addUpdateListener {
            zoomAt(start + (target - start) * (it.animatedValue as Float), fx, fy)
            if (keep >= 0 && zoom > 1.05f) {
                val r = panRangeX(keep)
                panX = panX.coerceIn(r[0], r[1])
            }
        }
        a.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(an: Animator) {
                if (mode == ViewMode.BOOK && zoom <= 1.05f) snapToPage(0f)
                else settleZoomed(0)
            }
        })
        a.start()
        anim = a
    }

    private fun showThumb() {
        thumbUntil = System.currentTimeMillis() + 1300
    }

    override fun computeScroll() {
        if (flinger.computeScrollOffset()) {
            panX = flinger.currX.toFloat()
            panY = flinger.currY.toFloat()
            clamp()
            showThumb()
            postInvalidateOnAnimation()
        } else if (pendingSettle) {
            pendingSettle = false
            if (!touching) settleZoomed(0)
        }
    }

    // ------------------------------------------------------------------ coordinates

    private fun pageAt(sx: Float, sy: Float): Int {
        val p = ppp
        if (mode == ViewMode.BOOK) {
            val i = ((sx - panX) / (slotW * p)).toInt() - slotOff
            if (sx < panX || i < 0 || i >= docY.size) return -1
            val t = panY + docY[i] * p
            val l = panX + dxs[i] * p
            return if (sy in t..(t + ph[i] * p) && sx in l..(l + pw[i] * p)) i else -1
        }
        for (i in docY.indices) {
            val t = panY + docY[i] * p
            val b = t + ph[i] * p
            if (sy in t..b) return i
            if (t > sy) break
        }
        return -1
    }

    private fun toPage(pg: Int, sx: Float, sy: Float) =
        PointF((sx - panX) / ppp - docX(pg), (sy - panY) / ppp - docY[pg])

    private fun clampToPage(pg: Int, p: PointF) {
        p.x = p.x.coerceIn(0f, pw[pg])
        p.y = p.y.coerceIn(0f, ph[pg])
    }

    private fun screenRect(pg: Int, r: RectF): RectF {
        val p = ppp
        val l = panX + (docX(pg) + r.left) * p
        val t = panY + (docY[pg] + r.top) * p
        return RectF(l, t, l + r.width() * p, t + r.height() * p)
    }

    // ------------------------------------------------------------------ drawing

    override fun onDraw(c: Canvas) {
        c.drawColor(if (night) 0xFF0C0D10.toInt() else canvasColor)
        val d = doc ?: return
        val p = ppp
        val wantedNow = HashSet<String>()
        val reqs = ArrayList<Req>()
        var first = -1
        var last = -1
        for (i in docY.indices) {
            val top = panY + docY[i] * p
            val h = ph[i] * p
            if (mode == ViewMode.BOOK) {
                val l0 = panX + dxs[i] * p
                if (l0 + pw[i] * p < 0) continue
                if (l0 > width) break
            } else {
                if (top + h < 0) continue
                if (top > height) break
            }
            if (first < 0) first = i
            last = i
            drawPage(c, d, i, top, p, wantedNow, reqs)
        }
        if (first >= 0) {
            for (i in intArrayOf(first - 1, last + 1)) {
                if (i < 0 || i >= docY.size) continue
                val key = baseKey(d, i)
                wantedNow.add(key)
                if (cache.get(key) == null) reqs.add(baseReq(d, i, key))
            }
        }
        wanted = wantedNow
        for (r in reqs) request(d, r)
        drawThumb(c, p)
        updateCurrentPage(p)
    }

    private fun baseKey(d: PdfDoc, i: Int) = "${d.gen}:b:$i"

    private fun baseReq(d: PdfDoc, i: Int, key: String): Req {
        val g = d.geoms.getOrNull(i)
        val w = ceil((g?.dispW ?: 1f) * fit).toInt().coerceAtLeast(1)
        val h = ceil((g?.dispH ?: 1f) * fit).toInt().coerceAtLeast(1)
        return Req(key, i, fit, 0, 0, w, h)
    }

    private fun drawPage(c: Canvas, d: PdfDoc, i: Int, top: Float, p: Float, wantedNow: MutableSet<String>, reqs: MutableList<Req>) {
        val left = panX + docX(i) * p
        val w = pw[i] * p
        val h = ph[i] * p
        pagePaint.color = if (night) 0xFF111111.toInt() else Color.WHITE
        c.drawRect(left, top, left + w, top + h, pagePaint)
        bmpPaint.colorFilter = if (night) invert else null

        val bk = baseKey(d, i)
        wantedNow.add(bk)
        val base = cache.get(bk)
        if (base != null) c.drawBitmap(base, null, RectF(left, top, left + w, top + h), bmpPaint)
        else reqs.add(0, baseReq(d, i, bk))

        if (zoom > 1.15f) {
            val level = ceil(ln(zoom.toDouble()) / ln(2.0) * 2).toInt().coerceIn(1, 6)
            if (level != lastLevel) {
                prevLevel = lastLevel
                lastLevel = level
            }

            /** Draws the sharp tiles of one zoom level that are ready; asks for the missing ones when [ask] is true. */
            fun tiles(lv: Int, ask: Boolean) {
                val rs = fit * 2.0.pow(lv / 2.0).toFloat()
                val pagePxW = ceil(pw[i] * rs).toInt()
                val pagePxH = ceil(ph[i] * rs).toInt()
                val k = p / rs
                val x0 = max(0f, -left) / k
                val x1 = min(w, width - left) / k
                val y0 = max(0f, -top) / k
                val y1 = min(h, height - top) / k
                if (x1 > x0 && y1 > y0) {
                    val tx0 = (x0 / TILE).toInt()
                    val tx1 = ((x1 - 1) / TILE).toInt().coerceAtLeast(tx0)
                    val ty0 = (y0 / TILE).toInt()
                    val ty1 = ((y1 - 1) / TILE).toInt().coerceAtLeast(ty0)
                    for (ty in ty0..ty1) for (tx in tx0..tx1) {
                        val tw = min(TILE, pagePxW - tx * TILE)
                        val th = min(TILE, pagePxH - ty * TILE)
                        if (tw <= 0 || th <= 0) continue
                        val key = "${d.gen}:$lv:$i:$tx:$ty"
                        if (ask) wantedNow.add(key)
                        val bmp = cache.get(key)
                        if (bmp != null) {
                            val dl = left + tx * TILE * k
                            val dt = top + ty * TILE * k
                            c.drawBitmap(bmp, null, RectF(dl, dt, dl + tw * k + 0.6f, dt + th * k + 0.6f), bmpPaint)
                        } else if (ask) reqs.add(Req(key, i, rs, tx * TILE, ty * TILE, tw, th))
                    }
                }
            }
            // While the new, sharper tiles load, keep showing the last level's tiles instead of dropping back to the blurry page image.
            if (prevLevel in 1..6 && prevLevel != level) tiles(prevLevel, false)
            tiles(level, true)
        }

        if (tool == Tool.VIEW && flinger.isFinished) {
            d.prefetchText(i) { invalidate() }
            d.prefetchExtras(i) { invalidate() }
        }

        c.save()
        c.clipRect(left, top, left + w, top + h)
        c.translate(left, top)
        c.scale(p, p)
        drawOverlay(c, d, i)
        c.restore()

        if (multiMode && group.size > 1) {
            for (m in group) if (m.page == i) drawSelectionBox(c, i, m, false)
        } else {
            val s = selected
            if (s != null && s.page == i) drawSelectionBox(c, i, s)
        }
        val fa = flashAnnot
        if (fa != null && fa.page == i) drawFlash(c, i, fa)
    }

    private fun drawFlash(c: Canvas, i: Int, a: Annot) {
        val t = System.currentTimeMillis() - flashStart
        if (t > 1800) {
            flashAnnot = null
            return
        }
        val r = screenRect(i, a.bounds())
        val phase = (t % 600) / 600f
        val grow = dp(4f) + dp(14f) * phase
        r.inset(-grow, -grow)
        stroke.color = 0xFF3D7BFF.toInt()
        stroke.alpha = ((1f - t / 1800f) * (1f - phase * 0.6f) * 255).toInt().coerceIn(0, 255)
        stroke.strokeWidth = dp(3f)
        c.drawRoundRect(r, dp(10f), dp(10f), stroke)
        stroke.alpha = 255
        postInvalidateOnAnimation()
    }

    private fun drawOverlay(c: Canvas, d: PdfDoc, i: Int) {
        if (tool == Tool.VIEW) {
            d.cachedExtras(i)?.let { ex ->
                fill.color = 0x2A3D7BFF
                stroke.color = 0x883D7BFF.toInt()
                stroke.strokeWidth = 0.8f
                for (wd in ex.widgets) {
                    c.drawRect(wd.r, fill)
                    c.drawRect(wd.r, stroke)
                }
            }
        }
        val s = store
        if (s != null) for (a in s.list) if (a.page == i) a.draw(c)
        cur?.let { if (it.page == i) it.draw(c) }

        if (hits.isNotEmpty()) {
            for ((k, h) in hits.withIndex()) {
                if (h.page != i) continue
                fill.color = if (k == hitIndex) 0x99FF8A00.toInt() else 0x66FFD400
                for (r in h.rects) c.drawRect(r, fill)
            }
        }
        textSel?.let { ts ->
            if (ts.page == i) {
                fill.color = 0x663D7BFF
                for (r in ts.lineRects()) c.drawRect(r, fill)
            }
        }
    }

    private fun pageToScreen(pg: Int, p: PointF) = PointF(panX + (docX(pg) + p.x) * ppp, panY + (docY[pg] + p.y) * ppp)

    /**
     * Resize handles in screen space. Ids: 0-3 corners (TL, TR, BR, BL), 4-7 edges (top, right, bottom, left),
     * 8 and 9 the two ends of a line.
     */
    private fun handlesFor(a: Annot, r: RectF): List<Pair<Int, PointF>> {
        val out = ArrayList<Pair<Int, PointF>>()
        if (!a.canResize) return out
        if (a.kind == Kind.LINE || a.kind == Kind.ARROW) {
            val s = a.strokes.firstOrNull() ?: return out
            if (s.size < 2) return out
            out.add(Pair(8, pageToScreen(a.page, s.first())))
            out.add(Pair(9, pageToScreen(a.page, s.last())))
            return out
        }
        val cs = corners(r)
        val mids = arrayOf(PointF(r.centerX(), r.top), PointF(r.right, r.centerY()), PointF(r.centerX(), r.bottom), PointF(r.left, r.centerY()))
        for (k in 0..3) out.add(Pair(k, cs[k]))
        for (k in 0..3) out.add(Pair(4 + k, mids[k]))
        return out
    }

    private fun drawSelectionBox(c: Canvas, i: Int, a: Annot, handles: Boolean = true) {
        val r = screenRect(i, a.bounds())
        r.inset(-dp(3f), -dp(3f))
        stroke.color = 0xFF3D7BFF.toInt()
        stroke.strokeWidth = dp(1.5f)
        stroke.pathEffect = DashPathEffect(floatArrayOf(dp(6f), dp(4f)), 0f)
        if (a.kind != Kind.LINE && a.kind != Kind.ARROW) c.drawRect(r, stroke)
        stroke.pathEffect = null
        if (handles) for ((id, pt) in handlesFor(a, r)) {
            val rad = if (id in 4..7) dp(5f) else dp(7f)
            fill.color = Color.WHITE
            c.drawCircle(pt.x, pt.y, rad, fill)
            stroke.strokeWidth = dp(2f)
            c.drawCircle(pt.x, pt.y, rad, stroke)
        }
    }

    private fun corners(r: RectF) = arrayOf(
        PointF(r.left, r.top), PointF(r.right, r.top), PointF(r.right, r.bottom), PointF(r.left, r.bottom)
    )

    private fun drawThumb(c: Canvas, p: Float) {
        if (mode == ViewMode.BOOK) return
        val ch = totalH * p
        if (ch < height * 1.5f) return
        val now = System.currentTimeMillis()
        if (now > thumbUntil && !scrub) return
        val th = max(dp(44f), height * height / ch)
        val range = max(ch + insetTop + insetBottom - height, 1f)
        val y = (insetTop - panY) / range * (height - th)
        fill.color = if (scrub) 0xFF3D7BFF.toInt() else 0x99606670.toInt()
        c.drawRoundRect(width - dp(8f), y, width - dp(3f), y + th, dp(3f), dp(3f), fill)
        postInvalidateDelayed(200)
    }

    private fun updateCurrentPage(p: Float) {
        val mid = height / 2f
        var found = currentPage
        if (mode == ViewMode.BOOK) {
            if (docY.isNotEmpty()) {
                val k = Math.round(spreadPos(p)).coerceIn(0, spreadTotal() - 1)
                found = pageOfSpread(k).coerceIn(0, docY.size - 1)
            }
        } else for (i in docY.indices) {
            val t = panY + docY[i] * p
            val b = t + ph[i] * p
            if (mid < b + GAP * p / 2) {
                found = i
                break
            }
            found = i
        }
        if (found != currentPage) {
            currentPage = found
            val n = doc?.pageCount ?: 0
            post { host?.onPage(found, n) }
        }
    }

    private fun request(d: PdfDoc, r: Req) {
        if (!pending.add(r.key)) return
        renderExec.execute {
            if (!wanted.contains(r.key) || d !== doc) {
                pending.remove(r.key)
                return@execute
            }
            val bmp = d.render(r.page, r.scale, r.ox, r.oy, r.w, r.h)
            Bg.ui.post {
                pending.remove(r.key)
                if (bmp != null && d === doc) {
                    cache.put(r.key, bmp)
                    invalidate()
                }
            }
        }
    }

    // ------------------------------------------------------------------ touch

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (doc == null) return false
        if (!(penStroke && e.pointerCount > 1)) scaleDetector.onTouchEvent(e)
        val act = e.actionMasked
        if (e.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS) stylusSeen = true
        if (act == MotionEvent.ACTION_DOWN) {
            touching = true
            panAnim?.cancel()
            flingHandled = false
            pendingSettle = false
            scrolled = false
            multi = false
            parent?.requestDisallowInterceptTouchEvent(true)
        }
        if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
            touching = false
            autoLast = System.nanoTime()
        }
        // A palm resting on the screen while the pen draws must not turn the stroke into a pinch.
        if (penStroke && e.pointerCount > 1 && act != MotionEvent.ACTION_CANCEL) return true
        if (e.pointerCount > 1 || scaleDetector.isInProgress) {
            if (!multi) {
                multi = true
                cancelInteraction()
                val cc = MotionEvent.obtain(e)
                cc.action = MotionEvent.ACTION_CANCEL
                gestures.onTouchEvent(cc)
                cc.recycle()
            }
            return true
        }
        if (multi) {
            if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                multi = false
                if (mode == ViewMode.BOOK && zoom <= 1.05f) snapToPage(0f)
                else settleZoomed(0)
            }
            return true
        }
        if (scrubTouch(e)) return true
        val drawing = when (tool) {
            Tool.PEN, Tool.MARKER, Tool.RECT, Tool.OVAL, Tool.LINE, Tool.ARROW, Tool.REDACT, Tool.ERASER -> true
            else -> false
        }
        // With a stylus in use, fingers scroll and zoom instead of drawing (palm rejection).
        val fingerPans = drawing && Prefs.palmRejection && stylusSeen && cur == null &&
            e.getToolType(0) != MotionEvent.TOOL_TYPE_STYLUS && e.getToolType(0) != MotionEvent.TOOL_TYPE_ERASER
        if (act == MotionEvent.ACTION_DOWN) penStroke = drawing && !fingerPans && e.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS
        if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) penStroke = false
        return when {
            drawing && !fingerPans && tool == Tool.ERASER -> eraseTouch(e)
            drawing && !fingerPans -> drawTouch(e)
            else -> {
                val r = gestures.onTouchEvent(e)
                if (selecting) selectionTouch(e)
                if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                    val wasDrag = drag != Drag.NONE
                    endDrag()
                    if (mode == ViewMode.BOOK && zoom <= 1.05f && !flingHandled && !selecting && drag == Drag.NONE) snapToPage(0f)
                    else if (mode == ViewMode.BOOK && zoom > 1.05f && !flingHandled && !selecting && !wasDrag && scrolled) settleZoomed(0)
                }
                r
            }
        }
    }

    private fun cancelInteraction() {
        cur = null
        drag = Drag.NONE
        dragBefore = null
        dragged = false
        scrub = false
        if (selecting) {
            selecting = false
        }
    }

    private fun scrubTouch(e: MotionEvent): Boolean {
        if (mode == ViewMode.BOOK) return false
        val ch = totalH * ppp
        if (ch < height * 1.5f) return false
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            val visible = System.currentTimeMillis() < thumbUntil
            if (visible && e.x > width - dp(40f) && (tool == Tool.VIEW || tool == Tool.SELECT)) {
                scrub = true
                flinger.forceFinished(true)
            }
        }
        if (!scrub) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                val th = max(dp(44f), height * height / ch)
                val f = ((e.y - th / 2) / (height - th)).coerceIn(0f, 1f)
                panY = insetTop - f * max(ch + insetTop + insetBottom - height, 1f)
                clamp()
                showThumb()
                invalidate()
            }
            else -> {
                scrub = false
                invalidate()
            }
        }
        return true
    }

    private fun newAnnot(pg: Int): Annot {
        val a = when (tool) {
            Tool.RECT -> Annot(pg, Kind.RECT)
            Tool.OVAL -> Annot(pg, Kind.OVAL)
            Tool.LINE -> Annot(pg, Kind.LINE)
            Tool.ARROW -> Annot(pg, Kind.ARROW)
            Tool.REDACT -> Annot(pg, Kind.REDACT)
            else -> Annot(pg, Kind.INK)
        }
        a.color = curColor
        a.width = curWidth
        if (tool == Tool.MARKER) {
            a.marker = true
            a.alpha = 0.4f
        }
        return a
    }

    private fun drawTouch(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val pg = pageAt(e.x, e.y)
                if (pg < 0) return true
                val a = newAnnot(pg)
                val p = toPage(pg, e.x, e.y)
                clampToPage(pg, p)
                startPt = PointF(p.x, p.y)
                lastX = e.x
                lastY = e.y
                when (a.kind) {
                    Kind.INK -> {
                        a.strokes.add(arrayListOf(PointF(p.x, p.y)))
                        if (Prefs.pressure && tool == Tool.PEN && e.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS) {
                            lastPr = e.pressure.coerceIn(0.05f, 1f)
                            a.pressures.add(arrayListOf(lastPr))
                        }
                    }
                    Kind.LINE, Kind.ARROW -> a.strokes.add(arrayListOf(PointF(p.x, p.y), PointF(p.x, p.y)))
                    else -> a.rects.add(RectF(p.x, p.y, p.x, p.y))
                }
                cur = a
            }
            MotionEvent.ACTION_MOVE -> {
                val a = cur ?: return true
                val n = e.historySize
                for (k in 0..n) {
                    val x = if (k < n) e.getHistoricalX(k) else e.x
                    val y = if (k < n) e.getHistoricalY(k) else e.y
                    extend(a, x, y, if (k < n) e.getHistoricalPressure(k) else e.pressure)
                }
            }
            MotionEvent.ACTION_UP -> {
                val a = cur
                cur = null
                if (a != null) {
                    extend(a, e.x, e.y, -1f)
                    commit(a)
                }
            }
            MotionEvent.ACTION_CANCEL -> cur = null
        }
        invalidate()
        return true
    }

    private fun extend(a: Annot, sx: Float, sy: Float, pr: Float = -1f) {
        val p = toPage(a.page, sx, sy)
        clampToPage(a.page, p)
        when (a.kind) {
            Kind.INK -> {
                if (hypot(sx - lastX, sy - lastY) >= dp(1.5f)) {
                    a.strokes[0].add(p)
                    if (a.pressures.isNotEmpty()) {
                        // smoothed, so the width changes gently instead of in steps
                        val raw = if (pr < 0f) lastPr else pr.coerceIn(0.05f, 1f)
                        lastPr = lastPr * 0.6f + raw * 0.4f
                        a.pressures[0].add(lastPr)
                    }
                    lastX = sx
                    lastY = sy
                }
            }
            Kind.LINE, Kind.ARROW -> a.strokes[0][1] = p
            else -> a.rects[0].set(min(startPt.x, p.x), min(startPt.y, p.y), max(startPt.x, p.x), max(startPt.y, p.y))
        }
    }

    private fun commit(a: Annot) {
        val b = a.bounds()
        val tiny = a.kind != Kind.INK && max(b.width(), b.height()) < 3f + a.width
        if (tiny) return
        store?.add(a)
    }

    private fun eraseTouch(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN || e.actionMasked == MotionEvent.ACTION_MOVE) {
            val pg = pageAt(e.x, e.y)
            if (pg >= 0) {
                val p = toPage(pg, e.x, e.y)
                val hit = store?.topAt(pg, p.x, p.y, dp(10f) / ppp)
                if (hit != null) {
                    store?.remove(hit)
                    invalidate()
                }
            }
        }
        return true
    }

    private fun onTap(x: Float, y: Float) {
        val pg = pageAt(x, y)
        val p = if (pg >= 0) toPage(pg, x, y) else null
        val tol = dp(10f) / ppp
        when (tool) {
            Tool.VIEW -> {
                if (textSel != null) {
                    clearTextSelection()
                    return
                }
                if (pg >= 0 && p != null) {
                    val a = store?.topAt(pg, p.x, p.y, tol)
                    if (a != null && a.kind == Kind.NOTE) {
                        host?.onEditText(a)
                        return
                    }
                    doc?.cachedExtras(pg)?.let { ex ->
                        ex.widgets.firstOrNull { it.r.contains(p.x, p.y) }?.let {
                            host?.onForm(it)
                            return
                        }
                        ex.links.firstOrNull { it.r.contains(p.x, p.y) }?.let {
                            host?.onLink(it)
                            return
                        }
                    }
                }
                host?.onTapEmpty()
            }
            Tool.SELECT -> {
                val hit = if (pg >= 0 && p != null) store?.topAt(pg, p.x, p.y, tol) else null
                if (!multiMode && hit != null && hit === selected && hit.kind == Kind.NOTE) {
                    // tapping a selected note reads it
                    host?.onEditText(hit)
                    return
                }
                if (multiMode) toggleGroup(hit) else select(hit)
            }
            Tool.TEXT, Tool.NOTE, Tool.SIGN, Tool.STAMP -> if (pg >= 0 && p != null) host?.onPlace(tool, pg, p.x, p.y)
            else -> {}
        }
    }

    // ---- text selection

    private fun wordAt(words: List<Word>, x: Float, y: Float, tol: Float): Int {
        var best = -1
        var bd = Float.MAX_VALUE
        for ((i, w) in words.withIndex()) {
            val r = w.r
            val dx = max(max(r.left - x, 0f), x - r.right)
            val dy = max(max(r.top - y, 0f), y - r.bottom)
            val dd = hypot(dx, dy)
            if (dd < bd) {
                bd = dd
                best = i
            }
        }
        return if (bd <= tol) best else -1
    }

    private fun longPress(e: MotionEvent) {
        if (tool != Tool.VIEW || drag != Drag.NONE) return
        val d = doc ?: return
        val pg = pageAt(e.x, e.y)
        if (pg < 0) return
        val pt = d.cachedText(pg)
        if (pt == null) {
            host?.onMessage("Preparing text…")
            d.prefetchText(pg) { invalidate() }
            return
        }
        val p = toPage(pg, e.x, e.y)
        val idx = wordAt(pt.words, p.x, p.y, 14f)
        if (idx < 0) {
            host?.onMessage(if (pt.words.isEmpty()) "No selectable text on this page" else "No text here")
            return
        }
        textSel = TextSel(pg, idx, idx, pt.words)
        selecting = true
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        invalidate()
    }

    private fun selectionTouch(e: MotionEvent) {
        val ts = textSel ?: return
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val p = toPage(ts.page, e.x, e.y)
                val idx = wordAt(ts.words, p.x, p.y, Float.MAX_VALUE)
                if (idx >= 0 && idx != ts.b) {
                    ts.b = idx
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                selecting = false
                host?.onTextSelection(ts)
            }
        }
    }

    // ---- moving and resizing the selected annotation

    private fun startDragIfAny(e: MotionEvent) {
        drag = Drag.NONE
        dragged = false
        groupBefore = null
        if (tool != Tool.SELECT) return
        if (multiMode && group.size > 1) {
            // several marks selected: touching any of them drags them all together
            for (m in group) {
                val gp = toPage(m.page, e.x, e.y)
                if (m.hit(gp.x, gp.y, dp(12f) / ppp) || m.bounds().contains(gp.x, gp.y)) {
                    drag = Drag.MOVE
                    groupBefore = group.map { Pair(it, it.copy()) }
                    lastX = e.x
                    lastY = e.y
                    return
                }
            }
            return
        }
        val a = selected ?: return
        val pg = a.page
        val r = screenRect(pg, a.bounds())
        r.inset(-dp(3f), -dp(3f))
        var best = -1
        var bd = dp(26f)
        for ((id, pt) in handlesFor(a, r)) {
            val d = hypot(e.x - pt.x, e.y - pt.y)
            if (d < bd) {
                bd = d
                best = id
            }
        }
        if (best >= 0) {
            drag = Drag.RESIZE
            dragHandle = best
            dragBefore = a.copy()
            dragStartP.set(toPage(pg, e.x, e.y))
            return
        }
        val p = toPage(pg, e.x, e.y)
        if (a.hit(p.x, p.y, dp(12f) / ppp) || a.bounds().contains(p.x, p.y)) {
            drag = Drag.MOVE
            dragBefore = a.copy()
            lastX = e.x
            lastY = e.y
        }
    }

    private fun dragAnnot(e: MotionEvent) {
        if (groupBefore != null) {
            dragged = true
            val gx = (e.x - lastX) / ppp
            val gy = (e.y - lastY) / ppp
            for (m in group) m.move(gx, gy)
            lastX = e.x
            lastY = e.y
            invalidate()
            return
        }
        val a = selected ?: return
        dragged = true
        if (drag == Drag.MOVE) {
            a.move((e.x - lastX) / ppp, (e.y - lastY) / ppp)
            lastX = e.x
            lastY = e.y
        } else {
            val before = dragBefore ?: return
            val pg = a.page
            val p = toPage(pg, e.x, e.y)
            val dx = p.x - dragStartP.x
            val dy = p.y - dragStartP.y
            // Always measured from how the mark looked when the drag began, with the opposite side held still.
            a.assign(before)
            if (dragHandle >= 8) {
                val s = a.strokes[0]
                val idx = if (dragHandle == 8) 0 else s.size - 1
                val np = PointF(s[idx].x + dx, s[idx].y + dy)
                clampToPage(pg, np)
                s[idx] = np
            } else {
                val b = before.bounds(false)
                val hx = when (dragHandle) {
                    0, 3, 7 -> -1
                    1, 2, 5 -> 1
                    else -> 0
                }
                val hy = when (dragHandle) {
                    0, 1, 4 -> -1
                    2, 3, 6 -> 1
                    else -> 0
                }
                // an edge handle grows the mark from the middle of the other axis
                val ax = if (hx < 0) b.right else if (hx > 0) b.left else b.centerX()
                val ay = if (hy < 0) b.bottom else if (hy > 0) b.top else b.centerY()
                val cx = if (hx > 0) b.right else if (hx < 0) b.left else b.centerX()
                val cy = if (hy > 0) b.bottom else if (hy < 0) b.top else b.centerY()
                val ncx = (cx + dx).coerceIn(0f, pw[pg])
                val ncy = (cy + dy).coerceIn(0f, ph[pg])
                var sx = 1f
                var sy = 1f
                if (hx != 0 && abs(cx - ax) > 0.5f) sx = (ncx - ax) / (cx - ax)
                if (hy != 0 && abs(cy - ay) > 0.5f) sy = (ncy - ay) / (cy - ay)
                // Corners keep the proportions of pictures and symbols; the side handles stretch one way only, like every
                // other mark. Stamps stretch freely. Plain text boxes keep their proportions except on the left and right handles.
                val corner = dragHandle < 4
                val keep = when (a.kind) {
                    Kind.IMAGE, Kind.SYMBOL -> corner
                    Kind.TEXT -> !a.stamp && dragHandle != 5 && dragHandle != 7
                    else -> false
                }
                if (keep) {
                    val s = if (abs(sx - 1f) >= abs(sy - 1f)) abs(sx) else abs(sy)
                    sx = (if (sx < 0) -1f else 1f) * s
                    sy = (if (sy < 0) -1f else 1f) * s
                }
                val bw = abs(cx - ax)
                val bh = abs(cy - ay)
                if (hx != 0 && bw > 0.5f && abs(sx) * bw < 6f) sx = (if (sx < 0) -1f else 1f) * 6f / bw
                if (hy != 0 && bh > 0.5f && abs(sy) * bh < 6f) sy = (if (sy < 0) -1f else 1f) * 6f / bh
                a.resizeAbout(ax, ay, sx, sy)
            }
        }
        invalidate()
    }

    private fun endDrag() {
        val gb = groupBefore
        if (gb != null) {
            if (drag != Drag.NONE && dragged) store?.modifiedAll(gb)
            groupBefore = null
            drag = Drag.NONE
            dragBefore = null
            dragged = false
            return
        }
        val a = selected
        val before = dragBefore
        if (drag != Drag.NONE && dragged && a != null && before != null) store?.modified(a, before)
        drag = Drag.NONE
        dragBefore = null
        dragged = false
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(autoTick)
        autoSpeed = 0f
        renderExec.shutdownNow()
    }

    // ------------------------------------------------------------------ accessibility

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (doc == null) return
        info.isScrollable = true
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }

    override fun performAccessibilityAction(action: Int, args: Bundle?): Boolean {
        val n = doc?.pageCount ?: 0
        if (n > 0) {
            if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) {
                goToPage(min(pageOfSpread(spreadOf(currentPage) + 1), n - 1))
                return true
            }
            if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
                goToPage(max(pageOfSpread(spreadOf(currentPage) - 1), 0))
                return true
            }
        }
        return super.performAccessibilityAction(action, args)
    }

    fun clearCaches() {
        cache.evictAll()
        pending.clear()
    }

    /** Frees page bitmaps when the phone is short on memory; they are drawn again when needed. */
    fun trimMemory(all: Boolean) {
        if (all) cache.evictAll() else cache.trimToSize(cache.size() / 2)
    }

}
