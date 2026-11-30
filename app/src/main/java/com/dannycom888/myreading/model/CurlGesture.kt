package com.dannycom888.myreading.model

import kotlin.math.abs
import kotlin.math.hypot

/**
 * Pure release decisions for the page-curl gesture (no Android
 * classes, so the feel is unit-testable). The user drags and flicks
 * on a real phone; these functions decide, from the release
 * position and the finger's velocity, whether the turn completes
 * or the sheet springs back.
 *
 * Rules, in priority order for a drag release:
 *  1. A flick BACK (velocity against the turn direction, past the
 *     threshold, predominantly horizontal) cancels — even if the
 *     finger already crossed the middle.
 *  2. A flick FORWARD completes — even from a short drag that
 *     never reached the middle ("只要手指拨一下，它就翻过去了").
 *  3. Otherwise the classic distance rule: past the middle
 *     completes, before it springs back.
 *
 * A flick that never grew into a drag (finger lifted almost where
 * it landed, but fast) is recognised separately by [flickDirection]:
 * short travel (>= ~24 dp), predominantly horizontal, velocity in
 * the travel direction past the threshold.
 */
object CurlGesture {

    enum class Release { COMPLETE, SPRING_BACK }

    /** Velocity counts as horizontal intent when |vx| clearly dominates |vy|. */
    fun isHorizontal(vx: Float, vy: Float): Boolean = abs(vx) > abs(vy) * 1.4f

    /**
     * Decide a drag release. [dir] is the turn direction (+1 next
     * page — the finger travels left, so forward velocity is
     * negative; −1 previous). [flingVelocityPx] is the flick
     * threshold in px/s (≈275 dp/s at the view's density).
     */
    fun dragRelease(
        dir: Int,
        upX: Float,
        pageWidth: Float,
        velocityX: Float,
        velocityY: Float,
        flingVelocityPx: Float,
    ): Release {
        val pastMiddle = if (dir > 0) upX < pageWidth / 2f else upX > pageWidth / 2f
        if (isHorizontal(velocityX, velocityY)) {
            val forward =
                if (dir > 0) velocityX <= -flingVelocityPx else velocityX >= flingVelocityPx
            val backward =
                if (dir > 0) velocityX >= flingVelocityPx else velocityX <= -flingVelocityPx
            if (backward) return Release.SPRING_BACK
            if (forward) return Release.COMPLETE
        }
        return if (pastMiddle) Release.COMPLETE else Release.SPRING_BACK
    }

    /**
     * Recognise a flick in a gesture that ended before becoming a
     * drag. Returns the turn direction (+1 / −1), or 0 when the
     * gesture was a tap, a vertical scroll, or too slow.
     * [minTravelPx] ≈ 24 dp; [flingVelocityPx] ≈ 275 dp/s.
     */
    fun flickDirection(
        dx: Float,
        dy: Float,
        velocityX: Float,
        velocityY: Float,
        minTravelPx: Float,
        flingVelocityPx: Float,
    ): Int {
        if (hypot(dx, dy) < minTravelPx) return 0
        if (abs(dx) <= abs(dy) * 1.5f) return 0 // not predominantly horizontal
        if (!isHorizontal(velocityX, velocityY)) return 0
        val dir = if (dx < 0) 1 else -1
        val forward =
            if (dir > 0) velocityX <= -flingVelocityPx else velocityX >= flingVelocityPx
        return if (forward) dir else 0
    }
}
