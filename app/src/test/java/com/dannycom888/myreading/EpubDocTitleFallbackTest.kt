package com.dannycom888.myreading

import com.dannycom888.myreading.model.EpubParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * v1.0.19: a spine document the NCX does not title falls back to
 * the document's OWN title instead of a bare 第N章 — in-body
 * heading / bold lead-in first, then the HTML <title> when it is
 * not just the book title repeated, and only then 第N章.
 * Chapters the NCX titles, and chapters the pre-v1.0.19
 * first-line-heading rule names, keep their exact names.
 *
 * The real-file test pins the user's "The Longest Ride": its
 * DocBook-generated contents page (bk01-toc.html) has no NCX
 * navPoint; its <title> and <h1> merely repeat the book title,
 * and its own heading is the bold lead-in "Table of Contents".
 * Before the fix the chapter was named 第5章.
 */
class EpubDocTitleFallbackTest {

    // ------------------------------------------------------------ real file

    private fun realFile(): File? {
        val candidates = listOf(
            "/home/hatch/workspace/my-reading/samples/longest-ride.epub",
            "/home/hatch/workspace/user/files/07._The_Longest_Ride_-_Nicholas_Sparks_120_l2g0.epub",
        )
        return candidates.map(::File).firstOrNull { it.isFile }
    }

    @Test
    fun longestRideTocPageUsesItsOwnTitle() {
        val file = realFile()
        assumeTrue("Longest Ride sample not present", file != null)
        val book = EpubParser.parse(file!!.readBytes())
        assertEquals(42, book.chapters.size)
        assertEquals(702_931, book.fullText.length)
        // The one name the fix changes…
        assertEquals("Table of Contents", book.chapters[4].title)
        // …and every other chapter keeps its exact (NCX) name.
        val expected = listOf(
            "Cover", "About the Author", "Also by Nicholas Sparks", "Copyright",
            "Table of Contents", "Dedication", "Acknowledgments",
            "1:  Early February 2011", "2:  Four Months Earlier",
            "3", "4", "5", "6", "7", "8", "9", "10", "11", "12", "13", "14",
            "15", "16", "17", "18", "19", "20", "21", "22", "23", "24", "25",
            "26", "27", "28", "29", "30", "31", "32", "33",
            "Epilogue", "Discover more from Nicholas Sparks",
        )
        assertEquals(expected, book.chapters.map { it.title })
        // Still a text book (image classification unaffected).
        assertTrue(EpubParser.parseBook(file.readBytes()) is EpubParser.EpubResult.Text)
    }

    // ------------------------------------------------------------ synthetic

    /** A no-NCX EPUB whose spine docs exercise each fallback step. */
    private fun fallbackEpub(): ByteArray {
        val container = """<?xml version="1.0"?>
            <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
              <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
            </container>"""
        val opf = """<?xml version="1.0" encoding="utf-8"?>
            <package xmlns="http://www.idpf.org/2007/opf" unique-identifier="id" version="2.0">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:title>The Test Book</dc:title>
                <dc:creator>Tester</dc:creator>
              </metadata>
              <manifest>
                <item id="d1" href="d1.xhtml" media-type="application/xhtml+xml"/>
                <item id="d2" href="d2.xhtml" media-type="application/xhtml+xml"/>
                <item id="d3" href="d3.xhtml" media-type="application/xhtml+xml"/>
                <item id="d4" href="d4.xhtml" media-type="application/xhtml+xml"/>
              </manifest>
              <spine>
                <itemref idref="d1"/><itemref idref="d2"/>
                <itemref idref="d3"/><itemref idref="d4"/>
              </spine>
            </package>"""
        // d1: <title> and <h1> repeat the book title; the bold
        // lead-in is the document's own title (DocBook TOC shape).
        val d1 = """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>The Test Book</title></head>
            <body><h1>The Test Book</h1><div><p><strong>Contents Page</strong></p>
            <p>One link after another.</p></div></body></html>"""
        // d2: no usable in-body title; <title> is the doc's own.
        val d2 = """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Preface</title></head>
            <body><p>Some prefatory prose that just runs on.</p></body></html>"""
        // d3: nothing usable anywhere — <title> repeats the book.
        val d3 = """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>The Test Book</title></head>
            <body><p>Anonymous prose with no heading at all.</p></body></html>"""
        // d4: an ordinary heading element names the document.
        val d4 = """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>The Test Book</title></head>
            <body><h2>Appendix A</h2><p>Supplementary material.</p></body></html>"""
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            fun add(name: String, content: String) {
                z.putNextEntry(ZipEntry(name))
                z.write(content.toByteArray(Charsets.UTF_8))
                z.closeEntry()
            }
            add("META-INF/container.xml", container)
            add("OEBPS/content.opf", opf)
            add("OEBPS/d1.xhtml", d1)
            add("OEBPS/d2.xhtml", d2)
            add("OEBPS/d3.xhtml", d3)
            add("OEBPS/d4.xhtml", d4)
        }
        return bos.toByteArray()
    }

    @Test
    fun fallbackChainUsesDocTitlesBeforeGeneratedName() {
        val book = EpubParser.parse(fallbackEpub())
        assertEquals(4, book.chapters.size)
        assertEquals("Contents Page", book.chapters[0].title)
        assertEquals("Preface", book.chapters[1].title)
        assertEquals("第3章", book.chapters[2].title)
        assertEquals("Appendix A", book.chapters[3].title)
    }
}
