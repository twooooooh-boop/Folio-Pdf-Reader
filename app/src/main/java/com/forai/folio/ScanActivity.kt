package com.forai.folio

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.util.LruCache
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Draggable crop quad over a photo, with a magnifier while a handle is held. */
private class CropView(ctx: Context, val ui: Ui) : View(ctx) {
    var bmp: Bitmap? = null
    var quad = floatArrayOf(0.05f, 0.05f, 0.95f, 0.05f, 0.95f, 0.95f, 0.05f, 0.95f)
    private val img = RectF()
    private var active = -1
    private var lastX = 0f
    private var lastY = 0f
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bp = Paint(Paint.FILTER_BITMAP_FLAG)
    private val path = Path()

    fun setImage(b: Bitmap?, q: FloatArray) {
        bmp = b
        quad = q.copyOf()
        invalidate()
    }

    private fun layoutImg() {
        val b = bmp ?: return
        val pad = ui.dpf(26f)
        val s = min((width - 2 * pad) / b.width, (height - 2 * pad) / b.height)
        val w = b.width * s
        val h = b.height * s
        img.set((width - w) / 2f, (height - h) / 2f, (width + w) / 2f, (height + h) / 2f)
    }

    private fun px(i: Int) = img.left + quad[i * 2] * img.width()
    private fun py(i: Int) = img.top + quad[i * 2 + 1] * img.height()
    private fun hx(h: Int) = if (h < 4) px(h) else (px(h - 4) + px((h - 3) % 4)) / 2f
    private fun hy(h: Int) = if (h < 4) py(h) else (py(h - 4) + py((h - 3) % 4)) / 2f

    override fun onDraw(c: Canvas) {
        val b = bmp ?: return
        layoutImg()
        c.drawBitmap(b, null, img, bp)
        c.save()
        c.clipRect(img)
        path.reset()
        path.fillType = Path.FillType.EVEN_ODD
        path.addRect(img, Path.Direction.CW)
        path.moveTo(px(0), py(0))
        for (i in 1..3) path.lineTo(px(i), py(i))
        path.close()
        p.style = Paint.Style.FILL
        p.color = 0x99000000.toInt()
        c.drawPath(path, p)
        c.restore()
        path.reset()
        path.moveTo(px(0), py(0))
        for (i in 1..3) path.lineTo(px(i), py(i))
        path.close()
        p.style = Paint.Style.STROKE
        p.strokeWidth = ui.dpf(2f)
        p.color = ui.accent
        c.drawPath(path, p)
        for (h in 0 until 8) {
            val r = if (h < 4) ui.dpf(11f) else ui.dpf(7f)
            p.style = Paint.Style.FILL
            p.color = Color.WHITE
            c.drawCircle(hx(h), hy(h), r, p)
            p.style = Paint.Style.STROKE
            p.color = ui.accent
            p.strokeWidth = ui.dpf(2.2f)
            c.drawCircle(hx(h), hy(h), r, p)
        }
        if (active >= 0) drawLoupe(c, b)
    }

