package com.forai.folio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.LruCache
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDDocumentInformation
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionURI
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDNamedDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDField
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDPushButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDSignatureField
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.File
import java.io.IOException
import java.text.Normalizer
import kotlin.math.max
import kotlin.math.min

class Word(val text: String, val r: RectF)
class PageText(val words: List<Word>)
class FormWidget(val field: PDField, val r: RectF, val page: Int)
class LinkItem(val r: RectF, val uri: String?, val page: Int?)
class PageExtras(val widgets: List<FormWidget>, val links: List<LinkItem>)
class OutlineEntry(val title: String, val page: Int, val depth: Int)
class SearchHit(val page: Int, val rects: List<RectF>, val snippet: String = "", val mStart: Int = 0, val mEnd: Int = 0)

class NeedPassword : Exception()
class BadPassword : Exception()

/**
 * One open document. PDFBox holds the editable structure; Android's PdfRenderer draws from a "base" copy that is
 * rewritten whenever the structure or form values change. Annotations live outside both until export.
 */
class PdfDoc private constructor(private val ctx: Context, private val dir: File, private val src: File) {
    lateinit var pdd: PDDocument
        private set
    private var pfd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private val rlock = Any()
    val plock = Any()
    private var baseFile: File = src
    private val extraDocs = ArrayList<PDDocument>()

    /** Changes whenever the rendered pages change, so cached bitmaps can be told apart. */
    @Volatile
    var gen = 0
        private set
    var geoms: List<PageGeom> = emptyList()
        private set
    val pageCount get() = geoms.size
    var readOnly = false
        private set
    var imported: List<Annot> = emptyList()
        private set
    var encrypted = false
        private set
    val sourceSize: Long get() = src.length()

    private val textCache = LruCache<Int, PageText>(80)
    private val extraCache = HashMap<Int, PageExtras>()
    private val textLoading = HashSet<Int>()

    companion object {
        fun open(ctx: Context, uri: Uri, password: String?): PdfDoc {
            val dir = File(ctx.cacheDir, "work/" + System.nanoTime())
            dir.mkdirs()
            try {
                val src = File(dir, "src.pdf")
                val ins = ctx.contentResolver.openInputStream(uri) ?: throw IOException("Cannot open file")
                ins.use { i -> src.outputStream().use { o -> i.copyTo(o) } }
                if (src.length() < 8) throw IOException("File is empty")
                val d = PdfDoc(ctx, dir, src)
                d.init(password)
                return d
            } catch (e: Throwable) {
                dir.deleteRecursively()
                throw e
            }
        }
    }

    private fun init(password: String?) {
        try {
            pdd = PDDocument.load(src, password ?: "", MemoryUsageSetting.setupMixed(24L * 1024 * 1024))
        } catch (e: InvalidPasswordException) {
            throw if (password == null) NeedPassword() else BadPassword()
        }
        if (pdd.isEncrypted()) {
            encrypted = true
            val ap: AccessPermission = pdd.currentAccessPermission
            readOnly = !(ap.canModify() && ap.canModifyAnnotations())
            pdd.setAllSecurityToBeRemoved(true)
        }
        if (pdd.numberOfPages == 0) throw IOException("Document has no pages")
        imported = AnnotPdf.importAll(pdd)
        if (encrypted || imported.isNotEmpty()) {
            val f = File(dir, "base0.pdf")
            pdd.save(f)
            baseFile = f
        }
        openRenderer()
        computeGeoms()
    }

    private fun openRenderer() {
        val p = ParcelFileDescriptor.open(baseFile, ParcelFileDescriptor.MODE_READ_ONLY)
        try {
            renderer = PdfRenderer(p)
            pfd = p
        } catch (e: Throwable) {
            p.close()
            throw if (e is SecurityException) IOException("This PDF cannot be displayed") else e
        }
    }

    private fun computeGeoms() {
        val list = ArrayList<PageGeom>()
        for (pg in pdd.pages) list.add(PageGeom.of(pg))
        geoms = list
        pageIdx = null
        val rc = renderer?.pageCount ?: 0
        if (rc != list.size) throw IOException("Page count mismatch ($rc vs ${list.size})")
        gen++
        formMapCache = null
        textCache.evictAll()
        synchronized(extraCache) { extraCache.clear() }
    }

