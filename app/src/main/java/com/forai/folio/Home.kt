package com.forai.folio

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.util.Calendar

/** What the home screen can ask the activity to do. */
interface HomeActions {
    fun openPdf()
    fun scan()
    fun themes()
    fun settings()
    fun menu(anchor: View)
    fun openRecent(uri: String)
    fun refresh()
}

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
private const val WHITE = -1

fun buildHomeView(ctx: Context, ui: Ui, act: HomeActions): ScrollView {
    val sv = ScrollView(ctx)
    sv.isFillViewport = true
    val col = LinearLayout(ctx)
    col.orientation = LinearLayout.VERTICAL
    col.setPadding(ui.dp(20), ui.dp(14), ui.dp(20), ui.dp(32))
    // Keeps the search box from grabbing focus, and the keyboard with it, when the screen appears.
    col.isFocusableInTouchMode = true
    sv.addView(col)

    col.addView(header(ctx, ui, act))
    col.addView(hero(ctx, ui, act), LinearLayout.LayoutParams(MATCH, WRAP).also { it.topMargin = ui.dp(18) })

    val tiles = LinearLayout(ctx)
    tile(ctx, ui, tiles, Ic.SCAN, "Scan") { act.scan() }
    tile(ctx, ui, tiles, Ic.PALETTE, "Themes") { act.themes() }
    tile(ctx, ui, tiles, Ic.SETTINGS, "Settings") { act.settings() }
    col.addView(tiles, LinearLayout.LayoutParams(MATCH, WRAP).also { it.topMargin = ui.dp(12) })

    val all = Prefs.recents()
    if (all.isEmpty()) {
        col.addView(emptyCard(ctx, ui), LinearLayout.LayoutParams(MATCH, WRAP).also { it.topMargin = ui.dp(24) })
        return sv
    }

    // continue where you left off
    val last = all.maxByOrNull { it.time } ?: all[0]
    col.addView(sectionTitle(ctx, ui, "Continue reading"))
    col.addView(continueCard(ctx, ui, act, last))

    val head = LinearLayout(ctx)
    head.gravity = Gravity.CENTER_VERTICAL
    // baseline alignment would push the small buttons down over the search box
    head.isBaselineAligned = false
    head.setPadding(0, ui.dp(22), 0, ui.dp(12))
    head.addView(ui.label("Recent files", 17f, ui.text, true), LinearLayout.LayoutParams(0, WRAP, 1f))
    val layoutBtn = pill(ctx, ui, if (Prefs.homeGrid) "List" else "Grid")
    head.addView(layoutBtn)
    val clear = pill(ctx, ui, "Clear all")
    clear.setOnClickListener {
        confirmClear(ctx, "Clear recent files?", "The list and pins are removed. Your PDF files are not deleted.", "Recent files cleared") {
            Prefs.clearRecents()
            File(ctx.filesDir, "thumbs").deleteRecursively()
            act.refresh()
        }
    }
    head.addView(clear, LinearLayout.LayoutParams(WRAP, WRAP).also { it.leftMargin = ui.dp(8) })
    col.addView(head)

    var search: EditText? = null
    val items = LinearLayout(ctx)
    items.orientation = LinearLayout.VERTICAL

    fun fill() {
        items.removeAllViews()
        val q = search?.text?.toString()?.trim().orEmpty()
        val shown = Prefs.recents()
            .filter { q.isEmpty() || it.name.contains(q, ignoreCase = true) }
            .sortedByDescending { Prefs.isPinned(it.uri) }
        if (shown.isEmpty()) {
            val none = ui.label("No file name matches \"$q\"", 14f, ui.sub)
            none.gravity = Gravity.CENTER
            none.setPadding(0, ui.dp(24), 0, ui.dp(24))
            items.addView(none)
            return
        }
        if (Prefs.homeGrid) {
            var row: LinearLayout? = null
            for ((i, r) in shown.withIndex()) {
                if (i % 2 == 0) {
                    row = LinearLayout(ctx)
                    row.isBaselineAligned = false
                    items.addView(row)
                }
                row?.addView(gridCard(ctx, ui, act, r), LinearLayout.LayoutParams(0, WRAP, 1f).also {
                    it.setMargins(if (i % 2 == 0) 0 else ui.dp(5), 0, if (i % 2 == 0) ui.dp(5) else 0, ui.dp(10))
                })
            }
            // keeps a lone last card at half width
            if (shown.size % 2 == 1) row?.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f).also { it.leftMargin = ui.dp(5) })
        } else {
            for (r in shown) {
                items.addView(listRow(ctx, ui, act, r), LinearLayout.LayoutParams(MATCH, WRAP).also { it.bottomMargin = ui.dp(10) })
            }
        }
    }

    if (all.size > 3) {
        val box = EditText(ctx)
        box.hint = "Search recent files"
        box.setSingleLine(true)
        box.textSize = 14f
        box.setTextColor(ui.text)
        box.setHintTextColor(ui.sub)
        box.background = ui.rounded(ui.bar, 24, 1, ui.line)
        box.setPadding(ui.dp(18), ui.dp(11), ui.dp(18), ui.dp(11))
        box.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(e: Editable?) = fill()
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        search = box
        col.addView(box, LinearLayout.LayoutParams(MATCH, WRAP).also { it.bottomMargin = ui.dp(12) })
    }

    layoutBtn.setOnClickListener {
        Prefs.homeGrid = !Prefs.homeGrid
        layoutBtn.text = if (Prefs.homeGrid) "List" else "Grid"
        fill()
    }
    fill()
    col.addView(items)
    return sv
}

