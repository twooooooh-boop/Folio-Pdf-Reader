package com.forai.folio

import android.content.Context
import android.content.SharedPreferences
import android.graphics.PointF
import org.json.JSONArray
import org.json.JSONObject

class Recent(val uri: String, val name: String, val time: Long, val pages: Int = 0)

class Bookmark(var page: Int, var name: String)

object Prefs {
    private lateinit var sp: SharedPreferences

    fun init(c: Context) {
        sp = c.getSharedPreferences("folio", Context.MODE_PRIVATE)
    }

    /** The raw store, for Backup & restore. */
    val store: SharedPreferences get() = sp

    var night: Boolean
        get() = sp.getBoolean("night", false)
        set(v) = sp.edit().putBoolean("night", v).apply()

    var theme: String
        get() = sp.getString("theme", "system") ?: "system"
        set(v) = sp.edit().putString("theme", v).apply()

    var homeGrid: Boolean
        get() = sp.getBoolean("homeGrid", false)
        set(v) = sp.edit().putBoolean("homeGrid", v).apply()

    fun isPinned(uri: String) = sp.getStringSet("pins", emptySet())?.contains(uri) == true

    fun setPinned(uri: String, on: Boolean) {
        val set = HashSet(sp.getStringSet("pins", emptySet()) ?: emptySet())
        if (on) set.add(uri) else set.remove(uri)
        sp.edit().putStringSet("pins", set).apply()
    }

    var keepAwake: Boolean
        get() = sp.getBoolean("awake", true)
        set(v) = sp.edit().putBoolean("awake", v).apply()

    fun color(key: String, def: Int) = sp.getInt("c_$key", def)
    fun setColor(key: String, v: Int) = sp.edit().putInt("c_$key", v).apply()
    fun width(key: String, def: Float) = sp.getFloat("w_$key", def)
    fun setWidth(key: String, v: Float) = sp.edit().putFloat("w_$key", v).apply()

    var author: String
        get() = sp.getString("author", "") ?: ""
        set(v) = sp.edit().putString("author", v).apply()

    /** Size of newly placed stamps, 1.0 = normal. */
    var stampScale: Float
        get() = sp.getFloat("stampScale", 1f)
        set(v) = sp.edit().putFloat("stampScale", v).apply()

    var rememberPage: Boolean
        get() = sp.getBoolean("rememberPage", true)
        set(v) = sp.edit().putBoolean("rememberPage", v).apply()

    var viewMode: String
        get() = sp.getString("mode", "SCROLL") ?: "SCROLL"
        set(v) = sp.edit().putString("mode", v).apply()

    /** Two pages side by side in book view when the screen is wider than tall. */
    var spread: Boolean
        get() = sp.getBoolean("spread", false)
        set(v) = sp.edit().putBoolean("spread", v).apply()

    /** While drawing, ignore fingers once a stylus has been used. */
    var palmRejection: Boolean
        get() = sp.getBoolean("palm", true)
        set(v) = sp.edit().putBoolean("palm", v).apply()

    /** Stylus pen strokes get thicker the harder the pen presses. */
    var pressure: Boolean
        get() = sp.getBoolean("pressure", true)
        set(v) = sp.edit().putBoolean("pressure", v).apply()

    /** Bigger toolbar buttons (applies the next time Folio opens). */
    var bigTargets: Boolean
        get() = sp.getBoolean("bigTargets", false)
        set(v) = sp.edit().putBoolean("bigTargets", v).apply()

    var tourShown: Boolean
        get() = sp.getBoolean("tour", false)
        set(v) = sp.edit().putBoolean("tour", v).apply()

    var textStyle: String?
        get() = sp.getString("textstyle", null)
        set(v) = sp.edit().putString("textstyle", v).apply()

    fun lastPage(uri: String) = sp.getInt("p_" + uri.hashCode(), 0)
    fun setLastPage(uri: String, p: Int) = sp.edit().putInt("p_" + uri.hashCode(), p).apply()

    fun recents(): List<Recent> {
        val out = ArrayList<Recent>()
        try {
            val a = JSONArray(sp.getString("recents", "[]"))
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                out.add(Recent(o.getString("u"), o.getString("n"), o.getLong("t"), o.optInt("g", 0)))
            }
        } catch (_: Exception) {
        }
        return out
    }

    fun addRecent(uri: String, name: String) {
        val old = recents().firstOrNull { it.uri == uri }
        val list = recents().filter { it.uri != uri }.toMutableList()
        list.add(0, Recent(uri, name, System.currentTimeMillis(), old?.pages ?: 0))
        saveRecents(list.filterIndexed { i, r -> i < 12 || isPinned(r.uri) })
    }

    fun setRecentPages(uri: String, pages: Int) {
        saveRecents(recents().map { if (it.uri == uri) Recent(it.uri, it.name, it.time, pages) else it })
    }

    fun clearRecents() {
        sp.edit().remove("pins").apply()
        saveRecents(emptyList())
    }

    fun bookmarks(key: String): MutableList<Bookmark> {
        val out = ArrayList<Bookmark>()
        try {
            val a = JSONArray(sp.getString("bm_" + key.hashCode(), "[]"))
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                out.add(Bookmark(o.getInt("p"), o.getString("n")))
            }
        } catch (_: Exception) {
        }
        return out
    }

    fun setBookmarks(key: String, list: List<Bookmark>) {
        val a = JSONArray()
        for (b in list) a.put(JSONObject().put("p", b.page).put("n", b.name))
        sp.edit().putString("bm_" + key.hashCode(), a.toString()).apply()
    }

    fun removeRecent(uri: String) {
        setPinned(uri, false)
        saveRecents(recents().filter { it.uri != uri })
    }

    private fun saveRecents(l: List<Recent>) {
        val a = JSONArray()
        for (r in l) a.put(JSONObject().put("u", r.uri).put("n", r.name).put("t", r.time).put("g", r.pages))
        sp.edit().putString("recents", a.toString()).apply()
    }

    /** Saved signature: strokes normalised to a 0..1 box (aspect ratio kept in the last slot). */
    private fun sigKey(key: String) = if (key == "sig") "sig" else "sig_$key"

    fun signature(key: String = "sig"): List<List<PointF>>? {
        val s = sp.getString(sigKey(key), null) ?: return null
        return try {
            val a = JSONArray(s)
            val out = ArrayList<List<PointF>>()
            for (i in 0 until a.length()) {
                val st = a.getJSONArray(i)
                val pts = ArrayList<PointF>()
                var j = 0
                while (j + 1 < st.length()) {
                    pts.add(PointF(st.getDouble(j).toFloat(), st.getDouble(j + 1).toFloat()))
                    j += 2
                }
                out.add(pts)
            }
            out
        } catch (_: Exception) {
            null
        }
    }

    fun setSignature(strokes: List<List<PointF>>?, key: String = "sig") {
        if (strokes == null) {
            sp.edit().remove(sigKey(key)).apply()
            return
        }
        val a = JSONArray()
        for (s in strokes) {
            val st = JSONArray()
            for (p in s) {
                st.put(p.x.toDouble())
                st.put(p.y.toDouble())
            }
            a.put(st)
        }
        sp.edit().putString(sigKey(key), a.toString()).apply()
    }
}
