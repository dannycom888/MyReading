package com.dannycom888.myreading

import com.dannycom888.myreading.model.UmdParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests driven by a REAL UMD file from the user's library
 * (《鬼葬》 by 猪首领大作家）, the file v1.0.3 failed to open with
 * "这本书打开失败". Unlike the synthetic fixtures in [UmdParserTest],
 * this file uses the sectioned UMD layout written by real converters:
 * a 4-byte file id instead of a "#UMD" magic, small sections with a
 * 1-byte total length, extended sections framed around a '$' sync byte,
 * '$'-framed zlib content chunks, and the cover in a 0x82 section.
 */
class UmdRealFileTest {

    private fun loadSample(): ByteArray {
        val stream = javaClass.classLoader!!.getResourceAsStream("umd/guizang.umd")
        assertNotNull("fixture umd/guizang.umd missing from test resources", stream)
        return stream!!.readBytes()
    }

    @Test
    fun parsesRealSectionedUmd() {
        val book = UmdParser.parse(loadSample())
        assertEquals("鬼葬", book.title)
        assertEquals("猪首领大作家", book.author)
        // Full novel text: 578,161 chars after cleaning.
        assertEquals(578_161, book.fullText.length)
        assertTrue(book.fullText.contains("《鬼葬》简介"))
        assertTrue(book.fullText.contains("杨州"))
        // The book's final teaser line survives to the very end.
        assertTrue(book.fullText.contains("接下来的故事会越来越曲折"))
        // The declared chapter list has a single whole-book chapter, so the
        // parser falls back to in-text headings (Chinese numerals).
        assertTrue("chapters: ${book.chapters.size}", book.chapters.size >= 30)
        assertEquals("第一章：杨州：鼻涕虫", book.chapters[1].title)
        assertEquals("第二章：朱涭灵：人眼", book.chapters[2].title)
        // Chapter ranges are inside the text and in order.
        var prev = -1
        for (ch in book.chapters) {
            assertTrue(ch.start in 0 until book.fullText.length)
            assertTrue(ch.end in ch.start..book.fullText.length)
            assertTrue(ch.start > prev || ch.start == 0)
            prev = ch.start
        }
    }

    @Test
    fun extractAuthorFromRealFiles() {
        assertEquals("猪首领大作家", UmdParser.extractAuthor(loadSample()))
        val stream = javaClass.classLoader!!.getResourceAsStream("umd/sanjian.umd")
        assertNotNull("fixture umd/sanjian.umd missing from test resources", stream)
        assertEquals("古龙", UmdParser.extractAuthor(stream!!.readBytes()))
    }

    @Test
    fun declaredChapterTitleIsReadFromFile() {
        // The one chapter the file itself declares (0x84 section).
        assertEquals(listOf("第 1 章"), UmdParser.declaredChapterTitles(loadSample()))
    }

    @Test
    fun parsesSecondRealSectionedUmd() {
        val stream = javaClass.classLoader!!.getResourceAsStream("umd/sanjian.umd")
        assertNotNull("fixture umd/sanjian.umd missing from test resources", stream)
        val book = UmdParser.parse(stream!!.readBytes())
        assertEquals("三少爷的剑", book.title)
        assertEquals("古龙", book.author)
        // Full text: 254,594 chars after cleaning.
        assertEquals(254_594, book.fullText.length)
        assertTrue(book.fullText.contains("剑气纵横三万里"))
        assertTrue(book.fullText.contains("谢晓峰"))
        assertTrue(book.fullText.endsWith("2007年9月13日"))
        // This file declares a full chapter table (0x83 offsets + 0x84
        // titles): 49 chapters, used as-is.
        assertEquals(49, book.chapters.size)
        assertEquals("前言", book.chapters[0].title)
        assertEquals("第一回　一剑穿心", book.chapters[1].title)
        assertEquals("制作者说", book.chapters[48].title)
        // Declared offsets land on the chapter headings in the text.
        val ch1 = book.chapters[1]
        assertTrue(book.fullText.substring(ch1.start, ch1.start + 12).contains("第一回"))
        var prev = -1
        for (ch in book.chapters) {
            assertTrue(ch.start in 0 until book.fullText.length)
            assertTrue(ch.end in ch.start..book.fullText.length)
            assertTrue(ch.start > prev || ch.start == 0)
            prev = ch.start
        }
    }

    @Test
    fun declaredChapterTitlesOfSecondFile() {
        val stream = javaClass.classLoader!!.getResourceAsStream("umd/sanjian.umd")
        assertNotNull(stream)
        val titles = UmdParser.declaredChapterTitles(stream!!.readBytes())
        assertEquals(49, titles.size)
        assertEquals("前言", titles[0])
        assertEquals("第一回　一剑穿心", titles[1])
        assertEquals("制作者说", titles[48])
    }

    @Test
    fun extractsSecondRealCover() {
        val stream = javaClass.classLoader!!.getResourceAsStream("umd/sanjian.umd")
        assertNotNull(stream)
        val cover = UmdParser.extractCover(stream!!.readBytes())
        assertNotNull("cover should be found in the 0x82 section", cover)
        assertEquals("GIF89a", String(cover!!.copyOf(6), Charsets.US_ASCII))
    }

    @Test
    fun extractsRealCover() {
        val cover = UmdParser.extractCover(loadSample())
        assertNotNull("cover should be found in the 0x82 section", cover)
        // GIF89a image, 176x208.
        assertEquals("GIF89a", String(cover!!.copyOf(6), Charsets.US_ASCII))
        assertTrue("cover too small: ${cover.size}", cover.size > 1_000)
    }
}