    // ---------------------------------------------------------------- rendering

    /** Renders part of a page at [scale] pixels per point; (offX, offY) is the tile origin in pixels. */
    fun render(page: Int, scale: Float, offX: Int, offY: Int, w: Int, h: Int): Bitmap? {
        return try {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.WHITE)
            val m = Matrix()
            m.setScale(scale, scale)
            m.postTranslate(-offX.toFloat(), -offY.toFloat())
            synchronized(rlock) {
                val r = renderer ?: return null
                val p = r.openPage(page)
                try {
                    p.render(bmp, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                } finally {
                    p.close()
                }
            }
            bmp
        } catch (e: Throwable) {
            null
        }
    }

    // ---------------------------------------------------------------- text

    fun cachedText(i: Int): PageText? = textCache.get(i)

    fun prefetchText(i: Int, done: () -> Unit) {
        if (textCache.get(i) != null) return
        synchronized(textLoading) { if (!textLoading.add(i)) return }
        val g = gen
        Bg.text.execute {
            try {
                if (g == gen) pageText(i)
            } catch (_: Throwable) {
            }
            synchronized(textLoading) { textLoading.remove(i) }
            Bg.ui.post(done)
        }
    }

    fun pageText(i: Int): PageText {
        textCache.get(i)?.let { return it }
        val words = ArrayList<Word>()
        synchronized(plock) {
            if (i >= pdd.numberOfPages) return PageText(words)
            val st = object : PDFTextStripper() {
                override fun writeString(text: String, textPositions: MutableList<TextPosition>) {
                    var sb = StringBuilder()
                    var rect: RectF? = null
                    for (tp in textPositions) {
                        val u = tp.unicode ?: ""
                        if (u.isBlank()) {
                            val r0 = rect
                            if (sb.isNotEmpty() && r0 != null) words.add(Word(Indic.fix(sb.toString()), r0))
                            sb = StringBuilder()
                            rect = null
                            continue
                        }
                        val h = tp.heightDir
                        val r = RectF(tp.xDirAdj, tp.yDirAdj - h, tp.xDirAdj + tp.widthDirAdj, tp.yDirAdj)
                        val r0 = rect
                        if (r0 == null) rect = RectF(r) else r0.union(r)
                        sb.append(u)
                    }
                    val r1 = rect
                    if (sb.isNotEmpty() && r1 != null) words.add(Word(Indic.fix(sb.toString()), r1))
                }
            }
            st.setSortByPosition(true)
            st.setStartPage(i + 1)
            st.setEndPage(i + 1)
            try {
                st.getText(pdd)
            } catch (_: Exception) {
            }
        }
        val pt = PageText(words)
        textCache.put(i, pt)
        return pt
    }

    private fun isWordChar(c: Char): Boolean {
        if (c == '_' || Character.isLetterOrDigit(c)) return true
        val t = Character.getType(c)
        return t == Character.NON_SPACING_MARK.toInt() || t == Character.COMBINING_SPACING_MARK.toInt()
    }

    /** Search text after folding: same letters in different spellings compare equal. [map] points each folded char back at the original. */
    private class Folded(val text: String, val map: IntArray)

    private val foldCache = java.util.concurrent.ConcurrentHashMap<Char, String>()

