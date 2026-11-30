package com.dannycom888.myreading

import com.dannycom888.myreading.model.ShelfGesture
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Shelf swipe-back decisions (v1.0.9). The gesture is LEFT →
 * RIGHT (the user clarified: like pulling the previous screen
 * back in); leftward never fires. Inputs are in px; the dp
 * thresholds (48 dp swipe, 24 dp + 275 dp/s flick, 1.5x
 * displacement dominance, 1.4x velocity dominance) are exercised
 * at density 3 and re-checked at density 1.
 */
class ShelfGestureTest {

    private val d = 3f // density: 48dp=144px, 24dp=72px, 275dp/s=825px/s

    private fun swipe(dx: Float, dy: Float, vx: Float, vy: Float, density: Float = d) =
        ShelfGesture.isRightSwipe(dx, dy, vx, vy, density)

    // ------------------------------------------------ distance branch

    @Test
    fun distanceSwipeFiresAtAnySpeed() {
        assertTrue(swipe(200f, 10f, 0f, 0f))
        assertTrue(swipe(144f, 0f, 0f, 0f)) // exactly 48 dp
        assertTrue(swipe(300f, -100f, 50f, 900f)) // velocity irrelevant here
    }

    @Test
    fun justUnderDistanceThresholdNeedsVelocity() {
        assertFalse(swipe(143f, 0f, 0f, 0f))
        assertFalse(swipe(100f, 0f, 100f, 0f)) // 33 dp, slow: a drag, not a flick
    }

    // --------------------------------------------------- flick branch

    @Test
    fun lightFlickFiresFromShortTravel() {
        assertTrue(swipe(72f, 5f, 825f, 0f)) // exactly 24 dp at exactly 275 dp/s
        assertTrue(swipe(80f, -20f, 1500f, 300f))
        assertTrue(swipe(100f, 0f, 900f, 0f)) // between the two travel thresholds
    }

    @Test
    fun flickBranchNeedsRightwardFastHorizontalVelocity() {
        assertFalse(swipe(72f, 5f, 824f, 0f)) // 1 px/s too slow
        assertFalse(swipe(72f, 5f, -900f, 0f)) // velocity points left
        assertFalse(swipe(72f, 5f, 0f, 0f)) // no velocity at all
        assertFalse(swipe(80f, 0f, 900f, 800f)) // velocity mostly vertical (900 < 1.4*800)
        assertFalse(swipe(71f, 0f, 2000f, 0f)) // under 24 dp travel, however fast
    }

    // ---------------------------------------------------- never fires

    @Test
    fun leftwardNeverFires() {
        assertFalse(swipe(-200f, 0f, -1500f, 0f))
        assertFalse(swipe(0f, 0f, 1500f, 0f)) // no travel
    }

    @Test
    fun verticalScrollNeverFires() {
        assertFalse(swipe(30f, -400f, 300f, -2000f)) // scrolling up with right drift
        assertFalse(swipe(30f, 400f, 300f, 2000f)) // scrolling down with right drift
        assertFalse(swipe(200f, 150f, 1500f, 0f)) // diagonal: 200 < 1.5 * 150
        assertFalse(swipe(200f, -134f, 1500f, 0f)) // diagonal, just past dominance
    }

    @Test
    fun dominanceBoundaryIsExclusive() {
        // dx == 1.5 * |dy| is NOT predominantly horizontal.
        assertFalse(swipe(150f, 100f, 2000f, 0f))
        assertTrue(swipe(151f, 100f, 0f, 0f))
    }

    @Test
    fun tapNeverFires() {
        assertFalse(swipe(2f, 1f, 0f, 0f))
        assertFalse(swipe(10f, -8f, 100f, -50f))
    }

    // ------------------------------------------------------- density

    @Test
    fun thresholdsScaleWithDensity() {
        assertTrue(swipe(48f, 0f, 0f, 0f, density = 1f))
        assertFalse(swipe(47f, 0f, 0f, 0f, density = 1f))
        assertTrue(swipe(24f, 0f, 275f, 0f, density = 1f))
        assertFalse(swipe(24f, 0f, 274f, 0f, density = 1f))
        assertTrue(swipe(96f, 0f, 0f, 0f, density = 2f))
    }
}
