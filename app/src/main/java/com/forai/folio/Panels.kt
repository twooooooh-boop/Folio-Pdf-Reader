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
import android.widget.ScrollView
import android.widget.Toast
import android.widget.TextView
import java.util.TreeSet
import kotlin.math.max
import kotlin.math.min

/** Pads [v] so its content stays clear of the system bars (apps targeting a recent SDK draw edge to edge). */
fun applyInsets(v: View, extraTop: Int = 0, extraBottom: Int = 0, includeIme: Boolean = true) {
    v.setOnApplyWindowInsetsListener { view, ins ->
        val t: Int
        val b: Int
        val l: Int
        val r: Int
        if (Build.VERSION.SDK_INT >= 30) {
            val mask = WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or (if (includeIme) WindowInsets.Type.ime() else 0)
            val i = ins.getInsets(mask)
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
    val ui = Ui(ctx)
    val d = Dialog(ctx, if (ui.dark) android.R.style.Theme_DeviceDefault_NoActionBar else android.R.style.Theme_DeviceDefault_Light_NoActionBar)
    val host = FrameLayout(ctx)
    host.addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    UndoToast.track(host)
    d.setContentView(host)
    d.window?.let { styleSystemBars(it, ui, ui.bar, ui.bar) }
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

fun colorRow(ctx: Context, ui: Ui, selected: Int, allowNone: Boolean = false, onPick: (Int) -> Unit): HorizontalScrollView {
    val sv = HorizontalScrollView(ctx)
    sv.isHorizontalScrollBarEnabled = false
    val row = LinearLayout(ctx)
    row.orientation = LinearLayout.HORIZONTAL
    row.gravity = Gravity.CENTER_VERTICAL
    row.setPadding(ui.dp(8), ui.dp(4), ui.dp(8), ui.dp(4))
    val colors = ArrayList<Int>()
    if (allowNone) colors.add(0)
    for (c in PALETTE) colors.add(c)
    val views = ArrayList<View>()
    fun style(v: View, c: Int, on: Boolean) {
        v.background = if (c == 0) ui.rounded(ui.chip, 16, if (on) 3 else 1, if (on) ui.accent else ui.line)
        else ui.rounded(c, 16, if (on) 3 else 1, if (on) ui.accent else ui.line)
    }
    for (c in colors) {
        val v: View
        if (c == 0) {
            val t = ui.label("∅", 14f, ui.sub, true)
            t.gravity = Gravity.CENTER
            v = t
        } else v = View(ctx)
        val lp = LinearLayout.LayoutParams(ui.dp(32), ui.dp(32))
        lp.setMargins(ui.dp(4), 0, ui.dp(4), 0)
        v.layoutParams = lp
        style(v, c, c == selected)
        v.setOnClickListener {
            for ((i, o) in views.withIndex()) style(o, colors[i], colors[i] == c)
            onPick(c)
        }
        views.add(v)
        row.addView(v)
    }
    sv.addView(row)
    return sv
}

fun sliderRow(ctx: Context, ui: Ui, label: String, min: Float, max: Float, value: Float, unit: String = "", onChange: (Float) -> Unit): LinearLayout {
    val row = LinearLayout(ctx)
    row.gravity = Gravity.CENTER_VERTICAL
    row.setPadding(ui.dp(8), 0, ui.dp(8), 0)
    val l = ui.label(label, 13f, ui.sub)
    row.addView(l, LinearLayout.LayoutParams(ui.dp(92), ViewGroup.LayoutParams.WRAP_CONTENT))
    val sb = android.widget.SeekBar(ctx)
    sb.max = 100
    sb.progress = (((value - min) / (max - min)) * 100).toInt().coerceIn(0, 100)
    val v = ui.label("", 13f, ui.text)
    fun fmt(x: Float) = (if (x >= 10f || unit == "%") x.toInt().toString() else String.format("%.1f", x)) + unit
    v.text = fmt(value)
    v.gravity = Gravity.END
    sb.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(s: android.widget.SeekBar, p: Int, user: Boolean) {
            val x = min + (max - min) * p / 100f
            v.text = fmt(x)
            if (user) onChange(x)
        }

        override fun onStartTrackingTouch(s: android.widget.SeekBar) {}
        override fun onStopTrackingTouch(s: android.widget.SeekBar) {}
    })
    row.addView(sb, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    row.addView(v, LinearLayout.LayoutParams(ui.dp(48), ViewGroup.LayoutParams.WRAP_CONTENT))
    return row
}

/** A row of mutually exclusive text chips. */
fun chipRow(ctx: Context, ui: Ui, options: List<String>, selected: Int, onPick: (Int) -> Unit): LinearLayout {
    val row = LinearLayout(ctx)
    row.setPadding(ui.dp(8), ui.dp(2), ui.dp(8), ui.dp(2))
    val views = ArrayList<TextView>()
    fun paint(t: TextView, on: Boolean) {
        t.setTextColor(if (on) Color.WHITE else ui.text)
        t.background = ui.rounded(if (on) ui.accent else ui.chip, 18)
    }
    for ((i, o) in options.withIndex()) {
        val t = ui.label(o, 13f, ui.text, true)
        t.gravity = Gravity.CENTER
        t.setPadding(ui.dp(14), ui.dp(8), ui.dp(14), ui.dp(8))
        val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        lp.setMargins(ui.dp(3), 0, ui.dp(3), 0)
        paint(t, i == selected)
        t.setOnClickListener {
            for ((k, v) in views.withIndex()) paint(v, k == i)
            onPick(i)
        }
        views.add(t)
        row.addView(t, lp)
    }
    return row
}

fun toggleChip(ctx: Context, ui: Ui, label: String, on: Boolean, bold: Boolean, italic: Boolean, onChange: (Boolean) -> Unit): TextView {
    var state = on
    val t = ui.label(label, 15f, ui.text, false)
    t.setTypeface(null, (if (bold) android.graphics.Typeface.BOLD else 0) or (if (italic) android.graphics.Typeface.ITALIC else 0))
    t.gravity = Gravity.CENTER
    fun paint() {
        t.setTextColor(if (state) Color.WHITE else ui.text)
        t.background = ui.rounded(if (state) ui.accent else ui.chip, 18)
    }
    paint()
    t.setOnClickListener {
        state = !state
        paint()
        onChange(state)
    }
    return t
}

fun sectionLabel(ctx: Context, ui: Ui, t: String): TextView {
    val v = ui.label(t, 12f, ui.sub, true)
    v.setPadding(ui.dp(12), ui.dp(14), ui.dp(12), ui.dp(2))
    return v
}

// ------------------------------------------------------------------ style editor for shapes, lines, pen, markup

fun styleDialog(ctx: Context, ui: Ui, a: Annot, live: () -> Unit, onClosed: () -> Unit) {
    val col = LinearLayout(ctx)
    col.orientation = LinearLayout.VERTICAL
    col.setPadding(0, 0, 0, ui.dp(8))
    fun section(t: String) = col.addView(sectionLabel(ctx, ui, t))

    val markup = a.kind == Kind.HIGHLIGHT || a.kind == Kind.UNDERLINE || a.kind == Kind.STRIKE || a.kind == Kind.NOTE
    if (a.kind != Kind.IMAGE) {
        section(if (markup) "Colour" else "Line colour")
        col.addView(colorRow(ctx, ui, a.color) { a.color = it; live() })
    }
    if (a.kind == Kind.SYMBOL) {
        section("Symbol")
        col.addView(chipRow(ctx, ui, listOf("Check", "Cross", "Dot", "Ring"), a.symbol) { a.symbol = it; live() })
    }
    if (a.kind == Kind.INK || a.isShape || a.kind == Kind.SYMBOL) {
        val lo = if (a.marker) 4f else 0.5f
        val hi = if (a.marker) 40f else 30f
        col.addView(sliderRow(ctx, ui, "Thickness", if (a.kind == Kind.RECT || a.kind == Kind.OVAL) 0f else lo, hi, a.width, " pt") { a.width = it; live() })
    }
    if (a.kind == Kind.RECT || a.kind == Kind.OVAL) {
        section("Fill")
        col.addView(colorRow(ctx, ui, a.fill, true) {
            a.fill = it
            if (it != 0 && a.fillAlpha < 0.05f) a.fillAlpha = 1f
            live()
        })
        col.addView(sliderRow(ctx, ui, "Fill opacity", 5f, 100f, a.fillAlpha * 100f, "%") { a.fillAlpha = it / 100f; live() })
    }
    if (a.kind == Kind.RECT) {
        col.addView(sliderRow(ctx, ui, "Corners", 0f, 40f, a.radius, " pt") { a.radius = it; live() })
    }
    if (a.isShape) {
        section("Line style")
        col.addView(chipRow(ctx, ui, listOf("Solid", "Dashed", "Dotted"), a.dash) { a.dash = it; live() })
    }
    if (a.kind == Kind.LINE || a.kind == Kind.ARROW) {
        section("Arrowheads")
        col.addView(chipRow(ctx, ui, listOf("None", "End", "Both"), a.ends) { a.ends = it; live() })
    }
    if (a.kind == Kind.INK || a.isShape || a.kind == Kind.IMAGE) {
        section("Opacity")
        col.addView(sliderRow(ctx, ui, "Opacity", 10f, 100f, a.alpha * 100f, "%") { a.alpha = it / 100f; live() })
    }
    val sv = ScrollView(ctx)
    sv.addView(col)
    val d = AlertDialog.Builder(ctx).setTitle("Style").setView(sv).setPositiveButton("Done", null).create()
    d.setOnDismissListener { onClosed() }
    d.show()
}

// ------------------------------------------------------------------ text box editor

private class TextPreview(ctx: Context, val ui: Ui, val a: Annot) : View(ctx) {
    private val scale = ui.density * 1.25f
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        setBackgroundColor(0)
    }

    override fun onMeasure(w: Int, h: Int) {
        a.fit()
        val ph = (a.rects[0].height() * scale + ui.dp(28)).toInt()
        setMeasuredDimension(MeasureSpec.getSize(w), ph)
    }

    override fun onDraw(c: Canvas) {
        bg.color = Color.WHITE
        c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), ui.dpf(12f), ui.dpf(12f), bg)
        c.save()
        c.translate(ui.dpf(14f), ui.dpf(14f))
        c.scale(scale, scale)
        c.translate(-a.rects[0].left, -a.rects[0].top)
        a.draw(c)
        c.restore()
    }
}

