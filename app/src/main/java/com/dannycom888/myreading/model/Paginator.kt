package com.dannycom888.myreading.model

/**
 * Measures text width so the paginator can break lines without depending
 * on Android classes. Production wraps android.graphics.Paint.breakText;
 * tests use a fixed char-width fake.
 */
fun interface LineMeasurer {
    /** Width of text[start, end) in the same unit as the page width. */
    fun widthOf(text: CharSequence, start: Int, end: Int): Float
}

/**
 * Splits a chapter's text into pages. A page is a [start, end) char range
 * of the chapter text. Progress is always a char offset, so changing the
 * font size only re-runs pagination — [pageIndexForOffset] finds the page
 * containing the saved offset and the place is never lost.
 */
class Paginator(
    private val measurer: LineMeasurer,
    private val pageWidth: Float,
    private val linesPerPage: Int,
) {
    /** Start offsets of every display line in [text]. */
    fun lineStarts(text: CharSequence): List<Int> {
        val starts = ArrayList<Int>()
        var i = 0
        val n = text.length
        starts.add(0)
        while (i < n) {
            // End of the current hard line (paragraph).
            var paraEnd = text.indexOf('\n', i)
            if (paraEnd < 0) paraEnd = n
            var pos = i
            // Wrap the paragraph into display lines.
            while (pos < paraEnd) {
                var lo = pos + 1
                var hi = paraEnd
                // Binary search: furthest end that still fits the width.
                while (lo <= hi) {
                    val mid = (lo + hi) ushr 1
                    if (measurer.widthOf(text, pos, mid) <= pageWidth) lo = mid + 1 else hi = mid - 1
                }
                var end = maxOf(pos + 1, lo - 1)
                // Prefer breaking after a space when wrapping mid-paragraph.
                if (end < paraEnd) {
                    val sp = text.lastIndexOf(' ', end - 1)
                    if (sp > pos && measurer.widthOf(text, pos, sp + 1) <= pageWidth) end = sp + 1
                }
                pos = end
                if (pos < paraEnd) starts.add(pos)
            }
            i = paraEnd + 1
            if (i < n) starts.add(i)
        }
        return starts
    }

    /** Page start offsets (chapter-relative) for [text]. */
    fun pageStarts(text: CharSequence): List<Int> {
        if (text.isEmpty()) return listOf(0)
        val lines = lineStarts(text)
        val pages = ArrayList<Int>()
        var k = 0
        while (k < lines.size) {
            pages.add(lines[k])
            k += linesPerPage.coerceAtLeast(1)
        }
        if (pages.isEmpty()) pages.add(0)
        return pages
    }

    fun pageIndexForOffset(pageStarts: List<Int>, offset: Int): Int {
        var idx = 0
        for (i in pageStarts.indices) {
            if (pageStarts[i] <= offset) idx = i else break
        }
        return idx
    }
}
