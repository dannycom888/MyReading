package com.dannycom888.myreading

import com.dannycom888.myreading.model.CurlEasing
import com.dannycom888.myreading.model.CurlGesture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Curl gesture decisions (v1.0.7): flick support and the
 * lift-then-fall completion easing. Thresholds are in px here;
 * the view converts from dp (275 dp/s, 24 dp travel).
 */
class CurlGestureTest {

    private val w = 1000f
    private val thresh = 800f // px/s, stand-in for 275 dp/s at this density

    // ------------------------------------------------------ drag release

    @Test
    fun distanceRuleStillDecidesWithoutVelocity() {
        assertEquals(
            CurlGesture.Release.COMPLETE,
            CurlGesture.dragRelease(1, 400f, w, 0f, 0f, thresh),
        )
        assertEquals(
            CurlGesture.Release.SPRING_BACK,
            CurlGesture.dragRelease(1, 600f, w, 0f, 0f, thresh),
        )
        assertEquals(
            CurlGesture.Release.COMPLETE,
            CurlGesture.dragRelease(-1, 600f, w, 0f, 0f, thresh),
        )
        assertEquals(
            CurlGesture.Release.SPRING_BACK,
            CurlGesture.dragRelease(-1, 400f, w, 0f, 0f, thresh),
        )
    }

    @Test
    fun shortFlickForwardCompletesFromShortDrag() {
        // Finger only reached 80% across (never past the middle for
        // a next-page turn) but flicked hard left: it turns.
        assertEquals(
            CurlGesture.Release.COMPLETE,
            CurlGesture.dragRelease(1, 800f, w, -1400f, 60f, thresh),
        )
        // Previous page: short drag, hard right flick.
        assertEquals(
            CurlGesture.Release.COMPLETE,
            CurlGesture.dragRelease(-1, 200f, w, 1400f, -40f, thresh),
        )
    }

    @Test
    fun flickBackCancelsEvenPastTheMiddle() {
        assertEquals(
            CurlGesture.Release.SPRING_BACK,
            CurlGesture.dragRelease(1, 200f, w, 1500f, 0f, thresh),
        )
        assertEquals(
            CurlGesture.Release.SPRING_BACK,
            CurlGesture.dragRelease(-1, 800f, w, -1500f, 0f, thresh),
        )
    }

    @Test
    fun verticalDominantVelocityIsIgnored() {
        // Mostly-vertical fling: not a page-turn flick; the
        // distance rule decides (finger still right of middle).
        assertEquals(
            CurlGesture.Release.SPRING_BACK,
            CurlGesture.dragRelease(1, 800f, w, -1400f, 1300f, thresh),
        )
    }

    @Test
    fun slowReleaseVelocityDoesNotOverrideDistance() {
        assertEquals(
            CurlGesture.Release.COMPLETE,
            CurlGesture.dragRelease(1, 400f, w, -300f, 0f, thresh),
        )
        assertEquals(
            CurlGesture.Release.SPRING_BACK,
            CurlGesture.dragRelease(1, 600f, w, 300f, 0f, thresh),
        )
    }

    // ------------------------------------------------------ flick (no drag)

    @Test
    fun lightFlickTurnsThePage() {
        // ~24+ dp of travel, clear leftward velocity: next page.
        assertEquals(
            1,
            CurlGesture.flickDirection(-70f, 8f, -1200f, 90f, 64f, thresh),
        )
        // Rightward flick: previous page.
        assertEquals(
            -1,
            CurlGesture.flickDirection(75f, -6f, 1250f, -70f, 64f, thresh),
        )
    }

    @Test
    fun tapIsNotAFlick() {
        assertEquals(
            0,
            CurlGesture.flickDirection(-12f, 3f, -1200f, 0f, 64f, thresh),
        )
    }

    @Test
    fun verticalFlickIsNotAPageTurn() {
        assertEquals(
            0,
            CurlGesture.flickDirection(-30f, -90f, -300f, -1400f, 64f, thresh),
        )
        // Diagonal but downward-dominant velocity.
        assertEquals(
            0,
            CurlGesture.flickDirection(-80f, 40f, -500f, 900f, 64f, thresh),
        )
    }

    @Test
    fun flickVelocityMustMatchTravelDirection() {
        // Travelled left but the velocity points right (a hook):
        // not a committing flick.
        assertEquals(
            0,
            CurlGesture.flickDirection(-80f, 5f, 1300f, 0f, 64f, thresh),
        )
        // Travelled left, but too slow.
        assertEquals(
            0,
            CurlGesture.flickDirection(-80f, 5f, -300f, 0f, 64f, thresh),
        )
    }

    // ------------------------------------------------------ easing profile

    @Test
    fun fallEaseEndpointsAndMonotonic() {
        assertEquals(0f, CurlEasing.fallEase(0f), 0.0001f)
        assertEquals(1f, CurlEasing.fallEase(1f), 0.0001f)
        var prev = 0f
        for (i in 1..100) {
            val v = CurlEasing.fallEase(i / 100f)
            assertTrue("not monotonic at $i: $v < $prev", v >= prev)
            prev = v
        }
    }

    @Test
    fun fallEaseAcceleratesIntoTheLanding() {
        // Second half of the time covers MORE distance than the
        // first half (the fall), and by 95% of the time the page is
        // essentially down — no crawling ease-out tail.
        val mid = CurlEasing.fallEase(0.5f)
        assertTrue("mid=$mid", mid > 0.30f && mid < 0.48f)
        assertTrue(CurlEasing.fallEase(1f) - mid > mid - CurlEasing.fallEase(0f))
        assertTrue("at 95%: ${CurlEasing.fallEase(0.95f)}", CurlEasing.fallEase(0.95f) > 0.85f)
        // Gentle lift: the first tenth of the time moves the sheet
        // only a little.
        assertTrue("at 10%: ${CurlEasing.fallEase(0.1f)}", CurlEasing.fallEase(0.1f) < 0.08f)
    }
}