private fun gradient(ui: Ui, radius: Int): GradientDrawable {
    val g = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(ui.accent, ui.accent2))
    g.cornerRadius = ui.dpf(radius.toFloat())
    return g
}

private fun card(ui: Ui) = ui.rounded(ui.bar, 18, 1, ui.line)

/** Pinned files get an accent-tinted card with an accent edge. */
private fun fileCard(ui: Ui, r: Recent) =
    if (Prefs.isPinned(r.uri)) ui.rounded(mix(ui.bar, ui.accent, if (ui.dark) 0.28f else 0.14f), 18, 2, ui.accent) else card(ui)

private fun mix(a: Int, b: Int, t: Float): Int {
    fun ch(shift: Int) = (((a shr shift) and 0xFF) * (1 - t) + ((b shr shift) and 0xFF) * t).toInt() shl shift
    return (0xFF shl 24) or ch(16) or ch(8) or ch(0)
}

private fun header(ctx: Context, ui: Ui, act: HomeActions): View {
    val row = LinearLayout(ctx)
    row.gravity = Gravity.CENTER_VERTICAL
    val col = LinearLayout(ctx)
    col.orientation = LinearLayout.VERTICAL
    val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    val hello = if (hour < 5) "Good night" else if (hour < 12) "Good morning" else if (hour < 17) "Good afternoon" else "Good evening"
    col.addView(ui.label(hello, 13f, ui.sub))
    col.addView(ui.label("Folio", 32f, ui.text, true))
    row.addView(col, LinearLayout.LayoutParams(0, WRAP, 1f))
    val more = ui.icon(Ic.MORE)
    more.background = ui.ripple(ui.rounded(ui.bar, 22, 1, ui.line))
    more.setOnClickListener { act.menu(more) }
    row.addView(more)
    return row
}

private fun hero(ctx: Context, ui: Ui, act: HomeActions): View {
    val row = LinearLayout(ctx)
    row.gravity = Gravity.CENTER_VERTICAL
    row.background = ui.ripple(gradient(ui, 24))
    row.elevation = ui.dpf(4f)
    row.outlineProvider = ViewOutlineProvider.BACKGROUND
    row.setPadding(ui.dp(20), ui.dp(22), ui.dp(16), ui.dp(22))
    val col = LinearLayout(ctx)
    col.orientation = LinearLayout.VERTICAL
    col.addView(ui.label("Open a PDF", 22f, WHITE, true))
    col.addView(ui.label("Read, mark up and sign. It all stays on your device.", 13f, 0xE6FFFFFF.toInt()).also {
        it.setPadding(0, ui.dp(4), ui.dp(8), 0)
    })
    row.addView(col, LinearLayout.LayoutParams(0, WRAP, 1f))
    val ic = ImageView(ctx)
    ic.setImageDrawable(IconDrawable(Ic.OPEN, WHITE))
    ic.setPadding(ui.dp(13), ui.dp(13), ui.dp(13), ui.dp(13))
    ic.background = ui.rounded(0x33FFFFFF, 28)
    row.addView(ic, LinearLayout.LayoutParams(ui.dp(56), ui.dp(56)))
    row.contentDescription = "Open a PDF"
    row.setOnClickListener { act.openPdf() }
    return row
}

