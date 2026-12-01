package com.dannycom888.myreading

import com.dannycom888.myreading.model.ByteArrayZipSource
import com.dannycom888.myreading.model.EpubParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Image-dominant EPUBs (v1.0.14): a comic EPUB whose spine documents
 * are one page image + a short caption each must classify as an
 * IMAGE book (pages = the spine images in document order) instead
 * of opening as hundreds of caption-text chapters — the 蔡志忠
 * reference case. Text EPUBs, illustrated ones included, must stay
 * text books, and [EpubParser.parse] output must not change.
 */
class EpubImageBookTest {

    /** One spine document: body HTML + the image names it references. */
    private data class Doc(val href: String, val body: String)

    private fun epubOf(docs: List<Doc>, images: Map<String, ByteArray>): ByteArray {
        val container = """<?xml version="1.0"?>
            <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
              <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
            </container>"""
        val docItems = docs.mapIndexed { i, d ->
            """<item id="d$i" href="${d.href}" media-type="application/xhtml+xml"/>"""
        }
        val imgItems = images.keys.mapIndexed { i, name ->
            """<item id="im$i" href="$name" media-type="image/jpeg"/>"""
        }
        val refs = docs.indices.joinToString("") { """<itemref idref="d$it"/>""" }
        val opf = """<?xml version="1.0" encoding="utf-8"?>
            <package xmlns="http://www.idpf.org/2007/opf" unique-identifier="id" version="2.0">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:title>漫画书</dc:title>
                <dc:creator>蔡志忠</dc:creator>
              </metadata>
              <manifest>
                ${(docItems + imgItems).joinToString("\n")}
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
            for (d in docs) {
                val html = """<html xmlns="http://www.w3.org/1999/xhtml"><head><title></title></head>
                    <body>${d.body}</body></html>"""
                add("OEBPS/${d.href}", html.toByteArray(Charsets.UTF_8))
            }
            for ((name, bytes) in images) {
                add("OEBPS/$name", bytes)
            }
        }
        return bos.toByteArray()
    }

    private fun imgBytes(tag: String): ByteArray =
        byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + tag.toByteArray(Charsets.UTF_8)

    /** A 蔡志忠-style comic: [count] docs, caption + one page image each. */
    private fun comicEpub(count: Int, spineOrder: List<Int>? = null): ByteArray {
        val images = (1..count).associate { "images/p$it.jpg" to imgBytes("page-$it") }
        val order = spineOrder ?: (1..count).toList()
        val docs = order.map { n ->
            Doc("c$n.xhtml", """<p>P${"%03d".format(n)} 副本</p><div><img src="images/p$n.jpg"/></div>""")
        }
        return epubOf(docs, images)
    }

    @Test
    fun comicEpubClassifiesAsImageBookInSpineOrder() {
        // Spine order deliberately NOT filename order: pages must
        // follow the documents, not the image names.
        val order = listOf(5, 3, 9, 1, 12, 2, 7, 4, 11, 6, 10, 8)
        val result = EpubParser.parseBook(comicEpub(12, order))
        val image = result as EpubParser.EpubResult.Image
        assertEquals("漫画书", image.title)
        assertEquals(12, image.pageEntries.size)
        assertEquals(order.map { "OEBPS/images/p$it.jpg" }, image.pageEntries)
    }

    @Test
    fun comicEpubStillParsesAsTextViaParse() {
        // parse() is untouched by the classification: the same book
        // still yields its caption chapters through the old entry.
        val book = EpubParser.parse(comicEpub(12))
        assertEquals(12, book.chapters.size)
    }

    @Test
    fun svgImageComicAlsoClassifies() {
        val images = (1..11).associate { "images/s$it.jpg" to imgBytes("svg-$it") }
        val docs = (1..11).map { n ->
            Doc(
                "s$n.xhtml",
                """<p>图$n</p><svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink"><image xlink:href="images/s$n.jpg"/></svg>"""
            )
        }
        val result = EpubParser.parseBook(epubOf(docs, images))
        val image = result as EpubParser.EpubResult.Image
        assertEquals(11, image.pageEntries.size)
        assertEquals("OEBPS/images/s1.jpg", image.pageEntries.first())
    }

    @Test
    fun illustratedNovelStaysTextBook() {
        val images = (1..12).associate { "images/p$it.jpg" to imgBytes("page-$it") }
        val prose = "这是一个很长的故事段落，人物命运跌宕起伏，情节曲折动人。".repeat(30)
        val docs = (1..12).map { n ->
            Doc("c$n.xhtml", """<p>$prose</p><div><img src="images/p$n.jpg"/></div>""")
        }
        val result = EpubParser.parseBook(epubOf(docs, images))
        assertTrue(result is EpubParser.EpubResult.Text)
    }

    @Test
    fun textHeavyImageBookStaysText() {
        // Museum shape: image-rich documents but substantial prose
        // per page — the per-page text average must veto image mode.
        val images = (1..24).associate { "images/m$it.jpg" to imgBytes("m-$it") }
        val prose = "画作赏析：构图、色彩与笔触的详细解说。".repeat(60)
        val docs = (1..12).map { n ->
            Doc(
                "c$n.xhtml",
                """<p>$prose</p><div><img src="images/m${2 * n - 1}.jpg"/><img src="images/m${2 * n}.jpg"/></div>"""
            )
        }
        val result = EpubParser.parseBook(epubOf(docs, images))
        assertTrue(result is EpubParser.EpubResult.Text)
    }

    @Test
    fun tooFewPagesStaysText() {
        // 9 image documents: below the 10-page floor — a short
        // picture insert is not an image book.
        val result = EpubParser.parseBook(comicEpub(9))
        assertTrue(result is EpubParser.EpubResult.Text)
    }

    @Test
    fun danglingImageRefsDoNotCount() {
        // Captions referencing images that are not in the archive:
        // no resolvable pages, so no image classification.
        val docs = (1..12).map { n ->
            Doc("c$n.xhtml", """<p>图$n</p><div><img src="images/missing$n.jpg"/></div>""")
        }
        val result = EpubParser.parseBook(epubOf(docs, emptyMap()))
        assertTrue(result is EpubParser.EpubResult.Text)
    }

    @Test
    fun imageBookCoverIsFirstPageImage() {
        val bytes = comicEpub(12)
        val cover = EpubParser.extractImageBookCover(ByteArrayZipSource(bytes))
        assertTrue(cover!!.contentEquals(imgBytes("page-1")))
        // A text book has no image-book cover.
        assertNull(EpubParser.extractImageBookCover(ByteArrayZipSource(comicEpub(9))))
    }

    @Test
    fun entryBytesServesPageImages() {
        val bytes = comicEpub(12)
        val page = EpubParser.entryBytes(ByteArrayZipSource(bytes), "OEBPS/images/p7.jpg")
        assertTrue(page!!.contentEquals(imgBytes("page-7")))
        assertNull(EpubParser.entryBytes(ByteArrayZipSource(bytes), "OEBPS/images/nope.jpg"))
    }
}
