package com.forai.folio

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView

/** A rounded, theme-coloured drop-down menu with a divider between items. */
class RoundMenu(private val ctx: Context, private val anchor: View) {
    class Item(val itemId: Int, val title: String)

    class Items {
        val list = ArrayList<Item>()

        /** Same argument order as android.view.Menu; group and order are not needed here. */
        fun add(group: Int, id: Int, order: Int, title: String) {
            list.add(Item(id, title))
        }
    }

    val menu = Items()
    private var listener: (Item) -> Boolean = { false }

    fun setOnMenuItemClickListener(l: (Item) -> Boolean) {
        listener = l
    }

    fun show() {
        val ui = Ui(ctx)
        val width = ui.dp(230)
        val col = LinearLayout(ctx)
        col.orientation = LinearLayout.VERTICAL
        val popup = PopupWindow(ctx)
        for ((i, item) in menu.list.withIndex()) {
            if (i > 0) {
                val line = View(ctx)
                line.setBackgroundColor(ui.line)
                col.addView(line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(1)).also {
                    it.leftMargin = ui.dp(16)
                    it.rightMargin = ui.dp(16)
                })
            }
            val row = ui.label(item.title, 15f, ui.text)
            row.gravity = Gravity.CENTER_VERTICAL
            row.minHeight = ui.dp(48)
            row.setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(8))
            row.background = ui.ripple(ui.rounded(ui.bar, 0))
            row.setOnClickListener {
                popup.dismiss()
                listener(item)
            }
            col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val sv = ScrollView(ctx)
        sv.addView(col)
        sv.background = ui.rounded(ui.bar, 22, 1, ui.line)
        sv.outlineProvider = ViewOutlineProvider.BACKGROUND
        sv.clipToOutline = true

        sv.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        popup.contentView = sv
        popup.width = width
        popup.height = minOf(sv.measuredHeight, popup.getMaxAvailableHeight(anchor) - ui.dp(8))
        popup.setBackgroundDrawable(ui.rounded(ui.bar, 22))
        popup.elevation = ui.dpf(10f)
        popup.isFocusable = true
        popup.isOutsideTouchable = true
        popup.showAsDropDown(anchor, 0, ui.dp(4), Gravity.END)
    }
}
