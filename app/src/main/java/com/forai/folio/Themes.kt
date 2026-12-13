package com.forai.folio

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsetsController
import android.widget.LinearLayout
import android.widget.ScrollView

class Palette(
    val id: String, val name: String, val dark: Boolean,
    val bg: Int, val bg2: Int, val bar: Int, val text: Int, val sub: Int,
    val accent: Int, val accent2: Int, val line: Int, val chip: Int
)

object Themes {
    private fun p(id: String, name: String, dark: Boolean, vararg c: Long) = Palette(
        id, name, dark, c[0].toInt(), c[1].toInt(), c[2].toInt(), c[3].toInt(), c[4].toInt(),
        c[5].toInt(), c[6].toInt(), c[7].toInt(), c[8].toInt()
    )

    // Colour order: bg, bg2, bar, text, sub, accent, accent2, line, chip
    val all = listOf(
        p("light", "Daylight", false, 0xFFF4F6FB, 0xFFE4E9F5, 0xFFFFFFFF, 0xFF1B1E26, 0xFF5F6675, 0xFF3D6BFF, 0xFF8A4DFF, 0xFFD8DCE4, 0xFFF0F2F6),
        p("dark", "Midnight", true, 0xFF15171C, 0xFF1A1D28, 0xFF1E2128, 0xFFE8EAF0, 0xFF9AA1B0, 0xFF3D7BFF, 0xFF7A4DFF, 0xFF2D313B, 0xFF2A2E38),
        p("amoled", "Pure black", true, 0xFF000000, 0xFF000000, 0xFF0B0B0D, 0xFFF0F0F2, 0xFF93959C, 0xFF2F6FED, 0xFF00897B, 0xFF222327, 0xFF17181C),
        p("ocean", "Ocean", true, 0xFF06202E, 0xFF0A3346, 0xFF0B2A3A, 0xFFE3F4FA, 0xFF8FB7C7, 0xFF0891B2, 0xFF2563EB, 0xFF1C4A5E, 0xFF12394C),
        p("forest", "Forest", true, 0xFF0F1C15, 0xFF18301F, 0xFF16271D, 0xFFE6F2E9, 0xFF98B5A1, 0xFF2E9E5B, 0xFF5C8A1E, 0xFF2A4434, 0xFF213A2B),
        p("sunset", "Sunset", true, 0xFF22121C, 0xFF3A1A1F, 0xFF2C1822, 0xFFFBEAE6, 0xFFC7A09C, 0xFFE8590C, 0xFFD6336C, 0xFF4B2A35, 0xFF3D2230),
        p("dracula", "Dracula", true, 0xFF22212C, 0xFF2B2940, 0xFF2D2B3A, 0xFFF8F8F2, 0xFFA9A8C0, 0xFF8B5CF6, 0xFFDB2777, 0xFF454358, 0xFF3A3849),
        p("nord", "Nord", true, 0xFF2E3440, 0xFF3B4252, 0xFF353C4A, 0xFFECEFF4, 0xFFB0B9C9, 0xFF5E81AC, 0xFF4C8C8A, 0xFF4C566A, 0xFF434C5E),
        p("rose", "Rose", false, 0xFFFFF2F5, 0xFFFFE0E9, 0xFFFFFBFC, 0xFF35151F, 0xFF87606C, 0xFFD6336C, 0xFF9C36B5, 0xFFF2CDD8, 0xFFFFE8EE),
        p("lavender", "Lavender", false, 0xFFF5F2FF, 0xFFE8E0FF, 0xFFFCFBFF, 0xFF221A3A, 0xFF6B6288, 0xFF7048E8, 0xFFAE3EC9, 0xFFDAD1F5, 0xFFEEE9FF),
        p("sepia", "Sepia", false, 0xFFF4ECD8, 0xFFEADDBF, 0xFFFBF5E6, 0xFF3E2F1C, 0xFF7C6A50, 0xFF9C5B22, 0xFF8A3B12, 0xFFDCCBA4, 0xFFEFE3C6),
        p("mint", "Mint", false, 0xFFEDFAF5, 0xFFD6F2E8, 0xFFFAFFFD, 0xFF0F2E24, 0xFF52756A, 0xFF0C8F72, 0xFF1C7ED6, 0xFFC2E5D9, 0xFFE0F5EE)
    )

    fun resolve(id: String, night: Boolean): Palette =
        all.firstOrNull { it.id == id } ?: all[if (night) 1 else 0]

    fun name(id: String) = all.firstOrNull { it.id == id }?.name ?: "Follow system"
}

/** Sets the Android theme behind dialogs, menus and switches so it matches the chosen palette. */
fun applyActivityTheme(a: Activity, ui: Ui) {
    a.setTheme(if (ui.dark) R.style.Theme_Folio_Dark else R.style.Theme_Folio_Light)
}

@Suppress("DEPRECATION")
fun styleSystemBars(w: Window, ui: Ui, top: Int, bottom: Int) {
    w.decorView // make sure the window has its decor before asking for the insets controller
    w.statusBarColor = top
    w.navigationBarColor = bottom
    if (Build.VERSION.SDK_INT >= 30) {
        val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        w.insetsController?.setSystemBarsAppearance(if (ui.dark) 0 else mask, mask)
    } else {
        val mask = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        val old = w.decorView.systemUiVisibility
        w.decorView.systemUiVisibility = if (ui.dark) old and mask.inv() else old or mask
    }
}

