package com.dannycom888.myreading

import com.dannycom888.myreading.model.EpubParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EpubParserTest {

    private fun sampleEpub(): ByteArray {
        val container = """<?xml version="1.0"?>
            <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
              <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
            </container>"""
        val opf = """<?xml version="1.0" encoding="utf-8"?>
            <package xmlns="http://www.idpf.org/2007/opf" unique-identifier="id" version="2.0">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:title>测试小说</dc:title>
                <dc:creator>张三</dc:creator>
              </metadata>
              <manifest>
                <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                <item id="c1" href="chap1.xhtml" media-type="application/xhtml+xml"/>
                <item id="c2" href="chap2.xhtml" media-type="application/xhtml+xml"/>
              </manifest>
              <spine toc="ncx">
                <itemref idref="c1"/><itemref idref="c2"/>
              </spine>
            </package>"""
        val ncx = """<?xml version="1.0" encoding="utf-8"?>
            <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
              <navMap>
                <navPoint id="n1" playOrder="1"><navLabel><text>第一章 开始</text></navLabel><content src="chap1.xhtml"/></navPoint>
                <navPoint id="n2" playOrder="2"><navLabel><text>第二章 继续</text></navLabel><content src="chap2.xhtml"/></navPoint>
              </navMap>
            </ncx>"""
        val c1 = """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>第一章</title></head>
            <body><h1>第一章 开始</h1><p>村里有个寡妇，故事从她讲起。</p><p>第二段的内容。</p></body></html>"""
        val c2 = """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>第二章</title></head>
            <body><h1>第二章 继续</h1><p>后来发生了很多事 &amp; 转折。</p></body></html>"""
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            fun add(name: String, content: String) {
                z.putNextEntry(ZipEntry(name))
                z.write(content.toByteArray(Charsets.UTF_8))
                z.closeEntry()
            }
            add("META-INF/container.xml", container)
            add("OEBPS/content.opf", opf)
            add("OEBPS/toc.ncx", ncx)
            add("OEBPS/chap1.xhtml", c1)
            add("OEBPS/chap2.xhtml", c2)
        }
        return bos.toByteArray()
    }

    @Test
    fun extractAuthorReadsCreatorOnly() {
        assertEquals("张三", EpubParser.extractAuthor(sampleEpub()))
        assertNull(EpubParser.extractAuthor(byteArrayOf(1, 2, 3)))
        assertNull(EpubParser.extractAuthor(ByteArray(0)))
    }

    @Test
    fun parsesMetadataAndChapters() {
        val book = EpubParser.parse(sampleEpub())
        assertEquals("测试小说", book.title)
        assertEquals("张三", book.author)
        assertEquals(2, book.chapters.size)
        assertEquals("第一章 开始", book.chapters[0].title)
        assertEquals("第二章 继续", book.chapters[1].title)
    }

    @Test
    fun extractsChineseTextInSpineOrder() {
        val book = EpubParser.parse(sampleEpub())
        assertTrue(book.fullText.contains("村里有个寡妇"))
        assertTrue(book.fullText.contains("第二段的内容"))
        assertTrue(book.fullText.contains("后来发生了很多事 & 转折"))
        assertTrue(
            book.fullText.indexOf("村里有个寡妇") < book.fullText.indexOf("后来发生了")
        )
        val ch1 = book.fullText.substring(book.chapters[0].start, book.chapters[0].end)
        assertTrue(ch1.contains("村里有个寡妇"))
        assertNull(book.coverBytes)
    }

    @Test
    fun htmlToTextKeepsParagraphBreaks() {
        val text = EpubParser.htmlToText("<p>第一段</p><p>第二段</p>")
        assertTrue(text.contains("第一段"))
        assertTrue(text.contains("\n"))
        assertTrue(text.indexOf("第一段") < text.indexOf("第二段"))
    }
}
