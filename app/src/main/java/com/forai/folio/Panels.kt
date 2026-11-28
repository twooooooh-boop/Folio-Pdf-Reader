package com.forai.folio

import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Typeface
import android.os.Build
import android.text.InputType
import android.util.LruCache
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import java.util.TreeSet
import kotlin.math.max
import kotlin.math.min

/** Pads [v] so its content stays clear of the system bars (apps targeting a recent SDK draw edge to edge). */
fun applyInsets(v: View, extraTop: Int = 0, extraBottom: Int = 0) {
    v.setOnApplyWindowInsetsListener { view, ins ->
        val t: Int
        val b: Int
        val l: Int
        val r: Int
        if (Build.VERSION.SDK_INT >= 30) {
            val i = ins.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            t = i.top; b = i.bottom; l = i.left; r = i.right
        } else {
            @Suppress("DEPRECATION")
            t = ins.systemWindowInsetTop
            @Suppress("DEPRECATION")
            b = ins.systemWindowInsetBottom
            @Suppress("DEPRECATION")
            l = ins.systemWindowInsetLeft
            @Suppress("DEPRECATION")
            r = ins.systemWindowInsetRight
        }
        view.setPadding(l, t + extraTop, r, b + extraBottom)
        ins
    }
}

fun fullScreenDialog(ctx: Context, content: View): Dialog {
    val d = Dialog(ctx, android.R.style.Theme_DeviceDefault_NoActionBar)
    d.setContentView(content)
    d.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    content.requestApplyInsets()
    return d
}

fun busyDialog(ctx: Context, ui: Ui, msg: String): AlertDialog {
    val row = LinearLayout(ctx)
    row.orientation = LinearLayout.HORIZONTAL
    row.gravity = Gravity.CENTER_VERTICAL
    row.setPadding(ui.dp(24), ui.dp(20), ui.dp(24), ui.dp(20))
    row.addView(ProgressBar(ctx), LinearLayout.LayoutParams(ui.dp(36), ui.dp(36)))
    val t = ui.label(msg, 15f)
    t.setPadding(ui.dp(16), 0, 0, 0)
    row.addView(t)
    val d = AlertDialog.Builder(ctx).setView(row).setCancelable(false).create()
    d.show()
    return d
}

fun textInputDialog(ctx: Context, ui: Ui, title: String, initial: String, multiline: Boolean, hint: String = "", password: Boolean = false, onOk: (String) -> Unit) {
    val et = EditText(ctx)
    et.setText(initial)
    et.hint = hint
    et.setTextColor(ui.text)
    et.setHintTextColor(ui.sub)
    if (password) {
        et.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    } else if (multiline) {
        et.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        et.minLines = 3
        et.gravity = Gravity.TOP or Gravity.START
    } else {
        et.inputType = InputType.TYPE_CLASS_TEXT
        et.setSingleLine(true)
    }
    val box = FrameLayout(ctx)
    box.setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0)
    box.addView(et, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    val d = AlertDialog.Builder(ctx).setTitle(title).setView(box)
        .setPositiveButton("OK") { _, _ -> onOk(et.text.toString()) }
        .setNegativeButton("Cancel", null).create()
    d.show()
    et.requestFocus()
    et.setSelection(et.text.length)
    d.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
}

val PALETTE = intArrayOf(
    0xFF000000.toInt(), 0xFFE53935.toInt(), 0xFFFB8C00.toInt(), 0xFFFFD600.toInt(), 0xFF43A047.toInt(),
    0xFF1E88E5.toInt(), 0xFF3949AB.toInt(), 0xFF8E24AA.toInt(), 0xFF6D4C41.toInt(), 0xFFFFFFFF.toInt()
)

