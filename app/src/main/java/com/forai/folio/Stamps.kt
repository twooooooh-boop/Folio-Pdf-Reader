package com.forai.folio

import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import java.text.DateFormat
import java.util.Date
import kotlin.math.max
import kotlin.math.min

/** Ready-made marks for forms and reviews: ticks, crosses, rubber stamps, today's date and your initials. */
object Stamps {
    /** type: 0 symbol, 1 text stamp, 2 date, 3 initials, 4 custom text */
    class Def(val id: String, val label: String, val type: Int, val symbol: Int = 0, val text: String = "", val color: Int)

    private val GREEN = 0xFF2E7D32.toInt()
    private val RED = 0xFFC62828.toInt()
    private val BLUE = 0xFF1565C0.toInt()
    private val ORANGE = 0xFFEF6C00.toInt()
    private val PURPLE = 0xFF6A1B9A.toInt()
    private val GREY = 0xFF546E7A.toInt()
    private val NAVY = 0xFF1A237E.toInt()

    val symbols = listOf(
        Def("check", "Check mark", 0, 0, "", GREEN), Def("cross", "Cross", 0, 1, "", RED),
        Def("dot", "Dot", 0, 2, "", BLUE), Def("ring", "Circle", 0, 3, "", BLUE)
    )
    val texts = listOf(
        Def("approved", "Approved", 1, text = "APPROVED", color = GREEN), Def("rejected", "Rejected", 1, text = "REJECTED", color = RED),
        Def("draft", "Draft", 1, text = "DRAFT", color = ORANGE), Def("confidential", "Confidential", 1, text = "CONFIDENTIAL", color = RED),
        Def("reviewed", "Reviewed", 1, text = "REVIEWED", color = BLUE), Def("final", "Final", 1, text = "FINAL", color = PURPLE),
        Def("paid", "Paid", 1, text = "PAID", color = GREEN), Def("void", "Void", 1, text = "VOID", color = RED),
        Def("copy", "Copy", 1, text = "COPY", color = GREY), Def("forreview", "For review", 1, text = "FOR REVIEW", color = BLUE)
    )

    fun dateText(style: Int): String = DateFormat.getDateInstance(
        when (style) {
            0 -> DateFormat.MEDIUM
            1 -> DateFormat.SHORT
            else -> DateFormat.LONG
        }
    ).format(Date())

    fun dateDef(style: Int) = Def("date$style", "Date", 2, text = dateText(style), color = NAVY)
    val initials = Def("initials", "Initials", 3, color = NAVY)
    fun custom(text: String, color: Int = RED) = Def("custom", "Custom", 4, text = text, color = color)

    private fun sizeText(a: Annot) {
        a.rects.add(RectF(0f, 0f, a.stampWidth(), 0f))
        a.fit()
    }

    /** Builds the mark centred on (cx, cy) and keeps it inside the page. Returns null if the stamp needs setting up first. */
    fun create(d: Def, page: Int, cx: Float, cy: Float, pw: Float, ph: Float, scale: Float = Prefs.stampScale): Annot? {
        val a: Annot
        when (d.type) {
            0 -> {
                a = Annot(page, Kind.SYMBOL)
                a.symbol = d.symbol
                a.color = d.color
                a.width = 2.8f * scale
                a.rects.add(RectF(0f, 0f, 24f * scale, 24f * scale))
            }
            3 -> {
                val sig = Prefs.signature("initials") ?: return null
                a = Annot(page, Kind.INK)
                a.color = NAVY
                a.width = 1.8f * scale
                for (s in sig) a.strokes.add(ArrayList(s.map { PointF(it.x * 60f * scale, it.y * 60f * scale) }))
            }
            2 -> {
                a = Annot(page, Kind.TEXT)
                a.text = d.text
                a.color = d.color
                a.fontSize = 13f * scale
                a.stamp = true
                sizeText(a)
            }
            else -> {
                a = Annot(page, Kind.TEXT)
                a.text = d.text.uppercase()
                a.color = d.color
                a.bold = true
                a.align = 1
                a.fontSize = 15f * scale
                a.stamp = true
                a.border = 2f * scale
                a.borderColor = d.color
                a.radius = 4f * scale
                sizeText(a)
            }
        }
        val b = a.bounds()
        var dx = cx - b.centerX()
        var dy = cy - b.centerY()
        if (b.left + dx < 2f) dx = 2f - b.left
        if (b.right + dx > pw - 2f) dx = pw - 2f - b.right
        if (b.top + dy < 2f) dy = 2f - b.top
        if (b.bottom + dy > ph - 2f) dy = ph - 2f - b.bottom
        a.move(dx, dy)
        return a
    }

    fun preview(d: Def): Annot? = create(d, 0, 500f, 500f, 1000f, 1000f, 1f)
}

