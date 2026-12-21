package com.forai.folio

import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import java.io.File
import kotlin.math.max
import kotlin.math.min

private fun fill(ctx: Context) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

/** A scrollable form in an alert dialog. [build] adds the controls; [onOk] runs when the main button is pressed. */
fun formDialog(ctx: Context, ui: Ui, title: String, ok: String, build: (LinearLayout) -> Unit, onOk: () -> Unit) {
    val col = LinearLayout(ctx)
    col.orientation = LinearLayout.VERTICAL
    col.setPadding(ui.dp(8), ui.dp(4), ui.dp(8), ui.dp(8))
    build(col)
    val sv = ScrollView(ctx)
    sv.addView(col)
    AlertDialog.Builder(ctx).setTitle(title).setView(sv)
        .setPositiveButton(ok) { _, _ -> onOk() }
        .setNegativeButton("Cancel", null).show()
}

fun fieldRow(ctx: Context, ui: Ui, hint: String, value: String, multiline: Boolean = false): EditText {
    val et = EditText(ctx)
    et.setText(value)
    et.hint = hint
    et.setTextColor(ui.text)
    et.setHintTextColor(ui.sub)
    et.inputType = InputType.TYPE_CLASS_TEXT or (if (multiline) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0)
    return et
}

fun toggleRow(ctx: Context, ui: Ui, label: String, sub: String?, on: Boolean, onChange: (Boolean) -> Unit): LinearLayout {
    val row = LinearLayout(ctx)
    row.gravity = Gravity.CENTER_VERTICAL
    row.setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8))
    val col = LinearLayout(ctx)
    col.orientation = LinearLayout.VERTICAL
    col.addView(ui.label(label, 15f, ui.text))
    if (sub != null) col.addView(ui.label(sub, 12f, ui.sub))
    row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    val sw = Switch(ctx)
    sw.isChecked = on
    sw.setOnCheckedChangeListener { _, v -> onChange(v) }
    row.addView(sw)
    return row
}

// ------------------------------------------------------------------ settings

interface SettingsActions {
    fun themes(settings: Dialog)
    fun tour()
    fun report()
    fun backup()
}

