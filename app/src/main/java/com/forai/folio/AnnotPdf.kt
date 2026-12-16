package com.forai.folio

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PointF
import android.graphics.RectF
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import android.graphics.BitmapFactory
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.blend.BlendMode
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import com.tom_roush.pdfbox.util.Matrix as PdfMatrix
import android.graphics.Color
import kotlin.math.max
import kotlin.math.min

/** Maps between the displayed page (points, top-left origin) and PDF user space (crop box, page /Rotate). */
class PageGeom(val llx: Float, val lly: Float, val w: Float, val h: Float, val rot: Int) {
    val dispW get() = if (rot % 180 == 0) w else h
    val dispH get() = if (rot % 180 == 0) h else w

    fun toUser(x: Float, y: Float): PointF = when (rot) {
        0 -> PointF(llx + x, lly + h - y)
        90 -> PointF(llx + y, lly + x)
        180 -> PointF(llx + w - x, lly + y)
        else -> PointF(llx + w - y, lly + h - x)
    }

    fun fromUser(ux: Float, uy: Float): PointF {
        val x = ux - llx
        val y = uy - lly
        return when (rot) {
            0 -> PointF(x, h - y)
            90 -> PointF(y, x)
            180 -> PointF(w - x, y)
            else -> PointF(h - y, w - x)
        }
    }

    fun userRect(r: RectF): RectF {
        val a = toUser(r.left, r.top)
        val b = toUser(r.right, r.bottom)
        return RectF(min(a.x, b.x), min(a.y, b.y), max(a.x, b.x), max(a.y, b.y))
    }

    fun dispRect(ux1: Float, uy1: Float, ux2: Float, uy2: Float): RectF {
        val a = fromUser(ux1, uy1)
        val b = fromUser(ux2, uy2)
        return RectF(min(a.x, b.x), min(a.y, b.y), max(a.x, b.x), max(a.y, b.y))
    }

    companion object {
        fun of(p: PDPage): PageGeom {
            val cb = p.cropBox
            val rot = (((p.rotation % 360) + 360) % 360) / 90 * 90
            return PageGeom(cb.lowerLeftX, cb.lowerLeftY, cb.width, cb.height, rot)
        }
    }
}

/** Reads and writes our annotations as real PDF annotations with appearance streams. */
object AnnotPdf {
    const val NM = "folio-"

    private fun pdfDate(): String {
        val f = java.text.SimpleDateFormat("yyyyMMddHHmmss", java.util.Locale.US)
        f.timeZone = java.util.TimeZone.getTimeZone("UTC")
        return "D:" + f.format(java.util.Date()) + "Z"
    }

    private fun arr(vararg f: Float): COSArray {
        val a = COSArray()
        for (v in f) a.add(COSFloat(v))
        return a
    }

    private fun nums(a: COSBase?): FloatArray {
        if (a !is COSArray) return FloatArray(0)
        return FloatArray(a.size()) { i -> (a.getObject(i) as? COSNumber)?.floatValue() ?: 0f }
    }

    private fun rgb(c: Int) = Triple(Color.red(c), Color.green(c), Color.blue(c))

    // ---------------------------------------------------------------- write

    class Added(val page: PDPage, val dict: COSDictionary)

    /** The page's raw /Annots array. We edit it in place so annotations we don't own keep their object identity. */
    private fun annotsArray(page: PDPage, create: Boolean): COSArray? {
        val po = page.cosObject
        val a = po.getDictionaryObject(COSName.ANNOTS)
        if (a is COSArray) return a
        if (!create) return null
        val n = COSArray()
        po.setItem(COSName.ANNOTS, n)
        return n
    }

    fun write(pdd: PDDocument, annots: List<Annot>): List<Added> {
        val added = ArrayList<Added>()
        val all = pdd.pages.toList()
        val n = all.size
        for (a in annots) {
            if (a.page < 0 || a.page >= n) continue
            val page = all[a.page]
            val geom = PageGeom.of(page)
            val d = try {
                build(pdd, geom, a)
            } catch (e: Exception) {
                null
            } ?: continue
            annotsArray(page, true)!!.add(d)
            added.add(Added(page, d))
        }
        return added
    }

