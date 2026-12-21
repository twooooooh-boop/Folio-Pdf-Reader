package com.forai.folio

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Backup and restore of everything Folio keeps on the device: settings, bookmarks, last pages, recent files and pins,
 * signature and initials. Marks and edits live inside the PDF files themselves, so they are not part of this.
 */
object Backup {
    const val FORMAT = 1
    const val APP = "com.forai.folio"
    const val C_SETTINGS = 0
    const val C_MARKS = 1
    const val C_RECENT = 2
    const val C_SIGN = 3
    val CATS = setOf(C_SETTINGS, C_MARKS, C_RECENT, C_SIGN)
    val NAMES = listOf("settings", "bookmarks and last pages", "recent files", "signature and initials")
    const val KEEP_AUTO = 5
    const val MAX_BYTES = 20 * 1024 * 1024
    private const val DAY = 24L * 60 * 60 * 1000

    /** Which group a stored key belongs to. -1 means Folio's own backup bookkeeping, never exported. */
    fun catOf(key: String): Int = when {
        key.startsWith("ab_") -> -1
        key.startsWith("bm_") || key.startsWith("p_") -> C_MARKS
        key == "recents" || key == "pins" -> C_RECENT
        key == "sig" || key.startsWith("sig_") -> C_SIGN
        else -> C_SETTINGS
    }

