package com.forai.folio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ExifInterface
import android.net.Uri
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDDocumentInformation
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** One scanned page: the photo on disk plus how it is cropped and cleaned up. */
class ScanPage(var file: File) {
    /** Corners TL, TR, BR, BL as fractions of the photo. */
    var quad = floatArrayOf(0.05f, 0.05f, 0.95f, 0.05f, 0.95f, 0.95f, 0.05f, 0.95f)
    var filter = 1          // 0 original, 1 auto, 2 grey, 3 black & white
    var bright = 0f         // -0.4 .. 0.4
    var contrast = 1f       // 0.6 .. 1.8
    var detected = false

    fun key() = "${file.name}:${file.lastModified()}:${quad.joinToString(",") { "%.3f".format(it) }}:$filter:${"%.2f".format(bright)}:${"%.2f".format(contrast)}"

    fun toJson(): JSONObject {
        val q = JSONArray()
        for (v in quad) q.put(v.toDouble())
        return JSONObject().put("file", file.name).put("quad", q).put("filter", filter)
            .put("bright", bright.toDouble()).put("contrast", contrast.toDouble()).put("detected", detected)
    }

    companion object {
        fun fromJson(dir: File, o: JSONObject): ScanPage? {
            val f = File(dir, o.getString("file"))
            if (!f.exists()) return null
            val p = ScanPage(f)
            val q = o.getJSONArray("quad")
            if (q.length() == 8) p.quad = FloatArray(8) { q.getDouble(it).toFloat() }
            p.filter = o.optInt("filter", 1)
            p.bright = o.optDouble("bright", 0.0).toFloat()
            p.contrast = o.optDouble("contrast", 1.0).toFloat()
            p.detected = o.optBoolean("detected", false)
            return p
        }
    }
}

object ScanProc {
    // ---------------------------------------------------------------- loading

    fun decode(file: File, maxSide: Int): Bitmap? {
        val o = BitmapFactory.Options()
        o.inJustDecodeBounds = true
        BitmapFactory.decodeFile(file.path, o)
        if (o.outWidth <= 0) return null
        var s = 1
        while (max(o.outWidth, o.outHeight) / (s * 2) >= maxSide) s *= 2
        val o2 = BitmapFactory.Options()
        o2.inSampleSize = s
        val b = BitmapFactory.decodeFile(file.path, o2) ?: return null
        val longest = max(b.width, b.height)
        if (longest <= maxSide) return b
        val k = maxSide.toFloat() / longest
        val r = Bitmap.createScaledBitmap(b, max((b.width * k).roundToInt(), 1), max((b.height * k).roundToInt(), 1), true)
        if (r !== b) b.recycle()
        return r
    }

    /** Reads a photo, fixes its orientation, limits its size and stores it as a JPEG. */
    fun importStream(open: () -> InputStream?, dest: File, maxSide: Int = 3200): Boolean {
        val bounds = BitmapFactory.Options()
        bounds.inJustDecodeBounds = true
        open()?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0) return false
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        val o = BitmapFactory.Options()
        o.inSampleSize = sample
        var bmp = open()?.use { BitmapFactory.decodeStream(it, null, o) } ?: return false
        val orient = try {
            open()?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
        val deg = when (orient) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        val longest = max(bmp.width, bmp.height)
        val sc = if (longest > maxSide) maxSide.toFloat() / longest else 1f
        if (deg != 0f || sc != 1f) {
            val m = Matrix()
            m.postScale(sc, sc)
            m.postRotate(deg)
            val r = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            if (r !== bmp) bmp.recycle()
            bmp = r
        }
        FileOutputStream(dest).use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        bmp.recycle()
        return true
    }

    fun importUri(ctx: Context, uri: Uri, dest: File) = importStream({ ctx.contentResolver.openInputStream(uri) }, dest)
    fun importFile(src: File, dest: File) = importStream({ FileInputStream(src) }, dest)