fun colorRow(ctx: Context, ui: Ui, selected: Int, onPick: (Int) -> Unit): HorizontalScrollView {
    val sv = HorizontalScrollView(ctx)
    sv.isHorizontalScrollBarEnabled = false
    val row = LinearLayout(ctx)
    row.orientation = LinearLayout.HORIZONTAL
    row.setPadding(ui.dp(8), ui.dp(4), ui.dp(8), ui.dp(4))
    val views = ArrayList<View>()
    fun style(v: View, c: Int, on: Boolean) {
        v.background = ui.rounded(c, 16, if (on) 3 else 1, if (on) ui.accent else ui.line)
    }
    for (c in PALETTE) {
        val v = View(ctx)
        val lp = LinearLayout.LayoutParams(ui.dp(32), ui.dp(32))
        lp.setMargins(ui.dp(4), 0, ui.dp(4), 0)
        v.layoutParams = lp
        style(v, c, c == selected)
        v.setOnClickListener {
            for ((i, o) in views.withIndex()) style(o, PALETTE[i], PALETTE[i] == c)
            onPick(c)
        }
        views.add(v)
        row.addView(v)
    }
    sv.addView(row)
    return sv
}

// ------------------------------------------------------------------ signature

private class SignView(ctx: Context, val ui: Ui) : View(ctx) {
    val strokes = ArrayList<ArrayList<PointF>>()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        background = ui.rounded(Color.WHITE, 8, 1, ui.line)
    }

    override fun onDraw(c: Canvas) {
        p.style = Paint.Style.STROKE
        p.color = 0xFFCCCCCC.toInt()
        p.strokeWidth = ui.dpf(1f)
        c.drawLine(ui.dpf(16f), height * 0.72f, width - ui.dpf(16f), height * 0.72f, p)
        p.color = 0xFF1A237E.toInt()
        p.strokeWidth = ui.dpf(3f)
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND
        for (s in strokes) {
            for (i in 1 until s.size) c.drawLine(s[i - 1].x, s[i - 1].y, s[i].x, s[i].y, p)
            if (s.size == 1) c.drawPoint(s[0].x, s[0].y, p)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        parent?.requestDisallowInterceptTouchEvent(true)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> strokes.add(arrayListOf(PointF(e.x, e.y)))
            MotionEvent.ACTION_MOVE -> {
                val s = strokes.lastOrNull() ?: return true
                for (k in 0 until e.historySize) s.add(PointF(e.getHistoricalX(k), e.getHistoricalY(k)))
                s.add(PointF(e.x, e.y))
            }
        }
        invalidate()
        return true
    }
}

fun signatureDialog(ctx: Context, ui: Ui, onSaved: () -> Unit) {
    val sv = SignView(ctx, ui)
    val box = LinearLayout(ctx)
    box.orientation = LinearLayout.VERTICAL
    box.setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0)
    val hint = ui.label("Sign with your finger. It is saved on this device and reused.", 13f, ui.sub)
    hint.setPadding(0, 0, 0, ui.dp(8))
    box.addView(hint)
    box.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(190)))
    val d = AlertDialog.Builder(ctx).setTitle("Your signature").setView(box)
        .setPositiveButton("Save", null)
        .setNeutralButton("Clear", null)
        .setNegativeButton("Cancel", null).create()
    d.show()
    d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
        sv.strokes.clear()
        sv.invalidate()
    }
    d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val strokes = sv.strokes.filter { it.isNotEmpty() }
        if (strokes.isEmpty()) return@setOnClickListener
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        for (s in strokes) for (p in s) {
            minX = min(minX, p.x)
            minY = min(minY, p.y)
            maxX = max(maxX, p.x)
        }
        val scale = 1f / max(maxX - minX, 1f)
        val norm = strokes.map { s -> s.map { PointF((it.x - minX) * scale, (it.y - minY) * scale) } }
        Prefs.setSignature(norm)
        d.dismiss()
        onSaved()
    }
}

// ------------------------------------------------------------------ outline

