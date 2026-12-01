package com.dannycom888.myreading

import com.dannycom888.myreading.model.EpubParser
import com.dannycom888.myreading.model.TextLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * v1.0.20: tappable internal links in EPUB text books. The HTML
 * conversion records <a href> ranges and element-id positions
 * WITHOUT changing the extracted text (byte-identical, pinned
 * here against the plain converter), and the parser resolves
 * hrefs at parse time: path -> spine document -> chapter index,
 * #fragment -> the id's char offset in the target chapter.
 */
class EpubLinkTest {

    // ------------------------------------------------------------ converter

    @Test
    fun converterCapturesRangeAcrossSplitWhitespaceRun() {
        // The space before <a> and the space inside it form ONE
        // collapsible run in the plain pass and a sentinel-split
        // run in the marked pass — the alignment must still land
        // the range exactly on the visible text.
        val html = """<p>foo <a href="ch1.xhtml"> bar baz</a> qux</p>"""
        val conv = EpubParser.htmlToTextWithLinks(html)
        assertEquals(EpubParser.htmlToText(html), conv.text)
        assertEquals(1, conv.links.size)
        val link = conv.links[0]
        assertEquals("bar baz", conv.text.substring(link.start, link.end))
        assertEquals("ch1.xhtml", link.href)
    }

    @Test
    fun converterRecordsIdPositions() {
        val html = """<p>Intro paragraph.</p><h2 id="sec2">Section Two</h2><p>Body.</p>"""
        val conv = EpubParser.htmlToTextWithLinks(html)
        assertEquals(EpubParser.htmlToText(html), conv.text)
        assertEquals(conv.text.indexOf("Section Two"), conv.ids["sec2"])
    }

    @Test
    fun converterWithoutAnchorsIsThePlainText() {
        val html = """<html><body><h1>标题</h1><p>正文 &amp; 更多。</p></body></html>"""
        val conv = EpubParser.htmlToTextWithLinks(html)
        assertEquals(EpubParser.htmlToText(html), conv.text)
        assertTrue(conv.links.isEmpty())
        assertTrue(conv.ids.isEmpty())
    }

    // ------------------------------------------------------------ synthetic epub

    private val tocHtml = """<html xmlns="http://www.idpf.org/2007/opf"><head><title>Contents</title></head>
        <body><p><strong>Contents</strong></p>
        <p><a href="ch1.xhtml">Chapter One</a></p>
        <p><a href="ch2.xhtml#sec2">Second Section</a></p>
        <p><a href="ch1.xhtml">Back to One</a></p>
        <p><a href="https://example.com/page">External</a></p>
        <p><a href="missing.xhtml">Missing</a></p>
        <p><a href="#local">Local Note</a></p>
        <p id="local">A local note paragraph.</p></body></html>"""

    private val ch1Html = """<html xmlns="http://www.idpf.org/2007/opf"><head><title>One</title></head>
        <body><h1>Chapter One</h1><p>The first chapter's prose.</p></body></html>"""

    private val ch2Html = """<html xmlns="http://www.idpf.org/2007/opf"><head><title>Two</title></head>
        <body><h1>Chapter Two</h1><p>Opening prose of chapter two.</p>
        <h2 id="sec2">Section Two</h2><p>Section body text.</p></body></html>"""