    private fun bmList(s: String?): List<Pair<Int, String>> {
        val out = ArrayList<Pair<Int, String>>()
        try {
            val a = JSONArray(s ?: "[]")
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                out.add(Pair(o.getInt("p"), o.getString("n")))
            }
        } catch (_: Exception) {
        }
        return out
    }

    private fun bmJson(l: List<Pair<Int, String>>): String {
        val a = JSONArray()
        for (b in l) a.put(JSONObject().put("p", b.first).put("n", b.second))
        return a.toString()
    }

    private fun recList(s: String?): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        try {
            val a = JSONArray(s ?: "[]")
            for (i in 0 until a.length()) out.add(a.getJSONObject(i))
        } catch (_: Exception) {
        }
        return out
    }

    /** How many items of group [c] are in [m]. */
    fun units(c: Int, m: Map<String, Any?>): Int {
        var n = 0
        for ((k, v) in m) {
            if (catOf(k) != c) continue
            if (c == C_MARKS && k.startsWith("bm_")) n += bmList(v as? String).size
            else if (c == C_RECENT) {
                if (k == "recents") n += recList(v as? String).size
            } else n += 1
        }
        return n
    }

    // ------------------------------------------------------------------ file format

    private fun encodeValue(v: Any): JSONObject? = when (v) {
        is Boolean -> JSONObject().put("t", "b").put("v", v)
        is Int -> JSONObject().put("t", "i").put("v", v)
        is Long -> JSONObject().put("t", "l").put("v", v)
        is Float -> JSONObject().put("t", "f").put("v", v.toDouble())
        is String -> JSONObject().put("t", "s").put("v", v)
        is Set<*> -> JSONObject().put("t", "ss").put("v", JSONArray(v.map { it.toString() }))
        else -> null
    }

    private fun decodeValue(o: JSONObject): Any? = when (o.optString("t")) {
        "b" -> o.getBoolean("v")
        "i" -> o.getInt("v")
        "l" -> o.getLong("v")
        "f" -> o.getDouble("v").toFloat()
        "s" -> o.getString("v")
        "ss" -> {
            val a = o.getJSONArray("v")
            val s = HashSet<String>()
            for (i in 0 until a.length()) s.add(a.getString(i))
            s
        }
        else -> null
    }

    fun build(cats: Set<Int>, version: String): JSONObject {
        val prefs = JSONObject()
        for ((k, v) in Prefs.store.all) {
            val c = catOf(k)
            if (c < 0 || c !in cats || v == null) continue
            encodeValue(v)?.let { prefs.put(k, it) }
        }
        val o = JSONObject()
        o.put("app", APP)
        o.put("format", FORMAT)
        o.put("exported", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date()))
        o.put("appVersion", version)
        o.put("includes", JSONArray(cats.sorted()))
        o.put("prefs", prefs)
        return o
    }

    fun decodeAll(prefs: JSONObject): Map<String, Any> {
        val out = LinkedHashMap<String, Any>()
        val it = prefs.keys()
        while (it.hasNext()) {
            val k = it.next()
            try {
                val v = decodeValue(prefs.getJSONObject(k))
                if (v != null) out[k] = v
            } catch (_: Exception) {
            }
        }
        return out
    }

    fun catsIn(file: Map<String, Any>): Set<Int> = file.keys.map { catOf(it) }.filter { it >= 0 }.toSet()

    class Opened(val doc: JSONObject?, val error: String?, val encrypted: JSONObject? = null)

    /** Checks that the bytes are a Folio backup this version can read. */
    fun open(bytes: ByteArray): Opened {
        val o = try {
            JSONObject(String(bytes, Charsets.UTF_8))
        } catch (_: Exception) {
            return Opened(null, "This isn't a Folio backup, or the file is damaged.")
        }
        val app = o.optString("app")
        if (app.isEmpty()) return Opened(null, "This isn't a Folio backup.")
        if (app != APP) return Opened(null, "This looks like a different app's backup.")
        val fmt = o.optInt("format", 0)
        if (fmt > FORMAT) return Opened(null, "This file is from a newer version. Update Folio.")
        if (fmt < 1) return Opened(null, "The file is damaged.")
        if (o.optInt("enc", 0) == 1) return Opened(null, null, o)
        if (o.optJSONObject("prefs") == null) return Opened(null, "The file is damaged.")
        return Opened(o, null)
    }

    // ------------------------------------------------------------------ encryption

    private fun key(pw: String, salt: ByteArray): SecretKeySpec {
        val f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val k = f.generateSecret(PBEKeySpec(pw.toCharArray(), salt, 120000, 256))
        return SecretKeySpec(k.encoded, "AES")
    }

    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)

    fun encrypt(plain: ByteArray, pw: String): ByteArray {
        val rnd = SecureRandom()
        val salt = ByteArray(16)
        val iv = ByteArray(12)
        rnd.nextBytes(salt)
        rnd.nextBytes(iv)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key(pw, salt), GCMParameterSpec(128, iv))
        val data = c.doFinal(plain)
        val o = JSONObject()
        o.put("app", APP)
        o.put("format", FORMAT)
        o.put("enc", 1)
        o.put("salt", b64(salt))
        o.put("iv", b64(iv))
        o.put("data", b64(data))
        return o.toString().toByteArray(Charsets.UTF_8)
    }

    /** The backup inside an encrypted envelope, or null when the password is wrong or the file is damaged. */
    fun decrypt(env: JSONObject, pw: String): JSONObject? {
        return try {
            val salt = Base64.decode(env.getString("salt"), Base64.NO_WRAP)
            val iv = Base64.decode(env.getString("iv"), Base64.NO_WRAP)
            val data = Base64.decode(env.getString("data"), Base64.NO_WRAP)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key(pw, salt), GCMParameterSpec(128, iv))
            val o = JSONObject(String(c.doFinal(data), Charsets.UTF_8))
            if (o.optJSONObject("prefs") == null) null else o
        } catch (_: Exception) {
            null
        }
    }

    // ------------------------------------------------------------------ restore

    class Plan(val put: Map<String, Any>, val remove: Set<String>, val added: IntArray, val skipped: IntArray, val lost: Int)

    /** Works out what restoring [file] would do. Nothing is written. */
    fun plan(local: Map<String, Any?>, file: Map<String, Any>, cats: Set<Int>, replace: Boolean): Plan {
        val put = LinkedHashMap<String, Any>()
        val added = IntArray(4)
        val skipped = IntArray(4)
        val remove = HashSet<String>()
        var lost = 0
        if (replace) {
            for (c in cats) lost += units(c, local)
            for (k in local.keys) if (catOf(k) in cats) remove.add(k)
        }
        val base: Map<String, Any?> = if (replace) emptyMap() else local
        for ((k, fv) in file) {
            val c = catOf(k)
            if (c < 0 || c !in cats) continue
            val lv = base[k]
            if (k.startsWith("bm_")) {
                val have = bmList(lv as? String)
                val merged = ArrayList(have)
                var a = 0
                for (b in bmList(fv as? String)) {
                    if (have.contains(b)) skipped[c]++ else {
                        merged.add(b)
                        a++
                    }
                }
                added[c] += a
                if (a > 0 || lv == null) put[k] = bmJson(merged)
            } else if (k == "recents") {
                val have = recList(lv as? String)
                val seen = HashSet<String>()
                for (o in have) seen.add(o.optString("u"))
                val merged = ArrayList(have)
                var a = 0
                for (o in recList(fv as? String)) {
                    if (seen.contains(o.optString("u"))) skipped[c]++ else {
                        seen.add(o.optString("u"))
                        merged.add(o)
                        a++
                    }
                }
                added[c] += a
                if (a > 0 || lv == null) {
                    merged.sortByDescending { it.optLong("t") }
                    val arr = JSONArray()
                    for (o in merged.take(30)) arr.put(o)
                    put[k] = arr.toString()
                }
            } else if (k == "pins") {
                val have = (lv as? Set<*>)?.map { it.toString() }?.toHashSet() ?: HashSet<String>()
                val before = have.size
                (fv as? Set<*>)?.forEach { have.add(it.toString()) }
                if (have.size != before || lv == null) put[k] = have
            } else if (lv == null) {
                put[k] = fv
                added[c]++
            } else skipped[c]++
        }
        return Plan(put, remove, added, skipped, lost)
    }

    /** Writes a plan in one commit, so a restore either happens completely or not at all. */
    fun apply(p: Plan): Boolean {
        val e = Prefs.store.edit()
        for (k in p.remove) e.remove(k)
        for ((k, v) in p.put) {
            when (v) {
                is Boolean -> e.putBoolean(k, v)
                is Int -> e.putInt(k, v)
                is Long -> e.putLong(k, v)
                is Float -> e.putFloat(k, v)
                is String -> e.putString(k, v)
                is Set<*> -> e.putStringSet(k, v.map { it.toString() }.toHashSet())
            }
        }
        return e.commit()
    }

    fun stamp(prefix: String) = prefix + "-" + SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.US).format(Date())

    /** Saves everything as it is now, so a restore can be undone. Keeps the last three. Returns the saved text, or null. */
    fun snapshot(ctx: Context, version: String): String? {
        return try {
            val s = build(CATS, version).toString()
            val dir = File(ctx.filesDir, "backups")
            dir.mkdirs()
            File(dir, stamp("folio-before-restore") + ".json").writeText(s)
            dir.listFiles()?.sortedBy { it.name }?.dropLast(3)?.forEach { it.delete() }
            s
        } catch (_: Exception) {
            null
        }
    }

    /** Removes leftover temporary copies made for sharing. */
    fun cleanTemp(ctx: Context) {
        try {
            File(ctx.cacheDir, "share").listFiles()?.forEach { if (it.name.startsWith("folio-backup-")) it.delete() }
        } catch (_: Exception) {
        }
    }

    fun lastLabel(): String {
        val t = Prefs.store.getLong("ab_last", 0L)
        if (t == 0L) return "No backup yet"
        val then = Calendar.getInstance()
        then.timeInMillis = t
        val now = Calendar.getInstance()
        val hm = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(t))
        val yest = Calendar.getInstance()
        yest.add(Calendar.DAY_OF_YEAR, -1)
        fun same(a: Calendar, b: Calendar) = a.get(Calendar.YEAR) == b.get(Calendar.YEAR) && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
        return "Last backup: " + when {
            same(then, now) -> "today, $hm"
            same(then, yest) -> "yesterday, $hm"
            else -> SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault()).format(Date(t))
        }
    }

    // ------------------------------------------------------------------ automatic backups

    private fun hash(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    /**
     * Runs the automatic backup when it is due. This happens when Folio opens (Folio keeps no background service),
     * and only if something changed since the last one. [onFail] gets a message to show.
     */
    fun autoIfDue(ctx: Context, version: String, force: Boolean, onFail: (String) -> Unit, onDone: () -> Unit) {
        val sp = Prefs.store
        val mode = sp.getInt("ab_mode", 0)
        val tree = sp.getString("ab_tree", null)
        if (mode == 0 || tree == null) return
        val gap = if (mode == 1) DAY else 7 * DAY
        if (!force && System.currentTimeMillis() - sp.getLong("ab_auto", 0L) < gap) return
        Bg.io.execute {
            val now = System.currentTimeMillis()
            try {
                val o = build(CATS, version)
                val h = hash(o.getJSONObject("prefs").toString())
                if (h == sp.getString("ab_hash", "")) {
                    sp.edit().putLong("ab_auto", now).apply()
                } else {
                    val treeUri = Uri.parse(tree)
                    val name = stamp("folio-backup-auto") + ".json"
                    if (!writeToTree(ctx, treeUri, name, o.toString().toByteArray(Charsets.UTF_8))) throw java.io.IOException("write")
                    prune(ctx, treeUri)
                    sp.edit().putLong("ab_auto", now).putLong("ab_last", now).putString("ab_hash", h).remove("ab_fail").apply()
                }
                Bg.ui.post { onDone() }
            } catch (_: Exception) {
                val m = "Automatic backup failed. Check the folder."
                sp.edit().putString("ab_fail", m).apply()
                Bg.ui.post {
                    onFail(m)
                    onDone()
                }
            }
        }
    }

    private fun writeToTree(ctx: Context, tree: Uri, name: String, bytes: ByteArray): Boolean {
        val cr = ctx.contentResolver
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val f = DocumentsContract.createDocument(cr, parent, "application/json", name) ?: return false
        val out = cr.openOutputStream(f, "wt") ?: return false
        out.use { it.write(bytes) }
        return true
    }

    private fun prune(ctx: Context, tree: Uri) {
        try {
            val cr = ctx.contentResolver
            val kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val found = ArrayList<Pair<String, String>>()
            cr.query(kids, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val n = c.getString(1) ?: continue
                    if (n.startsWith("folio-backup-auto-")) found.add(Pair(c.getString(0), n))
                }
            }
            found.sortBy { it.second }
            while (found.size > KEEP_AUTO) {
                val x = found.removeAt(0)
                DocumentsContract.deleteDocument(cr, DocumentsContract.buildDocumentUriUsingTree(tree, x.first))
            }
        } catch (_: Exception) {
        }
    }
}