fun outlineDialog(ctx: Context, ui: Ui, items: List<OutlineEntry>, onPick: (Int) -> Unit) {
    val root = LinearLayout(ctx)
    root.orientation = LinearLayout.VERTICAL
    root.setBackgroundColor(ui.bg)
    val head = LinearLayout(ctx)
    head.gravity = Gravity.CENTER_VERTICAL
    head.setBackgroundColor(ui.bar)
    val title = ui.label("Contents", 18f, ui.text, true)
    title.setPadding(ui.dp(16), 0, 0, 0)
    head.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    root.addView(head, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(56)))
    var dialog: Dialog? = null
    head.addView(ui.icon(Ic.CLOSE) { dialog?.dismiss() })
    if (items.isEmpty()) {
        val t = ui.label("This document has no table of contents.", 15f, ui.sub)
        t.gravity = Gravity.CENTER
        t.setPadding(ui.dp(24), ui.dp(48), ui.dp(24), 0)
        root.addView(t)
    } else {
        val lv = ListView(ctx)
        lv.divider = null
        lv.adapter = object : BaseAdapter() {
            override fun getCount() = items.size
            override fun getItem(i: Int) = items[i]
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, cv: View?, parent: ViewGroup?): View {
                val e = items[i]
                val row = LinearLayout(ctx)
                row.gravity = Gravity.CENTER_VERTICAL
                row.setPadding(ui.dp(16 + e.depth * 18), ui.dp(12), ui.dp(16), ui.dp(12))
                val t = ui.label(e.title.ifBlank { "(untitled)" }, 15f, ui.text, e.depth == 0)
                row.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                if (e.page >= 0) row.addView(ui.label((e.page + 1).toString(), 13f, ui.sub))
                return row
            }
        }
        lv.setOnItemClickListener { _, _, i, _ ->
            if (items[i].page >= 0) {
                dialog?.dismiss()
                onPick(items[i].page)
            }
        }
        root.addView(lv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    }
    applyInsets(root)
    dialog = fullScreenDialog(ctx, root)
    dialog.show()
}

// ------------------------------------------------------------------ pages panel

interface PageOps {
    fun goTo(p: Int)
    fun rotate(pages: List<Int>)
    fun delete(pages: List<Int>)
    fun move(from: Int, to: Int)
    fun insertBlank(at: Int)
    fun extract(pages: List<Int>)
    fun merge()
}

