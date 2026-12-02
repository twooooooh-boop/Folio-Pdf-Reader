package com.forai.folio

import android.app.AlertDialog
import android.content.Context
import android.graphics.Typeface
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.format.DateFormat
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject

/** One reply in the comment thread under a mark. */
class Reply(val author: String, val date: Long, val text: String)

fun repliesToJson(l: List<Reply>): JSONArray {
    val a = JSONArray()
    for (r in l) a.put(JSONObject().put("a", r.author).put("d", r.date).put("t", r.text))
    return a
}

fun repliesFromJson(a: JSONArray?): ArrayList<Reply> {
    val out = ArrayList<Reply>()
    if (a == null) return out
    for (i in 0 until a.length()) {
        val o = a.optJSONObject(i) ?: continue
        out.add(Reply(o.optString("a", ""), o.optLong("d", 0L), o.optString("t", "")))
    }
    return out
}

fun commentStamp(author: String, date: Long): String {
    val who = if (author.isBlank()) "Unknown" else author
    if (date <= 0L) return who
    return who + "  ·  " + DateFormat.format("d MMM yyyy, HH:mm", date)
}

/**
 * Shows the thread under [a]. [onEdit] (notes only) edits the note's own text; [onReply] adds a reply;
 * [onDeleteReply] removes the reply at that position after a long press.
 */
fun showThreadDialog(
    ctx: Context,
    ui: Ui,
    a: Annot,
    onEdit: (() -> Unit)?,
    onReply: (String) -> Unit,
    onDeleteReply: (Int) -> Unit
) {
    val col = LinearLayout(ctx)
    col.orientation = LinearLayout.VERTICAL
    col.setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0)

    fun entry(stamp: String, body: String): LinearLayout {
        val box = LinearLayout(ctx)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(0, ui.dp(8), 0, ui.dp(8))
        box.addView(ui.label(stamp, 12f, ui.accent, true))
        box.addView(ui.label(body, 15f))
        return box
    }

    if (a.kind == Kind.NOTE || a.text.isNotBlank()) {
        col.addView(entry(commentStamp(a.author, a.date), a.text.ifBlank { "(empty note)" }))
    }
    for ((i, r) in a.replies.withIndex()) {
        val e = entry(commentStamp(r.author, r.date), r.text)
        e.setPadding(ui.dp(14), ui.dp(8), 0, ui.dp(8))
        e.setOnLongClickListener {
            AlertDialog.Builder(ctx).setTitle("Delete this reply?")
                .setPositiveButton("Delete") { _, _ -> onDeleteReply(i) }
                .setNegativeButton("Cancel", null).show()
            true
        }
        col.addView(e)
    }
    if (col.childCount == 0) col.addView(ui.label("No comments yet. Write the first one below.", 14f, ui.sub))
    else if (a.replies.isNotEmpty()) col.addView(ui.label("Press and hold a reply to delete it.", 11f, ui.sub))

    val input = EditText(ctx)
    input.hint = "Write a reply…"
    input.setTextColor(ui.text)
    input.setHintTextColor(ui.sub)
    input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
    input.minLines = 2
    input.gravity = Gravity.TOP
    col.addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

    val sv = ScrollView(ctx)
    sv.addView(col)
    val b = AlertDialog.Builder(ctx).setTitle("Comments").setView(sv)
        .setPositiveButton("Reply", null)
        .setNegativeButton("Close", null)
    if (onEdit != null) b.setNeutralButton("Edit note") { _, _ -> onEdit() }
    val dlg = b.create()
    dlg.show()
    dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val s = input.text.toString().trim()
        if (s.isEmpty()) {
            input.error = "Write something first"
        } else {
            dlg.dismiss()
            onReply(s)
        }
    }
}

/** Every comment in the document, by page, with author, date and reply count. */
fun showCommentsList(ctx: Context, ui: Ui, items: List<Annot>, onPick: (Annot) -> Unit) {
    val sorted = items.sortedWith(compareBy<Annot>({ it.page }, { it.bounds(false).top }))
    val lv = ListView(ctx)
    lv.divider = null
    lv.adapter = object : BaseAdapter() {
        override fun getCount() = sorted.size
        override fun getItem(position: Int): Any = sorted[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val a = sorted[position]
            val tv = (convertView as? TextView) ?: ui.label("", 14f)
            val head = "Page ${a.page + 1}  ·  " + commentStamp(a.author, a.date)
            val body = a.text.ifBlank { if (a.kind == Kind.NOTE) "(empty note)" else "Comment on a ${a.kind.name.lowercase()}" }
            val tail = if (a.replies.isEmpty()) "" else "\n${a.replies.size} repl${if (a.replies.size == 1) "y" else "ies"}"
            val s = SpannableStringBuilder(head + "\n" + body + tail)
            s.setSpan(StyleSpan(Typeface.BOLD), 0, head.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            tv.text = s
            tv.setTextColor(ui.text)
            tv.maxLines = 5
            tv.ellipsize = TextUtils.TruncateAt.END
            tv.setPadding(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(10))
            return tv
        }
    }
    val dlg = AlertDialog.Builder(ctx)
        .setTitle("${sorted.size} comment${if (sorted.size == 1) "" else "s"}")
        .setView(lv)
        .setNegativeButton("Close", null)
        .create()
    lv.setOnItemClickListener { _, _, pos, _ ->
        dlg.dismiss()
        onPick(sorted[pos])
    }
    dlg.show()
}
