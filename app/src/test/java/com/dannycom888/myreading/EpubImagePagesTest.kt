package com.dannycom888.myreading

import com.dannycom888.myreading.model.EpubParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Image-based EPUBs (v1.0.7): a spine document with no text but an
 * image (scanned page / plate / cover page) must become a placeholder
 * chapter in spine order — before the fix such documents were
 * skipped, an all-image book threw "no readable text", and a mixed
 * book silently lost every picture page.
 */
class EpubImagePagesTest {

    private fun epubOf(docs: List<Pair<String, String>>): ByteArray {
        val container = """<?xml version="1.0"?>
            <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
              <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
            </container>"""
        val items = docs.mapIndexed { i, (href, _) ->
            """<item id="d$i" href="$href" media-type="application/xhtml+xml"/>"""
        }.joinToString("\n")
        val refs = docs.indices.joinToString("") { """<itemref idref="d$it"/>""" }
        val opf = """<?xml version="1.0" encoding="utf-8"?>
            <package xmlns="http://www.idpf.org/2007/opf" unique-identifier="id" version="2.0">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:title>图画书</dc:title>
                <dc:creator>画家</dc:creator>
              </metadata>
              <manifest>
                $items
                <item id="img1" href="images/p1.jpg" media-type="image/jpeg"/>
              </manifest>
              <spine>$refs</spine>
            </package>"""
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            fun add(name: String, content: ByteArray) {
                z.putNextEntry(ZipEntry(name))
                z.write(content)
                z.closeEntry()
            }
            add("META-INF/container.xml", container.toByteArray(Charsets.UTF_8))
            add("OEBPS/content.opf", opf.toByteArray(Charsets.UTF_8))
            for ((href, body) in docs) {
                add("OEBPS/$href", body.toByteArray(Charsets.UTF_8))
            }
            add("OEBPS/images/p1.jpg", byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3))
        }
        return bos.toByteArray()
    }

    private fun imageDoc(src: String): String =
        """<html xmlns="http://www.w3.org/1999/xhtml"><head><title></title></head>
           <body><div><img src="$src" alt=""/></div></body></html>"""

    private fun textDoc(text: String): String =
        """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>t</title></head>
           <body><p>$text</p></body></html>"""

    @Test
    fun allImageEpubOpensAsPlaceholderPages() {
        val book = EpubParser.parse(
            epubOf(
                listOf(
                    "p1.xhtml" to imageDoc("images/p1.jpg"),
                    "p2.xhtml" to imageDoc("images/p1.jpg"),
                    "p3.xhtml" to imageDoc("images/p1.jpg"),
                )
            )
        )
        assertEquals(3, book.chapters.size)
        assertEquals("图片页 1", book.chapters[0].title)
        assertEquals("图片页 2", book.chapters[1].title)
        assertEquals("图片页 3", book.chapters[2].title)
        val first = book.fullText.substring(book.chapters[0].start, book.chapters[0].end)
        assertTrue(first.contains("图片页"))
        assertTrue(first.contains("文字阅读模式无法显示图片"))
        // Chapters tile the text with no gaps or overlaps.
        assertEquals(0, book.chapters.first().start)
        assertEquals(book.fullText.length, book.chapters.last().end)
        for (i in 1 until book.chapters.size) {
            assertTrue(book.chapters[i].start > book.chapters[i - 1].start)
        }
    }

    @Test
    fun mixedEpubKeepsImagePagesInSpineOrder() {
        val book = EpubParser.parse(
            epubOf(
                listOf(
                    "a.xhtml" to textDoc("正文第一段，讲了一个故事。"),
                    "b.xhtml" to imageDoc("images/p1.jpg"),
                    "c.xhtml" to textDoc("正文第二段，故事继续发展。"),
                )
            )
        )
        assertEquals(3, book.chapters.size)
        val mid = book.fullText.substring(book.chapters[1].start, book.chapters[1].end)
        assertTrue(mid.contains("图片页"))
        assertTrue(book.fullText.indexOf("正文第一段") < book.chapters[1].start)
        assertTrue(book.chapters[1].end < book.fullText.indexOf("正文第二段"))
    }

    @Test
    fun svgImageElementAlsoCountsAsImagePage() {
        val svgDoc =
            """<html xmlns="http://www.w3.org/1999/xhtml"><head><title></title></head>
               <body><svg xmlns="http://www.w3.org/2000/svg"><image href="images/p1.jpg"/></svg></body></html>"""
        val book = EpubParser.parse(epubOf(listOf("s.xhtml" to svgDoc)))
        assertEquals(1, book.chapters.size)
        assertEquals("图片页 1", book.chapters[0].title)
    }

    @Test
    fun trulyEmptySpineStillThrows() {
        val blank =
            """<html xmlns="http://www.w3.org/1999/xhtml"><head><title></title></head>
               <body><p>   </p></body></html>"""
        try {
            EpubParser.parse(epubOf(listOf("e.xhtml" to blank)))
            fail("a book with neither text nor images must still fail")
        } catch (expected: IllegalArgumentException) {
            // Controlled failure path — the reader shows 打开失败.
        }
    }
}