fun settingsDialog(ctx: Context, ui: Ui, version: String, actions: SettingsActions, onChanged: () -> Unit) {
    val root = LinearLayout(ctx)
    root.orientation = LinearLayout.VERTICAL
    root.setBackgroundColor(ui.bg)
    var dialog: Dialog? = null
    val head = LinearLayout(ctx)
    head.gravity = Gravity.CENTER_VERTICAL
    head.setBackgroundColor(ui.bar)
    val t = ui.label("Settings", 18f, ui.text, true)
    t.setPadding(ui.dp(16), 0, 0, 0)
    head.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    head.addView(ui.icon(Ic.CLOSE) { dialog?.dismiss() })
    root.addView(head, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(56)))

    val col = LinearLayout(ctx)
    col.orientation = LinearLayout.VERTICAL
    col.setPadding(ui.dp(8), ui.dp(4), ui.dp(8), ui.dp(24))
    fun section(s: String) = col.addView(sectionLabel(ctx, ui, s.uppercase()))

    section("Look")
    col.addView(ui.button("Theme: " + Themes.name(Prefs.theme)) {
        dialog?.let { actions.themes(it) }
    }, fill(ctx).also { it.setMargins(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(4)) })

    section("Reading")
    col.addView(chipRow(ctx, ui, listOf("Scroll view", "Book view"), if (Prefs.viewMode == "BOOK") 1 else 0) {
        Prefs.viewMode = if (it == 1) "BOOK" else "SCROLL"
        onChanged()
    })
    col.addView(toggleRow(ctx, ui, "Two pages side by side", "Book view on a screen that is wider than tall", Prefs.spread) { Prefs.spread = it; onChanged() })
    col.addView(toggleRow(ctx, ui, "Night mode", "Inverts the pages for dark rooms", Prefs.night) { Prefs.night = it; onChanged() })
    col.addView(toggleRow(ctx, ui, "Keep the screen on", "While a document is open", Prefs.keepAwake) { Prefs.keepAwake = it; onChanged() })
    col.addView(toggleRow(ctx, ui, "Remember where I stopped", "Reopen documents on the last page", Prefs.rememberPage) { Prefs.rememberPage = it })

    section("Pen and screen")
    col.addView(toggleRow(ctx, ui, "Pen: pressure sensitive", "Stylus strokes get thicker the harder you press", Prefs.pressure) { Prefs.pressure = it })
    col.addView(toggleRow(ctx, ui, "Pen: ignore fingers", "Once a stylus is used, fingers scroll and zoom instead of drawing", Prefs.palmRejection) { Prefs.palmRejection = it })
    col.addView(toggleRow(ctx, ui, "Larger buttons", "Bigger toolbar buttons, from the next time Folio opens", Prefs.bigTargets) { Prefs.bigTargets = it })

    section("Marks")
    val author = fieldRow(ctx, ui, "Author name for comments and marks", Prefs.author)
    author.addTextChangedListener(object : TextWatcher {
        override fun afterTextChanged(e: Editable?) {
            Prefs.author = e?.toString()?.trim() ?: ""
        }

        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
    })
    col.addView(author, fill(ctx).also { it.setMargins(ui.dp(12), 0, ui.dp(12), 0) })
    col.addView(ui.label("Highlight colour", 13f, ui.sub).also { it.setPadding(ui.dp(12), ui.dp(10), 0, 0) })
    col.addView(colorRow(ctx, ui, Prefs.color("hl", 0xFFFFD600.toInt())) { Prefs.setColor("hl", it) })

    section("Signature and initials")
    col.addView(ui.button("Draw a new signature") {
        signatureDialog(ctx, ui) { UndoToast.toast(ctx, "Signature saved", UndoToast.Kind.SUCCESS) }
    }, fill(ctx).also { it.setMargins(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(4)) })
    col.addView(ui.button("Draw new initials") {
        signatureDialog(ctx, ui, "Your initials", "initials") { UndoToast.toast(ctx, "Initials saved", UndoToast.Kind.SUCCESS) }
    }, fill(ctx).also { it.setMargins(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(4)) })

    section("Backup")
    col.addView(ui.button("Backup & restore") { actions.backup() }, fill(ctx).also { it.setMargins(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(4)) })
    col.addView(ui.label(Backup.lastLabel(), 12f, ui.sub).also { it.setPadding(ui.dp(12), 0, ui.dp(12), 0) })

    section("Data on this device")
    fun action(label: String, message: String, done: String, run: () -> Unit) {
        col.addView(ui.button(label) {
            confirmClear(ctx, "$label?", message, done) {
                run()
                onChanged()
            }
        }, fill(ctx).also { it.setMargins(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(4)) })
    }
    action("Clear recent files", "The list and pins are removed. Your PDF files are not deleted.", "Recent files cleared") {
        Prefs.clearRecents()
        File(ctx.filesDir, "thumbs").deleteRecursively()
    }
    action("Clear saved signature", "You will need to draw it again.", "Signature cleared") {
        Prefs.setSignature(null)
    }
    action("Clear saved initials", "You will need to draw them again.", "Initials cleared") {
        Prefs.setSignature(null, "initials")
    }
    action("Delete unsaved-edit drafts", "Edits you have not saved will be lost for good.", "Drafts deleted") {
        File(ctx.filesDir, "drafts").deleteRecursively()
    }

    section("Help")
    for ((label, run) in listOf<Pair<String, () -> Unit>>("Quick tour" to { actions.tour() }, "Report a problem…" to { actions.report() })) {
        col.addView(ui.button(label) { run() }, fill(ctx).also { it.setMargins(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(4)) })
    }

    section("About")
    col.addView(ui.label("Folio $version", 15f, ui.text, true).also { it.setPadding(ui.dp(12), ui.dp(4), 0, 0) })
    col.addView(ui.label("Everything stays on your device. Folio has no account and no internet permission.", 13f, ui.sub).also { it.setPadding(ui.dp(12), ui.dp(2), ui.dp(12), 0) })

    val sv = ScrollView(ctx)
    sv.addView(col)
    root.addView(thumbed(ctx, ui, sv), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    applyInsets(root)
    dialog = fullScreenDialog(ctx, root)
    dialog.show()
}

// ------------------------------------------------------------------ bookmarks

