package com.dannycom888.myreading.model

import kotlin.math.abs

/**
 * Pure page-navigation decisions for the PDF reader — factored out
 * of PdfReaderActivity so the exact calls the activity makes are
 * unit-testable (PdfRenderer itself is Android-only).
 *
 * v1.0.7 audit context: the PDF reader shipped with tap zones and
 * bottom buttons only — NO swipe or flick handling at all, while
 * the text reader (and Moon+, and this user's habit) turns pages by
 * flicking. A flick on a PDF page therefore did literally nothing,
 * which reads as "opens to the cover, then cannot turn pages" for
 * whole folders of PDF manuals. [swipeTurn] is the missing gesture
 * decision.
 */
object PdfNav {

    /** Restore position: saved page clamped into the book. */
    fun clampPage(saved: Int, pageCount: Int): Int =
        if (pageCount <= 0) 0 else saved.coerceIn(0, pageCount - 1)

    /** Page a turn from [current] lands on, or null at the ends. */
    fun turnTarget(current: Int, dir: Int, pageCount: Int): Int? {
        if (pageCount <= 0) return null
        val t = current + dir
        return if (t in 0 until pageCount) t else null
    }

    /** Reading percentage for the status line / saved progress. */
    fun percent(page: Int, pageCount: Int): Double =
        if (pageCount <= 0) 0.0 else (page + 1) * 100.0 / pageCount

    /**
     * Which horizontal zone a tap at [x] falls in, for a view
     * [width] px wide: -1 = left third (previous page), 0 = centre
     * third, +1 = right third (next page). The same thirds the text
     * reader has always used — its centre third toggles the menu;
     * the PDF reader's centre third toggles its top/bottom bars.
     * Only consulted for a confirmed single tap, so drags, pinches
     * and page-turn swipes never reach it. A degenerate width
     * reports centre: no page turn off a not-yet-laid-out view.
     */
    fun tapZone(x: Float, width: Int): Int {
        if (width <= 0) return 0
        return when {
            x < width / 3 -> -1
            x > width * 2 / 3 -> 1
            else -> 0
        }
    }

    /**
     * Does a completed touch gesture turn the page, and which way?
     * Returns +1 (next), -1 (previous) or 0 (not a page turn).
     *
     * Two ways to qualify, both requiring a predominantly horizontal
     * gesture (|dx| > 1.5 * |dy|) so vertical pans never turn:
     *  - a real swipe: |dx| >= [swipeMinPx];
     *  - a light flick: |dx| >= [flickMinPx] with an average velocity
     *    of at least [flickVelocityPx] per second in the same
     *    direction — "只要手指拨一下，它就翻过去了".
     */
    fun swipeTurn(
        dx: Float,
        dy: Float,
        durationMs: Long,
        flickMinPx: Float,
        swipeMinPx: Float,
        flickVelocityPx: Float,
    ): Int {
        val adx = abs(dx)
        if (adx <= abs(dy) * 1.5f) return 0
        if (adx >= swipeMinPx) return if (dx < 0) 1 else -1
        if (adx >= flickMinPx && durationMs > 0) {
            val vx = adx / durationMs * 1000f
            if (vx >= flickVelocityPx) return if (dx < 0) 1 else -1
        }
        return 0
    }
}
