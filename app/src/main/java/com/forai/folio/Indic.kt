package com.forai.folio

/**
 * Some PDFs store Bengali and Devanagari text in the order the glyphs are drawn, not the order it is written:
 * a vowel sign that sits to the left of its consonant (ি ে ৈ in Bengali, ि in Hindi) comes out before it.
 * A real word never starts with such a sign, so a word that does is in drawing order, and the signs are moved
 * behind the consonant (with any conjunct) they belong to. Text already in the right order is left alone.
 */
object Indic {
    private fun isPrebase(c: Char) = c == '\u093F' || c == '\u09BF' || c == '\u09C7' || c == '\u09C8'

    private fun isConsonant(c: Char) =
        c in '\u0915'..'\u0939' || c in '\u0958'..'\u095F' || c in '\u0995'..'\u09B9' || c in '\u09DC'..'\u09DF' || c == '\u09CE'

    private fun isNukta(c: Char) = c == '\u093C' || c == '\u09BC'

    private fun isVirama(c: Char) = c == '\u094D' || c == '\u09CD'

    /** Returns [s] with drawing-order vowel signs put back into writing order. */
    fun fix(s: String): String {
        if (s.length < 2 || !isPrebase(s[0])) return s
        val out = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (isPrebase(c) && i + 1 < s.length && isConsonant(s[i + 1])) {
                var j = i + 2
                while (j < s.length) {
                    val d = s[j]
                    if (isNukta(d)) j++
                    else if (isVirama(d) && j + 1 < s.length && isConsonant(s[j + 1])) j += 2
                    else break
                }
                out.append(s, i + 1, j)
                out.append(c)
                i = j
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }
}