private class StampChip(ctx: Context, val ui: Ui, val annot: Annot?, val caption: String?) : View(ctx) {
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(c: Canvas) {
        bg.color = Color.WHITE
        c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), ui.dpf(12f), ui.dpf(12f), bg)
        bg.style = Paint.Style.STROKE
        bg.color = ui.line
        bg.strokeWidth = ui.dpf(1f)
        c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), ui.dpf(12f), ui.dpf(12f), bg)
        bg.style = Paint.Style.FILL
        val a = annot
        if (a != null) {
            val b = a.bounds()
            val pad = ui.dpf(10f)
            val s = min((width - 2 * pad) / max(b.width(), 1f), (height - 2 * pad) / max(b.height(), 1f)).coerceAtMost(2.4f)
            c.save()
            c.translate(width / 2f, height / 2f)
            c.scale(s, s)
            c.translate(-b.centerX(), -b.centerY())
            a.draw(c)
            c.restore()
        } else if (caption != null) {
            tp.color = ui.sub
            tp.textSize = ui.dpf(13f)
            tp.textAlign = Paint.Align.CENTER
            c.drawText(caption, width / 2f, height / 2f + ui.dpf(4.5f), tp)
        }
    }
}

/** Bottom sheet with every stamp. [onPick] gets the chosen one; the sheet closes itself. */
fun showStampPicker(ctx: Context, ui: Ui, onPick: (Stamps.Def) -> Unit) {
    var dialog: Dialog? = null
    fun pick(d: Stamps.Def) {
        dialog?.dismiss()
        onPick(d)
    }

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
    val tcol = LinearLayout(ctx)
    tcol.orientation = LinearLayout.VERTICAL
    tcol.addView(ui.label("Stamps", 18f, ui.text, true))
    tcol.addView(ui.label("Pick one, then tap the page. Tap as many times as you need.", 12f, ui.sub))
    head.addView(tcol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    head.addView(ui.icon(Ic.CLOSE) { dialog?.dismiss() })
    root.addView(head)

    val col = LinearLayout(ctx)
    col.orientation = LinearLayout.VERTICAL
    col.setPadding(ui.dp(12), 0, ui.dp(12), ui.dp(16))

    fun chipRowOf(items: List<View>) {
        val row = LinearLayout(ctx)
        for (v in items) {
            val lp = LinearLayout.LayoutParams(0, ui.dp(62), 1f)
            lp.setMargins(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4))
            row.addView(v, lp)
        }
        col.addView(row)
    }

    fun chip(d: Stamps.Def, caption: String? = null): View {
        val v = StampChip(ctx, ui, Stamps.preview(d), caption)
        v.setOnClickListener { pick(d) }
        return v
    }

    col.addView(sectionLabel(ctx, ui, "SIZE"))
    col.addView(sliderRow(ctx, ui, "Stamp size", 40f, 300f, Prefs.stampScale * 100f, "%") { Prefs.stampScale = it / 100f })
    col.addView(ui.label("Applies to the next stamps you place. Drag the corners of a stamp to resize it afterwards.", 12f, ui.sub).also { it.setPadding(ui.dp(12), ui.dp(2), ui.dp(12), ui.dp(4)) })
    col.addView(sectionLabel(ctx, ui, "MARKS"))
    chipRowOf(Stamps.symbols.map { chip(it) })
    col.addView(sectionLabel(ctx, ui, "STAMPS"))
    for (i in Stamps.texts.indices step 2) {
        chipRowOf(listOf(chip(Stamps.texts[i]), chip(Stamps.texts[i + 1])))
    }
    col.addView(sectionLabel(ctx, ui, "DATE AND INITIALS"))
    chipRowOf(listOf(chip(Stamps.dateDef(0)), chip(Stamps.dateDef(1))))
    val hasInit = Prefs.signature("initials") != null
    val initChip = StampChip(ctx, ui, Stamps.preview(Stamps.initials), if (hasInit) null else "Draw your initials")
    initChip.setOnClickListener {
        if (hasInit) pick(Stamps.initials) else {
            dialog?.dismiss()
            signatureDialog(ctx, ui, "Your initials", "initials") { onPick(Stamps.initials) }
        }
    }
    val dateLong = chip(Stamps.dateDef(2))
    chipRowOf(listOf(dateLong, initChip))
    if (hasInit) {
        val redo = ui.button("Redraw initials") {
            dialog?.dismiss()
            signatureDialog(ctx, ui, "Your initials", "initials") { onPick(Stamps.initials) }
        }
        col.addView(redo, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.setMargins(ui.dp(4), ui.dp(6), ui.dp(4), 0) })
    }
    val custom = ui.button("Custom text stamp…") {
        dialog?.dismiss()
        textInputDialog(ctx, ui, "Stamp text", "", false, "e.g. RECEIVED") { t ->
            if (t.isNotBlank()) onPick(Stamps.custom(t.trim()))
        }
    }
    col.addView(custom, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.setMargins(ui.dp(4), ui.dp(8), ui.dp(4), 0) })

    val sv = ScrollView(ctx)
    sv.addView(col)
    root.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    applyInsets(root)

    val d = Dialog(ctx, android.R.style.Theme_DeviceDefault_NoActionBar)
    d.setContentView(root)
    d.window?.let { w ->
        w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        w.setGravity(Gravity.BOTTOM)
        w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        w.setDimAmount(0.45f)
        w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, (ctx.resources.displayMetrics.heightPixels * 0.78f).toInt())
    }
    d.setCanceledOnTouchOutside(true)
    root.requestApplyInsets()
    dialog = d
    d.show()
}