fun bookmarksDialog(ctx: Context, ui: Ui, items: MutableList<Bookmark>, current: Int, onGo: (Int) -> Unit, onChanged: () -> Unit) {
    val root = LinearLayout(ctx)
    root.orientation = LinearLayout.VERTICAL
    root.setBackgroundColor(ui.bg)
    var dialog: Dialog? = null
    val head = LinearLayout(ctx)
    head.gravity = Gravity.CENTER_VERTICAL
    head.setBackgroundColor(ui.bar)
    val t = ui.label("Bookmarks", 18f, ui.text, true)
    t.setPadding(ui.dp(16), 0, 0, 0)
    head.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    head.addView(ui.icon(Ic.CLOSE) { dialog?.dismiss() })
    root.addView(head, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(56)))

    val list = ListView(ctx)
    list.divider = null
    lateinit var adapter: BaseAdapter
    val empty = ui.label("No bookmarks yet. Tap the bookmark button next to the page slider to add one.", 14f, ui.sub)
    empty.setPadding(ui.dp(24), ui.dp(32), ui.dp(24), ui.dp(16))
    adapter = object : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(i: Int) = items[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, cv: View?, parent: ViewGroup?): View {
            val b = items[i]
            val row = LinearLayout(ctx)
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(ui.dp(16), ui.dp(12), ui.dp(4), ui.dp(12))
            val ic = android.widget.ImageView(ctx)
            ic.setImageDrawable(IconDrawable(Ic.BOOKMARK, ui.accent).also { it.filled = true })
            row.addView(ic, LinearLayout.LayoutParams(ui.dp(22), ui.dp(22)).also { it.rightMargin = ui.dp(12) })
            val col = LinearLayout(ctx)
            col.orientation = LinearLayout.VERTICAL
            col.addView(ui.label(b.name, 15f, ui.text, true))
            col.addView(ui.label("Page ${b.page + 1}", 12f, ui.sub))
            row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val more = ui.icon(Ic.MORE, ui.sub, 40)
            more.setOnClickListener { v ->
                val m = RoundMenu(ctx, v)
                m.menu.add(1, 1, 0, "Rename")
                m.menu.add(2, 2, 0, "Delete")
                m.setOnMenuItemClickListener {
                    if (it.itemId == 1) textInputDialog(ctx, ui, "Rename bookmark", b.name, false) { s ->
                        if (s.isNotBlank()) {
                            b.name = s.trim()
                            onChanged()
                            adapter.notifyDataSetChanged()
                        }
                    } else {
                        items.removeAt(i)
                        onChanged()
                        empty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
                        adapter.notifyDataSetChanged()
                    }
                    true
                }
                m.show()
            }
            row.addView(more)
            return row
        }
    }
    list.adapter = adapter
    list.setOnItemClickListener { _, _, i, _ ->
        dialog?.dismiss()
        onGo(items[i].page)
    }
    empty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
    root.addView(empty)
    root.addView(thumbed(ctx, ui, list), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    applyInsets(root)
    dialog = fullScreenDialog(ctx, root)
    dialog.show()
}

// ------------------------------------------------------------------ page tools

private class InsetPreview(ctx: Context, val ui: Ui, val pw: Float, val ph: Float) : View(ctx) {
    var l = 0f
    var t = 0f
    var r = 0f
    var b = 0f
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), ui.dp(150))

    override fun onDraw(c: Canvas) {
        val s = min((width - ui.dpf(24f)) / pw, (height - ui.dpf(16f)) / ph)
        val x0 = (width - pw * s) / 2f
        val y0 = (height - ph * s) / 2f
        p.style = Paint.Style.FILL
        p.color = ui.chip
        c.drawRect(x0, y0, x0 + pw * s, y0 + ph * s, p)
        val keep = RectF(x0 + l * s, y0 + t * s, x0 + (pw - r) * s, y0 + (ph - b) * s)
        p.color = Color.WHITE
        c.drawRect(keep, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = ui.dpf(2f)
        p.color = ui.accent
        c.drawRect(keep, p)
    }
}