    /** Turns the stored photo a quarter turn and returns the matching corner positions. */
    fun rotate(page: ScanPage, cw: Boolean) {
        val b = BitmapFactory.decodeFile(page.file.path) ?: return
        val m = Matrix()
        m.postRotate(if (cw) 90f else -90f)
        val r = Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
        FileOutputStream(page.file).use { r.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        b.recycle()
        r.recycle()
        val q = page.quad
        val f = FloatArray(8)
        for (i in 0 until 4) {
            val x = q[i * 2]
            val y = q[i * 2 + 1]
            if (cw) {
                f[i * 2] = 1f - y
                f[i * 2 + 1] = x
            } else {
                f[i * 2] = y
                f[i * 2 + 1] = 1f - x
            }
        }
        val order = if (cw) intArrayOf(3, 0, 1, 2) else intArrayOf(1, 2, 3, 0)
        val out = FloatArray(8)
        for ((k, src) in order.withIndex()) {
            out[k * 2] = f[src * 2]
            out[k * 2 + 1] = f[src * 2 + 1]
        }
        page.quad = out
        page.file.setLastModified(System.currentTimeMillis())
    }

    // ---------------------------------------------------------------- finding the page edges

    private class Comp(var area: Int = 0, var sides: Int = 0) {
        val pts = IntArray(8)
    }

    /**
     * Looks for the sheet of paper: separates light from dark with Otsu's threshold, takes the largest blob of
     * either kind and uses its four extreme corners. Returns null when nothing page-shaped is found.
     */
    fun detect(src: Bitmap): FloatArray? {
        val scale = 360f / max(src.width, src.height)
        val w = max((src.width * scale).roundToInt(), 8)
        val h = max((src.height * scale).roundToInt(), 8)
        val small = Bitmap.createScaledBitmap(src, w, h, true)
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        if (small !== src) small.recycle()
        val g = IntArray(w * h) { (Color.red(px[it]) * 299 + Color.green(px[it]) * 587 + Color.blue(px[it]) * 114) / 1000 }
        val b = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0
            var n = 0
            for (dy in -1..1) {
                val yy = y + dy
                if (yy < 0 || yy >= h) continue
                for (dx in -1..1) {
                    val xx = x + dx
                    if (xx < 0 || xx >= w) continue
                    s += g[yy * w + xx]
                    n++
                }
            }
            b[y * w + x] = s / n
        }
        val hist = IntArray(256)
        for (v in b) hist[v]++
        var sum = 0f
        for (i in 0..255) sum += i * hist[i]
        var sumB = 0f
        var wB = 0
        var best = 0f
        var thr = 128
        val total = w * h
        for (t in 0..255) {
            wB += hist[t]
            if (wB == 0) continue
            val wF = total - wB
            if (wF == 0) break
            sumB += t * hist[t]
            val mB = sumB / wB
            val mF = (sum - sumB) / wF
            val between = wB.toFloat() * wF * (mB - mF) * (mB - mF)
            if (between > best) {
                best = between
                thr = t
            }
        }

        var bestQuad: FloatArray? = null
        var bestScore = 0f
        for (light in booleanArrayOf(true, false)) {
            val c = largest(b, w, h, thr, light) ?: continue
            val f = c.area.toFloat() / total
            if (f < 0.10f || f > 0.93f) continue
            val score = f * (if (c.sides >= 3 && f > 0.5f) 0.3f else 1f)
            if (score <= bestScore) continue
            val p = c.pts
            val q = floatArrayOf(
                (p[0] + 0.5f) / w, (p[1] + 0.5f) / h, (p[2] + 0.5f) / w, (p[3] + 0.5f) / h,
                (p[4] + 0.5f) / w, (p[5] + 0.5f) / h, (p[6] + 0.5f) / w, (p[7] + 0.5f) / h
            )
            if (!plausible(q)) continue
            bestScore = score
            bestQuad = q
        }
        return bestQuad
    }

    private fun plausible(q: FloatArray): Boolean {
        var area = 0f
        for (i in 0 until 4) {
            val j = (i + 1) % 4
            area += q[i * 2] * q[j * 2 + 1] - q[j * 2] * q[i * 2 + 1]
            if (hypot(q[j * 2] - q[i * 2], q[j * 2 + 1] - q[i * 2 + 1]) < 0.1f) return false
        }
        return kotlin.math.abs(area) / 2f >= 0.08f
    }