class PagesPanel(private val ctx: Context, private val ui: Ui, private val doc: PdfDoc, private val ops: PageOps) {
    private val selected = TreeSet<Int>()
    private val thumbs = object : LruCache<String, Bitmap>(24 shl 20) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val loading = HashSet<String>()
    private lateinit var dialog: Dialog
    private lateinit var grid: GridView
    private lateinit var title: TextView
    private lateinit var actions: LinearLayout
    private lateinit var selActions: LinearLayout
    private val adapter = object : BaseAdapter() {
        override fun getCount() = doc.pageCount
        override fun getItem(i: Int) = i
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, cv: View?, parent: ViewGroup?): View {
            val cell = (cv as? FrameLayout) ?: FrameLayout(ctx).also { f ->
                f.setPadding(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(6))
                val img = ImageView(ctx)
                img.scaleType = ImageView.ScaleType.FIT_CENTER
                img.tag = "img"
                f.addView(img, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(150)))
                val n = ui.label("", 12f, Color.WHITE, true)
                n.tag = "num"
                n.setPadding(ui.dp(8), ui.dp(2), ui.dp(8), ui.dp(2))
                f.addView(n, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).also { it.bottomMargin = ui.dp(4) })
            }
            val img = cell.findViewWithTag<ImageView>("img")
            val num = cell.findViewWithTag<TextView>("num")
            num.text = (i + 1).toString()
            val on = selected.contains(i)
            num.background = ui.rounded(if (on) ui.accent else 0xAA000000.toInt(), 10)
            cell.background = if (on) ui.rounded(0x333D7BFF, 8, 2, ui.accent) else null
            val key = "${doc.gen}:$i"
            img.tag = "img"
            val cached = thumbs.get(key)
            if (cached != null) img.setImageBitmap(cached) else {
                img.setImageDrawable(null)
                loadThumb(i, key, img)
            }
            return cell
        }
    }

    private fun loadThumb(i: Int, key: String, img: ImageView) {
        if (!loading.add(key)) return
        Bg.io.execute {
            val g = doc.geoms.getOrNull(i) ?: return@execute
            val w = 260
            val sc = w / g.dispW
            val h = max((g.dispH * sc).toInt(), 1)
            val bmp = doc.render(i, sc, 0, 0, w, h)
            Bg.ui.post {
                loading.remove(key)
                if (bmp != null) {
                    thumbs.put(key, bmp)
                    if (::grid.isInitialized) adapter.notifyDataSetChanged()
                }
            }
        }
    }

    fun show() {
        val root = LinearLayout(ctx)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(ui.bg)

        val head = LinearLayout(ctx)
        head.gravity = Gravity.CENTER_VERTICAL
        head.setBackgroundColor(ui.bar)
        title = ui.label("", 18f, ui.text, true)
        title.setPadding(ui.dp(16), 0, 0, 0)
        head.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(ui.icon(Ic.CLOSE) { dialog.dismiss() })
        root.addView(head, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(56)))

        grid = GridView(ctx)
        grid.numColumns = GridView.AUTO_FIT
        grid.columnWidth = ui.dp(104)
        grid.stretchMode = GridView.STRETCH_COLUMN_WIDTH
        grid.adapter = adapter
        grid.setOnItemClickListener { _, _, i, _ ->
            if (selected.isEmpty()) {
                dialog.dismiss()
                ops.goTo(i)
            } else toggle(i)
        }
        grid.setOnItemLongClickListener { _, _, i, _ ->
            toggle(i)
            true
        }
        root.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val bottom = LinearLayout(ctx)
        bottom.orientation = LinearLayout.VERTICAL
        bottom.setBackgroundColor(ui.bar)
        actions = LinearLayout(ctx)
        actions.gravity = Gravity.CENTER
        actions.setPadding(ui.dp(8), ui.dp(6), ui.dp(8), ui.dp(6))
        selActions = LinearLayout(ctx)
        selActions.gravity = Gravity.CENTER
        selActions.setPadding(ui.dp(8), ui.dp(6), ui.dp(8), ui.dp(6))
        bottom.addView(selActions)
        bottom.addView(actions)
        root.addView(bottom)
        rebuildActions()

        applyInsets(root)
        dialog = fullScreenDialog(ctx, root)
        dialog.show()
        refreshTitle()
    }

    private fun toggle(i: Int) {
        if (!selected.add(i)) selected.remove(i)
        rebuildActions()
        adapter.notifyDataSetChanged()
        refreshTitle()
    }

    private fun refreshTitle() {
        title.text = if (selected.isEmpty()) "Pages (${doc.pageCount})  ·  hold a page to select" else "${selected.size} selected"
    }

    private fun act(parent: LinearLayout, ic: Ic, label: String, on: () -> Unit) {
        val col = LinearLayout(ctx)
        col.orientation = LinearLayout.VERTICAL
        col.gravity = Gravity.CENTER
        col.background = ui.ripple(null)
        col.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4))
        val iv = ImageView(ctx)
        iv.setImageDrawable(IconDrawable(ic, ui.text))
        col.addView(iv, LinearLayout.LayoutParams(ui.dp(26), ui.dp(26)))
        col.addView(ui.label(label, 11f, ui.sub))
        col.setOnClickListener { on() }
        parent.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun rebuildActions() {
        selActions.removeAllViews()
        actions.removeAllViews()
        if (selected.isNotEmpty()) {
            val list = selected.toList()
            act(selActions, Ic.ROTATE, "Rotate") { ops.rotate(list) }
            act(selActions, Ic.TRASH, "Delete") { ops.delete(list) }
            act(selActions, Ic.EXTRACT, "Extract") { ops.extract(list) }
            if (list.size == 1) {
                act(selActions, Ic.UP, "Earlier") { if (list[0] > 0) ops.move(list[0], list[0] - 1) }
                act(selActions, Ic.DOWN, "Later") { if (list[0] < doc.pageCount - 1) ops.move(list[0], list[0] + 1) }
            }
            act(selActions, Ic.CLOSE, "Clear") {
                selected.clear()
                rebuildActions()
                adapter.notifyDataSetChanged()
                refreshTitle()
            }
        }
        val after = if (selected.size == 1) selected.first() + 1 else doc.pageCount
        act(actions, Ic.PLUS, "Blank page") { ops.insertBlank(after) }
        act(actions, Ic.OPEN, "Add PDF") { ops.merge() }
    }

    /** Called by the activity once an operation finished and the document has a new page list. */
    fun reload(newSelection: List<Int> = emptyList()) {
        selected.clear()
        selected.addAll(newSelection.filter { it in 0 until doc.pageCount })
        if (::grid.isInitialized) {
            rebuildActions()
            adapter.notifyDataSetChanged()
            refreshTitle()
        }
    }

    fun dismiss() {
        if (::dialog.isInitialized) dialog.dismiss()
    }
}