    private fun drawLoupe(c: Canvas, b: Bitmap) {
        val r = ui.dpf(56f)
        val tx = hx(active)
        val ty = hy(active)
        val cx = if (tx < width / 2f) width - r - ui.dpf(16f) else r + ui.dpf(16f)
        val cy = r + ui.dpf(16f)
        c.save()
        path.reset()
        path.addCircle(cx, cy, r, Path.Direction.CW)
        c.clipPath(path)
        p.style = Paint.Style.FILL
        p.color = Color.BLACK
        c.drawCircle(cx, cy, r, p)
        c.translate(cx, cy)
        c.scale(3f, 3f)
        c.translate(-tx, -ty)
        c.drawBitmap(b, null, img, bp)
        c.restore()
        p.style = Paint.Style.STROKE
        p.strokeWidth = ui.dpf(2.5f)
        p.color = Color.WHITE
        c.drawCircle(cx, cy, r, p)
        p.strokeWidth = ui.dpf(1f)
        p.color = ui.accent
        c.drawLine(cx - ui.dpf(10f), cy, cx + ui.dpf(10f), cy, p)
        c.drawLine(cx, cy - ui.dpf(10f), cx, cy + ui.dpf(10f), p)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (bmp == null) return false
        parent?.requestDisallowInterceptTouchEvent(true)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                var best = -1
                var bd = ui.dpf(40f)
                for (h in 0 until 8) {
                    val d = hypot(e.x - hx(h), e.y - hy(h)) - (if (h < 4) ui.dpf(6f) else 0f)
                    if (d < bd) {
                        bd = d
                        best = h
                    }
                }
                active = best
                lastX = e.x
                lastY = e.y
                invalidate()
                return best >= 0
            }
            MotionEvent.ACTION_MOVE -> {
                if (active < 0 || img.width() <= 0f) return true
                val dx = (e.x - lastX) / img.width()
                val dy = (e.y - lastY) / img.height()
                lastX = e.x
                lastY = e.y
                if (active < 4) {
                    quad[active * 2] = ((e.x - img.left) / img.width()).coerceIn(0f, 1f)
                    quad[active * 2 + 1] = ((e.y - img.top) / img.height()).coerceIn(0f, 1f)
                } else {
                    val a = active - 4
                    val b = (a + 1) % 4
                    for (i in intArrayOf(a, b)) {
                        quad[i * 2] = (quad[i * 2] + dx).coerceIn(0f, 1f)
                        quad[i * 2 + 1] = (quad[i * 2 + 1] + dy).coerceIn(0f, 1f)
                    }
                }
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                active = -1
                invalidate()
            }
        }
        return true
    }
}

/** Turns photos into a PDF: capture or pick pages, straighten and clean them up, then save or add to the open document. */
class ScanActivity : Activity() {
    companion object {
        const val REQ_CAM = 1
        const val REQ_PICK = 2
        const val REQ_SAVE = 3
    }

    private lateinit var ui: Ui
    private lateinit var root: FrameLayout
    private lateinit var dir: File
    private val pages = ArrayList<ScanPage>()
    private var camFile: File? = null
    private var hasDoc = false
    private lateinit var grid: GridView
    private lateinit var empty: View
    private lateinit var createBtn: TextView
    private lateinit var countLabel: TextView
    private val thumbs = object : LruCache<String, Bitmap>(16 shl 20) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val thumbLoading = HashSet<String>()
    private var editor: Editor? = null
    private var pendingOut: File? = null
    private var pendingName = "Scan"
    private lateinit var adapter: BaseAdapter

