package com.forai.folio

import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Bottom panel listing the marks on one page (or on every page): a small preview of each, what it holds,
 * where it sits, and a Locate button that closes the panel and jumps to it. Close just dismisses it.
 */
class MarksPanel(
    private val ctx: Context,
    private val ui: Ui,
    private val doc: PdfDoc,
    private val store: AnnotStore,
    private val pages: List<Int>,
    private val onLocate: (Annot) -> Unit
) {
    private sealed class Row {
        class Head(val page: Int, val count: Int) : Row()
        class Card(val a: Annot) : Row()
    }

    private val rows = ArrayList<Row>()
    private val previews = object : LruCache<String, Bitmap>(12 shl 20) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val loading = HashSet<String>()
    private var dialog: Dialog? = null
    private lateinit var adapter: BaseAdapter

    private fun position(a: Annot): String {
        val g = doc.geoms.getOrNull(a.page) ?: return ""
        val b = a.bounds()
        val fx = b.centerX() / g.dispW
        val fy = b.centerY() / g.dispH
        val v = if (fy < 0.34f) "Top" else if (fy < 0.67f) "Middle" else "Bottom"
        val h = if (fx < 0.34f) "left" else if (fx < 0.67f) "centre" else "right"
        return if (v == "Middle" && h == "centre") "Centre of the page" else "$v $h"
    }

    private fun wordsUnder(a: Annot): String? {
        val pt = doc.cachedText(a.page)
        if (pt == null) {
            doc.prefetchText(a.page) { if (::adapter.isInitialized) adapter.notifyDataSetChanged() }
            return null
        }
        val out = ArrayList<String>()
        for (w in pt.words) {
            val cx = w.r.centerX()
            val cy = w.r.centerY()
            if (a.rects.any { it.contains(cx, cy) }) out.add(w.text)
        }
        return if (out.isEmpty()) "" else out.joinToString(" ")
    }

    private fun detail(a: Annot): String {
        val b = a.bounds()
        return when (a.kind) {
            Kind.TEXT -> a.text.trim().ifEmpty { "(empty)" } + "\n" + (when (a.family) { 1 -> "Serif"; 2 -> "Mono"; else -> "Sans" }) + (if (a.bold) " bold" else "") + (if (a.italic) " italic" else "") + ", " + a.fontSize.roundToInt() + " pt"
            Kind.NOTE -> a.text.trim().ifEmpty { "(empty note)" }
            Kind.HIGHLIGHT, Kind.UNDERLINE, Kind.STRIKE -> {
                val t = wordsUnder(a)
                when {
                    t == null -> "Reading the marked text…"
                    t.isEmpty() -> "${a.rects.size} line${if (a.rects.size == 1) "" else "s"} marked"
                    else -> "“" + t.take(160) + (if (t.length > 160) "…" else "") + "”"
                }
            }
            Kind.INK -> {
                val pts = a.strokes.sumOf { it.size }
                (if (a.marker) "Highlighter stroke" else "Pen stroke") + "\n${a.strokes.size} stroke${if (a.strokes.size == 1) "" else "s"}, $pts points, ${"%.1f".format(a.width)} pt"
            }
            Kind.RECT, Kind.OVAL -> "${b.width().roundToInt()} × ${b.height().roundToInt()} pt\nline ${"%.1f".format(a.width)} pt, " + (if (a.fill != 0) "filled" else "no fill")
            Kind.LINE, Kind.ARROW -> {
                val s = a.strokes.firstOrNull()
                val len = if (s != null && s.size >= 2) hypot(s.last().x - s.first().x, s.last().y - s.first().y) else 0f
                "${len.roundToInt()} pt long, ${"%.1f".format(a.width)} pt thick"
            }
            Kind.IMAGE -> "${b.width().roundToInt()} × ${b.height().roundToInt()} pt\n${((a.image?.size ?: 0) / 1024)} KB"
            Kind.SYMBOL -> "${b.width().roundToInt()} × ${b.height().roundToInt()} pt"
            Kind.REDACT -> "Marked for permanent removal\n${a.rects.size} area${if (a.rects.size == 1) "" else "s"}"
        }
    }

    fun show() {
        for (pg in pages) {
            val list = store.list.filter { it.page == pg }
            if (list.isEmpty()) continue
            if (pages.size > 1) rows.add(Row.Head(pg, list.size))
            for (a in list) rows.add(Row.Card(a))
        }
        val total = rows.count { it is Row.Card }

        val root = LinearLayout(ctx)
        root.orientation = LinearLayout.VERTICAL
        val bg = GradientDrawable()
        bg.setColor(ui.bg)
        val r = ui.dpf(22f)
        bg.cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        root.background = bg

        val head = LinearLayout(ctx)
        head.gravity = Gravity.CENTER_VERTICAL
        head.setPadding(ui.dp(18), ui.dp(6), ui.dp(6), ui.dp(2))
        val titleCol = LinearLayout(ctx)
        titleCol.orientation = LinearLayout.VERTICAL
        val title = if (pages.size == 1) "Page ${pages[0] + 1}" else "All marks"
        titleCol.addView(ui.label(title, 18f, ui.text, true))
        titleCol.addView(ui.label("$total mark${if (total == 1) "" else "s"}", 13f, ui.sub))
        head.addView(titleCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(ui.icon(Ic.CLOSE) { dialog?.dismiss() })
        root.addView(head)

        if (rows.isEmpty()) {
            val t = ui.label("Nothing marked here yet.", 15f, ui.sub)
            t.gravity = Gravity.CENTER
            t.setPadding(ui.dp(24), ui.dp(40), ui.dp(24), ui.dp(40))
            root.addView(t)
        } else {
            val lv = ListView(ctx)
            lv.divider = null
            lv.clipToPadding = false
            lv.setPadding(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(8))
            adapter = object : BaseAdapter() {
                override fun getCount() = rows.size
                override fun getItem(i: Int) = rows[i]
                override fun getItemId(i: Int) = i.toLong()
                override fun getViewTypeCount() = 2
                override fun getItemViewType(i: Int) = if (rows[i] is Row.Head) 0 else 1
                override fun getView(i: Int, cv: View?, parent: ViewGroup?): View {
                    val row = rows[i]
                    return if (row is Row.Head) headView(row, cv) else cardView(row as Row.Card, cv)
                }
            }
            lv.adapter = adapter
            root.addView(lv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }

        val foot = LinearLayout(ctx)
        foot.gravity = Gravity.CENTER
        foot.setPadding(ui.dp(16), ui.dp(6), ui.dp(16), ui.dp(10))
        foot.addView(ui.button("Close") { dialog?.dismiss() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(foot)
        applyInsets(root)

        val d = Dialog(ctx, android.R.style.Theme_DeviceDefault_NoActionBar)
        d.setContentView(root)
        d.window?.let { w ->
            w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            w.setGravity(Gravity.BOTTOM)
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            w.setDimAmount(0.45f)
            val h = (ctx.resources.displayMetrics.heightPixels * 0.66f).toInt()
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, h)
        }
        d.setCanceledOnTouchOutside(true)
        root.requestApplyInsets()
        dialog = d
        d.show()
    }

    private fun headView(h: Row.Head, cv: View?): View {
        val t = (cv as? TextView) ?: ui.label("", 13f, ui.sub, true).also { it.setPadding(ui.dp(6), ui.dp(12), ui.dp(6), ui.dp(4)) }
        t.text = "PAGE ${h.page + 1}  ·  ${h.count}"
        return t
    }

    private fun cardView(c: Row.Card, cv: View?): View {
        val a = c.a
        val card = (cv as? LinearLayout) ?: buildCard()
        val prev = card.findViewWithTag<ImageView>("prev")
        val dot = card.findViewWithTag<View>("dot")
        val title = card.findViewWithTag<TextView>("title")
        val body = card.findViewWithTag<TextView>("body")
        val meta = card.findViewWithTag<TextView>("meta")
        val loc = card.findViewWithTag<TextView>("loc")
        dot.background = ui.rounded(MarkKinds.colorOf(a.kind), 6)
        title.text = MarkKinds.nameOf(a)
        body.text = detail(a)
        meta.text = (if (pages.size > 1) "Page ${a.page + 1} · " else "") + position(a)
        loc.setOnClickListener {
            dialog?.dismiss()
            onLocate(a)
        }
        val key = a.id + ":" + doc.gen
        prev.tag = key
        val cached = previews.get(key)
        if (cached != null) prev.setImageBitmap(cached) else {
            prev.setImageDrawable(null)
            loadPreview(a, key, prev)
        }
        return card
    }

    private fun buildCard(): LinearLayout {
        val card = LinearLayout(ctx)
        card.gravity = Gravity.CENTER_VERTICAL
        card.background = ui.rounded(ui.bar, 14, 1, ui.line)
        card.setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(10))

        val prev = ImageView(ctx)
        prev.tag = "prev"
        prev.scaleType = ImageView.ScaleType.CENTER_CROP
        prev.background = ui.rounded(0xFFF4F4F4.toInt(), 10, 1, ui.line)
        prev.clipToOutline = true
        prev.outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
        card.addView(prev, LinearLayout.LayoutParams(ui.dp(92), ui.dp(76)))

        val col = LinearLayout(ctx)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(ui.dp(12), 0, ui.dp(8), 0)
        val tr = LinearLayout(ctx)
        tr.gravity = Gravity.CENTER_VERTICAL
        val dot = View(ctx)
        dot.tag = "dot"
        tr.addView(dot, LinearLayout.LayoutParams(ui.dp(10), ui.dp(10)).also { it.rightMargin = ui.dp(6) })
        val title = ui.label("", 14f, ui.text, true)
        title.tag = "title"
        tr.addView(title)
        col.addView(tr)
        val body = ui.label("", 13f, ui.text)
        body.tag = "body"
        body.maxLines = 3
        body.ellipsize = android.text.TextUtils.TruncateAt.END
        col.addView(body)
        val meta = ui.label("", 12f, ui.sub)
        meta.tag = "meta"
        meta.maxLines = 1
        col.addView(meta)
        card.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val loc = ui.button("Locate", true) {}
        loc.tag = "loc"
        loc.setPadding(ui.dp(14), ui.dp(8), ui.dp(14), ui.dp(8))
        card.addView(loc, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val wrap = LinearLayout(ctx)
        wrap.orientation = LinearLayout.VERTICAL
        wrap.setPadding(0, ui.dp(5), 0, ui.dp(5))
        wrap.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return wrap
    }

    private fun loadPreview(a: Annot, key: String, iv: ImageView) {
        if (!loading.add(key)) return
        val g = doc.geoms.getOrNull(a.page)
        if (g == null) {
            loading.remove(key)
            return
        }
        val r = RectF(a.bounds())
        r.inset(-14f, -14f)
        if (r.width() < 110f) r.inset(-(110f - r.width()) / 2f, 0f)
        if (r.height() < 80f) r.inset(0f, -(80f - r.height()) / 2f)
        if (!r.intersect(0f, 0f, g.dispW, g.dispH)) {
            loading.remove(key)
            return
        }
        val scale = min(280f / r.width(), 220f / r.height()).coerceIn(0.2f, 4f)
        val w = max((r.width() * scale).roundToInt(), 1)
        val h = max((r.height() * scale).roundToInt(), 1)
        val ox = (r.left * scale).roundToInt()
        val oy = (r.top * scale).roundToInt()
        val page = a.page
        Bg.io.execute {
            val bmp = doc.render(page, scale, ox, oy, w, h)
            Bg.ui.post {
                loading.remove(key)
                if (bmp == null) return@post
                // Marks are drawn here, on the UI thread, because the mark painter is not thread safe.
                val cv = Canvas(bmp)
                cv.translate(-ox.toFloat(), -oy.toFloat())
                cv.scale(scale, scale)
                for (o in store.list) if (o.page == page && RectF.intersects(o.bounds(), r)) o.draw(cv)
                previews.put(key, bmp)
                if (iv.tag == key) iv.setImageBitmap(bmp)
            }
        }
    }
}
