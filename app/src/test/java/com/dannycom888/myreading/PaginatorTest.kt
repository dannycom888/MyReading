package com.dannycom888.myreading

import com.dannycom888.myreading.model.LineMeasurer
import com.dannycom888.myreading.model.Paginator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PaginatorTest {

    /** Fake measurer: every char is [charWidth] units wide. */
    private fun measurer(charWidth: Float) = LineMeasurer { text, s, e -> (e - s) * charWidth }

    @Test
    fun wrapsAndPaginates() {
        // 10 units per char, page width 100 -> 10 chars/line, 3 lines/page -> 30 chars/page.
        val paginator = Paginator(measurer(10f), pageWidth = 100f, linesPerPage = 3)
        val text = "一二三四五六七八九十".repeat(10) // 100 chars, single paragraph
        val pages = paginator.pageStarts(text)
        assertEquals(listOf(0, 30, 60, 90), pages)
    }

    @Test
    fun paragraphsStartNewLines() {
        val paginator = Paginator(measurer(10f), pageWidth = 100f, linesPerPage = 2)
        val text = "甲乙丙\n丁戊己"
        val lines = paginator.lineStarts(text)
        assertEquals(listOf(0, 4), lines)
    }

    @Test
    fun offsetRestoreAfterFontSizeChange() {
        val text = buildString {
            repeat(20) { append("这是正文的一句话，用来测试分页。") } // 17 chars x 20 = 340
        }
        // "Small font": 10 chars/line, 4 lines/page = 40 chars/page.
        val small = Paginator(measurer(10f), 100f, 4)
        // "Large font": 5 chars/line, 3 lines/page = 15 chars/page.
        val large = Paginator(measurer(20f), 100f, 3)
        val savedOffset = 137 // a char offset saved while reading
        val smallPages = small.pageStarts(text)
        val largePages = large.pageStarts(text)
        val sp = small.pageIndexForOffset(smallPages, savedOffset)
        val lp = large.pageIndexForOffset(largePages, savedOffset)
        // The page found under BOTH settings contains the saved offset.
        fun contains(pages: List<Int>, idx: Int): Boolean {
            val start = pages[idx]
            val end = if (idx + 1 < pages.size) pages[idx + 1] else text.length
            return savedOffset in start until end
        }
        assertTrue(contains(smallPages, sp))
        assertTrue(contains(largePages, lp))
    }

    @Test
    fun emptyTextHasOnePage() {
        val paginator = Paginator(measurer(10f), 100f, 3)
        assertEquals(listOf(0), paginator.pageStarts(""))
    }
}