    /**
     * Makes text comparable across spellings that PDFs and keyboards disagree on: composed and split Indic vowel
     * signs (Bengali, Hindi), joiners, Arabic diacritics and tatweel, Arabic presentation forms and the Persian
     * yeh / kaf. Plain Latin text is left alone, so accents there still count.
     */
    private fun fold(s: String, matchCase: Boolean): Folded {
        val sb = StringBuilder(s.length + 8)
        var map = IntArray(s.length + 8)
        var n = 0
        for (j in s.indices) {
            val c = s[j]
            if (c.code < 0x300 || Character.isSurrogate(c)) {
                if (n == map.size) map = map.copyOf(n * 2)
                map[n++] = j
                sb.append(if (matchCase) c else Character.toLowerCase(c))
                continue
            }
            val d = foldCache.getOrPut(c) { Normalizer.normalize(c.toString(), Normalizer.Form.NFKD) }
            for (ch in d) {
                val code = ch.code
                if (code == 0x200C || code == 0x200D || code == 0x200E || code == 0x200F || code == 0x00AD || code == 0x0640 ||
                    code == 0xFEFF || code in 0x202A..0x202E || code in 0x2066..0x2069 || code in 0x064B..0x065F ||
                    code == 0x0670 || code in 0xFE00..0xFE0F
                ) continue
                val m = when (code) {
                    0x06CC, 0x0649 -> 0x064A
                    0x06A9 -> 0x0643
                    0x06BE -> 0x0647
                    else -> code
                }.toChar()
                if (n == map.size) map = map.copyOf(n * 2)
                map[n++] = j
                sb.append(if (matchCase) m else Character.toLowerCase(m))
            }
        }
        return Folded(sb.toString(), map.copyOf(n))
    }

    fun search(q: String, matchCase: Boolean = false, wholeWord: Boolean = false, onProgress: ((Int, Int) -> Unit)? = null, cancelled: () -> Boolean): List<SearchHit> {
        val out = ArrayList<SearchHit>()
        if (q.isBlank()) return out
        val fq = fold(q, matchCase).text
        if (fq.isEmpty()) return out
        for (i in 0 until pageCount) {
            if (cancelled()) break
            if (i % 20 == 0) onProgress?.invoke(i, pageCount)
            val words = pageText(i).words
            if (words.isEmpty()) continue
            val sb = StringBuilder()
            val starts = IntArray(words.size)
            for ((k, w) in words.withIndex()) {
                if (k > 0) sb.append(' ')
                starts[k] = sb.length
                sb.append(w.text)
            }
            val hay = sb.toString()
            val fh = fold(hay, matchCase)
            val fhay = fh.text
            var from = 0
            while (true) {
                val fat = fhay.indexOf(fq, from)
                if (fat < 0) break
                val fend = fat + fq.length
                from = max(fend, fat + 1)
                if (wholeWord) {
                    if (fat > 0 && isWordChar(fhay[fat - 1])) continue
                    if (fend < fhay.length && isWordChar(fhay[fend])) continue
                }
                val at = fh.map[fat]
                val end = fh.map[fend - 1] + 1
                val rs = ArrayList<RectF>()
                for ((k, w) in words.withIndex()) {
                    val ws = starts[k]
                    val we = ws + w.text.length
                    if (we > at && ws < end) rs.add(w.r)
                }
                if (rs.isNotEmpty()) {
                    val s0 = max(0, at - 36)
                    val e0 = min(hay.length, end + 56)
                    val lead = if (s0 > 0) "…" else ""
                    val tail = if (e0 < hay.length) "…" else ""
                    out.add(SearchHit(i, rs, lead + hay.substring(s0, e0) + tail, lead.length + (at - s0), lead.length + (end - s0)))
                }
            }
        }
        return out
    }

    // ---------------------------------------------------------------- outline, links, forms

    fun outline(): List<OutlineEntry> {
        val out = ArrayList<OutlineEntry>()
        synchronized(plock) {
            val root = try {
                pdd.documentCatalog.documentOutline
            } catch (e: Exception) {
                null
            } ?: return out

            fun walk(item: PDOutlineItem, depth: Int) {
                if (out.size > 3000 || depth > 12) return
                val page = try {
                    val p = item.findDestinationPage(pdd)
                    if (p == null) -1 else indexOfPage(p)
                } catch (e: Exception) {
                    -1
                }
                out.add(OutlineEntry(item.title ?: "", page, depth))
                for (c in item.children()) walk(c, depth + 1)
            }
            for (c in root.children()) walk(c, 0)
        }
        return out
    }

    private fun destPage(d: PDDestination?): Int? {
        try {
            if (d is PDPageDestination) {
                val n = d.retrievePageNumber()
                if (n >= 0) return n
                val p = d.page
                if (p != null) return indexOfPage(p)
            } else if (d is PDNamedDestination) {
                val pd = pdd.documentCatalog.findNamedDestinationPage(d)
                if (pd != null) return destPage(pd)
            }
        } catch (_: Exception) {
        }
        return null
    }