// ---------------------------------------------------------------------- screens

/** A scroll area that never grows taller than [maxPx], so the buttons under it stay on screen. */
class MaxHeightScroll(ctx: Context, private val maxPx: Int) : ScrollView(ctx) {
    override fun onMeasure(w: Int, h: Int) {
        super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(maxPx, View.MeasureSpec.AT_MOST))
    }
}

/** A panel that rises from the bottom edge. */
fun bottomSheet(ctx: Context, ui: Ui, content: View): Dialog {
    val d = Dialog(ctx)
    d.requestWindowFeature(Window.FEATURE_NO_TITLE)
    val g = GradientDrawable()
    g.setColor(ui.bg)
    val r = ui.dpf(20f)
    g.cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
    content.background = g
    val pad = ui.dp(16)
    content.setPadding(pad, pad, pad, pad)
    content.setOnApplyWindowInsetsListener { v, ins ->
        val b: Int
        if (Build.VERSION.SDK_INT >= 30) {
            b = ins.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime()).bottom
        } else {
            @Suppress("DEPRECATION")
            b = ins.systemWindowInsetBottom
        }
        v.setPadding(pad, pad, pad, pad + b)
        ins
    }
    d.setContentView(content)
    d.window?.let { w ->
        w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        w.setGravity(Gravity.BOTTOM)
        w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }
    return d
}

