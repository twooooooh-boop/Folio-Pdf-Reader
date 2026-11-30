package com.forai.folio

import android.content.Context
import android.content.SharedPreferences
import android.graphics.PointF
import org.json.JSONArray
import org.json.JSONObject

class Recent(val uri: String, val name: String, val time: Long)

object Prefs {
    private lateinit var sp: SharedPreferences

    fun init(c: Context) {
        sp = c.getSharedPreferences("folio", Context.MODE_PRIVATE)
    }

    var night: Boolean
        get() = sp.getBoolean("night", false)
        set(v) = sp.edit().putBoolean("night", v).apply()

    var keepAwake: Boolean
        get() = sp.getBoolean("awake", true)
        set(v) = sp.edit().putBoolean("awake", v).apply()

    fun color(key: String, def: Int) = sp.getInt("c_$key", def)
    fun setColor(key: String, v: Int) = sp.edit().putInt("c_$key", v).apply()
    fun width(key: String, def: Float) = sp.getFloat("w_$key", def)
    fun setWidth(key: String, v: Float) = sp.edit().putFloat("w_$key", v).apply()

    var viewMode: String
        get() = sp.getString("mode", "SCROLL") ?: "SCROLL"
        set(v) = sp.edit().putString("mode", v).apply()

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
                out.add(Recent(o.getString("u"), o.getString("n"), o.getLong("t")))
            }
        } catch (_: Exception) {
        }
        return out
    }

    fun addRecent(uri: String, name: String) {
        val list = recents().filter { it.uri != uri }.toMutableList()
        list.add(0, Recent(uri, name, System.currentTimeMillis()))
        saveRecents(list.take(12))
    }

    fun removeRecent(uri: String) = saveRecents(recents().filter { it.uri != uri })

    private fun saveRecents(l: List<Recent>) {
        val a = JSONArray()
        for (r in l) a.put(JSONObject().put("u", r.uri).put("n", r.name).put("t", r.time))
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
