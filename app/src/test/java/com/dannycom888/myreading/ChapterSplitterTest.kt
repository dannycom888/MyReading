package com.dannycom888.myreading

import com.dannycom888.myreading.model.ChapterSplitter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterSplitterTest {

    @Test
    fun chineseNumeralHeadings() {
        assertTrue(ChapterSplitter.isHeading("第一章 风起"))
        assertTrue(ChapterSplitter.isHeading("第十二回 大闹天宫"))
        assertTrue(ChapterSplitter.isHeading("第三节 归来"))
        assertTrue(ChapterSplitter.isHeading("第二百五十章 终局"))
    }

    @Test
    fun digitHeadingsAndSpaces() {
        assertTrue(ChapterSplitter.isHeading("第3章 开始"))
        assertTrue(ChapterSplitter.isHeading("第 5 章 转折"))
        assertTrue(ChapterSplitter.isHeading("　第七章　夜谈"))
    }

    @Test
    fun englishChapterHeadings() {
        assertTrue(ChapterSplitter.isHeading("Chapter 3"))
        assertTrue(ChapterSplitter.isHeading("chapter 12 The Return"))
    }

    @Test
    fun nonHeadingsRejected() {
        assertFalse(ChapterSplitter.isHeading("他说第一章很好看，大家都点头。"))
        assertFalse(ChapterSplitter.isHeading("这是一个普通的正文句子，里面提到了章节两个字而已。"))
        assertFalse(ChapterSplitter.isHeading(""))
        assertFalse(ChapterSplitter.isHeading("第"))
    }

    @Test
    fun splitProducesChaptersWithPreface() {
        val text = "这是前言内容。\n第一章 开始\n正文一。\n第二章 继续\n正文二。"
        val chapters = ChapterSplitter.split(text, "测试书")
        assertEquals(3, chapters.size)
        assertEquals("前言", chapters[0].title)
        assertEquals("第一章 开始", chapters[1].title)
        assertEquals("第二章 继续", chapters[2].title)
        // Ranges are contiguous and cover the whole text.
        assertEquals(0, chapters.first().start)
        assertEquals(text.length, chapters.last().end)
        for (i in 0 until chapters.size - 1) {
            assertEquals(chapters[i].end, chapters[i + 1].start)
        }
        assertTrue(text.substring(chapters[1].start, chapters[1].end).contains("正文一"))
    }

    @Test
    fun splitWithoutHeadingsIsSingleChapter() {
        val text = "没有章节的纯文本。\n第二段。"
        val chapters = ChapterSplitter.split(text, "散文集")
        assertEquals(1, chapters.size)
        assertEquals("散文集", chapters[0].title)
        assertEquals(text.length, chapters[0].end)
    }

    @Test
    fun splitStartingDirectlyWithHeadingHasNoPreface() {
        val text = "第一章 开篇\n内容。\n第二章 续\n内容二。"
        val chapters = ChapterSplitter.split(text, "书")
        assertEquals(2, chapters.size)
        assertEquals("第一章 开篇", chapters[0].title)
    }
}