    private fun largest(v: IntArray, w: Int, h: Int, thr: Int, light: Boolean): Comp? {
        val seen = BooleanArray(w * h)
        val stack = IntArray(w * h)
        var best: Comp? = null
        for (start in 0 until w * h) {
            if (seen[start]) continue
            val on = if (light) v[start] > thr else v[start] <= thr
            if (!on) continue
            val c = Comp()
            var sp = 0
            stack[sp++] = start
            seen[start] = true
            var minS = Int.MAX_VALUE
            var maxS = Int.MIN_VALUE
            var minD = Int.MAX_VALUE
            var maxD = Int.MIN_VALUE
            var touch = 0
            while (sp > 0) {
                val i = stack[--sp]
                val x = i % w
                val y = i / w
                c.area++
                val s = x + y
                val d = x - y
                if (s < minS) { minS = s; c.pts[0] = x; c.pts[1] = y }
                if (d > maxD) { maxD = d; c.pts[2] = x; c.pts[3] = y }
                if (s > maxS) { maxS = s; c.pts[4] = x; c.pts[5] = y }
                if (d < minD) { minD = d; c.pts[6] = x; c.pts[7] = y }
                if (x == 0) touch = touch or 1
                if (x == w - 1) touch = touch or 2
                if (y == 0) touch = touch or 4
                if (y == h - 1) touch = touch or 8
                if (x > 0) push(v, seen, stack, sp, i - 1, thr, light).also { if (it) sp++ }
                if (x < w - 1) push(v, seen, stack, sp, i + 1, thr, light).also { if (it) sp++ }
                if (y > 0) push(v, seen, stack, sp, i - w, thr, light).also { if (it) sp++ }
                if (y < h - 1) push(v, seen, stack, sp, i + w, thr, light).also { if (it) sp++ }
            }
            c.sides = Integer.bitCount(touch)
            if (best == null || c.area > best.area) best = c
        }
        return best
    }

    private fun push(v: IntArray, seen: BooleanArray, stack: IntArray, sp: Int, n: Int, thr: Int, light: Boolean): Boolean {
        if (seen[n]) return false
        val on = if (light) v[n] > thr else v[n] <= thr
        if (!on) return false
        seen[n] = true
        stack[sp] = n
        return true
    }

    // ---------------------------------------------------------------- straighten

    fun warp(src: Bitmap, q: FloatArray, maxSide: Int): Bitmap {
        val pts = FloatArray(8) { if (it % 2 == 0) q[it] * src.width else q[it] * src.height }
        fun d(a: Int, b: Int) = hypot(pts[a * 2] - pts[b * 2], pts[a * 2 + 1] - pts[b * 2 + 1])
        var ow = max(d(0, 1), d(3, 2))
        var oh = max(d(0, 3), d(1, 2))
        val s = min(1f, maxSide / max(max(ow, oh), 1f))
        ow = max(ow * s, 16f)
        oh = max(oh * s, 16f)
        val dst = floatArrayOf(0f, 0f, ow, 0f, ow, oh, 0f, oh)
        val m = Matrix()
        m.setPolyToPoly(pts, 0, dst, 0, 4)
        val out = Bitmap.createBitmap(ow.roundToInt(), oh.roundToInt(), Bitmap.Config.ARGB_8888)
        out.eraseColor(Color.WHITE)
        val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        Canvas(out).drawBitmap(src, m, p)
        return out
    }

    // ---------------------------------------------------------------- clean-up filters

    private fun levels(b: Bitmap): ColorMatrix {
        val step = max(1, (b.width * b.height) / 40000)
        val hist = IntArray(256)
        var n = 0
        val row = IntArray(b.width)
        var y = 0
        while (y < b.height) {
            b.getPixels(row, 0, b.width, 0, y, b.width, 1)
            var x = 0
            while (x < b.width) {
                val c = row[x]
                hist[(Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000]++
                n++
                x += step
            }
            y += max(1, step)
        }
        var lo = 0
        var hi = 255
        var acc = 0
        for (i in 0..255) {
            acc += hist[i]
            if (acc >= n * 0.02f) {
                lo = i
                break
            }
        }
        acc = 0
        for (i in 255 downTo 0) {
            acc += hist[i]
            if (acc >= n * 0.10f) {
                hi = i
                break
            }
        }
        if (hi - lo < 40) return ColorMatrix()
        val s = min(255f / (hi - lo), 3f)
        val o = -lo * s
        return ColorMatrix(floatArrayOf(s, 0f, 0f, 0f, o, 0f, s, 0f, 0f, o, 0f, 0f, s, 0f, o, 0f, 0f, 0f, 1f, 0f))
    }

    fun enhance(b: Bitmap, filter: Int, bright: Float, contrast: Float): Bitmap {
        if (filter == 3) return blackWhite(b, bright)
        if (filter == 0 && bright == 0f && contrast == 1f) return b
        val cm = ColorMatrix()
        if (filter == 1) cm.postConcat(levels(b))
        if (filter == 2) {
            val g = ColorMatrix()
            g.setSaturation(0f)
            cm.postConcat(levels(b))
            cm.postConcat(g)
        }
        val c = contrast
        val o = bright * 255f + 128f * (1f - c)
        cm.postConcat(ColorMatrix(floatArrayOf(c, 0f, 0f, 0f, o, 0f, c, 0f, 0f, o, 0f, 0f, c, 0f, o, 0f, 0f, 0f, 1f, 0f)))
        val out = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)
        val p = Paint()
        p.colorFilter = ColorMatrixColorFilter(cm)
        Canvas(out).drawBitmap(b, 0f, 0f, p)
        return out
    }