    fun removeAdded(added: List<Added>) {
        for (x in added) {
            val arr = annotsArray(x.page, false) ?: continue
            for (i in arr.size() - 1 downTo 0) if (arr.getObject(i) === x.dict) arr.remove(i)
        }
    }

    private fun pdFont(family: Int, bold: Boolean, italic: Boolean): PDType1Font = when (family) {
        1 -> if (bold && italic) PDType1Font.TIMES_BOLD_ITALIC else if (bold) PDType1Font.TIMES_BOLD else if (italic) PDType1Font.TIMES_ITALIC else PDType1Font.TIMES_ROMAN
        2 -> if (bold && italic) PDType1Font.COURIER_BOLD_OBLIQUE else if (bold) PDType1Font.COURIER_BOLD else if (italic) PDType1Font.COURIER_OBLIQUE else PDType1Font.COURIER
        else -> if (bold && italic) PDType1Font.HELVETICA_BOLD_OBLIQUE else if (bold) PDType1Font.HELVETICA_BOLD else if (italic) PDType1Font.HELVETICA_OBLIQUE else PDType1Font.HELVETICA
    }

    private fun applyDash(cs: PDPageContentStream, a: Annot) {
        val w = max(a.width, 1f)
        when (a.dash) {
            1 -> cs.setLineDashPattern(floatArrayOf(w * 4f, w * 3f), 0f)
            2 -> {
                cs.setLineCapStyle(1)
                cs.setLineDashPattern(floatArrayOf(0f, w * 2.2f), 0f)
            }
            else -> {}
        }
    }

    private fun roundedRect(cs: PDPageContentStream, r: RectF, radius: Float) {
        val rad = min(radius, min(r.width(), r.height()) / 2)
        if (rad <= 0.1f) {
            cs.addRect(r.left, r.top, r.width(), r.height())
            return
        }
        val k = 0.5523f * rad
        cs.moveTo(r.left + rad, r.top)
        cs.lineTo(r.right - rad, r.top)
        cs.curveTo(r.right - rad + k, r.top, r.right, r.top + rad - k, r.right, r.top + rad)
        cs.lineTo(r.right, r.bottom - rad)
        cs.curveTo(r.right, r.bottom - rad + k, r.right - rad + k, r.bottom, r.right - rad, r.bottom)
        cs.lineTo(r.left + rad, r.bottom)
        cs.curveTo(r.left + rad - k, r.bottom, r.left, r.bottom - rad + k, r.left, r.bottom - rad)
        cs.lineTo(r.left, r.top + rad)
        cs.curveTo(r.left, r.top + rad - k, r.left + rad - k, r.top, r.left + rad, r.top)
        cs.closePath()
    }

    private fun ellipse(cs: PDPageContentStream, gr: RectF) {
        val k = 0.5523f
        val cx = gr.centerX()
        val cy = gr.centerY()
        val rx = gr.width() / 2
        val ry = gr.height() / 2
        cs.moveTo(cx + rx, cy)
        cs.curveTo(cx + rx, cy + k * ry, cx + k * rx, cy + ry, cx, cy + ry)
        cs.curveTo(cx - k * rx, cy + ry, cx - rx, cy + k * ry, cx - rx, cy)
        cs.curveTo(cx - rx, cy - k * ry, cx - k * rx, cy - ry, cx, cy - ry)
        cs.curveTo(cx + k * rx, cy - ry, cx + rx, cy - k * ry, cx + rx, cy)
        cs.closePath()
    }

    private fun ap(pdd: PDDocument, bbox: PDRectangle, draw: (PDPageContentStream, PDResources) -> Unit): PDAppearanceDictionary {
        val st = PDAppearanceStream(pdd)
        st.bBox = bbox
        val res = PDResources()
        st.resources = res
        val cs = PDPageContentStream(pdd, st)
        try {
            draw(cs, res)
        } finally {
            cs.close()
        }
        val ad = PDAppearanceDictionary()
        ad.setNormalAppearance(st)
        return ad
    }

    private fun gstate(alpha: Float, multiply: Boolean): PDExtendedGraphicsState {
        val gs = PDExtendedGraphicsState()
        gs.setStrokingAlphaConstant(alpha)
        gs.setNonStrokingAlphaConstant(alpha)
        if (multiply) gs.setBlendMode(BlendMode.MULTIPLY)
        return gs
    }

