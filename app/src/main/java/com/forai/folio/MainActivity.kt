package com.forai.folio

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.provider.DocumentsContract
import java.io.FileOutputStream
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.media.ExifInterface
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import android.graphics.PointF
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDChoice
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDRadioButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import java.io.File
import java.io.IOException
import kotlin.math.max
import kotlin.math.min

class MainActivity : Activity(), PdfView.Host, PageOps {
    private lateinit var ui: Ui
    private lateinit var root: FrameLayout
    private lateinit var topStack: LinearLayout
    private lateinit var floatRow: FrameLayout
    private lateinit var bottomWrap: LinearLayout
    private lateinit var pdf: PdfView
    private lateinit var home: ScrollView
    private lateinit var topBar: LinearLayout
    private lateinit var titleView: TextView
    private lateinit var undoBtn: ImageView
    private lateinit var redoBtn: ImageView
    private lateinit var saveBtn: ImageView
    private lateinit var searchBar: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var searchCount: TextView
    private lateinit var bottom: LinearLayout
    private lateinit var propsBar: LinearLayout
    private lateinit var propsColors: FrameLayout
    private lateinit var widthSeek: SeekBar
    private lateinit var widthLabel: TextView
    private lateinit var pageLabel: TextView
    private lateinit var scrubber: PageScrubber
    private lateinit var stampBar: TextView
    private lateinit var redactBar: TextView
    private lateinit var redactAllBtn: TextView
    private lateinit var bmBtn: ImageView
    private var bookmarks: MutableList<Bookmark> = ArrayList()
    private var exportAll = false
    private var exportPng = false
    private var exportDpi = 150
    private var copyShrink = false
    private var stampDef: Stamps.Def? = null
    private lateinit var modeBtn: ImageView
    private lateinit var selBar: LinearLayout
    private lateinit var annotBar: LinearLayout
    private val toolButtons = HashMap<Tool, ImageView>()
    private var shapeTool = Tool.RECT
    private lateinit var shapeBtn: ImageView

    private var doc: PdfDoc? = null
    private val store = AnnotStore()
    private var srcUri: Uri? = null
    private var docName = "document.pdf"
    private var structDirty = false
    private var chrome = true
    private var pagesPanel: PagesPanel? = null
    private var searchToken = 0
    private var selBefore: Annot? = null
    private var copyFlatten = false
    private var copyPassword: String? = null
    private var pendingCopyFile: File? = null
    private var pendingExtract: List<Int> = emptyList()
    private val draftRunnable = Runnable { writeDraft() }
    private var recoveryStale = false
    private var recoverFlag = false
    private var markClip: List<Annot> = emptyList()
    private var searchCase = false
    private var searchWord = false
    private lateinit var searchOpts: LinearLayout
    private lateinit var searchPage: TextView

    companion object {
        const val REQ_OPEN = 1
        const val REQ_MERGE = 2
        const val REQ_COPY = 3
        const val REQ_EXTRACT = 4
        const val REQ_IMAGE = 5
        const val REQ_SAVEAS = 6
        const val REQ_SCAN = 7
        const val REQ_TREE = 8

        /** Page changes are undoable for files up to this size; bigger ones would need too much storage. */
        const val UNDO_MAX = 150L * 1024 * 1024
    }

