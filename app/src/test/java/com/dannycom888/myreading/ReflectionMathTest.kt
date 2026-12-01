package com.dannycom888.myreading

import com.dannycom888.myreading.model.ReflectionMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Reflection geometry (v1.0.11), pinned to the user-approved
 * design samples. Bag (design/make_backpack_sample3.py): the
 * flipped region is squashed to 42% of its height and the fade
 * follows alpha = 135·(1−t)^1.4 — the stronger fade the user asked
 * for after the first sample round (89 was too faint on wood).
 * Books (design/make_book_sample10.py): the reflection is the
 * rendered book's bottom 55% slice, squashed to 124/402 of the
 * front height, alpha = 170·(1−t)^1.2, slanted by a progressive
 * rightward shear totalling 34/288 of the front width.
 */
class ReflectionMathTest {

    // ------------------------------------------------------ height

    @Test
    fun bagReflectionHeightMatchesSample() {
        // Sample: crop region 420 px tall → reflection 176 px (0.42×).
        assertEquals(176, ReflectionMath.reflectionHeight(420, ReflectionMath.BAG_HEIGHT_RATIO))
        assertEquals(42, ReflectionMath.reflectionHeight(100, ReflectionMath.BAG_HEIGHT_RATIO))
    }

    @Test
    fun bookReflectionHeightMatchesSample() {
        // Sample: front height 402 px → reflection band 124 px.
        assertEquals(124, ReflectionMath.reflectionHeight(402, ReflectionMath.BOOK_HEIGHT_RATIO))
        assertEquals(62, ReflectionMath.reflectionHeight(201, ReflectionMath.BOOK_HEIGHT_RATIO))
    }

    @Test
    fun reflectionHeightOfDegenerateSourcesIsZero() {
        assertEquals(0, ReflectionMath.reflectionHeight(0, ReflectionMath.BAG_HEIGHT_RATIO))
        assertEquals(0, ReflectionMath.reflectionHeight(-120, ReflectionMath.BAG_HEIGHT_RATIO))
        assertEquals(0, ReflectionMath.reflectionHeight(100, 0f))
    }

    @Test
    fun reflectionHeightRatioIsClamped() {
        assertEquals(100, ReflectionMath.reflectionHeight(100, 2.5f))
        assertEquals(0, ReflectionMath.reflectionHeight(100, -1f))
    }

    // -------------------------------------------------- bag alpha

    @Test
    fun alphaEndpointsMatchSample() {
        assertEquals(135, ReflectionMath.alphaAt(0f)) // ≈53% of 255
        assertEquals(0, ReflectionMath.alphaAt(1f))
    }

    @Test
    fun alphaMidpointFollowsPowerCurve() {
        // 135 · 0.5^1.4 ≈ 51.2 → 51.
        assertEquals(51, ReflectionMath.alphaAt(0.5f))
    }

    @Test
    fun alphaDecreasesMonotonically() {
        var prev = Int.MAX_VALUE
        for (i in 0..20) {
            val a = ReflectionMath.alphaAt(i / 20f)
            assertTrue("alpha rose at step $i: $a > $prev", a <= prev)
            prev = a
        }
    }

    @Test
    fun alphaFractionIsClamped() {
        assertEquals(135, ReflectionMath.alphaAt(-0.5f))
        assertEquals(0, ReflectionMath.alphaAt(1.5f))
    }

    // ------------------------------------------------- book alpha

    @Test
    fun bookAlphaEndpointsMatchSample() {
        assertEquals(170, ReflectionMath.bookAlphaAt(0f)) // ≈67% of 255
        assertEquals(0, ReflectionMath.bookAlphaAt(1f))
    }

    @Test
    fun bookAlphaMidpointFollowsPowerCurve() {
        // 170 · 0.5^1.2 ≈ 74.0 → 74.
        assertEquals(74, ReflectionMath.bookAlphaAt(0.5f))
    }

    @Test
    fun bookAlphaDecreasesMonotonically() {
        var prev = Int.MAX_VALUE
        for (i in 0..20) {
            val a = ReflectionMath.bookAlphaAt(i / 20f)
            assertTrue("book alpha rose at step $i: $a > $prev", a <= prev)
            prev = a
        }
    }

    // ------------------------------------------------------- shear

    @Test
    fun shearTopRowNeverShifts() {
        // The row attached to the book's base stays put.
        assertEquals(0, ReflectionMath.shearShift(0, 130, 35))
        assertEquals(0, ReflectionMath.shearShift(0, 124, 34))
    }

    @Test
    fun shearGrowsLinearlyAndTruncatesLikeTheSample() {
        // Sample: int(k_total · i / height) — truncation, not rounding.
        assertEquals(17, ReflectionMath.shearShift(65, 130, 35)) // 17.5 → 17
        assertEquals(34, ReflectionMath.shearShift(129, 130, 35)) // 34.7 → 34
        assertEquals(35, ReflectionMath.shearShift(130, 130, 35))
    }

    @Test
    fun shearIsMonotonicAndBounded() {
        var prev = -1
        for (i in 0..130) {
            val s = ReflectionMath.shearShift(i, 130, 35)
            assertTrue("shear fell at row $i: $s < $prev", s >= prev)
            assertTrue("shear exceeded total at row $i: $s", s <= 35)
            prev = s
        }
    }

    @Test
    fun shearOfDegenerateInputsIsZero() {
        assertEquals(0, ReflectionMath.shearShift(10, 0, 35))
        assertEquals(0, ReflectionMath.shearShift(10, -3, 35))
        assertEquals(0, ReflectionMath.shearShift(10, 130, 0))
        assertEquals(0, ReflectionMath.shearShift(-5, 130, 35))
    }
}
