package com.dannycom888.myreading

import com.dannycom888.myreading.model.ReadingLayout
import com.dannycom888.myreading.model.ScrollMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Feature 5 (v1.0.8): the orientation/mode decision and the scroll
 * reader's offset arithmetic. The decision table is the user's
 * exact rule — scroll ⇔ landscape OR the 滚动 choice — so every
 * combination is pinned here.
 */
class ScrollModeTest {

    // ------------------------------------------------ decision table

    @Test
    fun portraitKeepsChosenPageModes() {
        assertEquals(false, ReadingLayout.useScroll(false, "curl"))
        assertEquals(false, ReadingLayout.useScroll(false, "slide"))
        assertEquals(false, ReadingLayout.useScroll(false, "none"))
    }

    @Test
    fun portraitScrollChoiceScrolls() {
        assertEquals(true, ReadingLayout.useScroll(false, "scroll"))
        assertEquals(true, ReadingLayout.useScroll(false, ReadingLayout.MODE_SCROLL))
    }

    @Test
    fun landscapeAlwaysScrolls() {
        assertEquals(true, ReadingLayout.useScroll(true, "curl"))
        assertEquals(true, ReadingLayout.useScroll(true, "slide"))
        assertEquals(true, ReadingLayout.useScroll(true, "none"))
        assertEquals(true, ReadingLayout.useScroll(true, "scroll"))
    }

    @Test
    fun unknownModeFallsBackToOrientationOnly() {
        assertEquals(false, ReadingLayout.useScroll(false, "bogus"))
        assertEquals(true, ReadingLayout.useScroll(true, "bogus"))
    }

    // ------------------------------------------------ line <-> offset

    private val starts = intArrayOf(0, 10, 25, 40, 90)

    @Test
    fun lineIndexForOffsetFindsContainingLine() {
        assertEquals(0, ScrollMath.lineIndexForOffset(starts, 0))
        assertEquals(0, ScrollMath.lineIndexForOffset(starts, 9))
        assertEquals(1, ScrollMath.lineIndexForOffset(starts, 10))
        assertEquals(1, ScrollMath.lineIndexForOffset(starts, 24))
        assertEquals(2, ScrollMath.lineIndexForOffset(starts, 25))
        assertEquals(3, ScrollMath.lineIndexForOffset(starts, 89))
        assertEquals(4, ScrollMath.lineIndexForOffset(starts, 90))
        assertEquals(4, ScrollMath.lineIndexForOffset(starts, 100000))
    }

    @Test
    fun lineIndexForOffsetClamps() {
        assertEquals(0, ScrollMath.lineIndexForOffset(starts, -5))
        assertEquals(0, ScrollMath.lineIndexForOffset(IntArray(0), 42))
        assertEquals(0, ScrollMath.lineIndexForOffset(intArrayOf(0), 42))
    }

    @Test
    fun offsetForLineReadsAndClamps() {
        assertEquals(0, ScrollMath.offsetForLine(starts, 0))
        assertEquals(25, ScrollMath.offsetForLine(starts, 2))
        assertEquals(90, ScrollMath.offsetForLine(starts, 4))
        assertEquals(0, ScrollMath.offsetForLine(starts, -1))
        assertEquals(90, ScrollMath.offsetForLine(starts, 99))
        assertEquals(0, ScrollMath.offsetForLine(IntArray(0), 3))
    }

    @Test
    fun offsetLineRoundTrip() {
        for (line in starts.indices) {
            val off = ScrollMath.offsetForLine(starts, line)
            assertEquals(line, ScrollMath.lineIndexForOffset(starts, off))
        }
    }

    // ------------------------------------------------ line <-> top Y

    private val tops = intArrayOf(0, 20, 45, 70, 130)