    // ------------------------------------------------------------------ lifecycle

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        ui = Ui(this)
        applyActivityTheme(this, ui)
        buildUi()
        setContentView(root)
        showHome()
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
                if (!handleBack()) finish()
            }
        }
        handleIntent(intent)
        showCrashIfAny()
        Backup.autoIfDue(this, appVersion(), false, { UndoToast.toast(this, it, UndoToast.Kind.ERROR) }) {}
        if (!Prefs.tourShown && intent?.data == null && intent?.action != Intent.ACTION_SEND) {
            Prefs.tourShown = true
            showTour(this)
        }
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        handleIntent(i)
    }

    private fun handleIntent(i: Intent?) {
        if (i == null) return
        if (i.action == Intent.ACTION_SEND) {
            @Suppress("DEPRECATION")
            val s = if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
            if (s != null) openExternal(s)
            return
        }
        val u = i.data ?: return
        if (i.action == Intent.ACTION_VIEW) openExternal(u)
    }

    /**
     * Files sent to Folio from other apps usually come with a permission that ends when Folio closes, so the
     * entry in Recent files would stop opening. Those are copied into Folio's own storage first.
     */
    private fun openExternal(u: Uri) {
        if (u.scheme != "content" || u.authority?.startsWith(packageName) == true || canKeepAccess(u)) {
            open(u)
            return
        }
        Bg.io.execute {
            var copy: File? = null
            var err: Throwable? = null
            try {
                copy = importCopy(u)
            } catch (t: Throwable) {
                err = t
            }
            Bg.ui.post {
                if (isFinishing) return@post
                if (copy != null) {
                    toast("Opened a copy kept inside Folio. Use Save a copy to put it somewhere else.")
                    open(Uri.fromFile(copy))
                } else error("Can't open this PDF", err)
            }
        }
    }

    private fun canKeepAccess(u: Uri): Boolean {
        for (flags in intArrayOf(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION, Intent.FLAG_GRANT_READ_URI_PERMISSION)) {
            try {
                contentResolver.takePersistableUriPermission(u, flags)
                return true
            } catch (_: Exception) {
            }
        }
        return false
    }

    private fun importCopy(u: Uri): File {
        var name = (queryName(u) ?: "document.pdf").replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifEmpty { "document.pdf" }
        if (!name.endsWith(".pdf", true)) name += ".pdf"
        if (name.length > 120) name = name.takeLast(120)
        val dir = File(filesDir, "opened/" + Integer.toHexString(u.toString().hashCode()))
        dir.mkdirs()
        val f = File(dir, name)
        if (f.exists() && f.length() > 8) return f // opened before: keep any edits saved into that copy
        val tmp = File(dir, "$name.part")
        (contentResolver.openInputStream(u) ?: throw IOException("Cannot read this file")).use { i ->
            tmp.outputStream().use { o -> i.copyTo(o) }
        }
        if (tmp.length() < 8) {
            tmp.delete()
            throw IOException("The file is empty")
        }
        tmp.renameTo(f)
        return f
    }

    override fun onConfigurationChanged(c: Configuration) {
        super.onConfigurationChanged(c)
        val page = pdf.currentPage
        val d = doc
        ui = Ui(this)
        applyActivityTheme(this, ui)
        buildUi()
        setContentView(root)
        if (d != null) showDoc(d, page) else showHome()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (!::pdf.isInitialized) return
        when {
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
                level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> pdf.trimMemory(true)
            level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> pdf.trimMemory(false)
        }
    }

    override fun onPause() {
        super.onPause()
        srcUri?.let { Prefs.setLastPage(it.toString(), pdf.currentPage) }
        Bg.ui.removeCallbacks(draftRunnable)
        if (doc != null && isDirty()) writeDraft()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) {
            val d = doc
            doc = null
            if (d != null) Bg.io.execute { d.close() }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (!handleBack()) super.onBackPressed()
    }

    private fun handleBack(): Boolean {
        if (searchBar.visibility == View.VISIBLE) {
            closeSearch()
            return true
        }
        if (pdf.textSel != null) {
            pdf.clearTextSelection()
            return true
        }
        if (pdf.selected != null) {
            pdf.select(null)
            return true
        }
        if (pdf.tool != Tool.VIEW) {
            setTool(Tool.VIEW)
            return true
        }
        if (doc != null && !chrome) {
            setChrome(true)
            return true
        }
        if (doc != null) {
            askClose()
            return true
        }
        return false
    }

    /** Back or Escape on an open document closes it, after asking. From the home screen, Back leaves the app. */
    private fun askClose() {
        if (doc == null) return
        val b = AlertDialog.Builder(this).setTitle("Close document?")
        if (isDirty()) {
            b.setMessage("$docName has changes that aren't saved.")
                .setPositiveButton("Save and close") { _, _ -> saveInPlace { closeNow() } }
                .setNegativeButton("Close without saving") { _, _ ->
                    srcUri?.let { draftFile(it).delete() }
                    store.dirty = false
                    structDirty = false
                    refreshSaveBadge()
                    closeNow()
                }
                .setNeutralButton("Cancel", null)
        } else {
            b.setMessage(docName)
                .setPositiveButton("Close") { _, _ -> closeNow() }
                .setNegativeButton("Cancel", null)
        }
        b.show()
    }

    private fun closeNow() {
        val d = doc
        doc = null
        if (d != null) Bg.io.execute { d.close() }
        pdf.setDocument(null, store, 0)
        store.list.clear()
        store.clearHistory()
        store.dirty = false
        structDirty = false
        bookmarks = ArrayList()
        srcUri = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        showHome()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_ESCAPE) {
            handleBack()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun isDirty() = store.dirty || structDirty
    private fun toast(m: String) = UndoToast.toast(this, m)

    private fun error(title: String, t: Throwable?) {
        if (isFinishing) return
        Crash.note(title, t)
        val msg = if (t is SecurityException) {
            "Folio no longer has access to this file. Open it again from your Files app, or from the app that sent it."
        } else t?.message ?: t?.javaClass?.simpleName ?: "Unknown error"
        AlertDialog.Builder(this).setTitle(title).setMessage(msg).setPositiveButton("OK", null).show()
    }

    // ------------------------------------------------------------------ UI construction

    private fun buildUi() {
        toolButtons.clear()
        root = FrameLayout(this)
        UndoToast.setRoot(root)
        root.setBackgroundColor(ui.bar)
        applyInsets(root, includeIme = false)
        topStack = LinearLayout(this)
        topStack.orientation = LinearLayout.VERTICAL

        // top bar
        topBar = LinearLayout(this)
        topBar.gravity = Gravity.CENTER_VERTICAL
        topBar.setBackgroundColor(ui.bar)
        topBar.elevation = ui.dpf(4f)
        titleView = ui.label("Folio", 17f, ui.text, true)
        titleView.maxLines = 1
        titleView.ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        titleView.setPadding(ui.dp(16), 0, ui.dp(8), 0)
        topBar.addView(titleView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        undoBtn = ui.icon(Ic.UNDO) { store.undo() }
        redoBtn = ui.icon(Ic.REDO) { store.redo() }
        topBar.addView(undoBtn)
        topBar.addView(redoBtn)
        topBar.addView(ui.icon(Ic.SEARCH) { toggleSearch() })
        saveBtn = ui.icon(Ic.SAVE)
        saveBtn.setOnClickListener { showSaveMenu(saveBtn) }
        topBar.addView(saveBtn)
        val moreBtn = ui.icon(Ic.MORE)
        moreBtn.setOnClickListener { showMenu(moreBtn) }
        topBar.addView(moreBtn)
        topStack.addView(topBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(56)))

        // search bar
        searchBar = LinearLayout(this)
        searchBar.gravity = Gravity.CENTER_VERTICAL
        searchBar.setBackgroundColor(ui.bar)
        searchBar.visibility = View.GONE
        searchInput = EditText(this)
        searchInput.hint = "Search in document"
        searchInput.setHintTextColor(ui.sub)
        searchInput.setTextColor(ui.text)
        searchInput.setSingleLine(true)
        searchInput.imeOptions = EditorInfo.IME_ACTION_SEARCH
        searchInput.setOnEditorActionListener { _, _, _ ->
            runSearch()
            true
        }
        searchBar.addView(searchInput, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).also { it.leftMargin = ui.dp(16) })
        searchCount = ui.label("", 13f, ui.sub)
        searchCount.setPadding(ui.dp(6), 0, ui.dp(6), 0)
        searchBar.addView(searchCount)
        redactAllBtn = ui.label("Redact all", 12f, ui.accent, true)
        redactAllBtn.setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8))
        redactAllBtn.visibility = View.GONE
        redactAllBtn.setOnClickListener { redactAllHits() }
        searchBar.addView(redactAllBtn)
        searchBar.addView(ui.icon(Ic.UP, ui.text, 40) { stepHit(-1) })
        searchBar.addView(ui.icon(Ic.DOWN, ui.text, 40) { stepHit(1) })
        searchBar.addView(ui.icon(Ic.CLOSE, ui.text, 40) { closeSearch() })
        topStack.addView(searchBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(48)))

        // search options: match case, whole word, results list
        searchOpts = LinearLayout(this)
        searchOpts.gravity = Gravity.CENTER_VERTICAL
        searchOpts.setBackgroundColor(ui.bar)
        searchOpts.setPadding(ui.dp(8), 0, ui.dp(12), 0)
        searchOpts.visibility = View.GONE
        val caseBtn = ui.label("Match case", 12f, if (searchCase) ui.accent else ui.sub, true)
        val wordBtn = ui.label("Whole word", 12f, if (searchWord) ui.accent else ui.sub, true)
        val listBtn = ui.label("Results list", 12f, ui.accent, true)
        for (b in listOf(caseBtn, wordBtn, listBtn)) b.setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8))
        caseBtn.setOnClickListener {
            searchCase = !searchCase
            caseBtn.setTextColor(if (searchCase) ui.accent else ui.sub)
            if (searchInput.text.isNotBlank()) runSearch()
        }
        wordBtn.setOnClickListener {
            searchWord = !searchWord
            wordBtn.setTextColor(if (searchWord) ui.accent else ui.sub)
            if (searchInput.text.isNotBlank()) runSearch()
        }
        listBtn.setOnClickListener { showSearchResults() }
        searchPage = ui.label("", 12f, ui.sub)
        searchPage.gravity = Gravity.END
        searchOpts.addView(caseBtn)
        searchOpts.addView(wordBtn)
        searchOpts.addView(listBtn)
        searchOpts.addView(searchPage, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        topStack.addView(searchOpts, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(36)))

        // document area
        val area = FrameLayout(this)
        floatRow = FrameLayout(this)
        pdf = PdfView(this)
        pdf.host = this
        pdf.night = Prefs.night
        pdf.canvasColor = ui.bg
        pdf.presetMode(try { ViewMode.valueOf(Prefs.viewMode) } catch (_: Exception) { ViewMode.SCROLL })
        pdf.presetSpread(Prefs.spread)
        area.addView(pdf, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        home = buildHome()
        area.addView(home, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        pageLabel = ui.label("", 12f, Color.WHITE, true)
        pageLabel.setPadding(ui.dp(12), ui.dp(6), ui.dp(12), ui.dp(6))
        pageLabel.background = ui.rounded(0xCC20232B.toInt(), 16)
        pageLabel.setOnClickListener { goToPageDialog() }
        floatRow.addView(pageLabel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).also {
            it.leftMargin = ui.dp(12)
            it.bottomMargin = ui.dp(12)
        })

        selBar = floatingBar()
        selBar.addView(barBtn(Ic.COPY) { copySelection() })
        for (hc in intArrayOf(0xFFFFD600.toInt(), 0xFF66BB6A.toInt(), 0xFFFF6FA5.toInt(), 0xFF4FC3F7.toInt())) {
            val dot = View(this)
            dot.background = ui.rounded(hc, 14, 1, ui.line)
            val dlp = LinearLayout.LayoutParams(ui.dp(28), ui.dp(28))
            dlp.setMargins(ui.dp(6), 0, ui.dp(6), 0)
            dot.setOnClickListener {
                Prefs.setColor("hl", hc)
                markup(Kind.HIGHLIGHT)
            }
            selBar.addView(dot, dlp)
        }
        selBar.addView(barBtn(Ic.UNDERLINE) { markup(Kind.UNDERLINE) })
        selBar.addView(barBtn(Ic.STRIKE) { markup(Kind.STRIKE) })
        selBar.addView(barBtn(Ic.REDACT) { redactSelection() })
        selBar.addView(barBtn(Ic.CLOSE) { pdf.clearTextSelection() })
        stampBar = ui.label("", 13f, Color.WHITE, true)
        stampBar.setPadding(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(10))
        stampBar.background = ui.rounded(0xE6202633.toInt(), 22)
        stampBar.visibility = View.GONE
        stampBar.setOnClickListener { openStamps() }
        floatRow.addView(stampBar, floatingParams())
        redactBar = ui.label("", 13f, Color.WHITE, true)
        redactBar.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10))
        redactBar.background = ui.rounded(0xF0B71C1C.toInt(), 22)
        redactBar.visibility = View.GONE
        redactBar.setOnClickListener { redactDialog() }
        floatRow.addView(redactBar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).also {
            it.rightMargin = ui.dp(12)
            it.bottomMargin = ui.dp(10)
        })
        floatRow.addView(selBar, floatingParams())

        annotBar = floatingBar()
        annotBar.addView(barBtn(Ic.STYLE) { pdf.selected?.let { openStyle(it) } })
        annotBar.addView(barBtn(Ic.TRASH) { deleteSelected() })
        annotBar.addView(barBtn(Ic.EDIT) { pdf.selected?.let { onEditText(it) } })
        annotBar.addView(barBtn(Ic.COPY) { duplicateSelected() })
        annotBar.addView(barBtn(Ic.MORE) { showMarkMenu() })
        annotBar.addView(barBtn(Ic.CHECK) { pdf.select(null) })
        floatRow.addView(annotBar, floatingParams())
        root.addView(area, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // bottom: properties + tools
        bottom = LinearLayout(this)
        bottom.orientation = LinearLayout.VERTICAL
        bottom.setBackgroundColor(ui.bar)
        bottom.elevation = ui.dpf(8f)

        val sRow = LinearLayout(this)
        sRow.gravity = Gravity.CENTER_VERTICAL
        modeBtn = ui.icon(Ic.SCROLL) { toggleMode() }
        sRow.addView(modeBtn)
        scrubber = PageScrubber(this, ui)
        scrubber.onSeek = { pdf.goToPage(it) }
        scrubber.onMarkTap = { openMarks(listOf(it)) }
        sRow.addView(scrubber, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bmBtn = ui.icon(Ic.BOOKMARK)
        bmBtn.setOnClickListener { toggleBookmark() }
        bmBtn.setOnLongClickListener {
            showBookmarks()
            true
        }
        sRow.addView(bmBtn)
        bottom.addView(sRow)
        updateModeIcon()

        propsBar = LinearLayout(this)
        propsBar.gravity = Gravity.CENTER_VERTICAL
        propsBar.visibility = View.GONE
        propsColors = FrameLayout(this)
        propsBar.addView(propsColors, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f))
        widthSeek = SeekBar(this)
        propsBar.addView(widthSeek, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        widthLabel = ui.label("", 12f, ui.sub)
        widthLabel.minWidth = ui.dp(34)
        widthLabel.setPadding(0, 0, ui.dp(12), 0)
        propsBar.addView(widthLabel)
        bottom.addView(propsBar)

        val tools = LinearLayout(this)
        tools.gravity = Gravity.CENTER
        tools.addView(ui.icon(Ic.PAGES) { showPages() }, toolLp())
        addTool(tools, Tool.SELECT, Ic.SELECT)
        addTool(tools, Tool.PEN, Ic.PEN)
        addTool(tools, Tool.MARKER, Ic.MARKER)
        shapeBtn = ui.icon(Ic.RECT)
        shapeBtn.setOnClickListener { pickShape(shapeBtn) }
        tools.addView(shapeBtn, toolLp())
        toolButtons[Tool.RECT] = shapeBtn
        addTool(tools, Tool.TEXT, Ic.TEXT)
        addTool(tools, Tool.NOTE, Ic.NOTE)
        tools.addView(ui.icon(Ic.IMAGE) { pickImage() }, toolLp())
        addTool(tools, Tool.SIGN, Ic.SIGN)
        val stampBtn = ui.icon(Ic.STAMP) { if (pdf.tool == Tool.STAMP) setTool(Tool.VIEW) else openStamps() }
        toolButtons[Tool.STAMP] = stampBtn
        tools.addView(stampBtn, toolLp())
        addTool(tools, Tool.ERASER, Ic.ERASER)
        addTool(tools, Tool.REDACT, Ic.REDACT)
        val hs = android.widget.HorizontalScrollView(this)
        hs.isHorizontalScrollBarEnabled = false
        hs.addView(tools)
        bottom.addView(hs, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(52)))
        // The bars float over the page instead of squeezing it, so showing or hiding them never resizes or reloads the document.
        bottomWrap = LinearLayout(this)
        bottomWrap.orientation = LinearLayout.VERTICAL
        bottomWrap.addView(floatRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        bottomWrap.addView(bottom, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(topStack, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        root.addView(bottomWrap, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        pdf.setInsets(ui.dp(56), ui.dp(60 + 52))

        widthSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                if (fromUser) applyWidth(p)
            }

            override fun onStartTrackingTouch(s: SeekBar) {
                selBefore = pdf.selected?.copy()
            }

            override fun onStopTrackingTouch(s: SeekBar) {
                val a = pdf.selected
                val b = selBefore
                if (a != null && b != null) store.modified(a, b)
                selBefore = null
                if (a == null) Prefs.setWidth(styleKey(pdf.tool), pdf.curWidth)
            }
        })
        store.onChange = { onStoreChanged() }
        updateUndoRedo()
    }

    private fun toolLp() = LinearLayout.LayoutParams(ui.dp(48), ui.dp(48))

    private fun addTool(row: LinearLayout, t: Tool, ic: Ic) {
        val b = ui.icon(ic) { setTool(if (pdf.tool == t) Tool.VIEW else t) }
        toolButtons[t] = b
        row.addView(b, toolLp())
    }

    private fun floatingBar(): LinearLayout {
        val l = LinearLayout(this)
        l.gravity = Gravity.CENTER
        l.background = ui.rounded(if (ui.dark) ui.chip else ui.bar, 26, 1, ui.line)
        l.elevation = ui.dpf(8f)
        l.setPadding(ui.dp(6), ui.dp(2), ui.dp(6), ui.dp(2))
        l.visibility = View.GONE
        return l
    }

    private fun floatingParams() = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).also { it.bottomMargin = ui.dp(10) }

    private fun barBtn(ic: Ic, on: () -> Unit) = ui.icon(ic, ui.text, 44, on)

    private fun buildHome(): ScrollView = buildHomeView(this, ui, object : HomeActions {
        override fun openPdf() = pickPdf(REQ_OPEN)
        override fun scan() = startScan()
        override fun themes() {
            showThemes()
        }
        override fun settings() = showSettings()
        override fun menu(anchor: View) = showMenu(anchor)
        override fun openRecent(uri: String) = open(Uri.parse(uri))
        override fun refresh() {
            if (doc == null) showHome()
        }
    })

    private fun showHome() {
        // rebuild so the recent list is current
        val parent = home.parent as? FrameLayout
        if (parent != null) {
            val idx = parent.indexOfChild(home)
            val scroll = home.scrollY
            parent.removeView(home)
            home = buildHome()
            parent.addView(home, idx, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            home.post { home.scrollTo(0, scroll) }
        }
        home.visibility = View.VISIBLE
        pdf.visibility = View.INVISIBLE
        pageLabel.visibility = View.GONE
        bottom.visibility = View.GONE
        setChrome(true, false)
        topStack.visibility = View.GONE
        root.background = Backdrop(ui)
        styleSystemBars(window, ui, ui.bg, ui.bg2)
    }

    private fun showThemes(onClosed: () -> Unit = {}) {
        themeDialog(this, { applyTheme() }, onClosed)
    }

    /** Rebuilds the screen in the newly picked theme, keeping the open document. */
    private fun applyTheme() {
        val page = pdf.currentPage
        val d = doc
        pagesPanel?.dismiss()
        pagesPanel = null
        ui = Ui(this)
        applyActivityTheme(this, ui)
        buildUi()
        setContentView(root)
        if (d != null) {
            showDoc(d, page)
            refreshSaveBadge()
        } else showHome()
    }

    private fun showDoc(d: PdfDoc, page: Int) {
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(root.windowToken, 0)
        home.visibility = View.GONE
        pdf.visibility = View.VISIBLE
        topStack.visibility = View.VISIBLE
        root.setBackgroundColor(ui.bar)
        styleSystemBars(window, ui, ui.bar, ui.bar)
        pageLabel.visibility = View.VISIBLE
        bottom.visibility = View.VISIBLE
        undoBtn.visibility = View.VISIBLE
        redoBtn.visibility = View.VISIBLE
        saveBtn.visibility = View.VISIBLE
        setChrome(true, false)
        titleView.text = docName
        pdf.setDocument(d, store, page)
        pageLabel.text = "${page + 1} / ${d.pageCount}"
        scrubber.count = d.pageCount
        scrubber.current = page
        refreshMarks()
        refreshRedactBar()
        updateBookmarkUi()
        updateUndoRedo()
        setTool(Tool.VIEW)
    }

    // ------------------------------------------------------------------ opening and closing

    private fun pickPdf(req: Int) {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = "application/pdf"
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(i, req)
        } catch (e: ActivityNotFoundException) {
            toast("No file picker available")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        val uri = data?.data
        if (res != RESULT_OK || uri == null) {
            if (req == REQ_COPY) pendingCopyFile = null
            return
        }
        when (req) {
            REQ_OPEN -> {
                try {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                } catch (_: Exception) {
                    try {
                        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    } catch (_: Exception) {
                    }
                }
                open(uri)
            }
            REQ_MERGE -> mergeFrom(uri, null)
            REQ_COPY -> writeCopy(uri)
            REQ_EXTRACT -> writeExtract(uri)
            REQ_IMAGE -> addImage(uri)
            REQ_SAVEAS -> writeSaveAs(uri)
            REQ_TREE -> writeImages(uri)
            REQ_SCAN -> if (data?.getStringExtra("mode") == "append") mergeFrom(uri, null) else open(uri)
            BackupScreen.REQ_PICK, BackupScreen.REQ_SAVE, BackupScreen.REQ_TREE -> backupScreen().onResult(req, uri)
        }
    }

    private fun queryName(uri: Uri): String? {
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) return c.getString(0)
            }
        } catch (_: Exception) {
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun querySize(uri: Uri): Long {
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) return c.getLong(0)
            }
        } catch (_: Exception) {
        }
        return 0L
    }

    fun open(uri: Uri, password: String? = null) {
        if (doc != null && password == null) confirmLeave { doOpen(uri, null) } else doOpen(uri, password)
    }

    private fun doOpen(uri: Uri, password: String?, recover: Boolean = false) {
        val rf = recoveryPdf(uri)
        if (!recover && password == null && rf.exists() && rf.length() > 64) {
            AlertDialog.Builder(this).setTitle("Recover unsaved changes?")
                .setMessage("Folio closed before your page changes to ${queryName(uri) ?: "this file"} were saved. Recover them?")
                .setPositiveButton("Recover") { _, _ -> doOpen(uri, null, true) }
                .setNegativeButton("Discard") { _, _ ->
                    dropRecovery(uri)
                    doOpen(uri, null)
                }
                .setNeutralButton("Cancel", null).show()
            return
        }
        recoverFlag = recover
        val big = querySize(uri) > 30L * 1024 * 1024
        val busy = busyDialog(this, ui, if (big) "Opening a large file…\nThis can take a little while" else "Opening…")
        Bg.io.execute {
            var d: PdfDoc? = null
            var err: Throwable? = null
            try {
                d = PdfDoc.open(applicationContext, if (recover) Uri.fromFile(rf) else uri, password)
            } catch (t: Throwable) {
                err = t
            }
            Bg.ui.post {
                busy.dismiss()
                if (isFinishing) {
                    d?.close()
                    return@post
                }
                when {
                    err != null && recover -> {
                        dropRecovery(uri)
                        toast("Couldn't recover those changes. Opening the saved file instead.")
                        doOpen(uri, null)
                    }
                    err is NeedPassword -> askPassword(uri, false)
                    err is BadPassword -> askPassword(uri, true)
                    err != null -> {
                        Prefs.removeRecent(uri.toString())
                        error("Can't open this PDF", err)
                    }
                    d != null -> attach(d, uri)
                }
            }
        }
    }

    private fun isLarge(d: PdfDoc) = d.pageCount > 500 || d.sourceSize > 40L * 1024 * 1024

    /** Said once when a big file opens, so slow searches and page changes don't look like a freeze. */
    private fun warnLarge(d: PdfDoc) {
        val mb = d.sourceSize / (1024 * 1024)
        val sb = StringBuilder()
        sb.append("${d.pageCount} pages, $mb MB.\n\n")
        sb.append("Reading and marking work as usual. A few things take longer:\n\n")
        sb.append("• Search reads every page the first time, and shows its progress.\n")
        sb.append("• Page changes (delete, move, rotate, crop, redact) rewrite the whole file; a progress box stays up until they finish.\n")
        if (d.sourceSize > UNDO_MAX) sb.append("• Page changes can't be undone in a file this big, so save a copy first if you are unsure.\n")
        if (d.pageCount > 0 && d.sourceSize / d.pageCount > 1_500_000L) sb.append("• This looks like scanned pages. \"Reduce file size\" when saving a copy makes it much lighter.\n")
        AlertDialog.Builder(this).setTitle("This is a large file").setMessage(sb.toString()).setPositiveButton("OK", null).show()
    }

    private fun askPassword(uri: Uri, wrong: Boolean) {
        textInputDialog(this, ui, if (wrong) "Wrong password, try again" else "Password required", "", false, "Password", true) { pw ->
            doOpen(uri, pw)
        }
    }

    private fun draftFile(uri: Uri): File {
        val dir = File(filesDir, "drafts")
        dir.mkdirs()
        return File(dir, uri.toString().hashCode().toString() + ".json")
    }

    private fun attach(d: PdfDoc, uri: Uri) {
        val old = doc
        doc = d
        if (old != null) Bg.io.execute { old.close() }
        pagesPanel?.dismiss()
        pagesPanel = null
        srcUri = uri
        docName = queryName(uri) ?: "document.pdf"
        store.list.clear()
        store.clearHistory()
        store.list.addAll(d.imported)
        structDirty = recoverFlag
        recoverFlag = false
        val df = draftFile(uri)
        if (df.exists()) {
            try {
                store.load(df.readText())
                toast("Restored your unsaved edits")
            } catch (_: Exception) {
                df.delete()
            }
        }
        store.dirty = df.exists()
        if (isLarge(d)) warnLarge(d)
        closeSearch()
        Prefs.addRecent(uri.toString(), docName)
        if (Prefs.keepAwake) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        bookmarks = Prefs.bookmarks(uri.toString())
        showDoc(d, if (Prefs.rememberPage) Prefs.lastPage(uri.toString()) else 0)
        updateBookmarkUi()
        makeThumb(d, uri.toString())
        refreshSaveBadge()
        if (d.readOnly) toast("This PDF's permissions don't allow editing. You can still read it.")
    }

    private fun confirmLeave(then: () -> Unit) {
        if (doc == null || !isDirty()) {
            then()
            return
        }
        AlertDialog.Builder(this).setTitle("Unsaved changes").setMessage("Save your changes to $docName first?")
            .setPositiveButton("Save") { _, _ -> saveInPlace(then) }
            .setNegativeButton("Discard") { _, _ ->
                srcUri?.let { draftFile(it).delete() }
                store.dirty = false
                structDirty = false
                refreshSaveBadge()
                then()
            }
            .setNeutralButton("Cancel", null).show()
    }

    private fun closeDocument() = askClose()

    // ------------------------------------------------------------------ drafts

    private fun onStoreChanged() {
        updateUndoRedo()
        refreshRedactBar()
        refreshMarks()
        refreshSaveBadge()
        pdf.refresh()
        val s = pdf.selected
        if (s != null && !store.list.contains(s)) pdf.select(null)
        Bg.ui.removeCallbacks(draftRunnable)
        Bg.ui.postDelayed(draftRunnable, 700)
    }

    private fun recoveryPdf(uri: Uri): File {
        val dir = File(filesDir, "recovery")
        dir.mkdirs()
        return File(dir, uri.toString().hashCode().toString() + ".pdf")
    }

    private fun dropRecovery(uri: Uri) {
        val rf = recoveryPdf(uri)
        rf.delete()
        File(rf.path + ".tmp").delete()
        draftFile(uri).delete()
    }

    private fun scheduleRecovery() {
        recoveryStale = true
        Bg.ui.removeCallbacks(draftRunnable)
        Bg.ui.postDelayed(draftRunnable, 1500)
    }

    /**
     * Keeps a working copy of the pages plus the marks, so nothing is lost if Folio is killed. The marks file is
     * written after the pages file, so the two always belong together.
     */
    private fun writeDraft() {
        val uri = srcUri ?: return
        val d = doc ?: return
        val f = draftFile(uri)
        val rf = recoveryPdf(uri)
        if (!structDirty && store.list.isEmpty() && !store.dirty) {
            f.delete()
            return
        }
        val needPdf = structDirty && recoveryStale
        if (structDirty && !needPdf && !rf.exists()) return
        if (needPdf) recoveryStale = false
        val json = store.toJson()
        Bg.io.execute {
            var ok = true
            try {
                if (needPdf) {
                    val tmp = File(rf.path + ".tmp")
                    d.saveWorking(tmp)
                    if (!tmp.renameTo(rf)) {
                        tmp.copyTo(rf, overwrite = true)
                        tmp.delete()
                    }
                }
                f.writeText(json)
            } catch (_: Throwable) {
                ok = false
            }
            if (!ok && needPdf) Bg.ui.post { recoveryStale = true }
        }
    }

    private fun updateUndoRedo() {
        ui.setTint(undoBtn, if (store.canUndo) ui.text else ui.sub)
        ui.setTint(redoBtn, if (store.canRedo) ui.text else ui.sub)
        undoBtn.alpha = if (store.canUndo) 1f else 0.45f
        redoBtn.alpha = if (store.canRedo) 1f else 0.45f
    }

    // ------------------------------------------------------------------ saving

    private fun safeName(): String {
        val n = docName.replace(Regex("[^A-Za-z0-9._ -]"), "_")
        return if (n.endsWith(".pdf", true)) n else "$n.pdf"
    }

    private fun markSaved() {
        store.dirty = false
        structDirty = false
        refreshSaveBadge()
        srcUri?.let { draftFile(it).delete() }
        toast("Saved")
    }

    private fun saveInPlace(done: (() -> Unit)?) {
        val d = doc ?: return
        val uri = srcUri ?: return
        if (!isDirty()) {
            toast("No changes to save")
            done?.invoke()
            return
        }
        val busy = busyDialog(this, ui, "Saving…")
        val list = ArrayList(store.list)
        Bg.io.execute {
            val tmp = File(cacheDir, "save_${System.nanoTime()}.pdf")
            var err: Throwable? = null
            var exported = false
            var wrote = false
            try {
                d.export(list, false, null, tmp)
                if (tmp.length() < 64) throw IOException("The saved file came out empty")
                exported = true
                val out = contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Cannot write to this location")
                out.use { o -> tmp.inputStream().use { it.copyTo(o) } }
                wrote = true
            } catch (t: Throwable) {
                err = t
            }
            Bg.ui.post {
                busy.dismiss()
                if (wrote) {
                    tmp.delete()
                    markSaved()
                    done?.invoke()
                } else if (exported) {
                    pendingCopyFile = tmp
                    copyFlatten = false
                    copyPassword = null
                    AlertDialog.Builder(this).setTitle("Can't write to the original file")
                        .setMessage("${err?.message ?: "Write failed"}\n\nSave a copy somewhere else instead?")
                        .setPositiveButton("Save a copy") { _, _ -> launchCopyPicker() }
                        .setNegativeButton("Cancel") { _, _ -> pendingCopyFile = null }.show()
                } else error("Couldn't save", err)
            }
        }
    }

    private fun showSaveMenu(anchor: View) {
        if (doc == null) return
        val m = RoundMenu(this, anchor)
        m.menu.add(1, 1, 0, "Save")
        m.menu.add(2, 2, 0, "Save as new…")
        m.menu.add(3, 3, 0, "Save a copy…")
        m.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> saveInPlace(null)
                2 -> createDoc(REQ_SAVEAS, safeName().removeSuffix(".pdf") + "-new.pdf")
                3 -> copyDialog()
            }
            true
        }
        m.show()
    }

    /** Save as new: writes a new file and keeps working on that one from now on. */
    private fun writeSaveAs(uri: Uri) {
        val d = doc ?: return
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        } catch (_: Exception) {
        }
        val busy = busyDialog(this, ui, "Saving…")
        val list = ArrayList(store.list)
        Bg.io.execute {
            var err: Throwable? = null
            val tmp = File(cacheDir, "new_${System.nanoTime()}.pdf")
            try {
                d.export(list, false, null, tmp)
                if (tmp.length() < 64) throw IOException("The saved file came out empty")
                val out = contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Cannot write to this location")
                out.use { o -> tmp.inputStream().use { it.copyTo(o) } }
            } catch (t: Throwable) {
                err = t
            }
            tmp.delete()
            Bg.ui.post {
                busy.dismiss()
                if (err != null) error("Couldn't save the new file", err) else {
                    srcUri?.let { dropRecovery(it) }
                    srcUri = uri
                    docName = queryName(uri) ?: docName
                    titleView.text = docName
                    Prefs.addRecent(uri.toString(), docName)
                    Prefs.setBookmarks(uri.toString(), bookmarks)
                    makeThumb(d, uri.toString())
                    store.dirty = false
                    structDirty = false
                    refreshSaveBadge()
                    toast("Saved as $docName")
                }
            }
        }
    }

    private fun refreshSaveBadge() {
        if (doc != null && !isDirty()) srcUri?.let { dropRecovery(it) }
        (saveBtn.drawable as? IconDrawable)?.let {
            it.badge = doc != null && isDirty()
            it.invalidateSelf()
        }
    }

    private fun copyDialog() {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0)
        val flat = CheckBox(this)
        flat.text = "Flatten (burn marks and form fields into the pages)"
        flat.setTextColor(ui.text)
        val pw = EditText(this)
        pw.hint = "Password (optional)"
        pw.setHintTextColor(ui.sub)
        pw.setTextColor(ui.text)
        pw.setSingleLine(true)
        pw.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        val shrink = CheckBox(this)
        shrink.text = "Reduce file size (re-compress large pictures)"
        shrink.setTextColor(ui.text)
        box.addView(flat)
        box.addView(shrink)
        box.addView(pw)
        AlertDialog.Builder(this).setTitle("Save a copy").setView(box)
            .setPositiveButton("Choose location") { _, _ ->
                copyFlatten = flat.isChecked
                copyShrink = shrink.isChecked
                copyPassword = pw.text.toString().ifEmpty { null }
                pendingCopyFile = null
                launchCopyPicker()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun createDoc(req: Int, name: String) {
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = "application/pdf"
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        i.putExtra(Intent.EXTRA_TITLE, name)
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(i, req)
        } catch (e: ActivityNotFoundException) {
            toast("No file picker available")
        }
    }

    private fun launchCopyPicker() = createDoc(REQ_COPY, safeName().removeSuffix(".pdf") + "-edited.pdf")

    private fun writeCopy(uri: Uri) {
        val d = doc ?: return
        val busy = busyDialog(this, ui, "Saving copy…")
        val list = ArrayList(store.list)
        val pre = pendingCopyFile
        val flat = copyFlatten
        val pw = copyPassword
        val shrink = copyShrink
        pendingCopyFile = null
        Bg.io.execute {
            var err: Throwable? = null
            var outSize = 0L
            val tmp = pre ?: File(cacheDir, "copy_${System.nanoTime()}.pdf")
            try {
                if (pre == null) d.export(list, flat, pw, tmp, shrink)
                outSize = tmp.length()
                val out = contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Cannot write to this location")
                out.use { o -> tmp.inputStream().use { it.copyTo(o) } }
            } catch (t: Throwable) {
                err = t
            }
            tmp.delete()
            Bg.ui.post {
                busy.dismiss()
                if (err != null) error("Couldn't save the copy", err) else {
                    fun mb(b: Long) = String.format("%.1f MB", b / 1048576.0)
                    toast(if (shrink && pre == null) "Copy saved: ${mb(d.sourceSize)} → ${mb(outSize)}" else "Copy saved")
                    if (pre != null) markSaved()
                }
            }
        }
    }

    private fun exportTemp(flatten: Boolean, folder: String, then: (File) -> Unit) {
        val d = doc ?: return
        val busy = busyDialog(this, ui, "Preparing…")
        val list = ArrayList(store.list)
        Bg.io.execute {
            var err: Throwable? = null
            val dir = File(cacheDir, folder)
            dir.mkdirs()
            val f = File(dir, safeName())
            try {
                d.export(list, flatten, null, f)
            } catch (t: Throwable) {
                err = t
            }
            Bg.ui.post {
                busy.dismiss()
                if (err != null) error("Couldn't prepare the file", err) else then(f)
            }
        }
    }

    private fun share() = exportTemp(false, "share") { f ->
        val uri = Uri.parse("content://$packageName.share/" + Uri.encode(f.name))
        val i = Intent(Intent.ACTION_SEND)
        i.type = "application/pdf"
        i.putExtra(Intent.EXTRA_STREAM, uri)
        i.clipData = ClipData.newRawUri(f.name, uri)
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(i, "Share PDF"))
    }

    private fun print() = exportTemp(true, "print") { f ->
        val pm = getSystemService(Context.PRINT_SERVICE) as PrintManager
        pm.print(docName, object : PrintDocumentAdapter() {
            override fun onLayout(o: PrintAttributes?, n: PrintAttributes?, c: CancellationSignal?, cb: LayoutResultCallback, e: Bundle?) {
                if (c?.isCanceled == true) {
                    cb.onLayoutCancelled()
                    return
                }
                cb.onLayoutFinished(PrintDocumentInfo.Builder(f.name).setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).setPageCount(PrintDocumentInfo.PAGE_COUNT_UNKNOWN).build(), true)
            }

            override fun onWrite(pages: Array<PageRange>?, dest: ParcelFileDescriptor, c: CancellationSignal?, cb: WriteResultCallback) {
                try {
                    java.io.FileOutputStream(dest.fileDescriptor).use { out -> f.inputStream().use { it.copyTo(out) } }
                    cb.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                } catch (t: Throwable) {
                    cb.onWriteFailed(t.message)
                }
            }
        }, null)
    }

    // ------------------------------------------------------------------ menu

    private fun showMenu(anchor: View) {
        val m = RoundMenu(this, anchor)
        m.menu.add(1, 1, 0, "Open PDF…")
        m.menu.add(13, 13, 0, "Scan to PDF…")
        if (doc != null) {
            m.menu.add(2, 2, 0, "Contents")
            m.menu.add(3, 3, 0, "Go to page…")
            m.menu.add(11, 11, 0, "Marks list…")
            m.menu.add(19, 19, 0, "Comments list…")
            m.menu.add(20, 20, 0, if (pdf.autoSpeed > 0f) "Stop auto-scroll" else "Auto-scroll…")
            m.menu.add(5, 5, 0, "Save a copy…")
            m.menu.add(6, 6, 0, "Share")
            m.menu.add(7, 7, 0, "Print")
            m.menu.add(9, 9, 0, "Close document")
        }
        if (doc != null) {
            m.menu.add(17, 17, 0, "Bookmarks…")
            m.menu.add(16, 16, 0, "More tools…")
        }
        m.menu.add(15, 15, 0, "Settings")
        m.setOnMenuItemClickListener { it ->
            when (it.itemId) {
                1 -> pickPdf(REQ_OPEN)
                2 -> doc?.let { d -> showContents(d) }
                3 -> goToPageDialog()
                5 -> copyDialog()
                6 -> share()
                7 -> print()
                9 -> closeDocument()
                11 -> {
                    val pgs = store.list.map { it.page }.distinct().sorted()
                    if (pgs.isEmpty()) toast("No marks yet") else openMarks(pgs)
                }
                20 -> if (pdf.autoSpeed > 0f) pdf.stopAuto() else autoScrollDialog()
                19 -> openComments()
                13 -> startScan()
                15 -> showSettings()
                16 -> toolsDialog()
                17 -> showBookmarks()
            }
            true
        }
        m.show()
    }

    private fun showContents(d: PdfDoc) {
        val busy = busyDialog(this, ui, "Reading contents…")
        Bg.io.execute {
            val items = try {
                d.outline()
            } catch (t: Throwable) {
                emptyList()
            }
            Bg.ui.post {
                busy.dismiss()
                outlineDialog(this, ui, items) { pdf.goToPage(it) }
            }
        }
    }

    private fun goToPageDialog() {
        val d = doc ?: return
        textInputDialog(this, ui, "Go to page (1–${d.pageCount})", "", false, "Page number") { s ->
            val n = s.trim().toIntOrNull()
            if (n != null && n in 1..d.pageCount) pdf.goToPage(n - 1) else toast("Enter a number between 1 and ${d.pageCount}")
        }
    }

    // ------------------------------------------------------------------ search

    private fun toggleSearch() {
        if (doc == null) return
        if (searchBar.visibility == View.VISIBLE) {
            closeSearch()
            return
        }
        searchBar.visibility = View.VISIBLE
        searchOpts.visibility = View.VISIBLE
        searchInput.requestFocus()
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(searchInput, 0)
    }

    private fun closeSearch() {
        redactAllBtn.visibility = View.GONE
        searchToken++
        searchBar.visibility = View.GONE
        searchOpts.visibility = View.GONE
        searchPage.text = ""
        searchCount.text = ""
        pdf.hits = emptyList()
        pdf.hitIndex = -1
        pdf.refresh()
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(searchInput.windowToken, 0)
    }

    private fun runSearch() {
        val d = doc ?: return
        val q = searchInput.text.toString().trim()
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(searchInput.windowToken, 0)
        if (q.isEmpty()) return
        val token = ++searchToken
        searchCount.text = "Searching…"
        val startPage = pdf.currentPage
        Bg.io.execute {
            val hits = d.search(q, searchCase, searchWord, { p, n ->
                Bg.ui.post { if (token == searchToken) searchCount.text = "Searching… $p/$n" }
            }) { token != searchToken }
            Bg.ui.post {
                if (token != searchToken) return@post
                pdf.hits = hits
                redactAllBtn.visibility = if (hits.isEmpty()) View.GONE else View.VISIBLE
                if (hits.isEmpty()) {
                    pdf.hitIndex = -1
                    searchCount.text = "No results"
                } else {
                    var first = hits.indexOfFirst { it.page >= startPage }
                    if (first < 0) first = 0
                    pdf.hitIndex = first
                    gotoHit()
                }
                pdf.refresh()
            }
        }
    }

    private fun showSearchResults() {
        if (pdf.hits.isEmpty()) {
            toast("Search for something first")
            return
        }
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(searchInput.windowToken, 0)
        showSearchResultsDialog(this, ui, pdf.hits, pdf.hitIndex) { i ->
            pdf.hitIndex = i
            gotoHit()
            pdf.refresh()
        }
    }

    private fun stepHit(delta: Int) {
        val n = pdf.hits.size
        if (n == 0) return
        pdf.hitIndex = ((pdf.hitIndex + delta) % n + n) % n
        gotoHit()
    }

    private fun gotoHit() {
        val h = pdf.hits.getOrNull(pdf.hitIndex) ?: return
        searchCount.text = "${pdf.hitIndex + 1}/${pdf.hits.size}"
        val here = pdf.hits.count { it.page == h.page }
        searchPage.text = "Page ${h.page + 1}: $here match${if (here == 1) "" else "es"}"
        val r = RectF(h.rects[0])
        for (x in h.rects) r.union(x)
        pdf.showRect(h.page, r)
    }

    // ------------------------------------------------------------------ tools

    private fun canEdit(): Boolean {
        val d = doc ?: return false
        if (d.readOnly) {
            toast("This PDF's permissions don't allow editing")
            return false
        }
        return true
    }

    private fun styleKey(t: Tool) = when (t) {
        Tool.PEN -> "pen"
        Tool.MARKER -> "marker"
        Tool.TEXT -> "text"
        Tool.NOTE -> "note"
        else -> "shape"
    }

    private fun defaultColor(t: Tool) = when (t) {
        Tool.MARKER, Tool.NOTE -> 0xFFFFD600.toInt()
        Tool.TEXT -> 0xFF000000.toInt()
        else -> 0xFFE53935.toInt()
    }

    private fun defaultWidth(t: Tool) = when (t) {
        Tool.MARKER -> 14f
        Tool.TEXT -> 16f
        else -> 2.5f
    }

    private fun widthRange(t: Tool) = when (t) {
        Tool.MARKER -> Pair(6f, 36f)
        Tool.TEXT -> Pair(8f, 60f)
        else -> Pair(0.5f, 14f)
    }

    private fun setTool(t: Tool) {
        if (t != Tool.VIEW && !canEdit()) return
        if (t != Tool.VIEW && !chrome) setChrome(true)
        stampBar.visibility = if (t == Tool.STAMP) View.VISIBLE else View.GONE
        if (t == Tool.REDACT) toast("Drag over what to remove. Nothing is removed until you apply.")
        pdf.tool = t
        for ((k, b) in toolButtons) {
            val on = k == t || (k == Tool.RECT && t in listOf(Tool.RECT, Tool.OVAL, Tool.LINE, Tool.ARROW))
            ui.setTint(b, if (on) Color.WHITE else ui.text)
            b.background = ui.ripple(if (on) ui.rounded(ui.accent, 24) else null)
        }
        if (t in listOf(Tool.RECT, Tool.OVAL, Tool.LINE, Tool.ARROW)) shapeTool = t
        val key = styleKey(t)
        pdf.curColor = Prefs.color(key, defaultColor(t))
        pdf.curWidth = Prefs.width(key, defaultWidth(t))
        when (t) {
            Tool.PEN, Tool.MARKER, Tool.RECT, Tool.OVAL, Tool.LINE, Tool.ARROW, Tool.NOTE ->
                showProps(pdf.curColor, pdf.curWidth, t, t != Tool.NOTE)
            else -> if (pdf.selected == null) propsBar.visibility = View.GONE
        }
        if (t == Tool.SIGN && Prefs.signature() == null) signatureDialog(this, ui) { toast("Tap the page to place your signature") }
    }

    private fun openStamps() {
        if (!canEdit()) return
        showStampPicker(this, ui) { def ->
            stampDef = def
            setTool(Tool.STAMP)
            stampBar.text = "Stamping: ${def.label}  ·  tap the page  ·  tap here to change"
        }
    }

    private fun startScan() {
        val i = Intent(this, ScanActivity::class.java)
        i.putExtra("hasDoc", doc != null)
        @Suppress("DEPRECATION")
        startActivityForResult(i, REQ_SCAN)
    }

    private fun pickShape(v: View) {
        val m = RoundMenu(this, v)
        m.menu.add(1, 1, 0, "Rectangle")
        m.menu.add(2, 2, 0, "Oval")
        m.menu.add(3, 3, 0, "Line")
        m.menu.add(4, 4, 0, "Arrow")
        m.setOnMenuItemClickListener {
            val t = when (it.itemId) {
                1 -> Tool.RECT
                2 -> Tool.OVAL
                3 -> Tool.LINE
                else -> Tool.ARROW
            }
            val ic = when (t) {
                Tool.RECT -> Ic.RECT
                Tool.OVAL -> Ic.OVAL
                Tool.LINE -> Ic.LINE
                else -> Ic.ARROW
            }
            shapeBtn.setImageDrawable(IconDrawable(ic, ui.text))
            setTool(t)
            true
        }
        m.show()
    }

    private var propsRange = Pair(0.5f, 14f)

    private fun showProps(color: Int, width: Float, t: Tool?, withWidth: Boolean, a: Annot? = null) {
        propsBar.visibility = View.VISIBLE
        propsColors.removeAllViews()
        propsColors.addView(colorRow(this, ui, color) { c -> applyColor(c) })
        widthSeek.visibility = if (withWidth) View.VISIBLE else View.INVISIBLE
        widthLabel.visibility = widthSeek.visibility
        val range = if (a != null) (if (a.kind == Kind.TEXT) Pair(8f, 60f) else if (a.marker) Pair(6f, 36f) else Pair(0.5f, 14f)) else widthRange(t ?: Tool.PEN)
        propsRange = range
        widthSeek.max = 100
        widthSeek.progress = (((width - range.first) / (range.second - range.first)) * 100).toInt().coerceIn(0, 100)
        widthLabel.text = fmt(width)
    }

    private fun fmt(v: Float) = if (v >= 10) v.toInt().toString() else String.format("%.1f", v)

    private fun applyColor(c: Int) {
        val sel = pdf.selection()
        if (sel.isNotEmpty()) {
            val before = sel.map { Pair(it, it.copy()) }
            for (a in sel) a.color = c
            store.modifiedAll(before)
        } else {
            pdf.curColor = c
            Prefs.setColor(styleKey(pdf.tool), c)
        }
    }

    private fun applyWidth(p: Int) {
        val w = propsRange.first + (propsRange.second - propsRange.first) * p / 100f
        widthLabel.text = fmt(w)
        val sel = pdf.selection()
        if (sel.isNotEmpty()) {
            for (a in sel) {
                if (a.kind == Kind.TEXT) {
                    val ow = a.stampWidth()
                    val oh = a.stampHeight()
                    a.fontSize = w
                    if (a.stamp) a.rescaleStamp(ow, oh) else a.fit()
                } else a.width = w
            }
            pdf.refresh()
        } else pdf.curWidth = w
    }

    // ------------------------------------------------------------------ PdfView.Host

    override fun onPage(page: Int, count: Int) {
        pageLabel.text = "${page + 1} / $count"
        pdf.contentDescription = "Page ${page + 1} of $count"
        scrubber.count = count
        scrubber.current = page
        updateBookmarkUi()
    }

    private fun updateModeIcon() {
        val book = pdf.mode == ViewMode.BOOK
        modeBtn.setImageDrawable(IconDrawable(if (book) Ic.BOOK else Ic.SCROLL, if (book) ui.accent else ui.text))
        modeBtn.contentDescription = if (book) "Switch to scroll view" else "Switch to book view"
    }

    private fun autoScrollDialog() {
        if (doc == null) return
        if (pdf.mode != ViewMode.SCROLL) {
            toast("Auto-scroll works in scroll view")
            return
        }
        val names = arrayOf("Slow", "Medium", "Fast", "Very fast", "Stop")
        val speeds = floatArrayOf(20f, 45f, 85f, 150f, 0f)
        AlertDialog.Builder(this).setTitle("Auto-scroll")
            .setItems(names) { _, i ->
                if (speeds[i] <= 0f) {
                    pdf.stopAuto()
                } else if (pdf.startAuto(speeds[i])) {
                    toast("Tap the page to stop")
                }
            }.show()
    }

    private fun toggleMode() {
        if (doc == null) return
        val m = if (pdf.mode == ViewMode.SCROLL) ViewMode.BOOK else ViewMode.SCROLL
        pdf.setMode(m)
        Prefs.viewMode = m.name
        updateModeIcon()
        toast(if (m == ViewMode.BOOK) "Book view: swipe sideways for the next page" else "Scroll view")
    }

    private fun refreshMarks() {
        scrubber.marks = MarkKinds.summarize(store.list)
    }

    private fun openMarks(pages: List<Int>) {
        val d = doc ?: return
        MarksPanel(this, ui, d, store, pages) { a -> locate(a) }.show()
    }

    private fun locate(a: Annot) {
        pdf.locate(a.page, a.bounds())
        pdf.flash(a)
    }

    override fun onTapEmpty() = setChrome(!chrome)

    private fun setChrome(show: Boolean, animate: Boolean = true) {
        chrome = show
        val ty = if (show) 0f else -topStack.height.toFloat()
        val by = if (show) 0f else bottom.height.toFloat()
        val al = if (show) 1f else 0f
        if (animate) {
            topStack.animate().translationY(ty).alpha(al).setDuration(170).start()
            bottom.animate().translationY(by).alpha(al).setDuration(170).start()
        } else {
            topStack.animate().cancel()
            bottom.animate().cancel()
            topStack.translationY = ty
            topStack.alpha = al
            bottom.translationY = by
            bottom.alpha = al
        }
    }

    override fun onTextSelection(sel: TextSel?) {
        selBar.visibility = if (sel != null) View.VISIBLE else View.GONE
    }

    override fun onAnnotSelected(a: Annot?) {
        annotBar.visibility = if (a != null) View.VISIBLE else View.GONE
        if (a == null) {
            if (pdf.tool == Tool.SELECT) propsBar.visibility = View.GONE
            return
        }
        annotBar.getChildAt(2).visibility = if (a.kind == Kind.TEXT || a.kind == Kind.NOTE) View.VISIBLE else View.GONE
        if (a.kind == Kind.IMAGE) {
            propsBar.visibility = View.GONE
            return
        }
        val hasWidth = !(a.kind == Kind.HIGHLIGHT || a.kind == Kind.UNDERLINE || a.kind == Kind.STRIKE || a.kind == Kind.NOTE)
        showProps(a.color, if (a.kind == Kind.TEXT) a.fontSize else a.width, null, hasWidth, a)
    }

    override fun onMessage(m: String) = toast(m)

    override fun onGroupChanged(count: Int) {
        if (count > 1) toast("$count marks selected")
    }

    override fun onLink(l: LinkItem) {
        if (l.page != null) {
            pdf.goToPage(l.page)
            return
        }
        val u = l.uri ?: return
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)))
        } catch (e: Exception) {
            toast("Can't open this link")
        }
    }

    override fun onPlace(tool: Tool, page: Int, x: Float, y: Float) {
        val d = doc ?: return
        val g = d.geoms.getOrNull(page) ?: return
        when (tool) {
            Tool.TEXT -> {
                val a = Annot(page, Kind.TEXT)
                loadTextStyle(a)
                val w = min(220f, g.dispW - 8f).coerceAtLeast(60f)
                val left = x.coerceIn(2f, max(2f, g.dispW - w - 2f))
                a.rects.add(RectF(left, y, left + w, y))
                a.fit()
                textEditorDialog(this, ui, a, "New text") { t ->
                    t.fit()
                    val bottomEdge = t.rects[0].bottom
                    if (bottomEdge > g.dispH) t.move(0f, g.dispH - bottomEdge)
                    saveTextStyle(t)
                    store.add(t)
                    setTool(Tool.SELECT)
                    pdf.select(t)
                }
            }
            Tool.NOTE -> textInputDialog(this, ui, "Note", "", true) { s ->
                val a = Annot(page, Kind.NOTE)
                a.color = pdf.curColor
                a.text = s
                val left = x.coerceIn(0f, g.dispW - 20f)
                val top = y.coerceIn(0f, g.dispH - 20f)
                a.rects.add(RectF(left, top, left + 20f, top + 20f))
                store.add(a)
            }
            Tool.STAMP -> {
                val def = stampDef ?: return
                val a = Stamps.create(def, page, x, y, g.dispW, g.dispH)
                if (a == null) {
                    toast("Draw your initials first")
                    openStamps()
                    return
                }
                store.add(a)
            }
            Tool.SIGN -> {
                val sig = Prefs.signature()
                if (sig == null) {
                    signatureDialog(this, ui) { toast("Tap the page to place your signature") }
                    return
                }
                val w = min(150f, g.dispW - 8f)
                var maxY = 0f
                for (s in sig) for (p in s) maxY = max(maxY, p.y)
                val h = maxY * w
                val a = Annot(page, Kind.INK)
                a.color = 0xFF1A237E.toInt()
                a.width = 2f
                val ox = (x - w / 2).coerceIn(0f, max(0f, g.dispW - w))
                val oy = (y - h / 2).coerceIn(0f, max(0f, g.dispH - h))
                for (s in sig) a.strokes.add(ArrayList(s.map { PointF(ox + it.x * w, oy + it.y * w) }))
                store.add(a)
                setTool(Tool.SELECT)
                pdf.select(a)
            }
            else -> {}
        }
    }

    override fun onEditText(a: Annot) {
        if (!canEdit()) return
        if (a.kind == Kind.TEXT) {
            textEditorDialog(this, ui, a.copy(), "Edit text") { t ->
                val before = a.copy()
                val ow = a.stampWidth()
                val oh = a.stampHeight()
                a.assign(t)
                if (a.stamp) a.rescaleStamp(ow, oh) else a.fit()
                saveTextStyle(a)
                store.modified(a, before)
            }
            return
        }
        openThread(a)
    }

    private fun editNote(a: Annot) {
        if (!canEdit()) return
        textInputDialog(this, ui, "Note", a.text, true) { s ->
            val before = a.copy()
            a.text = s
            store.modified(a, before)
        }
    }

    private fun openStyle(a: Annot) {
        if (!canEdit()) return
        if (a.kind == Kind.TEXT) {
            onEditText(a)
            return
        }
        val before = a.copy()
        val beforeJson = a.toJson().toString()
        styleDialog(this, ui, a, { pdf.refresh() }) {
            if (a.toJson().toString() != beforeJson) store.modified(a, before)
            if (pdf.selected === a) onAnnotSelected(a)
        }
    }

    private fun loadTextStyle(a: Annot) {
        val js = try {
            Prefs.textStyle?.let { JSONObject(it) }
        } catch (_: Exception) {
            null
        }
        a.fontSize = js?.optDouble("size", 16.0)?.toFloat() ?: 16f
        a.color = js?.optInt("color", Color.BLACK) ?: Color.BLACK
        a.family = js?.optInt("family", 0) ?: 0
        a.bold = js?.optBoolean("bold", false) ?: false
        a.italic = js?.optBoolean("italic", false) ?: false
        a.align = js?.optInt("align", 0) ?: 0
        a.fill = js?.optInt("fill", 0) ?: 0
        a.fillAlpha = js?.optDouble("fillA", 1.0)?.toFloat() ?: 1f
        a.border = js?.optDouble("border", 0.0)?.toFloat() ?: 0f
        a.borderColor = js?.optInt("borderColor", Color.BLACK) ?: Color.BLACK
        a.radius = js?.optDouble("radius", 0.0)?.toFloat() ?: 0f
    }

    private fun saveTextStyle(a: Annot) {
        Prefs.textStyle = JSONObject().put("size", a.fontSize.toDouble()).put("color", a.color).put("family", a.family)
            .put("bold", a.bold).put("italic", a.italic).put("align", a.align).put("fill", a.fill)
            .put("fillA", a.fillAlpha.toDouble()).put("border", a.border.toDouble()).put("borderColor", a.borderColor)
            .put("radius", a.radius.toDouble()).toString()
    }

    // ------------------------------------------------------------------ pictures

    private fun pickImage() {
        if (!canEdit()) return
        val i = Intent(Intent.ACTION_GET_CONTENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = "image/*"
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(i, REQ_IMAGE)
        } catch (e: ActivityNotFoundException) {
            toast("No gallery or file picker available")
        }
    }

    private class Img(val bytes: ByteArray, val w: Int, val h: Int)

    private fun decodeImage(uri: Uri): Img {
        val bounds = BitmapFactory.Options()
        bounds.inJustDecodeBounds = true
        (contentResolver.openInputStream(uri) ?: throw IOException("Cannot open image")).use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > 2400) sample *= 2
        val o = BitmapFactory.Options()
        o.inSampleSize = sample
        var bmp = (contentResolver.openInputStream(uri) ?: throw IOException("Cannot open image")).use { BitmapFactory.decodeStream(it, null, o) }
            ?: throw IOException("This image format is not supported")
        val orient = try {
            contentResolver.openInputStream(uri)?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) } ?: ExifInterface.ORIENTATION_NORMAL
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
        val sc = if (longest > 1600) 1600f / longest else 1f
        if (deg != 0f || sc != 1f) {
            val m = Matrix()
            m.postScale(sc, sc)
            m.postRotate(deg)
            bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        }
        val out = ByteArrayOutputStream()
        if (bmp.hasAlpha()) bmp.compress(Bitmap.CompressFormat.PNG, 100, out) else bmp.compress(Bitmap.CompressFormat.JPEG, 88, out)
        return Img(out.toByteArray(), bmp.width, bmp.height)
    }

    private fun addImage(uri: Uri) {
        val d = doc ?: return
        val page = pdf.currentPage
        val g = d.geoms.getOrNull(page) ?: return
        val busy = busyDialog(this, ui, "Adding picture…")
        Bg.io.execute {
            var img: Img? = null
            var err: Throwable? = null
            try {
                img = decodeImage(uri)
            } catch (t: Throwable) {
                err = t
            }
            Bg.ui.post {
                busy.dismiss()
                if (err != null || img == null) {
                    error("Couldn't add the picture", err)
                    return@post
                }
                var w = min(g.dispW * 0.5f, 260f)
                var h = w * img.h / img.w
                if (h > g.dispH * 0.8f) {
                    h = g.dispH * 0.8f
                    w = h * img.w / img.h
                }
                val c = pdf.viewCenterOnPage(page)
                val left = (c.x - w / 2).coerceIn(0f, max(0f, g.dispW - w))
                val top = (c.y - h / 2).coerceIn(0f, max(0f, g.dispH - h))
                val a = Annot(page, Kind.IMAGE)
                a.image = img.bytes
                a.rects.add(RectF(left, top, left + w, top + h))
                store.add(a)
                setTool(Tool.SELECT)
                pdf.select(a)
            }
        }
    }

    override fun onForm(w: FormWidget) {
        if (!canEdit()) return
        val f = w.field
        when (f) {
            is PDTextField -> textInputDialog(this, ui, f.partialName ?: "Field", f.valueAsString ?: "", f.isMultiline) { s ->
                formEdit { f.setValue(s) }
            }
            is PDCheckBox -> formEdit { if (f.isChecked) f.unCheck() else f.check() }
            is PDRadioButton -> {
                val vals = f.onValues.toList()
                if (vals.isEmpty()) return
                AlertDialog.Builder(this).setTitle(f.partialName ?: "Choose")
                    .setItems(vals.toTypedArray()) { _, i -> formEdit { f.setValue(vals[i]) } }.show()
            }
            is PDChoice -> {
                val disp = f.optionsDisplayValues
                val exp = f.optionsExportValues
                if (disp.isEmpty()) return
                AlertDialog.Builder(this).setTitle(f.partialName ?: "Choose")
                    .setItems(disp.toTypedArray()) { _, i -> formEdit { f.setValue(if (i < exp.size) exp[i] else disp[i]) } }.show()
            }
            else -> toast("This field type can't be edited here")
        }
    }

    private fun formEdit(block: () -> Unit) {
        val d = doc ?: return
        val undoable = d.sourceSize <= UNDO_MAX
        val marksBefore = if (undoable) store.snapshotMarks() else null
        val bmBefore = if (undoable) snapshotBookmarks() else null
        val busy = busyDialog(this, ui, "Updating…")
        Bg.io.execute {
            var err: Throwable? = null
            var snap: File? = null
            try {
                if (undoable) snap = d.snapshot()
                d.editForm(block)
            } catch (t: Throwable) {
                err = t
            }
            Bg.ui.post {
                busy.dismiss()
                val sn = snap
                if (err != null) {
                    sn?.delete()
                    error("Couldn't update the field", err)
                } else {
                    structDirty = true
                    refreshSaveBadge()
                    pdf.clearCaches()
                    pdf.refresh()
                    if (sn != null && marksBefore != null && bmBefore != null) recordStep(sn, marksBefore, bmBefore) else scheduleRecovery()
                }
            }
        }
    }

    // ------------------------------------------------------------------ text selection and annotation actions

    private fun copySelection() {
        val s = pdf.textSel ?: return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("PDF text", s.text()))
        toast("Copied")
        pdf.clearTextSelection()
    }

    private fun markup(kind: Kind) {
        val s = pdf.textSel ?: return
        if (!canEdit()) return
        val a = Annot(s.page, kind)
        a.color = if (kind == Kind.HIGHLIGHT) Prefs.color("hl", 0xFFFFD600.toInt()) else 0xFFE53935.toInt()
        for (r in s.lineRects()) a.rects.add(RectF(r))
        store.add(a)
        pdf.clearTextSelection()
    }

    private fun deleteSelected() {
        val sel = pdf.selection()
        if (sel.isEmpty()) return
        pdf.select(null)
        if (sel.size == 1) store.remove(sel[0]) else store.removeAll(sel)
    }

    private fun duplicateSelected() {
        val sel = pdf.selection()
        if (sel.isEmpty()) return
        val out = sel.map { a ->
            val c = a.copy()
            c.id = java.util.UUID.randomUUID().toString()
            c.move(14f, 14f)
            c.date = System.currentTimeMillis()
            c.replies = ArrayList()
            c
        }
        store.addAll(out)
        pdf.selectGroup(out)
    }

    private fun showMarkMenu() {
        val sel = pdf.selection()
        if (sel.isEmpty()) return
        val names = ArrayList<String>()
        val acts = ArrayList<() -> Unit>()
        if (sel.size == 1) {
            names.add("Comment or reply…")
            acts.add { openThread(sel[0]) }
        }
        names.add(if (pdf.multiMode) "Stop selecting several" else "Select several marks")
        acts.add { if (pdf.multiMode) pdf.stopMulti() else pdf.startMulti() }
        names.add("Select all marks on this page")
        acts.add { pdf.selectAllOnPage(pdf.currentPage) }
        names.add("Copy")
        acts.add { copyMarks() }
        if (markClip.isNotEmpty()) {
            names.add("Paste on this page")
            acts.add { pasteMarks() }
        }
        AlertDialog.Builder(this).setTitle(if (sel.size > 1) "${sel.size} marks" else "Mark")
            .setItems(names.toTypedArray()) { _, i -> acts[i]() }.show()
    }

    private fun copyMarks() {
        val sel = pdf.selection()
        if (sel.isEmpty()) return
        markClip = sel.map { it.copy() }
        toast(if (sel.size == 1) "Mark copied" else "${sel.size} marks copied")
    }

    /** Pastes the copied marks into the middle of the page being viewed, as one undo step. */
    private fun pasteMarks() {
        if (!canEdit()) return
        val d = doc ?: return
        if (markClip.isEmpty()) return
        val pg = pdf.currentPage
        if (d.geoms.getOrNull(pg) == null) return
        val box = RectF(markClip[0].bounds())
        for (k in 1 until markClip.size) box.union(markClip[k].bounds())
        val c = pdf.viewCenterOnPage(pg)
        val dx = c.x - box.centerX()
        val dy = c.y - box.centerY()
        val out = markClip.map { o ->
            val n = o.copy()
            n.id = java.util.UUID.randomUUID().toString()
            n.page = pg
            n.move(dx, dy)
            n.date = System.currentTimeMillis()
            n.replies = ArrayList()
            n
        }
        store.addAll(out)
        pdf.selectGroup(out)
    }

    /** The comment thread under one mark: the note itself, then the replies with author and date. */
    private fun openThread(a: Annot) {
        showThreadDialog(this, ui, a, if (a.kind == Kind.NOTE) ({ editNote(a) }) else null,
            { s ->
                if (canEdit()) {
                    val before = a.copy()
                    a.replies.add(Reply(Prefs.author.ifBlank { "Me" }, System.currentTimeMillis(), s))
                    store.modified(a, before)
                    openThread(a)
                }
            },
            { idx ->
                if (canEdit() && idx in a.replies.indices) {
                    val before = a.copy()
                    a.replies.removeAt(idx)
                    store.modified(a, before)
                    openThread(a)
                }
            })
    }

    private fun openComments() {
        val list = store.list.filter { it.kind == Kind.NOTE || it.replies.isNotEmpty() }
        if (list.isEmpty()) {
            toast("No comments yet")
            return
        }
        showCommentsList(this, ui, list) { a ->
            locate(a)
            openThread(a)
        }
    }

    // ------------------------------------------------------------------ crash reports and settings

    private fun showCrashIfAny() {
        if (Crash.pendingCrash() == null) return
        AlertDialog.Builder(this).setTitle("Folio closed unexpectedly last time")
            .setMessage("Share the report so the problem can be fixed. It only holds the error details and your phone model.")
            .setPositiveButton("Share report") { _, _ ->
                shareReport()
                Crash.clearCrash()
            }
            .setNeutralButton("Copy") { _, _ ->
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Folio report", Crash.report()))
                toast("Report copied")
                Crash.clearCrash()
            }
            .setNegativeButton("Dismiss") { _, _ -> Crash.clearCrash() }.show()
    }

    private fun shareReport() {
        val i = Intent(Intent.ACTION_SEND)
        i.type = "text/plain"
        i.putExtra(Intent.EXTRA_SUBJECT, "Folio problem report")
        i.putExtra(Intent.EXTRA_TEXT, Crash.report())
        startActivity(Intent.createChooser(i, "Share report"))
    }

    private fun showSettings() {
        val v = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: ""
        } catch (_: Exception) {
            ""
        }
        val actions = object : SettingsActions {
            override fun themes(settings: Dialog) {
                val before = Prefs.theme
                showThemes {
                    // reopen so Settings picks up the new colours
                    if (Prefs.theme != before) {
                        settings.dismiss()
                        showSettings()
                    }
                }
            }

            override fun tour() = showTour(this@MainActivity)
            override fun report() {
                shareReport()
            }

            override fun backup() {
                backupScreen().show()
            }
        }
        settingsDialog(this, ui, v, actions) { applySettings() }
    }

    private var backupUi: BackupScreen? = null

    private fun appVersion(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: ""
    } catch (_: Exception) {
        ""
    }

    private fun backupScreen(): BackupScreen {
        val b = backupUi ?: BackupScreen(this, ui) { backupRestored() }
        backupUi = b
        return b
    }

    /** After a restore: pick up the new bookmarks, theme and settings. */
    private fun backupRestored() {
        srcUri?.let { bookmarks = Prefs.bookmarks(it.toString()) }
        applyTheme()
        applySettings()
        backupUi = null
    }

    private fun applySettings() {
        pdf.night = Prefs.night
        if (doc != null && Prefs.keepAwake) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val m = try {
            ViewMode.valueOf(Prefs.viewMode)
        } catch (_: Exception) {
            ViewMode.SCROLL
        }
        pdf.setSpread(Prefs.spread)
        if (doc != null && m != pdf.mode) pdf.setMode(m) else pdf.presetMode(m)
        updateModeIcon()
        if (doc == null) showHome()
    }

    // ------------------------------------------------------------------ bookmarks

    private fun saveBookmarks() {
        srcUri?.let { Prefs.setBookmarks(it.toString(), bookmarks) }
        updateBookmarkUi()
    }

    private fun updateBookmarkUi() {
        val on = doc != null && bookmarks.any { it.page == pdf.currentPage }
        (bmBtn.drawable as? IconDrawable)?.let {
            it.filled = on
            it.color = if (on) ui.accent else ui.text
            it.invalidateSelf()
        }
        scrubber.bookmarks = bookmarks.map { it.page }.toSet()
    }

    private fun toggleBookmark() {
        if (doc == null) return
        val p = pdf.currentPage
        val ex = bookmarks.firstOrNull { it.page == p }
        if (ex != null) {
            bookmarks.remove(ex)
            toast("Bookmark removed")
        } else {
            bookmarks.add(Bookmark(p, "Page ${p + 1}"))
            bookmarks.sortBy { it.page }
            toast("Bookmarked page ${p + 1}")
        }
        saveBookmarks()
    }

    private fun showBookmarks() {
        if (doc == null) return
        bookmarksDialog(this, ui, bookmarks, pdf.currentPage, { pdf.goToPage(it) }) { saveBookmarks() }
    }

    private fun bmAfterDelete(pages: List<Int>) {
        for (p in pages.sortedDescending()) {
            bookmarks.removeAll { it.page == p }
            for (b in bookmarks) if (b.page > p) b.page--
        }
        saveBookmarks()
    }

    private fun bmAfterMove(from: Int, to: Int) {
        for (b in bookmarks) {
            val p = b.page
            b.page = when {
                p == from -> to
                from < to && p in (from + 1)..to -> p - 1
                from > to && p in to until from -> p + 1
                else -> p
            }
        }
        saveBookmarks()
    }

    private fun bmAfterInsert(at: Int) {
        for (b in bookmarks) if (b.page >= at) b.page++
        saveBookmarks()
    }

    private fun makeThumb(d: PdfDoc, key: String) {
        Bg.io.execute {
            try {
                val g = d.geoms[0]
                val w = 220
                val sc = w / g.dispW
                val h = max((g.dispH * sc).toInt(), 1)
                val bmp = d.render(0, sc, 0, 0, w, h)
                if (bmp != null) {
                    val dir = File(filesDir, "thumbs")
                    dir.mkdirs()
                    FileOutputStream(File(dir, key.hashCode().toString() + ".jpg")).use { bmp.compress(Bitmap.CompressFormat.JPEG, 82, it) }
                    bmp.recycle()
                }
                Prefs.setRecentPages(key, d.pageCount)
            } catch (_: Throwable) {
            }
        }
    }

    // ------------------------------------------------------------------ redaction

    private fun refreshRedactBar() {
        val n = store.list.count { it.kind == Kind.REDACT }
        redactBar.visibility = if (n > 0) View.VISIBLE else View.GONE
        if (n > 0) redactBar.text = "$n redaction${if (n == 1) "" else "s"} pending  ·  Apply"
    }

    private fun redactSelection() {
        val s = pdf.textSel ?: return
        if (!canEdit()) return
        val a = Annot(s.page, Kind.REDACT)
        for (r in s.lineRects()) a.rects.add(RectF(r.left - 1f, r.top - 1f, r.right + 1f, r.bottom + 1f))
        store.add(a)
        pdf.clearTextSelection()
        toast("Marked for redaction. Nothing is removed until you apply.")
    }

    private fun redactAllHits() {
        if (!canEdit()) return
        val list = ArrayList<Annot>()
        for (h in pdf.hits) {
            val a = Annot(h.page, Kind.REDACT)
            for (r in h.rects) a.rects.add(RectF(r.left - 1f, r.top - 1f, r.right + 1f, r.bottom + 1f))
            list.add(a)
        }
        if (list.isEmpty()) return
        store.addAll(list)
        toast("${list.size} match${if (list.size == 1) "" else "es"} marked. Review them, then apply.")
    }

    private fun redactDialog() {
        if (!canEdit()) return
        val reds = store.list.filter { it.kind == Kind.REDACT }
        if (reds.isEmpty()) return
        val map = HashMap<Int, ArrayList<RectF>>()
        for (a in reds) map.getOrPut(a.page) { ArrayList() }.addAll(a.rects.map { RectF(it) })
        val hidden = store.list.filter { o -> o.kind != Kind.REDACT && map[o.page]?.any { r -> RectF.intersects(o.bounds(), r) } == true }
        val msg = "${reds.size} redaction${if (reds.size == 1) "" else "s"} on ${map.size} page${if (map.size == 1) "" else "s"} will be blacked out for good.\n\n" +
            "• Those pages become pictures, so their text can no longer be searched or selected.\n" +
            "• Form fields are flattened and the document info is cleared.\n" +
            (if (hidden.isNotEmpty()) "• ${hidden.size} other mark${if (hidden.size == 1) "" else "s"} under the boxes will be deleted.\n" else "") +
            "\nOnce you save, this cannot be undone."
        fun run(dpi: Int) {
            pageOp("Redacting…", true, { it.applyRedactions(map, dpi) }) {
                store.removeSilently(reds + hidden)
                toast("Redactions applied. Save the file to keep them.")
                pagesPanel?.reload()
            }
        }
        AlertDialog.Builder(this).setTitle("Apply redactions?").setMessage(msg)
            .setPositiveButton("Redact") { _, _ -> run(200) }
            .setNeutralButton("Redact, sharper") { _, _ -> run(300) }
            .setNegativeButton("Cancel", null).show()
    }

    // ------------------------------------------------------------------ page tools

    private fun toolsDialog() {
        val d = doc ?: return
        val items = arrayOf("Crop pages…", "Page numbers…", "Watermark…", "Export as pictures…", "Document info…", "Apply redactions…")
        AlertDialog.Builder(this).setTitle("More tools").setItems(items) { _, i ->
            when (i) {
                0 -> cropTool(d)
                1 -> numbersTool(d)
                2 -> watermarkTool(d)
                3 -> exportPicturesTool()
                4 -> infoTool(d)
                5 -> if (store.list.any { it.kind == Kind.REDACT }) redactDialog() else toast("Use the redact tool to mark areas first")
            }
        }.show()
    }

    private fun cropTool(d: PdfDoc) {
        if (!canEdit()) return
        val cur = pdf.currentPage
        val g = d.geoms.getOrNull(cur) ?: return
        cropDialog(this, ui, g.dispW, g.dispH) { all, l, t, r, b ->
            val pages = if (all) (0 until d.pageCount).toList() else listOf(cur)
            pageOp("Cropping…", true, { doc2 -> doc2.editPages { pdd, geoms -> PageTools.crop(pdd, geoms, pages, l, t, r, b) } }) {
                for (p in pages) store.pageCropped(p, l, t)
            }
        }
    }

    private fun numbersTool(d: PdfDoc) {
        if (!canEdit()) return
        numbersDialog(this, ui) { fmt, pos, size, start ->
            pageOp("Adding page numbers…", true, { doc2 -> doc2.editPages { pdd, geoms -> PageTools.numbers(pdd, geoms, fmt, pos, size, 28f, start, 0xFF333333.toInt()) } }) {
                toast("Page numbers added")
            }
        }
    }

    private fun watermarkTool(d: PdfDoc) {
        if (!canEdit()) return
        watermarkDialog(this, ui) { text, size, color, alpha, angle ->
            val pages = (0 until d.pageCount).toList()
            pageOp("Adding watermark…", true, { doc2 -> doc2.editPages { pdd, geoms -> PageTools.watermark(pdd, geoms, pages, text, size, color, alpha, angle) } }) {
                toast("Watermark added")
            }
        }
    }

    private fun infoTool(d: PdfDoc) {
        if (!canEdit()) return
        docInfoDialog(this, ui, d.info()) { t, a, s, k ->
            Bg.io.execute {
                d.setInfo(t, a, s, k)
                Bg.ui.post {
                    structDirty = true
                    refreshSaveBadge()
                    toast("Document info updated. Save to keep it.")
                }
            }
        }
    }

    private fun exportPicturesTool() {
        exportImagesDialog(this, ui) { all, png, dpi ->
            exportAll = all
            exportPng = png
            exportDpi = dpi
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            try {
                @Suppress("DEPRECATION")
                startActivityForResult(i, REQ_TREE)
            } catch (e: ActivityNotFoundException) {
                toast("No folder picker available")
            }
        }
    }

    private fun writeImages(tree: Uri) {
        val d = doc ?: return
        val pages = if (exportAll) (0 until d.pageCount).toList() else listOf(pdf.currentPage)
        val png = exportPng
        val dpi = exportDpi
        val list = ArrayList(store.list)
        val base = safeName().removeSuffix(".pdf")
        val (dlg, msg) = progressDialog(this, ui, "Exporting…")
        Bg.io.execute {
            var err: Throwable? = null
            try {
                val docId = DocumentsContract.getTreeDocumentId(tree)
                val parent = DocumentsContract.buildDocumentUriUsingTree(tree, docId)
                for ((n, i) in pages.withIndex()) {
                    runOnUiThread { msg.text = "Page ${n + 1} of ${pages.size}…" }
                    val g = d.geoms[i]
                    val scale = min(dpi / 72f, 5000f / max(g.dispW, g.dispH))
                    val w = max((g.dispW * scale).toInt(), 1)
                    val h = max((g.dispH * scale).toInt(), 1)
                    val bmp = d.render(i, scale, 0, 0, w, h) ?: throw IOException("Couldn't draw page ${i + 1}")
                    val cv = android.graphics.Canvas(bmp)
                    cv.scale(scale, scale)
                    for (a in list) if (a.page == i) a.draw(cv)
                    val out = ByteArrayOutputStream()
                    if (png) bmp.compress(Bitmap.CompressFormat.PNG, 100, out) else bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
                    bmp.recycle()
                    val name = base + "-p" + (i + 1).toString().padStart(3, '0') + (if (png) ".png" else ".jpg")
                    val child = DocumentsContract.createDocument(contentResolver, parent, if (png) "image/png" else "image/jpeg", name)
                        ?: throw IOException("Couldn't create a file in that folder")
                    (contentResolver.openOutputStream(child) ?: throw IOException("Couldn't write to that folder")).use { it.write(out.toByteArray()) }
                }
            } catch (t: Throwable) {
                err = t
            }
            Bg.ui.post {
                dlg.dismiss()
                if (err != null) error("Couldn't export the pictures", err) else toast("Exported ${pages.size} picture${if (pages.size == 1) "" else "s"}")
            }
        }
    }

    // ------------------------------------------------------------------ pages

    private fun showPages() {
        val d = doc ?: return
        val p = PagesPanel(this, ui, d, this)
        pagesPanel = p
        p.show()
    }

    private fun snapshotBookmarks() = bookmarks.map { Pair(it.page, it.name) }

    private fun restoreBookmarks(l: List<Pair<Int, String>>) {
        bookmarks = ArrayList(l.map { Bookmark(it.first, it.second) })
        saveBookmarks()
    }

    /** Adds a finished page change to the undo history, next to the mark edits. */
    private fun recordStep(snap: File, marksBefore: List<Pair<Annot, Annot>>, bmBefore: List<Pair<Int, String>>) {
        val step = PageStep(snap, marksBefore, store.snapshotMarks(), bmBefore, snapshotBookmarks())
        scheduleRecovery()
        store.addPageStep(AnnotStore.Cmd({ runStep(step, true) }, { runStep(step, false) }, true, { step.release() }))
    }

    /** Undoes or redoes one page change by putting the saved pages, marks and bookmarks back. */
    private fun runStep(step: PageStep, undo: Boolean) {
        val d = doc ?: return
        store.busy = true
        val busy = busyDialog(this, ui, if (undo) "Undoing…" else "Redoing…")
        Bg.io.execute {
            var err: Throwable? = null
            try {
                if (undo && step.after == null) step.after = d.snapshot()
                val f = (if (undo) step.before else step.after) ?: throw IOException("Nothing to restore")
                d.restore(f)
            } catch (t: Throwable) {
                err = t
            }
            Bg.ui.post {
                busy.dismiss()
                store.busy = false
                if (err != null) {
                    error("Couldn't undo that", err)
                } else {
                    store.restoreMarks(if (undo) step.marksBefore else step.marksAfter)
                    restoreBookmarks(if (undo) step.bmBefore else step.bmAfter)
                    structDirty = true
                    scheduleRecovery()
                    refreshSaveBadge()
                    pagesPanel?.reload()
                    pdf.clearCaches()
                    pdf.structureChanged()
                    scrubber.count = d.pageCount
                    onPage(min(pdf.currentPage, d.pageCount - 1), d.pageCount)
                    refreshMarks()
                }
            }
        }
    }

    private fun pageOp(label: String, structural: Boolean, work: (PdfDoc) -> Unit, after: () -> Unit) {
        if (!canEdit()) return
        val d = doc ?: return
        val undoable = d.sourceSize <= UNDO_MAX
        val marksBefore = if (undoable) store.snapshotMarks() else null
        val bmBefore = if (undoable) snapshotBookmarks() else null
        val busy = busyDialog(this, ui, if (isLarge(d)) "$label\nLarge file, this can take a while" else label)
        Bg.io.execute {
            var err: Throwable? = null
            var snap: File? = null
            try {
                if (undoable) snap = d.snapshot()
                work(d)
            } catch (t: Throwable) {
                err = t
                val s = snap
                // A change that failed halfway is rolled back so the document is never left half edited.
                if (s != null && t !is NeedPassword && t !is BadPassword) {
                    try {
                        d.restore(s)
                    } catch (_: Throwable) {
                    }
                }
            }
            Bg.ui.post {
                busy.dismiss()
                val sn = snap
                if (err is NeedPassword || err is BadPassword) {
                    sn?.delete()
                    toast("Password required")
                } else if (err != null) {
                    sn?.delete()
                    error("Couldn't complete that", err)
                } else {
                    structDirty = true
                    refreshSaveBadge()
                    srcUri?.let { draftFile(it).delete() }
                    store.keepHistory = sn != null
                    after()
                    store.keepHistory = false
                    pdf.clearCaches()
                    if (structural) pdf.structureChanged() else pdf.refresh()
                    scrubber.count = d.pageCount
                    onPage(min(pdf.currentPage, d.pageCount - 1), d.pageCount)
                    refreshMarks()
                    if (sn != null && marksBefore != null && bmBefore != null) {
                        recordStep(sn, marksBefore, bmBefore)
                    } else {
                        scheduleRecovery()
                        toast("This file is too large to undo page changes")
                    }
                }
            }
        }
    }

    override fun goTo(p: Int) = pdf.goToPage(p)

    override fun rotate(pages: List<Int>) {
        val d = doc ?: return
        val old = pages.map { d.geoms[it] }
        pageOp("Rotating…", true, { it.rotatePages(pages, 90) }) {
            for ((k, p) in pages.withIndex()) store.pageRotated(p, 90, old[k].dispW, old[k].dispH)
            pagesPanel?.reload(pages)
        }
    }

    override fun delete(pages: List<Int>) {
        val d = doc ?: return
        if (pages.size >= d.pageCount) {
            toast("A document needs at least one page")
            return
        }
        AlertDialog.Builder(this).setTitle("Delete ${pages.size} page${if (pages.size > 1) "s" else ""}?")
            .setMessage("Marks on those pages are removed too. You can bring them back with undo.")
            .setPositiveButton("Delete") { _, _ ->
                pageOp("Deleting…", true, { it.deletePages(pages) }) {
                    for (p in pages.sortedDescending()) store.pageDeleted(p)
                    bmAfterDelete(pages)
                    pagesPanel?.reload()
                }
            }.setNegativeButton("Cancel", null).show()
    }

    override fun move(from: Int, to: Int) {
        pageOp("Moving…", true, { it.movePage(from, to) }) {
            store.pageMoved(from, to)
            bmAfterMove(from, to)
            pagesPanel?.reload(listOf(to))
        }
    }

    override fun insertBlank(at: Int) {
        pageOp("Adding page…", true, { it.insertBlank(at) }) {
            store.pageInserted(at)
            bmAfterInsert(at)
            pagesPanel?.reload(listOf(at))
        }
    }

    override fun merge() {
        if (!canEdit()) return
        pickPdf(REQ_MERGE)
    }

    private fun mergeFrom(uri: Uri, password: String?) {
        var added = 0
        pageOp("Adding pages…", true, { added = it.append(uri, password) }) {
            toast("Added $added pages at the end")
            pagesPanel?.reload()
        }
    }

    override fun extract(pages: List<Int>) {
        pendingExtract = pages
        createDoc(REQ_EXTRACT, safeName().removeSuffix(".pdf") + "-pages.pdf")
    }

    private fun writeExtract(uri: Uri) {
        val d = doc ?: return
        val pages = pendingExtract
        val busy = busyDialog(this, ui, "Extracting…")
        Bg.io.execute {
            var err: Throwable? = null
            val tmp = File(cacheDir, "extract_${System.nanoTime()}.pdf")
            try {
                d.extract(pages, tmp)
                val out = contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Cannot write to this location")
                out.use { o -> tmp.inputStream().use { it.copyTo(o) } }
            } catch (t: Throwable) {
                err = t
            }
            tmp.delete()
            Bg.ui.post {
                busy.dismiss()
                if (err != null) error("Couldn't extract", err) else toast("Saved ${pages.size} page${if (pages.size > 1) "s" else ""}")
            }
        }
    }
}