    private fun base(sub: String, a: Annot, r: RectF): COSDictionary {
        val d = COSDictionary()
        d.setName("Type", "Annot")
        d.setName("Subtype", sub)
        d.setItem("Rect", arr(r.left, r.top, r.right, r.bottom))
        d.setItem("C", arr(Color.red(a.color) / 255f, Color.green(a.color) / 255f, Color.blue(a.color) / 255f))
        d.setFloat("CA", a.alpha)
        d.setInt("F", 4)
        d.setString("NM", NM + a.id)
        d.setString("M", pdfDate())
        val author = if (a.author.isNotBlank()) a.author else Prefs.author
        if (author.isNotBlank()) d.setString("T", author)
        if (a.date > 0L) d.setLong("FolioDate", a.date)
        if (a.replies.isNotEmpty()) d.setString("FolioReplies", repliesToJson(a.replies).toString())
        d.setName("FolioKind", a.kind.name)
        d.setFloat("FolioW", a.width)
        d.setFloat("FolioFont", a.fontSize)
        if (a.marker) d.setBoolean("FolioMarker", true)
        if (a.hasPressure) d.setString("FolioPressure", a.pressureToJson().toString())
        d.setInt("FolioFill", a.fill)
        d.setFloat("FolioFillA", a.fillAlpha)
        d.setInt("FolioDash", a.dash)
        d.setFloat("FolioRadius", a.radius)
        d.setInt("FolioEnds", a.ends)
        d.setInt("FolioFamily", a.family)
        d.setBoolean("FolioBold", a.bold)
        d.setBoolean("FolioItalic", a.italic)
        d.setInt("FolioAlign", a.align)
        d.setInt("FolioSymbol", a.symbol)
        d.setFloat("FolioBorder", a.border)
        if (a.stamp) d.setBoolean("FolioStamp", true)
        d.setInt("FolioBorderColor", a.borderColor)
        if (a.text.isNotEmpty()) d.setString("Contents", a.text)
        val bs = COSDictionary()
        bs.setFloat("W", a.width)
        bs.setName("S", "S")
        d.setItem("BS", bs)
        return d
    }