private fun tile(ctx: Context, ui: Ui, parent: LinearLayout, icon: Ic, name: String, onClick: () -> Unit) {
    val col = LinearLayout(ctx)
    col.orientation = LinearLayout.VERTICAL
    col.gravity = Gravity.CENTER_HORIZONTAL
    col.background = ui.ripple(card(ui))
    col.setPadding(ui.dp(6), ui.dp(14), ui.dp(6), ui.dp(12))
    val ic = ImageView(ctx)
    ic.setImageDrawable(IconDrawable(icon, ui.accent))
    col.addView(ic, LinearLayout.LayoutParams(ui.dp(26), ui.dp(26)))
    col.addView(ui.label(name, 13f, ui.text, true).also { it.setPadding(0, ui.dp(6), 0, 0) })
    col.setOnClickListener { onClick() }
    val first = parent.childCount == 0
    parent.addView(col, LinearLayout.LayoutParams(0, WRAP, 1f).also { it.leftMargin = if (first) 0 else ui.dp(10) })
}

private fun sectionTitle(ctx: Context, ui: Ui, t: String): TextView {
    val v = ui.label(t, 17f, ui.text, true)
    v.setPadding(0, ui.dp(26), 0, ui.dp(10))
    return v
}

private fun pill(ctx: Context, ui: Ui, t: String): TextView {
    val v = ui.label(t, 12f, ui.accent, true)
    v.setPadding(ui.dp(14), ui.dp(7), ui.dp(14), ui.dp(7))
    v.background = ui.ripple(ui.rounded(ui.bar, 18, 1, ui.line))
    return v
}

private fun thumb(ctx: Context, ui: Ui, r: Recent): ImageView {
    val v = ImageView(ctx)
    v.scaleType = ImageView.ScaleType.CENTER_CROP
    v.background = ui.rounded(ui.chip, 10, 1, ui.line)
    v.clipToOutline = true
    v.outlineProvider = ViewOutlineProvider.BACKGROUND
    val f = File(ctx.filesDir, "thumbs/" + r.uri.hashCode() + ".jpg")
    if (f.exists()) {
        try {
            v.setImageBitmap(BitmapFactory.decodeFile(f.path))
        } catch (_: Throwable) {
        }
    }
    return v
}

private fun meta(r: Recent): String {
    val ago = DateUtils.getRelativeTimeSpanString(r.time, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
    val pages = if (r.pages > 0) "${r.pages} page${if (r.pages == 1) "" else "s"} · " else ""
    return (if (Prefs.isPinned(r.uri)) "★ " else "") + pages + ago
}

private fun nameLabel(ui: Ui, name: String, lines: Int): TextView {
    val t = ui.label(name, 14f, ui.text, true)
    t.maxLines = lines
    t.ellipsize = if (lines == 1) android.text.TextUtils.TruncateAt.MIDDLE else android.text.TextUtils.TruncateAt.END
    return t
}

private fun moreButton(ctx: Context, ui: Ui, act: HomeActions, r: Recent): ImageView {
    val more = ui.icon(Ic.MORE, ui.sub, 40)
    more.setOnClickListener {
        val pinned = Prefs.isPinned(r.uri)
        val m = RoundMenu(ctx, more)
        m.menu.add(1, 1, 0, "Open")
        m.menu.add(2, 2, 0, if (pinned) "Unpin" else "Pin to top")
        m.menu.add(3, 3, 0, "Remove from recent")
        m.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> act.openRecent(r.uri)
                2 -> {
                    Prefs.setPinned(r.uri, !pinned)
                    act.refresh()
                }
                3 -> confirmClear(ctx, "Remove from recent?", "${r.name}\n\nThe file itself is not deleted.", "Removed from recent") {
                    Prefs.removeRecent(r.uri)
                    act.refresh()
                }
            }
            true
        }
        m.show()
    }
    return more
}

