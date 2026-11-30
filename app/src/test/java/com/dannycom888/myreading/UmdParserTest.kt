package com.dannycom888.myreading

import com.dannycom888.myreading.model.ComicUmdException
import com.dannycom888.myreading.model.UmdParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater

class UmdParserTest {

    private fun le16(out: ByteArrayOutputStream, v: Int) {
        out.write(v and 0xFF); out.write((v shr 8) and 0xFF)
    }

    private fun le32(out: ByteArrayOutputStream, v: Int) {
        out.write(v and 0xFF); out.write((v shr 8) and 0xFF)
        out.write((v shr 16) and 0xFF); out.write((v shr 24) and 0xFF)
    }

    private fun block(out: ByteArrayOutputStream, type: Int, payload: ByteArray) {
        out.write(0x23)
        out.write(type)
        le32(out, payload.size)
        out.write(payload)
    }

    private fun zlib(data: ByteArray): ByteArray {
        val deflater = Deflater()
        deflater.setInput(data)
        deflater.finish()
        val buf = ByteArray(data.size + 64)
        val n = deflater.deflate(buf)
        deflater.end()
        return buf.copyOf(n)
    }

    private fun buildUmd(bookType: Int = 1): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("#UMD".toByteArray(Charsets.US_ASCII))
        block(out, 0x01, byteArrayOf(bookType.toByte()))
        block(out, 0x02, "测试小说".toByteArray(Charsets.UTF_16LE))
        block(out, 0x03, "作者甲".toByteArray(Charsets.UTF_16LE))

        val seg1 = "第一章的内容：村里有个寡妇，她的故事很长。"
        val seg2 = "第二章的内容：故事继续了，大家都来看。"
        val rawText = seg1 + ' ' + seg2
        // Chapter table: offsets in chars into the raw text.
        val table = ByteArrayOutputStream()
        fun entry(offset: Int, title: String) {
            le32(table, offset)
            val t = title.toByteArray(Charsets.UTF_16LE)
            le16(table, t.size)
            table.write(t)
        }
        entry(0, "第一章 风起")
        entry(seg1.length + 1, "第二章 继续")
        block(out, 0x06, table.toByteArray())

        // Content: one block, one zlib chunk of UTF-16LE text.
        val compressed = zlib(rawText.toByteArray(Charsets.UTF_16LE))
        val content = ByteArrayOutputStream()
        le32(content, compressed.size)
        content.write(compressed)
        block(out, 0x09, content.toByteArray())
        return out.toByteArray()
    }

    @Test
    fun extractAuthorReadsHeaderSection() {
        assertEquals("作者甲", UmdParser.extractAuthor(buildUmd()))
        assertNull(UmdParser.extractAuthor(byteArrayOf(1, 2, 3, 4)))
    }

    @Test
    fun parsesChineseTextUmd() {
        val book = UmdParser.parse(buildUmd())
        assertEquals("测试小说", book.title)
        assertEquals("作者甲", book.author)
        assertEquals(2, book.chapters.size)
        assertEquals("第一章 风起", book.chapters[0].title)
        assertEquals("第二章 继续", book.chapters[1].title)
        assertTrue(book.fullText.contains("村里有个寡妇"))
        assertTrue(book.fullText.contains("故事继续了"))
        // Paragraph mark U+2029 became a newline; chapters split correctly.
        assertFalse(book.fullText.contains(' '))
        val ch1 = book.fullText.substring(book.chapters[0].start, book.chapters[0].end)
        val ch2 = book.fullText.substring(book.chapters[1].start, book.chapters[1].end)
        assertTrue(ch1.contains("寡妇"))
        assertTrue(ch2.contains("故事继续了"))
    }

    @Test
    fun comicUmdRejected() {
        try {
            UmdParser.parse(buildUmd(bookType = 2))
            fail("expected ComicUmdException")
        } catch (e: ComicUmdException) {
            // expected
        }
    }

    @Test
    fun noCoverReturnsNull() {
        assertEquals(null, UmdParser.extractCover(buildUmd()))
    }
}