fun cropDialog(ctx: Context, ui: Ui, pageW: Float, pageH: Float, onApply: (allPages: Boolean, l: Float, t: Float, r: Float, b: Float) -> Unit) {
    var all = false
    val v = floatArrayOf(0f, 0f, 0f, 0f)
    val prev = InsetPreview(ctx, ui, pageW, pageH)
    formDialog(ctx, ui, "Crop pages", "Crop", { col ->
        col.addView(prev)
        val maxH = pageW * 0.45f
        val maxV = pageH * 0.45f
        fun slider(label: String, idx: Int, mx: Float) = col.addView(sliderRow(ctx, ui, label, 0f, mx, 0f, " pt") {
            v[idx] = it
            prev.l = v[0]; prev.t = v[1]; prev.r = v[2]; prev.b = v[3]
            prev.invalidate()
        })
        slider("Left", 0, maxH)
        slider("Top", 1, maxV)
        slider("Right", 2, maxH)
        slider("Bottom", 3, maxV)
        col.addView(sectionLabel(ctx, ui, "APPLY TO"))
        col.addView(chipRow(ctx, ui, listOf("This page", "All pages"), 0) { all = it == 1 })
    }) { onApply(all, v[0], v[1], v[2], v[3]) }
}

fun numbersDialog(ctx: Context, ui: Ui, onApply: (fmt: Int, pos: Int, size: Float, start: Int) -> Unit) {
    var fmt = 1
    var pos = 0
    var size = 11f
    var start = 1f
    formDialog(ctx, ui, "Page numbers", "Add numbers", { col ->
        col.addView(sectionLabel(ctx, ui, "STYLE"))
        col.addView(chipRow(ctx, ui, listOf("1", "Page 1", "1 / 9", "Page 1 of 9"), fmt) { fmt = it })
        col.addView(sectionLabel(ctx, ui, "POSITION"))
        val names = listOf("Bottom centre", "Bottom right", "Bottom left", "Top centre", "Top right", "Top left")
        val chips = ArrayList<TextView>()
        fun paint() {
            for ((i, c) in chips.withIndex()) {
                c.setTextColor(if (i == pos) Color.WHITE else ui.text)
                c.background = ui.rounded(if (i == pos) ui.accent else ui.chip, 18)
            }
        }
        for (rowStart in intArrayOf(0, 3)) {
            val row = LinearLayout(ctx)
            row.setPadding(ui.dp(8), ui.dp(2), ui.dp(8), ui.dp(2))
            for (i in rowStart until rowStart + 3) {
                val c = ui.label(names[i], 12f, ui.text, true)
                c.gravity = Gravity.CENTER
                c.setPadding(ui.dp(4), ui.dp(9), ui.dp(4), ui.dp(9))
                c.setOnClickListener {
                    pos = i
                    paint()
                }
                chips.add(c)
                row.addView(c, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).also { it.setMargins(ui.dp(3), 0, ui.dp(3), 0) })
            }
            col.addView(row)
        }
        paint()
        col.addView(sliderRow(ctx, ui, "Size", 8f, 24f, size, " pt") { size = it })
        col.addView(sliderRow(ctx, ui, "Start at", 1f, 100f, start, "") { start = it })
    }) { onApply(fmt, pos, size, start.toInt()) }
}

fun watermarkDialog(ctx: Context, ui: Ui, onApply: (text: String, size: Float, color: Int, alpha: Float, angle: Float) -> Unit) {
    var size = 72f
    var alpha = 0.2f
    var angle = 45f
    var color = 0xFFC62828.toInt()
    lateinit var text: EditText
    formDialog(ctx, ui, "Watermark", "Add watermark", { col ->
        text = fieldRow(ctx, ui, "Watermark text", "CONFIDENTIAL")
        col.addView(text, fill(ctx).also { it.setMargins(ui.dp(12), 0, ui.dp(12), 0) })
        col.addView(sliderRow(ctx, ui, "Size", 20f, 160f, size, " pt") { size = it })
        col.addView(sliderRow(ctx, ui, "Opacity", 5f, 60f, alpha * 100f, "%") { alpha = it / 100f })
        col.addView(sectionLabel(ctx, ui, "DIRECTION"))
        col.addView(chipRow(ctx, ui, listOf("Diagonal", "Straight"), 0) { angle = if (it == 0) 45f else 0f })
        col.addView(sectionLabel(ctx, ui, "COLOUR"))
        col.addView(colorRow(ctx, ui, color) { color = it })
        col.addView(ui.label("The watermark is written into every page.", 12f, ui.sub).also { it.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), 0) })
    }) { onApply(text.text.toString().ifBlank { "CONFIDENTIAL" }, size, color, alpha, angle) }
}