private fun continueCard(ctx: Context, ui: Ui, act: HomeActions, r: Recent): View {
    val row = LinearLayout(ctx)
    row.gravity = Gravity.CENTER_VERTICAL
    row.background = ui.ripple(ui.rounded(ui.bar, 20, 2, ui.accent))
    row.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12))
    row.addView(thumb(ctx, ui, r), LinearLayout.LayoutParams(ui.dp(64), ui.dp(86)).also { it.rightMargin = ui.dp(14) })
    val col = LinearLayout(ctx)
    col.orientation = LinearLayout.VERTICAL
    col.addView(nameLabel(ui, r.name, 2))
    val page = Prefs.lastPage(r.uri) + 1
    val where = if (Prefs.rememberPage && r.pages > 0) "Page ${page.coerceAtMost(r.pages)} of ${r.pages}" else meta(r)
    col.addView(ui.label(where, 12f, ui.sub).also { it.setPadding(0, ui.dp(4), 0, 0) })
    if (Prefs.rememberPage && r.pages > 0) {
        // reading progress
        val bar = LinearLayout(ctx)
        bar.background = ui.rounded(ui.chip, 3)
        bar.weightSum = r.pages.toFloat()
        val done = View(ctx)
        done.background = gradient(ui, 3)
        bar.addView(done, LinearLayout.LayoutParams(0, MATCH, page.coerceAtMost(r.pages).toFloat()))
        col.addView(bar, LinearLayout.LayoutParams(MATCH, ui.dp(6)).also { it.topMargin = ui.dp(10) })
    }
    row.addView(col, LinearLayout.LayoutParams(0, WRAP, 1f))
    row.setOnClickListener { act.openRecent(r.uri) }
    return row
}

private fun listRow(ctx: Context, ui: Ui, act: HomeActions, r: Recent): View {
    val row = LinearLayout(ctx)
    row.gravity = Gravity.CENTER_VERTICAL
    row.background = ui.ripple(fileCard(ui, r))
    row.setPadding(ui.dp(10), ui.dp(10), ui.dp(4), ui.dp(10))
    row.addView(thumb(ctx, ui, r), LinearLayout.LayoutParams(ui.dp(46), ui.dp(60)).also { it.rightMargin = ui.dp(12) })
    val col = LinearLayout(ctx)
    col.orientation = LinearLayout.VERTICAL
    col.addView(nameLabel(ui, r.name, 1))
    col.addView(ui.label(meta(r), 12f, ui.sub).also { it.setPadding(0, ui.dp(3), 0, 0) })
    row.addView(col, LinearLayout.LayoutParams(0, WRAP, 1f))
    row.addView(moreButton(ctx, ui, act, r))
    row.setOnClickListener { act.openRecent(r.uri) }
    return row
}

private fun gridCard(ctx: Context, ui: Ui, act: HomeActions, r: Recent): View {
    val col = LinearLayout(ctx)
    col.orientation = LinearLayout.VERTICAL
    col.background = ui.ripple(fileCard(ui, r))
    col.setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(4))
    col.addView(thumb(ctx, ui, r), LinearLayout.LayoutParams(MATCH, ui.dp(150)))
    col.addView(nameLabel(ui, r.name, 1).also { it.setPadding(ui.dp(2), ui.dp(8), 0, 0) })
    val row = LinearLayout(ctx)
    row.gravity = Gravity.CENTER_VERTICAL
    val info = ui.label(meta(r), 11f, ui.sub)
    info.maxLines = 1
    info.ellipsize = android.text.TextUtils.TruncateAt.END
    info.setPadding(ui.dp(2), 0, 0, 0)
    row.addView(info, LinearLayout.LayoutParams(0, WRAP, 1f))
    row.addView(moreButton(ctx, ui, act, r))
    col.addView(row)
    col.setOnClickListener { act.openRecent(r.uri) }
    return col
}

private fun emptyCard(ctx: Context, ui: Ui): View {
    val col = LinearLayout(ctx)
    col.orientation = LinearLayout.VERTICAL
    col.gravity = Gravity.CENTER_HORIZONTAL
    col.background = card(ui)
    col.setPadding(ui.dp(24), ui.dp(28), ui.dp(24), ui.dp(28))
    val ic = ImageView(ctx)
    ic.setImageDrawable(IconDrawable(Ic.BOOK, ui.accent))
    col.addView(ic, LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)))
    col.addView(ui.label("No recent files yet", 16f, ui.text, true).also { it.setPadding(0, ui.dp(12), 0, 0) })
    col.addView(ui.label("Files you open will show up here.", 13f, ui.sub).also {
        it.gravity = Gravity.CENTER
        it.setPadding(0, ui.dp(4), 0, 0)
    })
    return col
}