    private fun linkEpub(): ByteArray {
        val container = """<?xml version="1.0"?>
            <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
              <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
            </container>"""
        val opf = """<?xml version="1.0" encoding="utf-8"?>
            <package xmlns="http://www.idpf.org/2007/opf" unique-identifier="id" version="2.0">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:title>Link Test Book</dc:title>
                <dc:creator>Tester</dc:creator>
              </metadata>
              <manifest>
                <item id="toc" href="toc.xhtml" media-type="application/xhtml+xml"/>
                <item id="c1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                <item id="c2" href="ch2.xhtml" media-type="application/xhtml+xml"/>
              </manifest>
              <spine>
                <itemref idref="toc"/><itemref idref="c1"/><itemref idref="c2"/>
              </spine>
            </package>"""
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            fun add(name: String, content: String) {
                z.putNextEntry(ZipEntry(name))
                z.write(content.toByteArray(Charsets.UTF_8))
                z.closeEntry()
            }
            add("META-INF/container.xml", container)
            add("OEBPS/content.opf", opf)
            add("OEBPS/toc.xhtml", tocHtml)
            add("OEBPS/ch1.xhtml", ch1Html)
            add("OEBPS/ch2.xhtml", ch2Html)
        }
        return bos.toByteArray()
    }

    private fun covered(bookText: String, chapterStart: Int, link: TextLink): String =
        bookText.substring(chapterStart + link.start, chapterStart + link.end)

    @Test
    fun syntheticEpubResolvesInternalLinks() {
        val book = EpubParser.parse(linkEpub())
        assertEquals(3, book.chapters.size)
        // Byte-identity: the book text is exactly the plain
        // conversion of the three documents, trimmed and joined.
        val expected = listOf(tocHtml, ch1Html, ch2Html)
            .joinToString("\n\n") { EpubParser.htmlToText(it).trim() }
        assertEquals(expected, book.fullText)

        val toc = book.chapters[0]
        // External and dangling hrefs are dropped; the rest resolve.
        assertEquals(4, toc.links.size)
        val byText = toc.links.associateBy { covered(book.fullText, toc.start, it) }

        val one = byText.getValue("Chapter One")
        assertEquals(1, one.targetChapter)
        assertEquals(0, one.targetOffset)

        val back = byText.getValue("Back to One")
        assertEquals(1, back.targetChapter)
        assertEquals(0, back.targetOffset)

        val section = byText.getValue("Second Section")
        assertEquals(2, section.targetChapter)
        val ch2 = book.chapters[2]
        val ch2Text = book.fullText.substring(ch2.start, ch2.end)
        assertEquals(ch2Text.indexOf("Section Two"), section.targetOffset)

        val local = byText.getValue("Local Note")
        assertEquals(0, local.targetChapter)
        val tocText = book.fullText.substring(toc.start, toc.end)
        assertEquals(tocText.indexOf("A local note paragraph."), local.targetOffset)

        // Chapters without anchors carry no links.
        assertTrue(book.chapters[1].links.isEmpty())
        assertTrue(book.chapters[2].links.isEmpty())
        // Hit-testing on the chapter model.
        assertEquals(one, toc.linkAt(one.start))
        assertEquals(one, toc.linkAt(one.end - 1))
        assertEquals(null, toc.linkAt(one.end))
    }

    // ------------------------------------------------------------ real file

    private fun realFile(): File? {
        val candidates = listOf(
            "/home/hatch/workspace/my-reading/samples/longest-ride.epub",
            "/home/hatch/workspace/user/files/07._The_Longest_Ride_-_Nicholas_Sparks_120_l2g0.epub",
        )
        return candidates.map(::File).firstOrNull { it.isFile }
    }

    @Test
    fun longestRideTocEntriesResolveToTheirChapters() {
        val file = realFile()
        assumeTrue("Longest Ride sample not present", file != null)
        val book = EpubParser.parse(file!!.readBytes())
        // Text and chaptering untouched by link capture.
        assertEquals(42, book.chapters.size)
        assertEquals(702_931, book.fullText.length)

        val toc = book.chapters[4]
        assertEquals("Table of Contents", toc.title)
        assertTrue("TOC chapter must carry links", toc.links.isNotEmpty())
        for (link in toc.links) {
            assertTrue(link.targetChapter in book.chapters.indices)
            assertTrue(link.start >= 0 && link.end <= toc.end - toc.start)
        }

        // The book spells the entry with a non-breaking space
        // ("1:  Early February 2011"); compare whitespace-normalised.
        val norm = { s: String ->
            s.replace('\u00A0', ' ').replace(Regex("\\s+"), " ").trim()
        }
        val first = toc.links.firstOrNull {
            norm(covered(book.fullText, toc.start, it)) == "1: Early February 2011"
        }
        assertTrue("entry '1: Early February 2011' must be a link", first != null)
        val ch1Idx = book.chapters.indexOfFirst { it.title.contains("Early February") }
        assertTrue(ch1Idx > 0)
        assertEquals(ch1Idx, first!!.targetChapter)
        assertEquals(0, first.targetOffset)

        val three = toc.links.firstOrNull {
            norm(covered(book.fullText, toc.start, it)) == "3"
        }
        assertTrue("bare entry '3' must be a link", three != null)
        assertEquals("3", book.chapters[three!!.targetChapter].title)
    }
}