    private var pageIdx: HashMap<Any, Int>? = null

    /** Page number of each page, built in one pass; looking pages up one by one is slow in documents with thousands of pages. */
    private fun indexOfPage(p: PDPage): Int {
        var m = pageIdx
        if (m == null) {
            m = HashMap()
            var n = 0
            for (pg in pdd.pages) m[pg.cosObject] = n++
            pageIdx = m
        }
        return m[p.cosObject] ?: -1
    }

    private var formMapCache: HashMap<Any, PDField>? = null

    /** Which form field each widget belongs to, built once per document state so big forms stay fast. */
    private fun formMap(): HashMap<Any, PDField> {
        formMapCache?.let { return it }
        val map = HashMap<Any, PDField>()
        val form = pdd.documentCatalog.acroForm
        if (form != null) {
            for (f in form.fieldTree) for (w in f.widgets) map[w.cosObject] = f
        }
        formMapCache = map
        return map
    }

    fun cachedExtras(i: Int): PageExtras? = synchronized(extraCache) { extraCache[i] }

    private val extrasLoading = HashSet<Int>()

    fun prefetchExtras(i: Int, done: () -> Unit) {
        if (cachedExtras(i) != null) return
        synchronized(extrasLoading) { if (!extrasLoading.add(i)) return }
        Bg.text.execute {
            try {
                extras(i)
            } catch (_: Throwable) {
            }
            synchronized(extrasLoading) { extrasLoading.remove(i) }
            Bg.ui.post(done)
        }
    }

    fun extras(i: Int): PageExtras {
        synchronized(extraCache) { extraCache[i]?.let { return it } }
        val widgets = ArrayList<FormWidget>()
        val links = ArrayList<LinkItem>()
        synchronized(plock) {
            if (i < pdd.numberOfPages) {
                try {
                    val page = pdd.getPage(i)
                    val g = geoms[i]
                    val map = formMap()
                    for (a in page.annotations) {
                        val rc = a.rectangle ?: continue
                        val r = g.dispRect(rc.lowerLeftX, rc.lowerLeftY, rc.upperRightX, rc.upperRightY)
                        if (a is PDAnnotationWidget) {
                            val f = map[a.cosObject] ?: continue
                            if (f is PDPushButton || f is PDSignatureField) continue
                            widgets.add(FormWidget(f, r, i))
                        } else if (a is PDAnnotationLink) {
                            var uri: String? = null
                            var target: Int? = null
                            val act = a.action
                            if (act is PDActionURI) uri = act.uri
                            else if (act is PDActionGoTo) target = destPage(act.destination)
                            else target = destPage(a.destination)
                            if (uri != null || target != null) links.add(LinkItem(r, uri, target))
                        }
                    }
                } catch (_: Exception) {
                }
            }
        }
        val e = PageExtras(widgets, links)
        synchronized(extraCache) { extraCache[i] = e }
        return e
    }

    // ---------------------------------------------------------------- structure changes (callers run these off the UI thread)

    private fun rebuild() {
        synchronized(rlock) {
            try {
                renderer?.close()
            } catch (_: Exception) {
            }
            try {
                pfd?.close()
            } catch (_: Exception) {
            }
            renderer = null
            pfd = null
        }
        val old = baseFile
        val nf = File(dir, "base${gen + 1}.pdf")
        pdd.save(nf)
        baseFile = nf
        if (old != src) old.delete()
        openRenderer()
        computeGeoms()
    }

    // ---------------------------------------------------------------- undo support and working copy

    private var liveFile: File? = null

    /** Saves the current pages to a file so a page change can be undone later. */
    fun snapshot(): File = synchronized(plock) {
        val f = File(dir, "snap${System.nanoTime()}.pdf")
        pdd.save(f)
        f
    }

    /** Writes the current pages (without marks) to [out], for crash recovery. */
    fun saveWorking(out: File) = synchronized(plock) {
        pdd.save(out)
    }

