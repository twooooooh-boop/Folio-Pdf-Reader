package com.forai.folio

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import com.tom_roush.pdfbox.pdmodel.common.COSObjectable
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.util.Matrix as PdfMatrix
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Operations that write straight into the pages: crop, page numbers, watermark, and picture shrinking. */
object PageTools {
    /** Display-space axes of a page expressed as user-space vectors, for placing text and pictures upright. */
    private class Axes(g: PageGeom, angleDeg: Float) {
        val o = g.toUser(0f, 0f)
        val ux: PointF
        val uy: PointF

        init {
            val a = Math.toRadians(angleDeg.toDouble())
            val du = PointF(cos(a).toFloat(), -sin(a).toFloat())
            val dup = PointF(-sin(a).toFloat(), -cos(a).toFloat())
            val u = g.toUser(du.x, du.y)
            val v = g.toUser(dup.x, dup.y)
            ux = PointF(u.x - o.x, u.y - o.y)
            uy = PointF(v.x - o.x, v.y - o.y)
        }
    }

    // ---------------------------------------------------------------- crop

    /** Insets are in points as displayed (left, top, right, bottom). */
    fun crop(pdd: PDDocument, geoms: List<PageGeom>, pages: List<Int>, l: Float, t: Float, r: Float, b: Float) {
        for (i in pages) {
            val g = geoms[i]
            val disp = RectF(l, t, g.dispW - r, g.dispH - b)
            if (disp.width() < 20f || disp.height() < 20f) throw IllegalArgumentException("Those margins leave nothing of page ${i + 1}")
            val u = g.userRect(disp)
            pdd.getPage(i).cropBox = PDRectangle(u.left, u.top, u.width(), u.height())
        }
    }

    // ---------------------------------------------------------------- page numbers

    /** fmt: 0 "N", 1 "Page N", 2 "N / M", 3 "Page N of M". pos: 0 bottom centre, 1 bottom right, 2 bottom left, 3 top centre, 4 top right, 5 top left. */
    fun numbers(pdd: PDDocument, geoms: List<PageGeom>, fmt: Int, pos: Int, size: Float, margin: Float, start: Int, color: Int) {
        val font = PDType1Font.HELVETICA
        val n = geoms.size
        for (i in 0 until n) {
            val num = start + i
            val total = start + n - 1
            val text = when (fmt) {
                1 -> "Page $num"
                2 -> "$num / $total"
                3 -> "Page $num of $total"
                else -> "$num"
            }
            val g = geoms[i]
            val w = font.getStringWidth(text) / 1000f * size
            val x = when (pos) {
                1, 4 -> g.dispW - margin - w
                2, 5 -> margin
                else -> (g.dispW - w) / 2f
            }
            val y = if (pos <= 2) g.dispH - margin else margin + size * 0.8f
            val ax = Axes(g, 0f)
            val p = g.toUser(x, y)
            val page = pdd.getPage(i)
            val cs = PDPageContentStream(pdd, page, PDPageContentStream.AppendMode.APPEND, true, true)
            try {
                cs.beginText()
                cs.setFont(font, size)
                cs.setNonStrokingColor(Color.red(color), Color.green(color), Color.blue(color))
                cs.setTextMatrix(PdfMatrix(ax.ux.x, ax.ux.y, ax.uy.x, ax.uy.y, p.x, p.y))
                cs.showText(text)
                cs.endText()
            } finally {
                cs.close()
            }
        }
    }

    // ---------------------------------------------------------------- watermark