    private fun build(pdd: PDDocument, g: PageGeom, a: Annot): COSDictionary? {
        val b = a.bounds()
        if (b.isEmpty && a.kind != Kind.INK) return null
        val ur = g.userRect(b)
        val pad = 1f
        ur.inset(-pad, -pad)
        val box = PDRectangle(ur.left, ur.top, ur.width(), ur.height())
        val (cr, cg, cb) = rgb(a.color)
        when (a.kind) {
            Kind.INK -> {
                val d = base("Ink", a, ur)
                val list = COSArray()
                for (s in a.strokes) {
                    val l = COSArray()
                    for (p in s) {
                        val u = g.toUser(p.x, p.y)
                        l.add(COSFloat(u.x))
                        l.add(COSFloat(u.y))
                    }
                    list.add(l)
                }
                d.setItem("InkList", list)
                d.setItem("AP", ap(pdd, box) { cs, _ ->
                    if (a.alpha < 1f) cs.setGraphicsStateParameters(gstate(a.alpha, a.marker))
                    cs.setStrokingColor(cr, cg, cb)
                    cs.setLineWidth(a.width)
                    cs.setLineCapStyle(if (a.marker) 2 else 1)
                    cs.setLineJoinStyle(1)
                    val variable = a.hasPressure && !a.marker && a.alpha >= 0.99f
                    for ((si, s) in a.strokes.withIndex()) {
                        if (s.isEmpty()) continue
                        if (variable && s.size > 1) {
                            // one short line per piece, each with the width of the pen pressure there
                            val pr = a.pressures[si]
                            for (i in 1 until s.size) {
                                val u0 = g.toUser(s[i - 1].x, s[i - 1].y)
                                val u1 = g.toUser(s[i].x, s[i].y)
                                cs.setLineWidth(pressureWidth(a.width, (pr[i - 1] + pr[i]) / 2))
                                cs.moveTo(u0.x, u0.y)
                                cs.lineTo(u1.x, u1.y)
                                cs.stroke()
                            }
                            continue
                        }
                        val f = g.toUser(s[0].x, s[0].y)
                        cs.moveTo(f.x, f.y)
                        if (s.size == 1) cs.lineTo(f.x + 0.01f, f.y)
                        for (i in 1 until s.size) {
                            val u = g.toUser(s[i].x, s[i].y)
                            cs.lineTo(u.x, u.y)
                        }
                        cs.stroke()
                    }
                })
                return d
            }
            Kind.HIGHLIGHT, Kind.UNDERLINE, Kind.STRIKE, Kind.REDACT -> {
                val sub = when (a.kind) {
                    Kind.HIGHLIGHT -> "Highlight"
                    Kind.UNDERLINE -> "Underline"
                    Kind.REDACT -> "Redact"
                    else -> "StrikeOut"
                }
                val d = base(sub, a, ur)
                d.setFloat("CA", if (a.kind == Kind.HIGHLIGHT) 1f else a.alpha)
                val quads = COSArray()
                for (r in a.rects) {
                    val tl = g.toUser(r.left, r.top)
                    val tr = g.toUser(r.right, r.top)
                    val bl = g.toUser(r.left, r.bottom)
                    val br = g.toUser(r.right, r.bottom)
                    for (v in floatArrayOf(tl.x, tl.y, tr.x, tr.y, bl.x, bl.y, br.x, br.y)) quads.add(COSFloat(v))
                }
                d.setItem("QuadPoints", quads)
                d.setItem("AP", ap(pdd, box) { cs, _ ->
                    if (a.kind == Kind.REDACT) {
                        val gs = PDExtendedGraphicsState()
                        gs.setNonStrokingAlphaConstant(0.28f)
                        gs.setStrokingAlphaConstant(1f)
                        cs.setGraphicsStateParameters(gs)
                        cs.setNonStrokingColor(211, 47, 47)
                        cs.setStrokingColor(211, 47, 47)
                        cs.setLineWidth(1.2f)
                        for (r in a.rects) {
                            val gr = g.userRect(r)
                            cs.addRect(gr.left, gr.top, gr.width(), gr.height())
                            cs.fillAndStroke()
                        }
                    } else if (a.kind == Kind.HIGHLIGHT) {
                        cs.setGraphicsStateParameters(gstate(1f, true))
                        cs.setNonStrokingColor(cr, cg, cb)
                        for (r in a.rects) {
                            val tl = g.toUser(r.left, r.top)
                            val tr = g.toUser(r.right, r.top)
                            val bl = g.toUser(r.left, r.bottom)
                            val br = g.toUser(r.right, r.bottom)
                            cs.moveTo(tl.x, tl.y)
                            cs.lineTo(tr.x, tr.y)
                            cs.lineTo(br.x, br.y)
                            cs.lineTo(bl.x, bl.y)
                            cs.closePath()
                            cs.fill()
                        }
                    } else {
                        cs.setStrokingColor(cr, cg, cb)
                        for (r in a.rects) {
                            cs.setLineWidth(max(0.8f, r.height() * 0.07f))
                            val y = if (a.kind == Kind.UNDERLINE) r.bottom - r.height() * 0.08f else r.centerY()
                            val p1 = g.toUser(r.left, y)
                            val p2 = g.toUser(r.right, y)
                            cs.moveTo(p1.x, p1.y)
                            cs.lineTo(p2.x, p2.y)
                            cs.stroke()
                        }
                    }
                })
                return d
            }
            Kind.RECT, Kind.OVAL -> {
                val d = base(if (a.kind == Kind.RECT) "Square" else "Circle", a, ur)
                if (a.fill != 0) d.setItem("IC", arr(Color.red(a.fill) / 255f, Color.green(a.fill) / 255f, Color.blue(a.fill) / 255f))
                val gr = g.userRect(a.rects[0])
                d.setItem("AP", ap(pdd, box) { cs, _ ->
                    val gs = PDExtendedGraphicsState()
                    gs.setStrokingAlphaConstant(a.alpha)
                    gs.setNonStrokingAlphaConstant(a.fillAlpha)
                    cs.setGraphicsStateParameters(gs)
                    val (fr, fg, fb) = rgb(a.fill)
                    cs.setNonStrokingColor(fr, fg, fb)
                    cs.setStrokingColor(cr, cg, cb)
                    cs.setLineWidth(a.width)
                    cs.setLineJoinStyle(0)
                    applyDash(cs, a)
                    if (a.kind == Kind.RECT) roundedRect(cs, gr, a.radius) else ellipse(cs, gr)
                    val doFill = a.fill != 0
                    val doStroke = a.width > 0f
                    if (doFill && doStroke) cs.fillAndStroke() else if (doFill) cs.fill() else if (doStroke) cs.stroke()
                })
                return d
            }
            Kind.LINE, Kind.ARROW -> {
                val s = a.strokes.firstOrNull() ?: return null
                if (s.size < 2) return null
                val p1 = g.toUser(s.first().x, s.first().y)
                val p2 = g.toUser(s.last().x, s.last().y)
                val d = base("Line", a, ur)
                d.setItem("L", arr(p1.x, p1.y, p2.x, p2.y))
                d.setItem("AP", ap(pdd, box) { cs, _ ->
                    if (a.alpha < 1f) cs.setGraphicsStateParameters(gstate(a.alpha, false))
                    cs.setStrokingColor(cr, cg, cb)
                    cs.setLineWidth(a.width)
                    cs.setLineCapStyle(1)
                    applyDash(cs, a)
                    cs.moveTo(p1.x, p1.y)
                    cs.lineTo(p2.x, p2.y)
                    cs.stroke()
                    cs.setLineDashPattern(floatArrayOf(), 0f)
                    val len = Annot.headLength(a.width)
                    if (a.ends >= 1) {
                        val (h1, h2) = Annot.arrowHead(PointF(p1.x, p1.y), PointF(p2.x, p2.y), len)
                        cs.moveTo(h1.x, h1.y)
                        cs.lineTo(p2.x, p2.y)
                        cs.lineTo(h2.x, h2.y)
                        cs.stroke()
                    }
                    if (a.ends >= 2) {
                        val (h1, h2) = Annot.arrowHead(PointF(p2.x, p2.y), PointF(p1.x, p1.y), len)
                        cs.moveTo(h1.x, h1.y)
                        cs.lineTo(p1.x, p1.y)
                        cs.lineTo(h2.x, h2.y)
                        cs.stroke()
                    }
                })
                return d
            }
            Kind.TEXT -> {
                val d = base("FreeText", a, ur)
                d.setString("DA", "/Helv ${a.fontSize} Tf ${cr / 255f} ${cg / 255f} ${cb / 255f} rg")
                val r = a.rects[0]
                val nat = if (a.stamp) a.stampLayout() else null
                val lines = if (nat != null) a.textLines(nat) else a.textLines()
                // a stamp is written at its natural size and stretched into its box
                val nw = if (nat != null) a.stampWidth() else 1f
                val sxs = if (nat != null) r.width() / nw else 1f
                val sys = if (nat != null) r.height() / (nat.height + 2 * Annot.PAD) else 1f
                val o = g.toUser(0f, 0f)
                val ex = g.toUser(1f, 0f)
                val ey = g.toUser(0f, -1f)
                val dx = PointF(ex.x - o.x, ex.y - o.y)
                val dy = PointF(ey.x - o.x, ey.y - o.y)
                val font = pdFont(a.family, a.bold, a.italic)
                var plain = true
                try {
                    for (l in lines) if (l.first.isNotEmpty()) font.getStringWidth(l.first)
                } catch (e: Exception) {
                    plain = false
                }
                val inner = if (nat != null) nw - 2 * Annot.PAD else r.width() - 2 * Annot.PAD
                d.setItem("AP", ap(pdd, box) { cs, res ->
                    val gr = g.userRect(r)
                    if (a.fill != 0) {
                        val gs = PDExtendedGraphicsState()
                        gs.setNonStrokingAlphaConstant(a.fillAlpha)
                        cs.setGraphicsStateParameters(gs)
                        val (fr, fg, fb) = rgb(a.fill)
                        cs.setNonStrokingColor(fr, fg, fb)
                        roundedRect(cs, gr, a.radius)
                        cs.fill()
                    }
                    if (a.border > 0f) {
                        val (br, bgc, bb) = rgb(a.borderColor)
                        cs.setStrokingColor(br, bgc, bb)
                        cs.setLineWidth(a.border)
                        val h = a.border / 2
                        roundedRect(cs, RectF(gr.left + h, gr.top + h, gr.right - h, gr.bottom - h), a.radius)
                        cs.stroke()
                    }
                    if (plain) {
                        cs.beginText()
                        cs.setFont(font, a.fontSize)
                        cs.setNonStrokingColor(cr, cg, cb)
                        for ((line, bl) in lines) {
                            if (line.isEmpty()) continue
                            val w = font.getStringWidth(line) / 1000f * a.fontSize
                            val off = when (a.align) {
                                1 -> (inner - w) / 2
                                2 -> inner - w
                                else -> 0f
                            }
                            val pt = g.toUser(r.left + (Annot.PAD + max(off, 0f)) * sxs, r.top + bl * sys)
                            cs.setTextMatrix(PdfMatrix(dx.x * sxs, dx.y * sxs, dy.x * sys, dy.y * sys, pt.x, pt.y))
                            cs.showText(line)
                        }
                        cs.endText()
                    } else {
                        val scale = 4f
                        val bw = max((r.width() * scale).toInt(), 1)
                        val bh = max((r.height() * scale).toInt(), 1)
                        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
                        val cv = Canvas(bmp)
                        cv.scale(scale, scale)
                        if (nat != null) cv.scale(sxs, sys)
                        cv.translate(Annot.PAD, Annot.PAD)
                        (nat ?: a.layout()).draw(cv)
                        val img = LosslessFactory.createFromImage(pdd, bmp)
                        val bl = g.toUser(r.left, r.bottom)
                        cs.drawImage(img, PdfMatrix(dx.x * r.width(), dx.y * r.width(), dy.x * r.height(), dy.y * r.height(), bl.x, bl.y))
                    }
                })
                return d
            }
            Kind.SYMBOL -> {
                val r = a.rects[0]
                val d = base("Stamp", a, ur)
                val w = r.width()
                val h = r.height()
                fun pt(nx: Float, ny: Float) = g.toUser(r.left + nx * w, r.top + ny * h)
                d.setItem("AP", ap(pdd, box) { cs, _ ->
                    cs.setStrokingColor(cr, cg, cb)
                    cs.setNonStrokingColor(cr, cg, cb)
                    cs.setLineWidth(a.width)
                    cs.setLineCapStyle(1)
                    cs.setLineJoinStyle(1)
                    when (a.symbol) {
                        0 -> {
                            val p1 = pt(0.16f, 0.54f)
                            val p2 = pt(0.40f, 0.80f)
                            val p3 = pt(0.86f, 0.22f)
                            cs.moveTo(p1.x, p1.y)
                            cs.lineTo(p2.x, p2.y)
                            cs.lineTo(p3.x, p3.y)
                            cs.stroke()
                        }
                        1 -> {
                            val a1 = pt(0.2f, 0.2f)
                            val a2 = pt(0.8f, 0.8f)
                            val b1 = pt(0.8f, 0.2f)
                            val b2 = pt(0.2f, 0.8f)
                            cs.moveTo(a1.x, a1.y)
                            cs.lineTo(a2.x, a2.y)
                            cs.stroke()
                            cs.moveTo(b1.x, b1.y)
                            cs.lineTo(b2.x, b2.y)
                            cs.stroke()
                        }
                        2 -> {
                            ellipse(cs, g.userRect(RectF(r.left + 0.12f * w, r.top + 0.12f * h, r.right - 0.12f * w, r.bottom - 0.12f * h)))
                            cs.fill()
                        }
                        else -> {
                            val hw = a.width / 2
                            ellipse(cs, g.userRect(RectF(r.left + hw + 0.06f * w, r.top + hw + 0.06f * h, r.right - hw - 0.06f * w, r.bottom - hw - 0.06f * h)))
                            cs.stroke()
                        }
                    }
                })
                return d
            }
            Kind.IMAGE -> {
                val bytes = a.image ?: return null
                val r = a.rects[0]
                val d = base("Stamp", a, ur)
                d.setItem("FolioData", PDStream(pdd, bytes.inputStream()))
                val isJpeg = bytes.size > 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()
                val img = if (isJpeg) JPEGFactory.createFromByteArray(pdd, bytes) else {
                    val bm = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
                    LosslessFactory.createFromImage(pdd, bm)
                }
                val o = g.toUser(0f, 0f)
                val ex = g.toUser(1f, 0f)
                val ey = g.toUser(0f, -1f)
                val dx = PointF(ex.x - o.x, ex.y - o.y)
                val dy = PointF(ey.x - o.x, ey.y - o.y)
                val bl = g.toUser(r.left, r.bottom)
                d.setItem("AP", ap(pdd, box) { cs, _ ->
                    if (a.alpha < 1f) cs.setGraphicsStateParameters(gstate(a.alpha, false))
                    cs.drawImage(img, PdfMatrix(dx.x * r.width(), dx.y * r.width(), dy.x * r.height(), dy.y * r.height(), bl.x, bl.y))
                })
                return d
            }
            Kind.NOTE -> {
                val d = base("Text", a, ur)
                d.setName("Name", "Note")
                val gr = g.userRect(a.rects[0])
                d.setItem("AP", ap(pdd, box) { cs, _ ->
                    cs.setNonStrokingColor(cr, cg, cb)
                    cs.addRect(gr.left, gr.top, gr.width(), gr.height())
                    cs.fill()
                    cs.setStrokingColor(90, 90, 90)
                    cs.setLineWidth(0.8f)
                    cs.addRect(gr.left, gr.top, gr.width(), gr.height())
                    cs.stroke()
                    for (i in 0..2) {
                        val y = gr.top + gr.height() * (0.3f + 0.2f * i)
                        cs.moveTo(gr.left + 4f, y)
                        cs.lineTo(gr.right - (if (i == 2) 9f else 4f), y)
                        cs.stroke()
                    }
                })
                return d
            }
        }
    }