fun exportImagesDialog(ctx: Context, ui: Ui, onApply: (allPages: Boolean, png: Boolean, dpi: Int) -> Unit) {
    var all = false
    var png = false
    var high = false
    formDialog(ctx, ui, "Export as pictures", "Choose folder", { col ->
        col.addView(sectionLabel(ctx, ui, "PAGES"))
        col.addView(chipRow(ctx, ui, listOf("Current page", "All pages"), 0) { all = it == 1 })
        col.addView(sectionLabel(ctx, ui, "FORMAT"))
        col.addView(chipRow(ctx, ui, listOf("JPEG", "PNG"), 0) { png = it == 1 })
        col.addView(sectionLabel(ctx, ui, "RESOLUTION"))
        col.addView(chipRow(ctx, ui, listOf("Standard 150 dpi", "High 300 dpi"), 0) { high = it == 1 })
        col.addView(ui.label("Your marks are included. You pick the folder next.", 12f, ui.sub).also { it.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), 0) })
    }) { onApply(all, png, if (high) 300 else 150) }
}

fun docInfoDialog(ctx: Context, ui: Ui, info: PdfDoc.Info, onSave: (String, String, String, String) -> Unit) {
    lateinit var a: EditText
    lateinit var b: EditText
    lateinit var c: EditText
    lateinit var d: EditText
    formDialog(ctx, ui, "Document info", "Apply", { col ->
        a = fieldRow(ctx, ui, "Title", info.title)
        b = fieldRow(ctx, ui, "Author", info.author)
        c = fieldRow(ctx, ui, "Subject", info.subject)
        d = fieldRow(ctx, ui, "Keywords", info.keywords)
        for (e in listOf(a, b, c, d)) col.addView(e, fill(ctx).also { it.setMargins(ui.dp(12), 0, ui.dp(12), ui.dp(4)) })
    }) { onSave(a.text.toString(), b.text.toString(), c.text.toString(), d.text.toString()) }
}

/** A small non-cancelable progress dialog; the returned TextView can be updated from the UI thread. */
fun progressDialog(ctx: Context, ui: Ui, initial: String): Pair<AlertDialog, TextView> {
    val row = LinearLayout(ctx)
    row.gravity = Gravity.CENTER_VERTICAL
    row.setPadding(ui.dp(24), ui.dp(20), ui.dp(24), ui.dp(20))
    row.addView(android.widget.ProgressBar(ctx), LinearLayout.LayoutParams(ui.dp(36), ui.dp(36)))
    val msg = ui.label(initial, 15f)
    msg.setPadding(ui.dp(16), 0, 0, 0)
    row.addView(msg)
    val d = AlertDialog.Builder(ctx).setView(row).setCancelable(false).create()
    d.show()
    return Pair(d, msg)
}

private val tourSteps = listOf(
    "Welcome to Folio" to "Open a PDF from the home screen, or from any app with Share or Open with. Everything stays on your device.",
    "Read your way" to "The book icon beside the page slider switches between scrolling and one page at a time. Pinch or double-tap to zoom. On a wide screen, Settings can show two pages side by side, and Auto-scroll in the menu reads for you.",
    "Mark it up" to "Pen, highlighter, text, notes, stamps and signatures sit in the toolbar. The select tool moves and resizes marks. Undo covers marks and page changes alike.",
    "Find things" to "Search shows every match with the words around it, grouped by page. Match case and Whole word are under the search bar.",
    "Safe to leave" to "Tap the floppy icon to save. If Folio closes before you do, your page changes and marks are offered back next time. You can replay this tour from Settings."
)

/** A short walk through the main ideas, shown once on first launch and again from Settings. */
fun showTour(ctx: Context, step: Int = 0) {
    val last = step >= tourSteps.size - 1
    val (title, msg) = tourSteps[step]
    val b = AlertDialog.Builder(ctx)
        .setTitle("$title  (${step + 1}/${tourSteps.size})")
        .setMessage(msg)
        .setPositiveButton(if (last) "Done" else "Next") { _, _ -> if (!last) showTour(ctx, step + 1) }
    if (!last) b.setNegativeButton("Skip", null)
    b.show()
}

/** Asks before removing something, then says what was done. */
fun confirmClear(ctx: Context, title: String, message: String, done: String, run: () -> Unit) {
    AlertDialog.Builder(ctx).setTitle(title).setMessage(message)
        .setPositiveButton("Clear") { _, _ ->
            run()
            UndoToast.toast(ctx, done, UndoToast.Kind.SUCCESS)
        }
        .setNegativeButton("Cancel", null).show()
}
