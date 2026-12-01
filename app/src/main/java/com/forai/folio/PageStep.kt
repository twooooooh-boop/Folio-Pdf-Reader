package com.forai.folio

import java.io.File

/**
 * One page change (delete, move, rotate, crop, redact, watermark, form edit...) in the undo history. It keeps the
 * pages as they were before the change, the pages after it (saved the first time the change is undone), and the
 * marks and bookmarks on both sides, so undo and redo put everything back together.
 */
class PageStep(
    val before: File,
    val marksBefore: List<Pair<Annot, Annot>>,
    val marksAfter: List<Pair<Annot, Annot>>,
    val bmBefore: List<Pair<Int, String>>,
    val bmAfter: List<Pair<Int, String>>
) {
    var after: File? = null

    fun release() {
        before.delete()
        after?.delete()
    }
}