    fun watermark(pdd: PDDocument, geoms: List<PageGeom>, pages: List<Int>, text: String, size: Float, color: Int, alpha: Float, angle: Float) {
        val font = PDType1Font.HELVETICA_BOLD
        var plain = true
        try {
            font.getStringWidth(text)
        } catch (e: Exception) {
            plain = false
        }
        // Text the standard fonts cannot draw (other scripts) is drawn as a picture instead.
        var bmp: Bitmap? = null
        var bw = 0f
        var bh = 0f
        if (!plain) {
            val scale = 3f
            val tp = Paint(Paint.ANTI_ALIAS_FLAG)
            tp.textSize = size * scale
            tp.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            tp.color = color or 0xFF000000.toInt()
            val m = tp.fontMetrics
            val w = max(tp.measureText(text), 1f)
            val h = m.descent - m.ascent
            bmp = Bitmap.createBitmap(max(w.toInt() + 8, 1), max(h.toInt() + 8, 1), Bitmap.Config.ARGB_8888)
            Canvas(bmp).drawText(text, 4f, 4f - m.ascent, tp)
            bw = bmp.width / scale
            bh = bmp.height / scale
        }
        val image: PDImageXObject? = if (bmp != null) LosslessFactory.createFromImage(pdd, bmp) else null
        val textW = if (plain) font.getStringWidth(text) / 1000f * size else bw
        val textH = if (plain) size else bh
        for (i in pages) {
            val g = geoms[i]
            val ax = Axes(g, angle)
            val a = Math.toRadians(angle.toDouble())
            val du = PointF(cos(a).toFloat(), -sin(a).toFloat())
            val dup = PointF(-sin(a).toFloat(), -cos(a).toFloat())
            val cx = g.dispW / 2f
            val cy = g.dispH / 2f
            // bottom-left corner of the text box, in display space
            val ox = cx - du.x * textW / 2f - dup.x * textH * (if (plain) 0.35f else 0.5f)
            val oy = cy - du.y * textW / 2f - dup.y * textH * (if (plain) 0.35f else 0.5f)
            val p = g.toUser(ox, oy)
            val page = pdd.getPage(i)
            val cs = PDPageContentStream(pdd, page, PDPageContentStream.AppendMode.APPEND, true, true)
            try {
                val gs = PDExtendedGraphicsState()
                gs.setNonStrokingAlphaConstant(alpha)
                gs.setStrokingAlphaConstant(alpha)
                cs.setGraphicsStateParameters(gs)
                if (plain) {
                    cs.beginText()
                    cs.setFont(font, size)
                    cs.setNonStrokingColor(Color.red(color), Color.green(color), Color.blue(color))
                    cs.setTextMatrix(PdfMatrix(ax.ux.x, ax.ux.y, ax.uy.x, ax.uy.y, p.x, p.y))
                    cs.showText(text)
                    cs.endText()
                } else if (image != null) {
                    cs.drawImage(image, PdfMatrix(ax.ux.x * bw, ax.ux.y * bw, ax.uy.x * bh, ax.uy.y * bh, p.x, p.y))
                }
            } finally {
                cs.close()
            }
        }
        bmp?.recycle()
    }

    // ---------------------------------------------------------------- shrink

    /** Re-encodes large pictures as JPEG at a smaller size. Returns how many pictures were replaced. */
    fun shrinkImages(pdd: PDDocument, maxSide: Int, quality: Float): Int {
        var replaced = 0
        val done = HashMap<COSObjectable, PDImageXObject>()
        for (page in pdd.pages) {
            val res = page.resources ?: continue
            for (name in res.xObjectNames) {
                val x = try {
                    res.getXObject(name)
                } catch (_: Exception) {
                    null
                } ?: continue
                if (x !is PDImageXObject) continue
                done[x.cosObject]?.let {
                    res.put(name, it)
                    continue
                }
                try {
                    if (x.isStencil || x.mask != null || x.softMask != null) continue
                    if (max(x.width, x.height) < 900 && x.width.toLong() * x.height < 1_500_000L) continue
                    val bmp = x.image ?: continue
                    var out = bmp
                    val longest = max(bmp.width, bmp.height)
                    if (longest > maxSide) {
                        val k = maxSide.toFloat() / longest
                        out = Bitmap.createScaledBitmap(bmp, max((bmp.width * k).toInt(), 1), max((bmp.height * k).toInt(), 1), true)
                    }
                    val ni = JPEGFactory.createFromImage(pdd, out, quality)
                    res.put(name, ni)
                    done[x.cosObject] = ni
                    replaced++
                    if (out !== bmp) out.recycle()
                    bmp.recycle()
                } catch (_: Throwable) {
                }
            }
        }
        return replaced
    }
}
