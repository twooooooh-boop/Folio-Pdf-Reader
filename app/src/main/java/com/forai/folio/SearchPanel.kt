package com.forai.folio

import android.app.AlertDialog
import android.content.Context
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.StyleSpan
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ListView
import android.widget.TextView

/** One line of the results list: a page header (with its match count) or a single match. */
private class ResultRow(val header: Boolean, val page: Int, val hit: Int, val count: Int)

/** Lists every match with the text around it, grouped by page. Tapping a line calls [onPick] with that match's index. */
fun showSearchResultsDialog(ctx: Context, ui: Ui, hits: List<SearchHit>, current: Int, onPick: (Int) -> Unit) {
    val rows = ArrayList<ResultRow>()
    var i = 0
    while (i < hits.size) {
        val p = hits[i].page
        var j = i
        while (j < hits.size && hits[j].page == p) j++
        rows.add(ResultRow(true, p, i, j - i))
        for (k in i until j) rows.add(ResultRow(false, p, k, 0))
        i = j
    }
    val pages = rows.count { it.header }
    val lv = ListView(ctx)
    lv.divider = null
    lv.adapter = object : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int): Any = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(position: Int) = if (rows[position].header) 0 else 1

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val r = rows[position]
            val tv = (convertView as? TextView) ?: ui.label("", 14f)
            if (r.header) {
                tv.text = "Page ${r.page + 1}  ·  ${r.count} match${if (r.count == 1) "" else "es"}"
                tv.setTextColor(ui.accent)
                tv.typeface = Typeface.DEFAULT_BOLD
                tv.textSize = 13f
                tv.setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(4))
                tv.setBackgroundColor(0)
            } else {
                val h = hits[r.hit]
                val s = SpannableString(h.snippet)
                val a = h.mStart.coerceIn(0, s.length)
                val b = h.mEnd.coerceIn(a, s.length)
                if (b > a) {
                    s.setSpan(StyleSpan(Typeface.BOLD), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    s.setSpan(BackgroundColorSpan(0x66FFD400), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                tv.text = s
                tv.setTextColor(ui.text)
                tv.typeface = Typeface.DEFAULT
                tv.textSize = 14f
                tv.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8))
                tv.setBackgroundColor(if (r.hit == current) 0x22FFD400 else 0)
            }
            return tv
        }
    }
    val dlg = AlertDialog.Builder(ctx)
        .setTitle("${hits.size} match${if (hits.size == 1) "" else "es"} on $pages page${if (pages == 1) "" else "s"}")
        .setView(lv)
        .setNegativeButton("Close", null)
        .create()
    lv.setOnItemClickListener { _, _, pos, _ ->
        onPick(rows[pos].hit)
        dlg.dismiss()
    }
    dlg.show()
    val at = rows.indexOfFirst { !it.header && it.hit == current }
    if (at > 0) lv.setSelection(at)
}