    // ---------------------------------------------------------------- read

    /** Pulls our own annotations out of the document so they can be edited again, and removes them from the pages. */
    fun importAll(pdd: PDDocument): ArrayList<Annot> {
        val out = ArrayList<Annot>()
        val all = pdd.pages.toList()
        for (pi in all.indices) {
            val page = all[pi]
            val g = PageGeom.of(page)
            val arr = annotsArray(page, false) ?: continue
            val found = ArrayList<Annot>()
            for (i in arr.size() - 1 downTo 0) {
                val d = arr.getObject(i) as? COSDictionary ?: continue
                val nm = d.getString("NM")
                if (nm == null || !nm.startsWith(NM)) continue
                val a = try {
                    parse(d, pi, g, nm.substring(NM.length))
                } catch (e: Exception) {
                    null
                }
                if (a != null) {
                    found.add(a)
                    arr.remove(i)
                }
            }
            found.reverse()
            out.addAll(found)
        }
        return out
    }

    private fun parse(d: COSDictionary, pi: Int, g: PageGeom, id: String): Annot? {
        val kind = try {
            Kind.valueOf(d.getNameAsString("FolioKind") ?: return null)
        } catch (e: Exception) {
            return null
        }
        val a = Annot(pi, kind)
        a.id = id
        val c = nums(d.getDictionaryObject("C"))
        if (c.size >= 3) a.color = Color.rgb((c[0] * 255).toInt(), (c[1] * 255).toInt(), (c[2] * 255).toInt())
        a.alpha = d.getFloat("CA", 1f)
        a.width = d.getFloat("FolioW", 2f)
        a.fontSize = d.getFloat("FolioFont", 14f)
        a.marker = d.getBoolean("FolioMarker", false)
        a.fill = d.getInt("FolioFill", 0)
        a.fillAlpha = d.getFloat("FolioFillA", 1f)
        a.dash = d.getInt("FolioDash", 0)
        a.radius = d.getFloat("FolioRadius", 0f)
        a.ends = d.getInt("FolioEnds", a.ends)
        a.family = d.getInt("FolioFamily", 0)
        a.bold = d.getBoolean("FolioBold", false)
        a.italic = d.getBoolean("FolioItalic", false)
        a.align = d.getInt("FolioAlign", 0)
        a.border = d.getFloat("FolioBorder", 0f)
        a.symbol = d.getInt("FolioSymbol", 0)
        a.stamp = d.getBoolean("FolioStamp", false)
        a.borderColor = d.getInt("FolioBorderColor", Color.BLACK)
        a.text = d.getString("Contents") ?: ""
        a.author = d.getString("T") ?: ""
        a.date = d.getLong("FolioDate", 0L)
        a.replies = repliesFromJson(d.getString("FolioReplies")?.let {
            try {
                org.json.JSONArray(it)
            } catch (_: Exception) {
                null
            }
        })
        val rect = nums(d.getDictionaryObject("Rect"))
        when (kind) {
            Kind.INK -> {
                val il = d.getDictionaryObject("InkList") as? COSArray ?: return null
                for (i in 0 until il.size()) {
                    val v = nums(il.getObject(i))
                    val s = ArrayList<PointF>()
                    var j = 0
                    while (j + 1 < v.size) {
                        s.add(g.fromUser(v[j], v[j + 1]))
                        j += 2
                    }
                    a.strokes.add(s)
                }
                d.getString("FolioPressure")?.let {
                    try {
                        a.pressureFromJson(org.json.JSONArray(it))
                    } catch (_: Exception) {
                        a.pressures = ArrayList()
                    }
                }
            }
            Kind.HIGHLIGHT, Kind.UNDERLINE, Kind.STRIKE, Kind.REDACT -> {
                val q = nums(d.getDictionaryObject("QuadPoints"))
                var j = 0
                while (j + 7 < q.size) {
                    val xs = floatArrayOf(q[j], q[j + 2], q[j + 4], q[j + 6])
                    val ys = floatArrayOf(q[j + 1], q[j + 3], q[j + 5], q[j + 7])
                    a.rects.add(g.dispRect(xs.min(), ys.min(), xs.max(), ys.max()))
                    j += 8
                }
            }
            Kind.RECT, Kind.OVAL, Kind.TEXT, Kind.NOTE, Kind.IMAGE, Kind.SYMBOL -> {
                if (rect.size < 4) return null
                val r = g.dispRect(rect[0], rect[1], rect[2], rect[3])
                // Remove the padding added when writing (1pt, plus half the stroke for shapes).
                val inset = if (kind == Kind.RECT || kind == Kind.OVAL || kind == Kind.SYMBOL) 1f + a.width / 2 else 1f
                r.inset(inset, inset)
                a.rects.add(r)
                if (kind == Kind.IMAGE) {
                    val st = d.getDictionaryObject("FolioData") as? COSStream ?: return null
                    a.image = st.createInputStream().use { it.readBytes() }
                }
                if (kind == Kind.TEXT) a.fit()
            }
            Kind.LINE, Kind.ARROW -> {
                val l = nums(d.getDictionaryObject("L"))
                if (l.size < 4) return null
                a.strokes.add(arrayListOf(g.fromUser(l[0], l[1]), g.fromUser(l[2], l[3])))
            }
        }
        return a
    }

    // ---------------------------------------------------------------- flatten

    /** Burns every Folio annotation into the page content and removes the annotation objects. */
    fun flatten(pdd: PDDocument) {
        for (page in pdd.pages.toList()) {
            val arr = annotsArray(page, false) ?: continue
            val burn = ArrayList<PDAppearanceStream>()
            val remove = ArrayList<Int>()
            for (i in 0 until arr.size()) {
                val d = arr.getObject(i) as? COSDictionary ?: continue
                val nm = d.getString("NM")
                if (nm == null || !nm.startsWith(NM)) continue
                remove.add(i)
                try {
                    val s = PDAnnotation.createAnnotation(d).appearance?.normalAppearance?.appearanceStream
                    if (s != null) burn.add(s)
                } catch (_: Exception) {
                }
            }
            if (remove.isEmpty()) continue
            if (burn.isNotEmpty()) {
                val cs = PDPageContentStream(pdd, page, PDPageContentStream.AppendMode.APPEND, true, true)
                try {
                    for (s in burn) cs.drawForm(s)
                } finally {
                    cs.close()
                }
            }
            for (i in remove.reversed()) arr.remove(i)
        }
    }
}
