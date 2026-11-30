package com.dannycom888.myreading.model

import java.text.BreakIterator
import java.util.Locale

/**
 * The word segment around a character offset (v1.0.10), used to
 * make ONE curl-mode long-press select immediately: when the curl
 * page swaps to the text layer, the word under the finger is
 * selected programmatically instead of waiting for a second
 * long-press.
 *
 * Segmentation uses [BreakIterator] — the same machinery the
 * framework's own long-press word picker is built on — so a
 * Chinese press lands on a Chinese word segment and an English
 * press on an English word, matching native behaviour as closely
 * as a programmatic pick can. Pure and JVM-tested.
 */
object WordRange {

    /**
     * (start, end) of the word containing [offset] in [text].
     * A press on whitespace hops to the nearest real word (next
     * first, then previous); a press on punctuation selects that
     * punctuation segment, as the native picker does. The result
     * always satisfies start < end for non-empty text, so a
     * selection started from it is never collapsed.
     */
    fun around(text: CharSequence, offset: Int, locale: Locale): Pair<Int, Int> {
        val s = text.toString()
        if (s.isEmpty()) return 0 to 0
        val at = offset.coerceIn(0, s.length)
        val seg = segment(s, at, locale)
        if (s.substring(seg.first, seg.second).isNotBlank()) return seg
        // Pressed a gap between words: hop to the nearest word
        // character and take ITS segment instead.
        var fwd = at
        while (fwd < s.length && s[fwd].isWhitespace()) fwd++
        if (fwd < s.length) {
            val seg2 = segment(s, fwd, locale)
            if (s.substring(seg2.first, seg2.second).isNotBlank()) return seg2
        }
        var back = at - 1
        while (back >= 0 && s[back].isWhitespace()) back--
        if (back >= 0) {
            val seg3 = segment(s, back, locale)
            if (s.substring(seg3.first, seg3.second).isNotBlank()) return seg3
            return seg3.first to seg3.second.coerceAtLeast(seg3.first + 1)
        }
        // Nothing but whitespace: select the single char at the press.
        val start = at.coerceAtMost(s.length - 1)
        return start to start + 1
    }

    /** The raw BreakIterator segment containing [at] (may be whitespace). */
    private fun segment(s: String, at: Int, locale: Locale): Pair<Int, Int> {
        val it = BreakIterator.getWordInstance(locale)
        it.setText(s)
        var end = it.following(at)
        if (end == BreakIterator.DONE) end = s.length
        var start = it.previous()
        if (start == BreakIterator.DONE) start = 0
        if (end <= start) {
            // Boundary-at-the-end edge: fall back to the last char.
            end = s.length
            start = (end - 1).coerceAtLeast(0)
        }
        return start to end
    }
}