    /** Adaptive threshold: each pixel is judged against the average of its neighbourhood, so uneven light and shadows vanish. */
    private fun blackWhite(src: Bitmap, bright: Float): Bitmap {
        var b = src
        if (b.width.toLong() * b.height > 8_000_000L) {
            val k = kotlin.math.sqrt(8_000_000.0 / (b.width.toDouble() * b.height)).toFloat()
            b = Bitmap.createScaledBitmap(src, (b.width * k).toInt(), (b.height * k).toInt(), true)
        }
        val w = b.width
        val h = b.height
        val px = IntArray(w * h)
        b.getPixels(px, 0, w, 0, 0, w, h)
        val gray = IntArray(w * h) { (Color.red(px[it]) * 299 + Color.green(px[it]) * 587 + Color.blue(px[it]) * 114) / 1000 }
        val integ = IntArray((w + 1) * (h + 1))
        for (y in 0 until h) {
            var row = 0
            for (x in 0 until w) {
                row += gray[y * w + x]
                integ[(y + 1) * (w + 1) + x + 1] = integ[y * (w + 1) + x + 1] + row
            }
        }
        val r = max(10, min(w, h) / 28)
        val k = 0.90f + bright * 0.25f
        for (y in 0 until h) {
            val y0 = max(0, y - r)
            val y1 = min(h, y + r + 1)
            for (x in 0 until w) {
                val x0 = max(0, x - r)
                val x1 = min(w, x + r + 1)
                val area = (x1 - x0) * (y1 - y0)
                val s = integ[y1 * (w + 1) + x1] - integ[y0 * (w + 1) + x1] - integ[y1 * (w + 1) + x0] + integ[y0 * (w + 1) + x0]
                px[y * w + x] = if (gray[y * w + x].toFloat() * area >= s * k) Color.WHITE else Color.BLACK
            }
        }
        if (b !== src) b.recycle()
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    fun render(p: ScanPage, maxSide: Int): Bitmap? {
        val src = decode(p.file, max(maxSide * 3 / 2, 600)) ?: return null
        val w = warp(src, p.quad, maxSide)
        if (w !== src) src.recycle()
        val out = enhance(w, p.filter, p.bright, p.contrast)
        if (out !== w) w.recycle()
        return out
    }

    // ---------------------------------------------------------------- PDF

    /** sizeMode: 0 fit each scan, 1 A4, 2 US Letter. quality: 0 standard, 1 high. */
    fun exportPdf(pages: List<ScanPage>, out: File, sizeMode: Int, quality: Int, title: String, progress: (Int) -> Unit) {
        val doc = PDDocument()
        try {
            for ((i, p) in pages.withIndex()) {
                progress(i)
                val bmp = render(p, if (quality == 1) 3300 else 2400) ?: continue
                val img = if (p.filter == 3) LosslessFactory.createFromImage(doc, bmp)
                else JPEGFactory.createFromImage(doc, bmp, if (quality == 1) 0.92f else 0.80f)
                val iw = bmp.width.toFloat()
                val ih = bmp.height.toFloat()
                val (pw, ph) = when (sizeMode) {
                    1 -> Pair(595.28f, 841.89f)
                    2 -> Pair(612f, 792f)
                    else -> Pair(595.28f, 595.28f * ih / iw)
                }
                val page = PDPage(PDRectangle(pw, ph))
                doc.addPage(page)
                val margin = if (sizeMode == 0) 0f else 18f
                val sc = min((pw - 2 * margin) / iw, (ph - 2 * margin) / ih)
                val dw = iw * sc
                val dh = ih * sc
                val cs = PDPageContentStream(doc, page)
                try {
                    cs.drawImage(img, (pw - dw) / 2f, (ph - dh) / 2f, dw, dh)
                } finally {
                    cs.close()
                }
                bmp.recycle()
            }
            val info = PDDocumentInformation()
            info.title = title
            info.creator = "Folio"
            doc.documentInformation = info
            doc.save(out)
        } finally {
            doc.close()
        }
    }
}
