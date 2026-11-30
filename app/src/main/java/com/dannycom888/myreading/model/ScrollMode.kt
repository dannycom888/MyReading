package com.dannycom888.myreading.model

/**
 * Landscape / scroll-reading decisions (v1.0.8, Feature 5). Pure and
 * JVM-tested; the activity supplies the live orientation and the
 * persisted 翻页动画 choice, and feeds the scroll view's layout
 * numbers through here.
 *
 * Mode model (user, 2026-11-29): 阅读设置 → 翻页动画 gains a fourth
 * choice 滚动 (scroll) next to 仿真 / 平移 / 无.
 * - 滚动 selected ⇒ continuous upward scrolling in BOTH orientations.
 * - Any other choice ⇒ that page-turn mode in portrait, but
 *   landscape still auto-switches to scrolling ("横版时可以做向上
 *   滚动，不是翻页").
 * So: scroll ⇔ landscape OR mode == scroll.
 */
object ReadingLayout {

    /** Settings.pageTurnMode value for the 滚动 choice. */
    const val MODE_SCROLL = "scroll"

    fun useScroll(isLandscape: Boolean, pageTurnMode: String): Boolean =
        isLandscape || pageTurnMode == MODE_SCROLL
}

/**
 * Arithmetic behind the scroll reader: line/offset mapping over a
 * chapter's rendered line table, chapter flow at the scroll edges,
 * and TTS chunk boundaries. The activity derives the line table
 * (line-start char offsets and line-top Y coordinates) from the
 * scroll TextView's Layout — ground truth for what is on screen —
 * and routes every mapping decision through these functions.
 */
object ScrollMath {

    enum class Edge { TOP, BOTTOM }

    /**
     * Index of the line whose start offset is the greatest one
     * <= [offset] — the line a char offset lives on (and the first
     * line to show when anchoring at that offset). Empty table ⇒ 0;
     * offsets before the first start clamp to line 0, offsets past
     * the last start land on the last line.
     */
    fun lineIndexForOffset(lineStarts: IntArray, offset: Int): Int {
        if (lineStarts.isEmpty()) return 0
        var lo = 0
        var hi = lineStarts.size - 1
        var ans = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (lineStarts[mid] <= offset) {
                ans = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return ans
    }

    /** Char offset starting [line], coerced into the table. */
    fun offsetForLine(lineStarts: IntArray, line: Int): Int {
        if (lineStarts.isEmpty()) return 0
        return lineStarts[line.coerceIn(0, lineStarts.size - 1)]
    }

    /**
     * Index of the first at-least-partially visible line when the
     * viewport top sits at content-Y [y]: the last line whose top
     * is <= y. Empty table ⇒ 0; y above the first top ⇒ line 0;
     * y past the last top ⇒ the last line.
     */
    fun lineIndexForTop(lineTops: IntArray, y: Int): Int {
        if (lineTops.isEmpty()) return 0
        var lo = 0
        var hi = lineTops.size - 1
        var ans = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (lineTops[mid] <= y) {
                ans = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return ans
    }

    /**
     * Chapter a scroll-edge overscroll flows into: BOTTOM ⇒ the
     * next chapter, TOP ⇒ the previous one; null at the book's
     * ends (the overscroll then does nothing).
     */
    fun chapterAt(edge: Edge, chapter: Int, chapterCount: Int): Int? {
        if (chapterCount <= 0) return null
        return when (edge) {
            Edge.BOTTOM -> (chapter + 1).takeIf { it < chapterCount }
            Edge.TOP -> (chapter - 1).takeIf { it >= 0 }
        }
    }

    /**
     * End offset (exclusive) of a TTS chunk starting at [start]:
     * at most [maxChars] ahead, preferring to stop just after a
     * paragraph break or sentence ender found in the back part of
     * the window, so speech pauses at natural boundaries. Returns
     * text.length when the rest of the text fits.
     */
    fun chunkEnd(text: CharSequence, start: Int, maxChars: Int): Int {
        val n = text.length
        if (start >= n) return n
        val hard = minOf(n, start + maxChars.coerceAtLeast(1))
        if (hard >= n) return n
        // Only accept a boundary in the last 60% of the window —
        // an early break would make chunks uselessly short.
        val floor = start + (hard - start) * 2 / 5
        var i = hard - 1
        while (i >= floor) {
            val c = text[i]
            if (c == '\n' || c == '。' || c == '！' || c == '？' ||
                c == '…' || c == '.' || c == '!' || c == '?'
            ) {
                return i + 1
            }
            i--
        }
        return hard
    }
}
