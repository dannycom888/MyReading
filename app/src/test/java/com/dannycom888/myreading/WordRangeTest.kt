package com.dannycom888.myreading

import com.dannycom888.myreading.model.WordRange
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WordRange (v1.0.10): the programmatic word pick behind
 * one-long-press selection in curl mode. English assertions are
 * exact (BreakIterator is deterministic for plain prose);
 * Chinese assertions stay loose — JDK and Android ICU segmenters
 * may draw different (both valid) word boundaries, so only the
 * invariants are pinned: the range contains the press point, is
 * non-empty, and stays inside the text.
 */
class WordRangeTest {

    private val en = "The quick brown fox jumps"

    @Test
    fun picksTheWordUnderTheFinger() {
        // offset 5 sits inside "quick" (4..9)
        assertEquals(4 to 9, WordRange.around(en, 5, Locale.ENGLISH))
        assertEquals(0 to 3, WordRange.around(en, 1, Locale.ENGLISH))
        assertEquals(10 to 15, WordRange.around(en, 12, Locale.ENGLISH))
    }

    @Test
    fun wordStartBoundaryPicksTheStartingWord() {
        assertEquals(4 to 9, WordRange.around(en, 4, Locale.ENGLISH))
    }

    @Test
    fun pressAtTextEndPicksTheLastWord() {
        assertEquals(20 to 25, WordRange.around(en, en.length, Locale.ENGLISH))
    }

    @Test
    fun pressOnSpaceHopsToTheNextWord() {
        // offset 3 is the space after "The"
        assertEquals(4 to 9, WordRange.around(en, 3, Locale.ENGLISH))
    }

    @Test
    fun pressOnPunctuationSelectsSomethingNonEmpty() {
        val text = "hello, world"
        val (s, e) = WordRange.around(text, 5, Locale.ENGLISH)
        assertTrue(s <= 5 && 5 < e)
        assertTrue(text.substring(s, e).contains(","))
    }

    @Test
    fun chinesePressLandsInsideAWordSegment() {
        val text = "剑气纵横三万里，一剑光寒十九洲。"
        val (s, e) = WordRange.around(text, 2, Locale.SIMPLIFIED_CHINESE)
        assertTrue(s <= 2 && 2 < e)
        assertTrue(s >= 0 && e <= text.length)
        assertTrue(text.substring(s, e).isNotBlank())
    }

    @Test
    fun emptyTextIsZeroRange() {
        assertEquals(0 to 0, WordRange.around("", 0, Locale.ENGLISH))
    }

    @Test
    fun outOfRangeOffsetsAreClamped() {
        val (s, e) = WordRange.around(en, 9999, Locale.ENGLISH)
        assertEquals(20 to 25, s to e)
    }
}
