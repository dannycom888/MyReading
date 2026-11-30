package com.dannycom888.myreading.model

import kotlin.math.abs

/**
 * Pure decision for the shelf's swipe-back gesture (v1.0.9) — no
 * Android classes, so the feel is unit-testable. The user asked for
 * Back on a swipe and clarified the direction: the finger starts
 * at the left and travels LEFT → RIGHT, like pulling the previous
 * screen back in from the left edge. A rightward swipe on the
 * bookshelf takes the same step the system Back button takes; a
 * leftward swipe does nothing.
 *
 * The shelf views (GridView at root/search, ListView inside a
 * folder) scroll VERTICALLY only, so the scroll-conflict case is a
 * drag whose travel is mostly vertical; the dominance rule below
 * (|dx| > 1.5 * |dy|, the same 1.5 the reader's swipe rule uses)
 * keeps every scroll and every diagonal drift out. A horizontal
 * drag is never consumed by these views for scrolling.
 *
 * A gesture qualifies when it is rightward, predominantly
 * horizontal, and either:
 *  - a real swipe: dx >= [SWIPE_MIN_DP] dp (the reader's distance
 *    rule — speed doesn't matter), or
 *  - a light flick: dx >= [FLICK_MIN_DP] dp with the release
 *    velocity at least [FLICK_VELOCITY_DP_PER_SEC] dp/s rightward
 *    and itself predominantly horizontal (|vx| > 1.4 * |vy|, the
 *    CurlGesture velocity-dominance factor).
 */
object ShelfGesture {

    const val SWIPE_MIN_DP = 48f
    const val FLICK_MIN_DP = 24f
    const val FLICK_VELOCITY_DP_PER_SEC = 275f

    /** Displacement dominance: horizontal travel must beat vertical by this factor. */
    const val DOMINANCE = 1.5f

    /** Velocity dominance for the flick branch (same factor as CurlGesture.isHorizontal). */
    const val VELOCITY_DOMINANCE = 1.4f

    /**
     * True when the completed gesture (DOWN→UP displacement
     * [dxPx]/[dyPx] in px, release velocity [velocityXPxPerSec] /
     * [velocityYPxPerSec] in px/s, screen [density]) is a
     * rightward back-swipe that should navigate the shelf back
     * one level.
     */
    fun isRightSwipe(
        dxPx: Float,
        dyPx: Float,
        velocityXPxPerSec: Float,
        velocityYPxPerSec: Float,
        density: Float,
    ): Boolean {
        if (dxPx <= 0f) return false // rightward only; leftward does nothing
        if (dxPx <= abs(dyPx) * DOMINANCE) return false // scroll / diagonal
        if (dxPx >= SWIPE_MIN_DP * density) return true
        if (dxPx < FLICK_MIN_DP * density) return false
        // Light-flick branch: fast, rightward, horizontally-dominant velocity.
        if (velocityXPxPerSec < FLICK_VELOCITY_DP_PER_SEC * density) return false
        if (abs(velocityXPxPerSec) <= abs(velocityYPxPerSec) * VELOCITY_DOMINANCE) return false
        return true
    }
}