    // ------------------------------------------------------------------ lifecycle

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        ui = Ui(this)
        applyActivityTheme(this, ui)
        styleSystemBars(window, ui, ui.bg, ui.bg)
        hasDoc = intent.getBooleanExtra("hasDoc", false)
        dir = File(cacheDir, "scan")
        dir.mkdirs()
        buildUi()
        setContentView(root)
        val cam = loadSession()
        if (cam != null) addFromCamera(cam)
        if (pages.isNotEmpty() && cam == null) {
            AlertDialog.Builder(this).setTitle("Resume your scan?")
                .setMessage("You have ${pages.size} unfinished page${if (pages.size == 1) "" else "s"}.")
                .setPositiveButton("Resume", null)
                .setNegativeButton("Start over") { _, _ -> clearAll() }
                .setCancelable(false).show()
        }
        refresh()
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) { handleBack() }
        }
    }

    override fun onConfigurationChanged(c: Configuration) {
        super.onConfigurationChanged(c)
        ui = Ui(this)
        val ed = editor
        val idx = ed?.index ?: 0
        val mode = ed?.mode ?: 0
        editor = null
        buildUi()
        setContentView(root)
        refresh()
        if (ed != null) openEditor(idx, mode)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = handleBack()

    private fun handleBack() {
        val ed = editor
        if (ed != null) ed.done() else confirmExit()
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()

    // ------------------------------------------------------------------ session (survives the camera app killing us)

    private fun sessionFile() = File(dir, "session.json")

    private fun saveSession() {
        try {
            val a = JSONArray()
            for (p in pages) a.put(p.toJson())
            val o = JSONObject().put("pages", a)
            camFile?.let { o.put("cam", it.name) }
            sessionFile().writeText(o.toString())
        } catch (_: Exception) {
        }
    }

    /** Returns a camera photo that was being taken when the app was last stopped, if it arrived. */
    private fun loadSession(): File? {
        try {
            val f = sessionFile()
            if (!f.exists()) return null
            val o = JSONObject(f.readText())
            val a = o.getJSONArray("pages")
            for (i in 0 until a.length()) ScanPage.fromJson(dir, a.getJSONObject(i))?.let { pages.add(it) }
            val cam = o.optString("cam", "")
            if (cam.isNotEmpty()) {
                val cf = File(dir, cam)
                if (cf.exists() && cf.length() > 0) return cf
            }
        } catch (_: Exception) {
        }
        return null
    }

    private fun clearAll() {
        pages.clear()
        thumbs.evictAll()
        for (f in dir.listFiles() ?: emptyArray()) if (!f.name.startsWith("out_")) f.delete()
        refresh()
    }

    // ------------------------------------------------------------------ main screen

    private fun buildUi() {
        root = FrameLayout(this)
        root.setBackgroundColor(ui.bg)
        applyInsets(root, includeIme = false)
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL

        val header = LinearLayout(this)
        header.gravity = Gravity.CENTER_VERTICAL
        header.setBackgroundColor(ui.bar)
        header.elevation = ui.dpf(4f)
        header.addView(ui.icon(Ic.CLOSE) { confirmExit() })
        val tcol = LinearLayout(this)
        tcol.orientation = LinearLayout.VERTICAL
        tcol.setPadding(ui.dp(4), 0, 0, 0)
        tcol.addView(ui.label("Scan to PDF", 17f, ui.text, true))
        countLabel = ui.label("", 12f, ui.sub)
        tcol.addView(countLabel)
        header.addView(tcol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        createBtn = ui.button("Create PDF", true) { createDialog() }
        header.addView(createBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.rightMargin = ui.dp(10) })
        col.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(56)))

        val body = FrameLayout(this)
        empty = LinearLayout(this).also { e ->
            e.orientation = LinearLayout.VERTICAL
            e.gravity = Gravity.CENTER
            e.setPadding(ui.dp(32), 0, ui.dp(32), ui.dp(40))
            val ic = ImageView(this)
            ic.setImageDrawable(IconDrawable(Ic.SCAN, ui.sub))
            e.addView(ic, LinearLayout.LayoutParams(ui.dp(72), ui.dp(72)))
            val t = ui.label("Photograph a document or pick photos from your gallery. Folio finds the page edges, straightens it and cleans it up.", 14f, ui.sub)
            t.gravity = Gravity.CENTER
            t.setPadding(0, ui.dp(14), 0, 0)
            e.addView(t)
        }
        body.addView(empty, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        grid = GridView(this)
        grid.numColumns = GridView.AUTO_FIT
        grid.columnWidth = ui.dp(150)
        grid.stretchMode = GridView.STRETCH_COLUMN_WIDTH
        grid.verticalSpacing = ui.dp(8)
        grid.horizontalSpacing = ui.dp(8)
        grid.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12))
        grid.clipToPadding = false
        adapter = object : BaseAdapter() {
            override fun getCount() = pages.size
            override fun getItem(i: Int) = pages[i]
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, cv: View?, parent: ViewGroup?): View = cell(i, cv)
        }
        grid.adapter = adapter
        grid.setOnItemClickListener { _, _, i, _ -> openEditor(i, 0) }
        body.addView(grid, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        col.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val footer = LinearLayout(this)
        footer.setBackgroundColor(ui.bar)
        footer.elevation = ui.dpf(8f)
        footer.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10))
        val cam = ui.button("Take photo", true) { capture() }
        val gal = ui.button("From gallery") { pickImages() }
        footer.addView(cam, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).also { it.rightMargin = ui.dp(6) })
        footer.addView(gal, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).also { it.leftMargin = ui.dp(6) })
        col.addView(footer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun refresh() {
        empty.visibility = if (pages.isEmpty()) View.VISIBLE else View.GONE
        grid.visibility = if (pages.isEmpty()) View.GONE else View.VISIBLE
        createBtn.alpha = if (pages.isEmpty()) 0.4f else 1f
        countLabel.text = if (pages.isEmpty()) "No pages yet" else "${pages.size} page${if (pages.size == 1) "" else "s"}"
        adapter.notifyDataSetChanged()
    }

    private fun cell(i: Int, cv: View?): View {
        val page = pages[i]
        val f = (cv as? FrameLayout) ?: FrameLayout(this).also { c ->
            c.layoutParams = android.widget.AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(210))
            c.background = ui.rounded(ui.bar, 12, 1, ui.line)
            val iv = ImageView(this)
            iv.tag = "img"
            iv.scaleType = ImageView.ScaleType.FIT_CENTER
            iv.setPadding(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(6))
            c.addView(iv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            val n = ui.label("", 12f, Color.WHITE, true)
            n.tag = "num"
            n.setPadding(ui.dp(9), ui.dp(3), ui.dp(9), ui.dp(3))
            n.background = ui.rounded(0xAA000000.toInt(), 10)
            c.addView(n, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).also { it.setMargins(ui.dp(8), 0, 0, ui.dp(8)) })
            val m = ui.icon(Ic.MORE, ui.text, 36)
            m.tag = "more"
            c.addView(m, FrameLayout.LayoutParams(ui.dp(36), ui.dp(36), Gravity.TOP or Gravity.END))
        }
        f.findViewWithTag<TextView>("num").text = (i + 1).toString()
        f.findViewWithTag<ImageView>("more").setOnClickListener { v -> pageMenu(v, i) }
        val iv = f.findViewWithTag<ImageView>("img")
        val key = page.key()
        val t = thumbs.get(key)
        if (t != null) iv.setImageBitmap(t) else {
            iv.setImageDrawable(null)
            if (thumbLoading.add(key)) {
                val snapshot = ScanPage(page.file)
                snapshot.quad = page.quad.copyOf()
                snapshot.filter = page.filter
                snapshot.bright = page.bright
                snapshot.contrast = page.contrast
                Bg.io.execute {
                    val b = ScanProc.render(snapshot, 380)
                    Bg.ui.post {
                        thumbLoading.remove(key)
                        if (b != null) {
                            thumbs.put(key, b)
                            adapter.notifyDataSetChanged()
                        }
                    }
                }
            }
        }
        return f
    }

    private fun pageMenu(anchor: View, i: Int) {
        val m = PopupMenu(this, anchor)
        m.menu.setGroupDividerEnabled(true)
        m.menu.add(1, 1, 0, "Edit")
        m.menu.add(2, 2, 0, "Rotate right")
        m.menu.add(3, 3, 0, "Rotate left")
        if (i > 0) m.menu.add(4, 4, 0, "Move earlier")
        if (i < pages.size - 1) m.menu.add(5, 5, 0, "Move later")
        m.menu.add(6, 6, 0, "Delete")
        m.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> openEditor(i, 0)
                2 -> rotatePage(i, true)
                3 -> rotatePage(i, false)
                4 -> swap(i, i - 1)
                5 -> swap(i, i + 1)
                6 -> {
                    val p = pages.removeAt(i)
                    p.file.delete()
                    saveSession()
                    refresh()
                }
            }
            true
        }
        m.show()
    }

    private fun swap(a: Int, b: Int) {
        val t = pages[a]
        pages[a] = pages[b]
        pages[b] = t
        saveSession()
        refresh()
    }

    private fun rotatePage(i: Int, cw: Boolean) {
        val p = pages[i]
        Bg.io.execute {
            ScanProc.rotate(p, cw)
            Bg.ui.post {
                saveSession()
                refresh()
            }
        }
    }

    // ------------------------------------------------------------------ adding pages

    private fun capture() {
        val f = File(dir, "cam_${System.nanoTime()}.jpg")
        camFile = f
        saveSession()
        val uri = Uri.parse("content://$packageName.share/scan/" + Uri.encode(f.name))
        val i = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
        i.putExtra(MediaStore.EXTRA_OUTPUT, uri)
        i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        i.clipData = ClipData.newRawUri("", uri)
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(i, REQ_CAM)
        } catch (e: ActivityNotFoundException) {
            camFile = null
            toast("No camera app found")
        }
    }

    private fun pickImages() {
        val i = Intent(Intent.ACTION_GET_CONTENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = "image/*"
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(i, REQ_PICK)
        } catch (e: ActivityNotFoundException) {
            toast("No gallery or file picker available")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        when (req) {
            REQ_CAM -> {
                val f = camFile
                camFile = null
                if (res == RESULT_OK && f != null && f.exists() && f.length() > 0) addFromCamera(f) else {
                    f?.delete()
                    saveSession()
                }
            }
            REQ_PICK -> {
                if (res != RESULT_OK || data == null) return
                val uris = ArrayList<Uri>()
                val cd = data.clipData
                if (cd != null) for (k in 0 until cd.itemCount) uris.add(cd.getItemAt(k).uri) else data.data?.let { uris.add(it) }
                if (uris.isNotEmpty()) addFromUris(uris)
            }
            REQ_SAVE -> {
                val uri = data?.data
                val out = pendingOut
                if (res != RESULT_OK || uri == null || out == null) return
                saveTo(uri, out)
            }
        }
    }

    private fun newPage(): ScanPage = ScanPage(File(dir, "p_${System.nanoTime()}.jpg"))

    private fun detectInto(p: ScanPage) {
        val small = ScanProc.decode(p.file, 800)
        if (small != null) {
            val q = ScanProc.detect(small)
            if (q != null) p.quad = q
            p.detected = true
            small.recycle()
        }
    }

    private fun addFromCamera(f: File) {
        val busy = busyDialog(this, ui, "Processing photo…")
        Bg.io.execute {
            val p = newPage()
            val ok = ScanProc.importFile(f, p.file)
            if (ok) detectInto(p)
            f.delete()
            Bg.ui.post {
                busy.dismiss()
                if (ok) pages.add(p) else toast("Couldn't read that photo")
                saveSession()
                refresh()
                if (ok) grid.smoothScrollToPosition(pages.size - 1)
            }
        }
    }

    private fun addFromUris(uris: List<Uri>) {
        val busy = busyDialog(this, ui, "Adding ${uris.size} photo${if (uris.size == 1) "" else "s"}…")
        Bg.io.execute {
            val added = ArrayList<ScanPage>()
            var failed = 0
            for (u in uris) {
                val p = newPage()
                val ok = try {
                    ScanProc.importUri(applicationContext, u, p.file)
                } catch (e: Exception) {
                    false
                }
                if (ok) {
                    detectInto(p)
                    added.add(p)
                } else failed++
            }
            Bg.ui.post {
                busy.dismiss()
                pages.addAll(added)
                saveSession()
                refresh()
                if (failed > 0) toast("$failed photo${if (failed == 1) "" else "s"} couldn't be read")
            }
        }
    }

    // ------------------------------------------------------------------ creating the PDF

    private fun createDialog() {
        if (pages.isEmpty()) {
            toast("Add a page first")
            return
        }
        var sizeMode = 0
        var quality = 0
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), 0)
        val name = EditText(this)
        name.setText("Scan " + SimpleDateFormat("yyyy-MM-dd HH.mm", Locale.US).format(Date()))
        name.setTextColor(ui.text)
        name.setSingleLine(true)
        box.addView(name)
        box.addView(sectionLabel(this, ui, "PAGE SIZE"))
        box.addView(chipRow(this, ui, listOf("Fit scan", "A4", "Letter"), 0) { sizeMode = it })
        box.addView(sectionLabel(this, ui, "QUALITY"))
        box.addView(chipRow(this, ui, listOf("Standard", "High"), 0) { quality = it })
        val b = AlertDialog.Builder(this).setTitle("Create PDF").setView(box)
            .setPositiveButton("Save as new PDF") { _, _ ->
                val n = name.text.toString().trim().ifEmpty { "Scan" }
                runExport(n, sizeMode, quality) { f ->
                    pendingOut = f
                    pendingName = n
                    val i = Intent(Intent.ACTION_CREATE_DOCUMENT)
                    i.addCategory(Intent.CATEGORY_OPENABLE)
                    i.type = "application/pdf"
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                    i.putExtra(Intent.EXTRA_TITLE, n.replace(Regex("[\\\\/:*?\"<>|]"), "_") + ".pdf")
                    try {
                        @Suppress("DEPRECATION")
                        startActivityForResult(i, REQ_SAVE)
                    } catch (e: ActivityNotFoundException) {
                        toast("No file picker available")
                    }
                }
            }
            .setNegativeButton("Cancel", null)
        if (hasDoc) b.setNeutralButton("Add to open document") { _, _ ->
            runExport(name.text.toString().trim().ifEmpty { "Scan" }, sizeMode, quality) { f ->
                val uri = Uri.parse("content://$packageName.share/scan/" + Uri.encode(f.name))
                val r = Intent().setData(uri).putExtra("mode", "append")
                setResult(RESULT_OK, r)
                cleanupPages()
                finish()
            }
        }
        b.show()
    }

    private fun runExport(name: String, sizeMode: Int, quality: Int, then: (File) -> Unit) {
        val row = LinearLayout(this)
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(ui.dp(24), ui.dp(20), ui.dp(24), ui.dp(20))
        row.addView(ProgressBar(this), LinearLayout.LayoutParams(ui.dp(36), ui.dp(36)))
        val msg = ui.label("Building PDF…", 15f)
        msg.setPadding(ui.dp(16), 0, 0, 0)
        row.addView(msg)
        val d = AlertDialog.Builder(this).setView(row).setCancelable(false).create()
        d.show()
        val snapshot = pages.map { p ->
            val c = ScanPage(p.file)
            c.quad = p.quad.copyOf()
            c.filter = p.filter
            c.bright = p.bright
            c.contrast = p.contrast
            c
        }
        Bg.io.execute {
            val out = File(dir, "out_${System.nanoTime()}.pdf")
            var err: Throwable? = null
            try {
                ScanProc.exportPdf(snapshot, out, sizeMode, quality, name) { i ->
                    runOnUiThread { msg.text = "Page ${i + 1} of ${snapshot.size}…" }
                }
                if (out.length() < 64) throw IOException("The PDF came out empty")
            } catch (t: Throwable) {
                err = t
            }
            Bg.ui.post {
                d.dismiss()
                if (err != null) {
                    AlertDialog.Builder(this).setTitle("Couldn't build the PDF").setMessage(err.message ?: err.javaClass.simpleName).setPositiveButton("OK", null).show()
                } else then(out)
            }
        }
    }

    private fun saveTo(uri: Uri, out: File) {
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        } catch (_: Exception) {
        }
        Bg.io.execute {
            var err: Throwable? = null
            try {
                val o = contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Cannot write to this location")
                o.use { s -> out.inputStream().use { it.copyTo(s) } }
            } catch (t: Throwable) {
                err = t
            }
            Bg.ui.post {
                if (err != null) {
                    AlertDialog.Builder(this).setTitle("Couldn't save").setMessage(err.message ?: "Write failed").setPositiveButton("OK", null).show()
                } else {
                    out.delete()
                    setResult(RESULT_OK, Intent().setData(uri).putExtra("mode", "open"))
                    cleanupPages()
                    finish()
                }
            }
        }
    }

    private fun cleanupPages() {
        for (f in dir.listFiles() ?: emptyArray()) if (!f.name.startsWith("out_")) f.delete()
    }

    private fun confirmExit() {
        if (pages.isEmpty()) {
            cleanupPages()
            finish()
            return
        }
        AlertDialog.Builder(this).setTitle("Leave the scanner?")
            .setMessage("Your ${pages.size} page${if (pages.size == 1) "" else "s"} can be kept for later or discarded.")
            .setPositiveButton("Keep for later") { _, _ -> finish() }
            .setNegativeButton("Discard") { _, _ ->
                cleanupPages()
                finish()
            }
            .setNeutralButton("Cancel", null).show()
    }

    // ------------------------------------------------------------------ page editor

    private fun openEditor(index: Int, mode: Int) {
        if (index !in pages.indices) return
        val ed = Editor(index)
        editor = ed
        root.addView(ed.view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        ed.load()
        if (mode != 0) ed.switchMode(mode)
    }

    private inner class Editor(var index: Int) {
        val view = LinearLayout(this@ScanActivity)
        private val crop = CropView(this@ScanActivity, ui)
        private val preview = ImageView(this@ScanActivity)
        private val spinner = ProgressBar(this@ScanActivity)
        private val title: TextView
        private val cropPanel = LinearLayout(this@ScanActivity)
        private val enhPanel = LinearLayout(this@ScanActivity)
        var mode = 0
        private var gen = 0
        private val page get() = pages[index]

        init {
            view.orientation = LinearLayout.VERTICAL
            view.setBackgroundColor(ui.bg)
            view.isClickable = true

            val head = LinearLayout(this@ScanActivity)
            head.gravity = Gravity.CENTER_VERTICAL
            head.setBackgroundColor(ui.bar)
            head.elevation = ui.dpf(4f)
            val prev = ui.icon(Ic.UP) { go(-1) }
            prev.rotation = -90f
            val next = ui.icon(Ic.UP) { go(1) }
            next.rotation = 90f
            title = ui.label("", 16f, ui.text, true)
            title.gravity = Gravity.CENTER
            head.addView(prev)
            head.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            head.addView(next)
            head.addView(ui.button("Done", true) { done() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.setMargins(ui.dp(4), 0, ui.dp(10), 0) })
            view.addView(head, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(56)))

            view.addView(chipRow(this@ScanActivity, ui, listOf("Crop", "Enhance"), 0) { switchMode(it) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.topMargin = ui.dp(6); it.bottomMargin = ui.dp(6) })

            val stage = FrameLayout(this@ScanActivity)
            stage.setBackgroundColor(0xFF101114.toInt())
            stage.addView(crop, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            preview.scaleType = ImageView.ScaleType.FIT_CENTER
            preview.setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(16))
            preview.visibility = View.GONE
            stage.addView(preview, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            stage.addView(spinner, FrameLayout.LayoutParams(ui.dp(40), ui.dp(40), Gravity.CENTER))
            view.addView(stage, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

            val bar = LinearLayout(this@ScanActivity)
            bar.orientation = LinearLayout.VERTICAL
            bar.setBackgroundColor(ui.bar)
            bar.elevation = ui.dpf(8f)

            cropPanel.gravity = Gravity.CENTER
            cropPanel.setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8))
            action(cropPanel, Ic.WAND, "Auto-detect", false) { autoDetect() }
            action(cropPanel, Ic.CROP, "Whole photo", false) { crop.quad = floatArrayOf(0.02f, 0.02f, 0.98f, 0.02f, 0.98f, 0.98f, 0.02f, 0.98f); crop.invalidate() }
            action(cropPanel, Ic.ROTATE, "Rotate left", true) { rotate(false) }
            action(cropPanel, Ic.ROTATE, "Rotate right", false) { rotate(true) }
            bar.addView(cropPanel)

            enhPanel.orientation = LinearLayout.VERTICAL
            enhPanel.setPadding(0, ui.dp(8), 0, ui.dp(8))
            enhPanel.visibility = View.GONE
            buildEnh()
            bar.addView(enhPanel)
            view.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        /** Rebuilt for every page so the filter and sliders always show that page's own settings. */
        private fun buildEnh() {
            enhPanel.removeAllViews()
            enhPanel.addView(chipRow(this@ScanActivity, ui, listOf("Original", "Auto", "Grey", "B&W"), page.filter) {
                page.filter = it
                saveSession()
                updatePreview()
            })
            enhPanel.addView(sliderRow(this@ScanActivity, ui, "Brightness", -40f, 40f, page.bright * 100f, "") {
                page.bright = it / 100f
                updatePreview()
            })
            enhPanel.addView(sliderRow(this@ScanActivity, ui, "Contrast", 60f, 180f, page.contrast * 100f, "%") {
                page.contrast = it / 100f
                updatePreview()
            })
        }

        private fun action(parent: LinearLayout, ic: Ic, label: String, flip: Boolean, on: () -> Unit) {
            val c = LinearLayout(this@ScanActivity)
            c.orientation = LinearLayout.VERTICAL
            c.gravity = Gravity.CENTER
            c.background = ui.ripple(null)
            c.setPadding(ui.dp(8), ui.dp(4), ui.dp(8), ui.dp(4))
            val iv = ImageView(this@ScanActivity)
            iv.setImageDrawable(IconDrawable(ic, ui.text))
            if (flip) iv.scaleX = -1f
            c.addView(iv, LinearLayout.LayoutParams(ui.dp(26), ui.dp(26)))
            c.addView(ui.label(label, 11f, ui.sub))
            c.setOnClickListener { on() }
            parent.addView(c, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }

        fun load() {
            title.text = "Page ${index + 1} of ${pages.size}"
            buildEnh()
            spinner.visibility = View.VISIBLE
            val old = crop.bmp
            crop.setImage(null, page.quad)
            old?.recycle()
            val p = page
            val my = ++gen
            Bg.io.execute {
                val b = ScanProc.decode(p.file, 1500)
                if (b != null && !p.detected) {
                    val q = ScanProc.detect(b)
                    if (q != null) p.quad = q
                    p.detected = true
                }
                Bg.ui.post {
                    if (editor !== this || my != gen) {
                        b?.recycle()
                        return@post
                    }
                    spinner.visibility = if (mode == 1) View.VISIBLE else View.GONE
                    crop.setImage(b, p.quad)
                    if (mode == 1) updatePreview()
                }
            }
        }

        fun commit() {
            if (crop.bmp != null) page.quad = crop.quad.copyOf()
            saveSession()
        }

        fun switchMode(m: Int) {
            if (m == mode) return
            if (mode == 0) commit()
            mode = m
            cropPanel.visibility = if (m == 0) View.VISIBLE else View.GONE
            enhPanel.visibility = if (m == 1) View.VISIBLE else View.GONE
            crop.visibility = if (m == 0) View.VISIBLE else View.GONE
            preview.visibility = if (m == 1) View.VISIBLE else View.GONE
            if (m == 1) updatePreview() else spinner.visibility = View.GONE
        }

        private fun updatePreview() {
            val my = ++gen
            spinner.visibility = View.VISIBLE
            val snap = ScanPage(page.file)
            snap.quad = page.quad.copyOf()
            snap.filter = page.filter
            snap.bright = page.bright
            snap.contrast = page.contrast
            Bg.io.execute {
                val b = ScanProc.render(snap, 1200)
                Bg.ui.post {
                    if (editor !== this || my != gen) {
                        return@post
                    }
                    spinner.visibility = View.GONE
                    if (b != null) preview.setImageBitmap(b)
                }
            }
        }

        private fun autoDetect() {
            val p = page
            spinner.visibility = View.VISIBLE
            Bg.io.execute {
                val b = ScanProc.decode(p.file, 900)
                val q = if (b != null) ScanProc.detect(b) else null
                b?.recycle()
                Bg.ui.post {
                    spinner.visibility = View.GONE
                    if (editor !== this) return@post
                    if (q != null) {
                        crop.quad = q
                        crop.invalidate()
                    } else toast("Couldn't find the page edges. Drag the corners by hand.")
                }
            }
        }

        private fun rotate(cw: Boolean) {
            commit()
            spinner.visibility = View.VISIBLE
            val p = page
            Bg.io.execute {
                ScanProc.rotate(p, cw)
                Bg.ui.post {
                    if (editor === this) load()
                }
            }
        }

        fun go(delta: Int) {
            val n = index + delta
            if (n !in pages.indices) return
            commit()
            index = n
            load()
        }

        fun done() {
            commit()
            gen++
            root.removeView(view)
            editor = null
            crop.bmp?.recycle()
            refresh()
        }
    }
}