class BackupScreen(private val act: Activity, private val ui: Ui, private val onRestored: () -> Unit) {
    companion object {
        const val REQ_PICK = 21
        const val REQ_SAVE = 22
        const val REQ_TREE = 23
        private const val ERR = 0xFFE5534B.toInt()
    }

    private var pendingSave: ByteArray? = null
    private var autoBox: LinearLayout? = null
    private var subtitle: TextView? = null

    private fun version(): String = try {
        act.packageManager.getPackageInfo(act.packageName, 0).versionName ?: ""
    } catch (_: Exception) {
        ""
    }

    private fun toast(m: String, k: UndoToast.Kind? = null) = UndoToast.toast(act, m, k)

    private fun lp(w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT) = LinearLayout.LayoutParams(w, h)

    private fun line(text: String, color: Int): TextView {
        val t = ui.label(text, 14f, color)
        t.setPadding(0, ui.dp(3), 0, ui.dp(3))
        return t
    }

    private fun watch(et: EditText, f: () -> Unit) {
        et.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(e: Editable?) = f()
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
    }

    private fun bigButton(t: String, filled: Boolean, onClick: () -> Unit): TextView {
        val b = ui.button(t, filled, onClick)
        b.minimumHeight = ui.dp(48)
        return b
    }

    // ---------------------------------------------------------------- main screen

    fun show() {
        Backup.cleanTemp(act)
        val root = LinearLayout(act)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(ui.bg)
        var dialog: Dialog? = null
        val head = LinearLayout(act)
        head.gravity = Gravity.CENTER_VERTICAL
        head.setBackgroundColor(ui.bar)
        val t = ui.label("Backup & restore", 18f, ui.text, true)
        t.setPadding(ui.dp(16), 0, 0, 0)
        head.addView(t, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.weight = 1f })
        head.addView(ui.icon(Ic.CLOSE) { dialog?.dismiss() })
        root.addView(head, lp(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(56)))