/** Home screen background: a soft gradient, two colour glows and a few faint paper sheets. */
class Backdrop(private val ui: Ui) : Drawable() {
    private val base = Paint()
    private val glowA = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowB = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sheet = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onBoundsChange(b: android.graphics.Rect) {
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        if (w <= 0f || h <= 0f) return
        base.shader = LinearGradient(0f, 0f, 0f, h, ui.bg, ui.bg2, Shader.TileMode.CLAMP)
        glowA.shader = glow(w * 0.95f, h * 0.06f, w * 0.85f, ui.accent)
        glowB.shader = glow(0f, h * 0.72f, w * 0.9f, ui.accent2)
    }

    private fun glow(x: Float, y: Float, r: Float, color: Int): Shader {
        val rgb = color and 0x00FFFFFF
        val a = if (ui.dark) 0x52 else 0x38
        return RadialGradient(x, y, r, (a shl 24) or rgb, rgb, Shader.TileMode.CLAMP)
    }

    override fun draw(c: Canvas) {
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        c.drawRect(0f, 0f, w, h, base)
        c.drawRect(0f, 0f, w, h, glowA)
        c.drawRect(0f, 0f, w, h, glowB)
        sheet.style = Paint.Style.STROKE
        sheet.strokeWidth = ui.dpf(1.5f)
        sheet.color = (ui.accent and 0x00FFFFFF) or 0x24000000
        paper(c, w - ui.dpf(70f), ui.dpf(110f), 14f)
        paper(c, w - ui.dpf(20f), ui.dpf(150f), 28f)
        paper(c, ui.dpf(30f), h - ui.dpf(90f), -18f)
    }

    private fun paper(c: Canvas, x: Float, y: Float, angle: Float) {
        c.save()
        c.translate(x, y)
        c.rotate(angle)
        val hw = ui.dpf(44f)
        val hh = ui.dpf(58f)
        c.drawRoundRect(RectF(-hw, -hh, hw, hh), ui.dpf(10f), ui.dpf(10f), sheet)
        for (i in 0 until 4) {
            val ly = -hh + ui.dpf(26f) + i * ui.dpf(18f)
            c.drawLine(-hw + ui.dpf(16f), ly, hw - ui.dpf(if (i == 3) 36f else 16f), ly, sheet)
        }
        c.restore()
    }

    override fun setAlpha(a: Int) {}

    override fun setColorFilter(f: ColorFilter?) {}

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.OPAQUE
}

/** Grid of theme previews. Picking one saves it and calls [onPicked]. */
fun themeDialog(ctx: Context, ui: Ui, onPicked: () -> Unit) {
    val root = LinearLayout(ctx)
    root.orientation = LinearLayout.VERTICAL
    root.setBackgroundColor(ui.bg)
    var dialog: Dialog? = null
    val head = LinearLayout(ctx)
    head.gravity = Gravity.CENTER_VERTICAL
    head.setBackgroundColor(ui.bar)
    val t = ui.label("Themes", 18f, ui.text, true)
    t.setPadding(ui.dp(16), 0, 0, 0)
    head.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    head.addView(ui.icon(Ic.CLOSE) { dialog?.dismiss() })
    root.addView(head, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(56)))

    val col = LinearLayout(ctx)
    col.orientation = LinearLayout.VERTICAL
    col.setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(24))

    fun pick(id: String) {
        Prefs.theme = id
        dialog?.dismiss()
        onPicked()
    }

    val auto = ui.button("Follow system" + if (Prefs.theme == "system") "  ✓" else "", Prefs.theme == "system") { pick("system") }
    col.addView(auto, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).also {
        it.setMargins(ui.dp(6), ui.dp(4), ui.dp(6), ui.dp(8))
    })

    var row: LinearLayout? = null
    for ((i, th) in Themes.all.withIndex()) {
        if (i % 2 == 0) {
            row = LinearLayout(ctx)
            col.addView(row)
        }
        val on = Prefs.theme == th.id
        val card = LinearLayout(ctx)
        card.orientation = LinearLayout.VERTICAL
        card.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12))
        card.background = ui.ripple(ui.rounded(th.bg, 18, if (on) 3 else 1, if (on) th.accent else ui.line))
        val strip = View(ctx)
        strip.background = ui.rounded(th.bar, 8, 1, th.line)
        card.addView(strip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(22)))
        val dots = LinearLayout(ctx)
        dots.setPadding(0, ui.dp(10), 0, ui.dp(10))
        for (color in intArrayOf(th.accent, th.accent2, th.chip)) {
            val d = View(ctx)
            d.background = ui.rounded(color, 12, 1, th.line)
            dots.addView(d, LinearLayout.LayoutParams(ui.dp(22), ui.dp(22)).also { it.rightMargin = ui.dp(8) })
        }
        card.addView(dots)
        card.addView(ui.label(th.name + if (on) "  ✓" else "", 14f, th.text, true))
        card.setOnClickListener { pick(th.id) }
        row?.addView(card, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).also {
            it.setMargins(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(6))
        })
    }

    val sv = ScrollView(ctx)
    sv.addView(col)
    root.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    applyInsets(root)
    dialog = fullScreenDialog(ctx, root)
    dialog.show()
}