    /** Replaces the document's pages with those saved in [f] by [snapshot], then refreshes the rendering. */
    fun restore(f: File) = synchronized(plock) {
        val live = File(dir, "live${System.nanoTime()}.pdf")
        f.copyTo(live, overwrite = true)
        val nd = try {
            PDDocument.load(live, "", MemoryUsageSetting.setupMixed(24L * 1024 * 1024))
        } catch (e: Throwable) {
            live.delete()
            throw e
        }
        val old = pdd
        val oldLive = liveFile
        pdd = nd
        liveFile = live
        try {
            old.close()
        } catch (_: Exception) {
        }
        oldLive?.delete()
        rebuild()
    }

    fun rotatePage(i: Int, delta: Int) = synchronized(plock) {
        val p = pdd.getPage(i)
        p.rotation = (((p.rotation + delta) % 360) + 360) % 360
        rebuild()
    }

    fun rotatePages(pages: List<Int>, delta: Int) = synchronized(plock) {
        val all = pdd.pages.toList()
        for (i in pages) {
            val p = all[i]
            p.rotation = (((p.rotation + delta) % 360) + 360) % 360
        }
        rebuild()
    }

    fun deletePages(pages: List<Int>) = synchronized(plock) {
        if (pages.size >= pdd.numberOfPages) throw IOException("A document needs at least one page")
        for (i in pages.sortedDescending()) pdd.removePage(i)
        rebuild()
    }

    fun movePage(from: Int, to: Int) = synchronized(plock) {
        val tree = pdd.pages
        val p = tree.get(from)
        tree.remove(from)
        if (to >= tree.count) tree.add(p) else tree.insertBefore(p, tree.get(to))
        rebuild()
    }

    fun insertBlank(at: Int) = synchronized(plock) {
        val n = pdd.numberOfPages
        val ref = pdd.getPage(min(max(at - 1, 0), n - 1))
        val np = PDPage(ref.mediaBox)
        np.rotation = ref.rotation
        val tree = pdd.pages
        if (at >= n) tree.add(np) else tree.insertBefore(np, tree.get(at))
        rebuild()
    }

    fun append(uri: Uri, password: String?): Int = synchronized(plock) {
        val f = File(dir, "add${System.nanoTime()}.pdf")
        val ins = ctx.contentResolver.openInputStream(uri) ?: throw IOException("Cannot open file")
        ins.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
        val other = try {
            PDDocument.load(f, password ?: "", MemoryUsageSetting.setupMixed(24L * 1024 * 1024))
        } catch (e: InvalidPasswordException) {
            throw if (password == null) NeedPassword() else BadPassword()
        }
        if (other.isEncrypted()) other.setAllSecurityToBeRemoved(true)
        val before = pdd.numberOfPages
        PDFMergerUtility().appendDocument(pdd, other)
        extraDocs.add(other)
        rebuild()
        pdd.numberOfPages - before
    }

    /** Runs any direct page edit (crop, page numbers, watermark) and refreshes the rendering. */
    fun editPages(block: (PDDocument, List<PageGeom>) -> Unit) = synchronized(plock) {
        block(pdd, geoms)
        rebuild()
    }

    class Info(val title: String, val author: String, val subject: String, val keywords: String)

    fun info(): Info = synchronized(plock) {
        val i = pdd.documentInformation
        Info(i?.title ?: "", i?.author ?: "", i?.subject ?: "", i?.keywords ?: "")
    }

    fun setInfo(title: String, author: String, subject: String, keywords: String) = synchronized(plock) {
        val i = pdd.documentInformation ?: PDDocumentInformation()
        i.title = title.ifBlank { null }
        i.author = author.ifBlank { null }
        i.subject = subject.ifBlank { null }
        i.keywords = keywords.ifBlank { null }
        pdd.documentInformation = i
    }