        val col = LinearLayout(act)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(24))

        val sub = ui.label(Backup.lastLabel(), 13f, ui.sub)
        subtitle = sub
        sub.setPadding(ui.dp(12), 0, ui.dp(12), ui.dp(6))
        col.addView(sub)

        col.addView(card(Ic.SAVE, "Export", "Save a copy of your Folio settings and bookmarks", "Back up…", null) { showExport() })
        col.addView(card(Ic.OPEN, "Import", "Restore from a Folio backup file", "Restore…", null) { startImport() })
        val box = LinearLayout(act)
        box.orientation = LinearLayout.VERTICAL
        autoBox = box
        fillAuto()
        col.addView(card(Ic.SETTINGS, "Automatic backups", "Saves a copy to a folder you pick, when Folio opens", "Choose folder…", box) { pickTree() })
        col.addView(ui.label("Marks and edits are saved inside your PDF files, so they are not part of this backup.", 12f, ui.sub).also {
            it.setPadding(ui.dp(12), ui.dp(8), ui.dp(12), 0)
        })

        val sv = ScrollView(act)
        sv.addView(col)
        root.addView(thumbed(act, ui, sv), lp(ViewGroup.LayoutParams.MATCH_PARENT, 0).also { it.weight = 1f })
        applyInsets(root)
        dialog = fullScreenDialog(act, root)
        dialog.show()
    }

    private fun card(ic: Ic, title: String, desc: String, btn: String, extra: View?, onClick: () -> Unit): LinearLayout {
        val c = LinearLayout(act)
        c.orientation = LinearLayout.VERTICAL
        c.background = ui.rounded(ui.bg2, 16)
        c.setPadding(ui.dp(14), ui.dp(14), ui.dp(14), ui.dp(14))
        val top = LinearLayout(act)
        top.gravity = Gravity.CENTER_VERTICAL
        top.addView(ui.icon(ic, ui.accent, 40))
        val text = LinearLayout(act)
        text.orientation = LinearLayout.VERTICAL
        text.setPadding(ui.dp(4), 0, 0, 0)
        text.addView(ui.label(title, 16f, ui.text, true))
        text.addView(ui.label(desc, 13f, ui.sub))
        top.addView(text, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.weight = 1f })
        c.addView(top)
        if (extra != null) c.addView(extra)
        c.addView(bigButton(btn, true) { onClick() }, lp().also { it.topMargin = ui.dp(12) })
        val p = lp()
        p.setMargins(ui.dp(4), ui.dp(6), ui.dp(4), ui.dp(6))
        c.layoutParams = p
        return c
    }

    private fun refreshSubtitle() {
        subtitle?.text = Backup.lastLabel()
    }

    // ---------------------------------------------------------------- export

    private fun showExport() {
        val local = Prefs.store.all
        val counts = IntArray(4) { Backup.units(it, local) }
        val on = BooleanArray(4) { counts[it] > 0 }
        var usePw = false
        var canGo = false

        val content = LinearLayout(act)
        content.orientation = LinearLayout.VERTICAL
        val scrollCol = LinearLayout(act)
        scrollCol.orientation = LinearLayout.VERTICAL
        scrollCol.addView(ui.label("Back up Folio data", 18f, ui.text, true))
        scrollCol.addView(ui.label("One file (.json). Choose what goes in it.", 13f, ui.sub).also { it.setPadding(0, ui.dp(2), 0, ui.dp(8)) })

        val summary = ui.label("", 14f, ui.text, true)
        val note = ui.label("", 12f, ERR)
        val share = bigButton("Share", false) {}
        val save = bigButton("Save", true) {}
        val pw = EditText(act)
        pw.hint = "Password"
        pw.setTextColor(ui.text)
        pw.setHintTextColor(ui.sub)
        pw.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        pw.visibility = View.GONE

        fun cats(): Set<Int> = (0..3).filter { on[it] && counts[it] > 0 }.toSet()

        fun refresh() {
            val cs = cats()
            val parts = ArrayList<String>()
            for (c in cs.sorted()) parts.add("${counts[c]} ${Backup.NAMES[c]}")
            summary.text = if (parts.isEmpty()) "Nothing to back up" else parts.joinToString(", ")
            val reason = when {
                cs.isEmpty() -> "Nothing is selected, so there is nothing to back up."
                usePw && pw.text.isEmpty() -> "Enter a password, or turn the password off."
                else -> null
            }
            note.text = reason ?: ""
            note.visibility = if (reason == null) View.GONE else View.VISIBLE
            canGo = reason == null
            share.alpha = if (canGo) 1f else 0.4f
            save.alpha = if (canGo) 1f else 0.4f
        }

        for (c in 0..3) {
            val cb = CheckBox(act)
            cb.text = Backup.NAMES[c].replaceFirstChar { it.uppercase() } + " (" + counts[c] + ")"
            cb.setTextColor(ui.text)
            cb.textSize = 15f
            cb.minimumHeight = ui.dp(48)
            cb.isChecked = on[c]
            cb.isEnabled = counts[c] > 0
            cb.setOnCheckedChangeListener { _, v ->
                on[c] = v
                refresh()
            }
            scrollCol.addView(cb)
        }
        scrollCol.addView(toggleRow(act, ui, "Protect with a password", "Encrypts the file. A lost password can't be recovered.", false) {
            usePw = it
            pw.visibility = if (it) View.VISIBLE else View.GONE
            refresh()
        })
        scrollCol.addView(pw, lp().also { it.setMargins(ui.dp(12), 0, ui.dp(12), 0) })
        watch(pw) { refresh() }

        val sv = MaxHeightScroll(act, (act.resources.displayMetrics.heightPixels * 0.5f).toInt())
        sv.addView(scrollCol)
        content.addView(sv, lp())
        content.addView(summary, lp().also { it.topMargin = ui.dp(10) })
        content.addView(note)
        val buttons = LinearLayout(act)
        buttons.addView(share, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT).also {
            it.weight = 1f
            it.rightMargin = ui.dp(6)
        })
        buttons.addView(save, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT).also {
            it.weight = 1f
            it.leftMargin = ui.dp(6)
        })
        content.addView(buttons, lp().also { it.topMargin = ui.dp(10) })

        val sheet = bottomSheet(act, ui, content)

        fun work(afterBytes: (ByteArray, String) -> Unit) {
            if (!canGo) return
            val cs = cats()
            val p = if (usePw) pw.text.toString() else null
            val ver = version()
            share.alpha = 0.4f
            save.alpha = 0.4f
            Bg.io.execute {
                try {
                    val plain = Backup.build(cs, ver).toString().toByteArray(Charsets.UTF_8)
                    val bytes = if (p != null) Backup.encrypt(plain, p) else plain
                    val name = Backup.stamp("folio-backup") + ".json"
                    Bg.ui.post {
                        sheet.dismiss()
                        afterBytes(bytes, name)
                    }
                } catch (_: Exception) {
                    Bg.ui.post {
                        refresh()
                        toast("Backup failed. Try again.", UndoToast.Kind.ERROR)
                    }
                }
            }
        }

        share.setOnClickListener {
            work { bytes, name ->
                try {
                    val dir = File(act.cacheDir, "share")
                    dir.mkdirs()
                    File(dir, name).writeBytes(bytes)
                    val uri = Uri.parse("content://${act.packageName}.share/" + Uri.encode(name))
                    val i = Intent(Intent.ACTION_SEND)
                    i.type = "application/json"
                    i.putExtra(Intent.EXTRA_STREAM, uri)
                    i.clipData = ClipData.newRawUri(name, uri)
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    act.startActivity(Intent.createChooser(i, "Share backup"))
                    Prefs.store.edit().putLong("ab_last", System.currentTimeMillis()).apply()
                    refreshSubtitle()
                } catch (_: Exception) {
                    toast("Could not share the backup. Try Save instead.", UndoToast.Kind.ERROR)
                }
            }
        }
        save.setOnClickListener {
            work { bytes, name ->
                pendingSave = bytes
                val i = Intent(Intent.ACTION_CREATE_DOCUMENT)
                i.addCategory(Intent.CATEGORY_OPENABLE)
                i.type = "application/json"
                i.putExtra(Intent.EXTRA_TITLE, name)
                try {
                    @Suppress("DEPRECATION")
                    act.startActivityForResult(i, REQ_SAVE)
                } catch (_: ActivityNotFoundException) {
                    toast("No file picker available", UndoToast.Kind.ERROR)
                }
            }
        }
        refresh()
        sheet.show()
        content.requestApplyInsets()
    }

    private fun writePending(uri: Uri) {
        val bytes = pendingSave ?: return
        pendingSave = null
        Bg.io.execute {
            val ok = try {
                act.contentResolver.openOutputStream(uri, "wt")?.use {
                    it.write(bytes)
                    true
                } ?: false
            } catch (_: Exception) {
                false
            }
            Bg.ui.post {
                if (ok) {
                    Prefs.store.edit().putLong("ab_last", System.currentTimeMillis()).apply()
                    refreshSubtitle()
                    toast("Backup saved", UndoToast.Kind.SUCCESS)
                } else toast("Backup failed. Check the folder.", UndoToast.Kind.ERROR)
            }
        }
    }

    // ---------------------------------------------------------------- import

    private fun startImport() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = "*/*"
        try {
            @Suppress("DEPRECATION")
            act.startActivityForResult(i, REQ_PICK)
        } catch (_: ActivityNotFoundException) {
            toast("No file picker available", UndoToast.Kind.ERROR)
        }
    }

    private fun displayName(uri: Uri): String {
        try {
            act.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) return c.getString(0) ?: "backup file"
            }
        } catch (_: Exception) {
        }
        return "backup file"
    }

    private fun readCapped(s: InputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16384)
        var total = 0
        while (true) {
            val n = s.read(buf)
            if (n < 0) break
            total += n
            if (total > Backup.MAX_BYTES) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun openPicked(uri: Uri) {
        Bg.io.execute {
            val name = displayName(uri)
            val bytes = try {
                act.contentResolver.openInputStream(uri)?.use { readCapped(it) }
            } catch (_: Exception) {
                null
            }
            Bg.ui.post {
                if (bytes == null) {
                    toast("Could not read the file.", UndoToast.Kind.ERROR)
                } else {
                    val o = Backup.open(bytes)
                    val err = o.error
                    val env = o.encrypted
                    val doc = o.doc
                    if (err != null) toast(err, UndoToast.Kind.ERROR)
                    else if (env != null) askPassword(env, name)
                    else if (doc != null) showPreview(doc, name)
                }
            }
        }
    }

    private fun askPassword(env: JSONObject, name: String) {
        textInputDialog(act, ui, "Password for $name", "", false, "Password", true) { pw ->
            Bg.io.execute {
                val d = Backup.decrypt(env, pw)
                Bg.ui.post {
                    if (d == null) {
                        toast("Wrong password. Try again.", UndoToast.Kind.ERROR)
                        askPassword(env, name)
                    } else showPreview(d, name)
                }
            }
        }
    }

    private fun showPreview(doc: JSONObject, name: String) {
        val file = Backup.decodeAll(doc.getJSONObject("prefs"))
        val fileCats = Backup.catsIn(file)
        if (fileCats.isEmpty()) {
            toast("This backup has nothing to restore.", UndoToast.Kind.ERROR)
            return
        }
        val local = Prefs.store.all
        var replace = false
        var canGo = false

        val content = LinearLayout(act)
        content.orientation = LinearLayout.VERTICAL
        content.addView(ui.label("Restore from backup", 18f, ui.text, true))
        val made = doc.optString("exported").replace('T', ' ').take(16)
        content.addView(ui.label(name + if (made.isNotEmpty()) " · $made" else "", 13f, ui.sub).also { it.setPadding(0, ui.dp(2), 0, ui.dp(8)) })

        val lines = LinearLayout(act)
        lines.orientation = LinearLayout.VERTICAL
        val confirm = bigButton("Restore", true) {}

        val group = RadioGroup(act)
        val merge = RadioButton(act)
        merge.text = "Merge (recommended)"
        merge.setTextColor(ui.text)
        merge.id = View.generateViewId()
        merge.minimumHeight = ui.dp(48)
        val repl = RadioButton(act)
        repl.text = "Replace everything"
        repl.setTextColor(ERR)
        repl.id = View.generateViewId()
        repl.minimumHeight = ui.dp(48)
        group.addView(merge)
        group.addView(repl)
        group.check(merge.id)

        fun refresh() {
            val p = Backup.plan(local, file, fileCats, replace)
            lines.removeAllViews()
            for (c in fileCats.sorted()) {
                if (p.added[c] > 0) lines.addView(line("+ ${p.added[c]} ${Backup.NAMES[c]} added", ui.text))
                if (p.skipped[c] > 0) lines.addView(line("= ${p.skipped[c]} ${Backup.NAMES[c]} already here, skipped", ui.sub))
            }
            val total = p.added.sum()
            if (replace) lines.addView(line("! Replaces ${p.lost} items now on this device with the file's contents", ERR))
            canGo = replace || total > 0 || p.put.isNotEmpty()
            if (!canGo) lines.addView(line("Everything in this file is already here.", ui.sub))
            confirm.text = if (replace) "Replace everything" else if (total > 0) "Restore $total items" else "Nothing new to restore"
            confirm.alpha = if (canGo) 1f else 0.4f
        }
        group.setOnCheckedChangeListener { _, id ->
            replace = id == repl.id
            refresh()
        }
        content.addView(group)
        val sv = MaxHeightScroll(act, (act.resources.displayMetrics.heightPixels * 0.4f).toInt())
        sv.addView(lines)
        content.addView(sv, lp().also { it.topMargin = ui.dp(6) })

        val sheet = bottomSheet(act, ui, content)
        val buttons = LinearLayout(act)
        val cancel = bigButton("Cancel", false) { sheet.dismiss() }
        buttons.addView(cancel, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT).also {
            it.weight = 1f
            it.rightMargin = ui.dp(6)
        })
        buttons.addView(confirm, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT).also {
            it.weight = 1f
            it.leftMargin = ui.dp(6)
        })
        content.addView(buttons, lp().also { it.topMargin = ui.dp(12) })
        confirm.setOnClickListener {
            if (canGo) {
                if (replace) {
                    AlertDialog.Builder(act).setTitle("Replace everything?")
                        .setMessage("What is on this device in these groups is replaced by the file. A safety copy is kept so you can undo.")
                        .setPositiveButton("Replace") { _, _ ->
                            sheet.dismiss()
                            doRestore(file, fileCats, true)
                        }
                        .setNegativeButton("Cancel", null).show()
                } else {
                    sheet.dismiss()
                    doRestore(file, fileCats, false)
                }
            }
        }
        refresh()
        sheet.show()
        content.requestApplyInsets()
    }

    private fun doRestore(file: Map<String, Any>, cats: Set<Int>, replace: Boolean) {
        val before = Backup.snapshot(act, version())
        if (before == null && replace) {
            toast("Restore failed. Could not make a safety copy first.", UndoToast.Kind.ERROR)
            return
        }
        val p = Backup.plan(Prefs.store.all, file, cats, replace)
        if (!Backup.apply(p)) {
            toast("Restore failed. Nothing was changed.", UndoToast.Kind.ERROR)
            return
        }
        onRestored()
        val msg = "Restored ${p.added.sum()} items"
        if (before != null) UndoToast.show(act, msg, UndoToast.Kind.SUCCESS, "Undo") { undo(before) }
        else toast(msg, UndoToast.Kind.SUCCESS)
    }

    private fun undo(before: String) {
        try {
            val file = Backup.decodeAll(JSONObject(before).getJSONObject("prefs"))
            val p = Backup.plan(Prefs.store.all, file, Backup.CATS, true)
            if (Backup.apply(p)) {
                onRestored()
                toast("Restore undone", UndoToast.Kind.SUCCESS)
                return
            }
        } catch (_: Exception) {
        }
        toast("Could not undo the restore.", UndoToast.Kind.ERROR)
    }

    // ---------------------------------------------------------------- automatic backups

    private fun fillAuto() {
        val box = autoBox ?: return
        box.removeAllViews()
        val sp = Prefs.store
        val mode = sp.getInt("ab_mode", 0)
        box.addView(chipRow(act, ui, listOf("Off", "Daily", "Weekly"), mode) { i ->
            sp.edit().putInt("ab_mode", i).apply()
            if (i != 0 && sp.getString("ab_tree", null) == null) pickTree()
            else if (i != 0) runAuto()
            fillAuto()
        })
        val tree = sp.getString("ab_tree", null)
        val folder = if (tree == null) "No folder chosen" else "Folder: " + (Uri.parse(tree).lastPathSegment ?: "chosen")
        box.addView(line(folder, ui.sub).also { it.setPadding(ui.dp(8), ui.dp(6), 0, 0) })
        if (mode != 0 && tree == null) box.addView(line("Choose a folder to start automatic backups.", ui.sub).also { it.setPadding(ui.dp(8), 0, 0, 0) })
        val fail = sp.getString("ab_fail", null)
        if (fail != null) box.addView(line(fail, ERR).also { it.setPadding(ui.dp(8), 0, 0, 0) })
    }

    private fun runAuto() {
        Prefs.store.edit().putLong("ab_auto", 0L).apply()
        Backup.autoIfDue(act, version(), true, { toast(it, UndoToast.Kind.ERROR) }) {
            refreshSubtitle()
            fillAuto()
        }
    }

    private fun pickTree() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        try {
            @Suppress("DEPRECATION")
            act.startActivityForResult(i, REQ_TREE)
        } catch (_: ActivityNotFoundException) {
            toast("No folder picker available", UndoToast.Kind.ERROR)
        }
    }

    private fun treePicked(uri: Uri) {
        try {
            act.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        } catch (_: Exception) {
        }
        val sp = Prefs.store
        val e = sp.edit().putString("ab_tree", uri.toString()).remove("ab_fail")
        if (sp.getInt("ab_mode", 0) == 0) e.putInt("ab_mode", 1)
        e.apply()
        fillAuto()
        runAuto()
        toast("Automatic backups are on", UndoToast.Kind.SUCCESS)
    }

    /** Called by the activity with the result of a picker this screen started. */
    fun onResult(req: Int, uri: Uri) {
        when (req) {
            REQ_SAVE -> writePending(uri)
            REQ_PICK -> openPicked(uri)
            REQ_TREE -> treePicked(uri)
        }
    }
}