/** Full text editor: live preview, font, size, alignment, colours, background and border. [t] is edited in place. */
fun textEditorDialog(ctx: Context, ui: Ui, t: Annot, title: String, onDone: (Annot) -> Unit) {
    val root = LinearLayout(ctx)
    root.orientation = LinearLayout.VERTICAL
    root.setBackgroundColor(ui.bg)

    var dialog: Dialog? = null
    val head = LinearLayout(ctx)
    head.gravity = Gravity.CENTER_VERTICAL
    head.setBackgroundColor(ui.bar)
    head.addView(ui.button("Cancel") { dialog?.dismiss() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.leftMargin = ui.dp(8) })
    val tl = ui.label(title, 17f, ui.text, true)
    tl.gravity = Gravity.CENTER
    head.addView(tl, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    head.addView(ui.button("Done", true) {
        if (t.text.isBlank()) {
            UndoToast.toast(ctx, "Type some text first", UndoToast.Kind.INFO)
        } else {
            dialog?.dismiss()
            onDone(t)
        }
    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.rightMargin = ui.dp(8) })
    root.addView(head, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(56)))

    val col = LinearLayout(ctx)
    col.orientation = LinearLayout.VERTICAL
    col.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(24))
    val preview = TextPreview(ctx, ui, t)
    fun refresh() {
        preview.requestLayout()
        preview.invalidate()
    }
    col.addView(preview, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

    val et = EditText(ctx)
    et.setText(t.text)
    et.hint = "Type here"
    et.setTextColor(ui.text)
    et.setHintTextColor(ui.sub)
    et.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
    et.minLines = 3
    et.gravity = Gravity.TOP or Gravity.START
    et.background = ui.rounded(ui.bar, 12, 1, ui.line)
    et.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12))
    et.addTextChangedListener(object : android.text.TextWatcher {
        override fun afterTextChanged(e: android.text.Editable?) {
            t.text = e?.toString() ?: ""
            refresh()
        }

        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
    })
    col.addView(et, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.topMargin = ui.dp(12) })

    fun section(s: String) = col.addView(sectionLabel(ctx, ui, s))
    section("Font")
    col.addView(chipRow(ctx, ui, listOf("Sans", "Serif", "Mono"), t.family) { t.family = it; refresh() })
    val styleRow = LinearLayout(ctx)
    styleRow.setPadding(ui.dp(8), ui.dp(6), ui.dp(8), ui.dp(2))
    val lp = { LinearLayout.LayoutParams(ui.dp(46), ui.dp(40)).also { it.setMargins(ui.dp(3), 0, ui.dp(3), 0) } }
    styleRow.addView(toggleChip(ctx, ui, "B", t.bold, true, false) { t.bold = it; refresh() }, lp())
    styleRow.addView(toggleChip(ctx, ui, "I", t.italic, false, true) { t.italic = it; refresh() }, lp())
    val sp = View(ctx)
    styleRow.addView(sp, LinearLayout.LayoutParams(ui.dp(16), 1))
    val aligns = listOf(Ic.ALIGN_L, Ic.ALIGN_C, Ic.ALIGN_R)
    val alignViews = ArrayList<ImageView>()
    fun paintAlign() {
        for ((i, v) in alignViews.withIndex()) {
            val on = t.align == i
            ui.setTint(v, if (on) Color.WHITE else ui.text)
            v.background = ui.rounded(if (on) ui.accent else ui.chip, 18)
        }
    }
    for ((i, ic) in aligns.withIndex()) {
        val v = ui.icon(ic, ui.text, 40) {
            t.align = i
            paintAlign()
            refresh()
        }
        v.layoutParams = lp()
        alignViews.add(v)
        styleRow.addView(v)
    }
    paintAlign()
    col.addView(styleRow)
    col.addView(sliderRow(ctx, ui, "Size", 8f, 72f, t.fontSize, " pt") { t.fontSize = it; refresh() })

    section("Text colour")
    col.addView(colorRow(ctx, ui, t.color) { t.color = it; refresh() })
    section("Background")
    col.addView(colorRow(ctx, ui, t.fill, true) {
        t.fill = it
        if (it != 0 && t.fillAlpha < 0.05f) t.fillAlpha = 1f
        refresh()
    })
    col.addView(sliderRow(ctx, ui, "Opacity", 5f, 100f, t.fillAlpha * 100f, "%") { t.fillAlpha = it / 100f; refresh() })
    section("Border")
    col.addView(colorRow(ctx, ui, t.borderColor) { t.borderColor = it; refresh() })
    col.addView(sliderRow(ctx, ui, "Thickness", 0f, 6f, t.border, " pt") { t.border = if (it < 0.3f) 0f else it; refresh() })
    col.addView(sliderRow(ctx, ui, "Corners", 0f, 20f, t.radius, " pt") { t.radius = it; refresh() })

    val sv = ScrollView(ctx)
    sv.addView(col)
    root.addView(thumbed(ctx, ui, sv), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    applyInsets(root)
    dialog = fullScreenDialog(ctx, root)
    dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    dialog.show()
    if (t.text.isEmpty()) {
        et.requestFocus()
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }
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

fun signatureDialog(ctx: Context, ui: Ui, title: String = "Your signature", key: String = "sig", onSaved: () -> Unit) {
    val sv = SignView(ctx, ui)
    val box = LinearLayout(ctx)
    box.orientation = LinearLayout.VERTICAL
    box.setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0)
    val hint = ui.label("Draw with your finger. It is saved on this device and reused.", 13f, ui.sub)
    hint.setPadding(0, 0, 0, ui.dp(8))
    box.addView(hint)
    box.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(190)))
    val d = AlertDialog.Builder(ctx).setTitle(title).setView(box)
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
        Prefs.setSignature(norm, key)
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
        root.addView(thumbed(ctx, ui, lv), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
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
        root.addView(thumbed(ctx, ui, grid), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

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
