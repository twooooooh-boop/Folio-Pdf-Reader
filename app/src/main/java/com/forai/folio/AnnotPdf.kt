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
        val n = pdd.numberOfPages
        for (a in annots) {
            if (a.page < 0 || a.page >= n) continue
            val page = pdd.getPage(a.page)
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
        d.setName("FolioKind", a.kind.name)
        d.setFloat("FolioW", a.width)
        d.setFloat("FolioFont", a.fontSize)
        if (a.marker) d.setBoolean("FolioMarker", true)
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
                    for (s in a.strokes) {
                        if (s.isEmpty()) continue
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
            Kind.HIGHLIGHT, Kind.UNDERLINE, Kind.STRIKE -> {
                val sub = when (a.kind) {
                    Kind.HIGHLIGHT -> "Highlight"
                    Kind.UNDERLINE -> "Underline"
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
                    if (a.kind == Kind.HIGHLIGHT) {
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
                val gr = g.userRect(a.rects[0])
                d.setItem("AP", ap(pdd, box) { cs, _ ->
                    if (a.alpha < 1f) cs.setGraphicsStateParameters(gstate(a.alpha, false))
                    cs.setStrokingColor(cr, cg, cb)
                    cs.setLineWidth(a.width)
                    cs.setLineJoinStyle(0)
                    if (a.kind == Kind.RECT) {
                        cs.addRect(gr.left, gr.top, gr.width(), gr.height())
                    } else {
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
                    cs.stroke()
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
                    cs.moveTo(p1.x, p1.y)
                    cs.lineTo(p2.x, p2.y)
                    cs.stroke()
                    if (a.kind == Kind.ARROW) {
                        val (h1, h2) = Annot.arrowHead(PointF(p1.x, p1.y), PointF(p2.x, p2.y))
                        cs.moveTo(h1.x, h1.y)
                        cs.lineTo(p2.x, p2.y)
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
                val lines = a.textLines()
                val o = g.toUser(0f, 0f)
                val ex = g.toUser(1f, 0f)
                val ey = g.toUser(0f, -1f)
                val dx = PointF(ex.x - o.x, ex.y - o.y)
                val dy = PointF(ey.x - o.x, ey.y - o.y)
                var plain = true
                try {
                    for (l in lines) if (l.first.isNotEmpty()) PDType1Font.HELVETICA.getStringWidth(l.first)
                } catch (e: Exception) {
                    plain = false
                }
                d.setItem("AP", ap(pdd, box) { cs, res ->
                    if (plain) {
                        cs.beginText()
                        cs.setFont(PDType1Font.HELVETICA, a.fontSize)
                        cs.setNonStrokingColor(cr, cg, cb)
                        for ((line, bl) in lines) {
                            if (line.isEmpty()) continue
                            val pt = g.toUser(r.left + 2f, r.top + bl)
                            cs.setTextMatrix(PdfMatrix(dx.x, dx.y, dy.x, dy.y, pt.x, pt.y))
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
                        cv.translate(2f, 2f)
                        a.layout().draw(cv)
                        val img = LosslessFactory.createFromImage(pdd, bmp)
                        val bl = g.toUser(r.left, r.bottom)
                        cs.drawImage(img, PdfMatrix(dx.x * r.width(), dx.y * r.width(), dy.x * r.height(), dy.y * r.height(), bl.x, bl.y))
                    }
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
        for (pi in 0 until pdd.numberOfPages) {
            val page = pdd.getPage(pi)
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
        a.text = d.getString("Contents") ?: ""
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
            }
            Kind.HIGHLIGHT, Kind.UNDERLINE, Kind.STRIKE -> {
                val q = nums(d.getDictionaryObject("QuadPoints"))
                var j = 0
                while (j + 7 < q.size) {
                    val xs = floatArrayOf(q[j], q[j + 2], q[j + 4], q[j + 6])
                    val ys = floatArrayOf(q[j + 1], q[j + 3], q[j + 5], q[j + 7])
                    a.rects.add(g.dispRect(xs.min(), ys.min(), xs.max(), ys.max()))
                    j += 8
                }
            }
            Kind.RECT, Kind.OVAL, Kind.TEXT, Kind.NOTE -> {
                if (rect.size < 4) return null
                val r = g.dispRect(rect[0], rect[1], rect[2], rect[3])
                // Remove the padding added when writing (1pt, plus half the stroke for shapes).
                val inset = if (kind == Kind.RECT || kind == Kind.OVAL) 1f + a.width / 2 else 1f
                r.inset(inset, inset)
                a.rects.add(r)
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
        for (pi in 0 until pdd.numberOfPages) {
            val page = pdd.getPage(pi)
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
