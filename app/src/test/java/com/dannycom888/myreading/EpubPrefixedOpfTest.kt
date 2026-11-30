package com.dannycom888.myreading

import com.dannycom888.myreading.model.EpubParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Regression for the v1.0.7 device failure on the user's real book
 * "The Da Vinci Code..epub": Moon+ opens it, My Reading showed
 * 打开失败. The book's OPF prefixes EVERY package element —
 * <opf:package>, <opf:metadata>, <opf:manifest>, <opf:item>,
 * <opf:spine>, <opf:itemref> — while the parser's manifest/spine
 * regexes only matched the unprefixed spellings (<item, <itemref).
 * The manifest therefore came up empty, every spine id resolved to
 * nothing, and parse() threw "epub has no readable text".
 * (Title/author still showed on the shelf because dc:title /
 * dc:creator are spelled with their dc: prefix in both worlds.)
 *
 * The synthetic fixture below mirrors that book's structure
 * (Calibre-style prefixed OPF, unprefixed container + NCX,
 * image-only title page, href-named cover fallback); the real-file
 * test pins the actual book, skipped when the file is absent (it is
 * a commercial user file, not committed to git).
 */
class EpubPrefixedOpfTest {

    private enum class CoverStyle { META, GUIDE, FALLBACK }

    private fun prefixedEpub(coverStyle: CoverStyle): ByteArray {
        val container = """<?xml version="1.0"?>
            <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
              <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
            </container>"""
        val coverMeta = if (coverStyle == CoverStyle.META)
            """<opf:meta name="cover" content="cover"/>""" else ""
        val guide = if (coverStyle == CoverStyle.GUIDE)
            """<opf:guide><opf:reference type="cover" href="images/cover.jpeg"/></opf:guide>""" else ""
        val opf = """<?xml version="1.0" encoding="UTF-8"?>
            <opf:package version="2.0" unique-identifier="dcid" xmlns:opf="http://www.idpf.org/2007/opf" xmlns:dc="http://purl.org/dc/elements/1.1/">
              <opf:metadata>
                <dc:identifier id="dcid" opf:scheme="UUID">urn:uuid:00000000-0000-0000-0000-000000000001</dc:identifier>
                <dc:title>The Prefixed Book</dc:title>
                <dc:creator>Some Author</dc:creator>
                <dc:language>en</dc:language>
                $coverMeta
              </opf:metadata>
              <opf:manifest>
                <opf:item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                <opf:item id="cover" href="images/cover.jpeg" media-type="image/jpeg"/>
                <opf:item id="title" href="title.xhtml" media-type="application/xhtml+xml"/>
                <opf:item id="part1" href="part1.xhtml" media-type="application/xhtml+xml"/>
                <opf:item id="part2" href="part2.xhtml" media-type="application/xhtml+xml"/>
              </opf:manifest>
              <opf:spine toc="ncx">
                <opf:itemref idref="title"/>
                <opf:itemref idref="part1"/>
                <opf:itemref idref="part2"/>
              </opf:spine>
              $guide
            </opf:package>"""
        val ncx = """<?xml version="1.0" encoding="UTF-8"?>
            <ncx version="2005-1" xmlns="http://www.daisy.org/z3986/2005/ncx/">
              <navMap>
                <navPoint id="part1" playOrder="1">
                  <navLabel><text>CHAPTER 1</text></navLabel>
                  <content src="part1.xhtml"/>
                </navPoint>
                <navPoint id="part2" playOrder="2">
                  <navLabel><text>CHAPTER 2</text></navLabel>
                  <content src="part2.xhtml"/>
                </navPoint>
              </navMap>
            </ncx>"""
        // (Empty <title> so the page is image-only, like the
        // EpubImagePagesTest fixtures; the real book's title page
        // carries its name in <title> and opens as a text page —
        // either way it must not vanish.)
        val titlePage = """<html xmlns="http://www.w3.org/1999/xhtml"><head><title></title></head>
            <body><div><img alt="cover" src="images/cover.jpeg"/></div></body></html>"""
        fun textDoc(text: String) =
            """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>t</title></head>
               <body><p>$text</p></body></html>"""
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            fun add(name: String, content: ByteArray) {
                z.putNextEntry(ZipEntry(name))
                z.write(content)
                z.closeEntry()
            }
            add("META-INF/container.xml", container.toByteArray(Charsets.UTF_8))
            add("OEBPS/content.opf", opf.toByteArray(Charsets.UTF_8))
            add("OEBPS/toc.ncx", ncx.toByteArray(Charsets.UTF_8))
            add("OEBPS/title.xhtml", titlePage.toByteArray(Charsets.UTF_8))
            add("OEBPS/part1.xhtml", textDoc("Robert Langdon awoke slowly.").toByteArray(Charsets.UTF_8))
            add("OEBPS/part2.xhtml", textDoc("The curator staggered backward.").toByteArray(Charsets.UTF_8))
            add("OEBPS/images/cover.jpeg", COVER_BYTES)
        }
        return bos.toByteArray()
    }

    private fun assertPrefixedBookOpens(bytes: ByteArray) {
        val book = EpubParser.parse(bytes)
        assertEquals("The Prefixed Book", book.title)
        assertEquals("Some Author", book.author)
        // Image-only title page -> placeholder, then the two text parts.
        assertEquals(3, book.chapters.size)
        assertEquals("图片页 1", book.chapters[0].title)
        // Chapter names come from the NCX, keyed by spine href.
        assertEquals("CHAPTER 1", book.chapters[1].title)
        assertEquals("CHAPTER 2", book.chapters[2].title)
        assertTrue(book.fullText.contains("Robert Langdon awoke slowly."))
        assertTrue(book.fullText.contains("The curator staggered backward."))
        assertNotNull("cover must resolve through the prefixed OPF", book.coverBytes)
        assertTrue(book.coverBytes!!.contentEquals(COVER_BYTES))
        // The shelf's cheap paths share the same OPF handling.
        assertEquals("Some Author", EpubParser.extractAuthor(bytes))
        val shelfCover = EpubParser.extractCover(bytes)
        assertNotNull(shelfCover)
        assertTrue(shelfCover!!.contentEquals(COVER_BYTES))
    }

    @Test
    fun prefixedOpfWithMetaCoverOpens() =
        assertPrefixedBookOpens(prefixedEpub(CoverStyle.META))

    @Test
    fun prefixedOpfWithGuideCoverOpens() =
        assertPrefixedBookOpens(prefixedEpub(CoverStyle.GUIDE))

    @Test
    fun prefixedOpfWithHrefNamedCoverOpens() =
        assertPrefixedBookOpens(prefixedEpub(CoverStyle.FALLBACK))

    // ------------------------------------------------------------ real file

    private fun realFile(): File? {
        val candidates = listOf(
            "/home/hatch/workspace/user/files/The_DaVinci_Code._79_5gz8.epub",
        )
        return candidates.map(::File).firstOrNull { it.isFile }
    }

    @Test
    fun daVinciCodeRealFileOpens() {
        val file = realFile()
        assumeTrue("Da Vinci Code sample not present", file != null)
        val bytes = file!!.readBytes()
        val book = EpubParser.parse(bytes)
        println(
            "DAVINCI title=${book.title} author=${book.author} " +
                "chapters=${book.chapters.size} chars=${book.fullText.length} " +
                "cover=${book.coverBytes?.size}"
        )
        assertEquals("The Da Vinci Code", book.title)
        assertEquals("Dan Brown", book.author)
        assertEquals(107, book.chapters.size)
        assertEquals(891_797, book.fullText.length)
        assertTrue(book.chapters.any { it.title == "CHAPTER 1" })
        // The book is typeset with soft hyphens (U+00AD) inside
        // words ("Lang­don"); strip them before the name check.
        assertTrue(book.fullText.replace("\u00AD", "").contains("Langdon"))
        assertNotNull(book.coverBytes)
        assertTrue(book.coverBytes!!.size > 10_000)
    }

    private companion object {
        val COVER_BYTES = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4, 5
        )
    }
}