    /**
     * Permanently blacks out areas. Every page that has an area is drawn to a picture with the boxes painted
     * solid black and replaces the original page, so the hidden text, pictures and drawings are really gone.
     * Form fields are flattened and the document information is cleared too.
     */
    fun applyRedactions(items: Map<Int, List<RectF>>, dpi: Int) = synchronized(plock) {
        var flattened = false
        try {
            val form = pdd.documentCatalog.acroForm
            if (form != null) {
                form.flatten()
                flattened = true
            }
        } catch (_: Exception) {
        }
        if (flattened) rebuild()
        val tree = pdd.pages
        for ((pi, rects) in items) {
            if (pi >= pageCount) continue
            val g = geoms[pi]
            val scale = min(dpi / 72f, 4600f / max(g.dispW, g.dispH))
            val w = max((g.dispW * scale).toInt(), 1)
            val h = max((g.dispH * scale).toInt(), 1)
            val bmp = render(pi, scale, 0, 0, w, h) ?: throw IOException("Couldn't draw page ${pi + 1} for redaction")
            val cv = Canvas(bmp)
            val black = Paint()
            black.color = Color.BLACK
            for (r in rects) cv.drawRect(r.left * scale - 1f, r.top * scale - 1f, r.right * scale + 1f, r.bottom * scale + 1f, black)
            val np = PDPage(PDRectangle(g.dispW, g.dispH))
            val img = JPEGFactory.createFromImage(pdd, bmp, 0.88f)
            val cs = PDPageContentStream(pdd, np)
            try {
                cs.drawImage(img, 0f, 0f, g.dispW, g.dispH)
            } finally {
                cs.close()
            }
            bmp.recycle()
            tree.insertBefore(np, tree.get(pi))
            tree.remove(pi + 1)
        }
        pdd.documentInformation = PDDocumentInformation()
        try {
            pdd.documentCatalog.metadata = null
        } catch (_: Exception) {
        }
        rebuild()
    }

    /** Runs a form edit (set values on fields) and refreshes the rendering. */
    fun editForm(block: () -> Unit) = synchronized(plock) {
        block()
        rebuild()
    }

    fun extract(pages: List<Int>, out: File) = synchronized(plock) {
        val nd = PDDocument()
        try {
            val all = pdd.pages.toList()
            for (i in pages.sorted()) nd.importPage(all[i])
            nd.save(out)
        } finally {
            nd.close()
        }
    }

    // ---------------------------------------------------------------- export

    /** Writes the document with all annotations to [out]. Optionally flattens and/or encrypts. */
    fun export(annots: List<Annot>, flatten: Boolean, password: String?, out: File, shrink: Boolean = false) {
        val t1 = File(dir, "exp1.pdf")
        synchronized(plock) {
            val added = AnnotPdf.write(pdd, annots)
            try {
                pdd.save(t1)
            } finally {
                AnnotPdf.removeAdded(added)
            }
        }
        var cur = t1
        if (shrink) {
            val ts = File(dir, "exp_s.pdf")
            val d = PDDocument.load(cur)
            try {
                PageTools.shrinkImages(d, 1700, 0.62f)
                d.save(ts)
            } finally {
                d.close()
            }
            if (ts.length() in 1 until cur.length()) cur = ts
        }
        if (flatten) {
            val t2 = File(dir, "exp2.pdf")
            val d = PDDocument.load(cur)
            try {
                try {
                    d.documentCatalog.acroForm?.flatten()
                } catch (_: Exception) {
                }
                AnnotPdf.flatten(d)
                d.save(t2)
            } finally {
                d.close()
            }
            cur = t2
        }
        if (password != null && password.isNotEmpty()) {
            val d = PDDocument.load(cur)
            try {
                val spp = StandardProtectionPolicy(password, password, AccessPermission())
                spp.setEncryptionKeyLength(256)
                d.protect(spp)
                d.save(out)
            } finally {
                d.close()
            }
        } else {
            cur.copyTo(out, overwrite = true)
        }
    }

    fun title(): String? = try {
        synchronized(plock) { pdd.documentInformation?.title }
    } catch (e: Exception) {
        null
    }

    fun close() {
        synchronized(rlock) {
            try {
                renderer?.close()
            } catch (_: Exception) {
            }
            try {
                pfd?.close()
            } catch (_: Exception) {
            }
            renderer = null
        }
        synchronized(plock) {
            try {
                pdd.close()
            } catch (_: Exception) {
            }
            for (d in extraDocs) try {
                d.close()
            } catch (_: Exception) {
            }
        }
        dir.deleteRecursively()
    }
}