    @Test
    fun lineIndexForTopFindsFirstVisibleLine() {
        assertEquals(0, ScrollMath.lineIndexForTop(tops, 0))
        assertEquals(0, ScrollMath.lineIndexForTop(tops, 19))
        assertEquals(1, ScrollMath.lineIndexForTop(tops, 20))
        assertEquals(2, ScrollMath.lineIndexForTop(tops, 69))
        assertEquals(3, ScrollMath.lineIndexForTop(tops, 70))
        assertEquals(4, ScrollMath.lineIndexForTop(tops, 130))
        assertEquals(4, ScrollMath.lineIndexForTop(tops, 99999))
    }

    @Test
    fun lineIndexForTopClamps() {
        assertEquals(0, ScrollMath.lineIndexForTop(tops, -30))
        assertEquals(0, ScrollMath.lineIndexForTop(IntArray(0), 10))
    }

    // ------------------------------------------------ chapter flow

    @Test
    fun chapterAtBottomAdvances() {
        assertEquals(1, ScrollMath.chapterAt(ScrollMath.Edge.BOTTOM, 0, 3))
        assertEquals(2, ScrollMath.chapterAt(ScrollMath.Edge.BOTTOM, 1, 3))
        assertNull(ScrollMath.chapterAt(ScrollMath.Edge.BOTTOM, 2, 3))
    }

    @Test
    fun chapterAtTopRetreats() {
        assertEquals(1, ScrollMath.chapterAt(ScrollMath.Edge.TOP, 2, 3))
        assertEquals(0, ScrollMath.chapterAt(ScrollMath.Edge.TOP, 1, 3))
        assertNull(ScrollMath.chapterAt(ScrollMath.Edge.TOP, 0, 3))
    }

    @Test
    fun chapterAtSingleChapterBookNeverFlows() {
        assertNull(ScrollMath.chapterAt(ScrollMath.Edge.BOTTOM, 0, 1))
        assertNull(ScrollMath.chapterAt(ScrollMath.Edge.TOP, 0, 1))
        assertNull(ScrollMath.chapterAt(ScrollMath.Edge.BOTTOM, 0, 0))
    }

    // ------------------------------------------------ TTS chunking

    @Test
    fun chunkEndReturnsTextEndWhenRestFits() {
        val text = "短短的一段话。"
        assertEquals(text.length, ScrollMath.chunkEnd(text, 0, 700))
        assertEquals(text.length, ScrollMath.chunkEnd(text, 3, 700))
    }

    @Test
    fun chunkEndPrefersSentenceBoundary() {
        // 800 chars: a sentence ends at index 500 (。 at 500),
        // the rest is filler without any boundary.
        val text = buildString {
            append("甲".repeat(500))
            append('。')
            append("乙".repeat(299))
        }
        assertEquals(501, ScrollMath.chunkEnd(text, 0, 700))
    }

    @Test
    fun chunkEndPrefersParagraphBreak() {
        val text = buildString {
            append("甲".repeat(600))
            append('\n')
            append("乙".repeat(300))
        }
        assertEquals(601, ScrollMath.chunkEnd(text, 0, 700))
    }

    @Test
    fun chunkEndHardCapsWithoutBoundary() {
        val text = "甲".repeat(2000)
        assertEquals(700, ScrollMath.chunkEnd(text, 0, 700))
        assertEquals(1700, ScrollMath.chunkEnd(text, 1000, 700))
    }

    @Test
    fun chunkEndIgnoresTooEarlyBoundary() {
        // A boundary at index 10 sits in the first 40% of a 700
        // window — accepting it would make a uselessly short chunk.
        val text = buildString {
            append("甲".repeat(10))
            append('。')
            append("乙".repeat(1500))
        }
        assertEquals(700, ScrollMath.chunkEnd(text, 0, 700))
    }

    @Test
    fun chunkEndAtOrPastEndIsEnd() {
        val text = "abc"
        assertEquals(3, ScrollMath.chunkEnd(text, 3, 700))
        assertEquals(3, ScrollMath.chunkEnd(text, 99, 700))
    }
}
