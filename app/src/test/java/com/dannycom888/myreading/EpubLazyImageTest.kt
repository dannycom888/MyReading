package com.dannycom888.myreading

import com.dannycom888.myreading.model.EpubParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Laziness proof that runs anywhere (no external fixture): an EPUB
 * carrying 120 MB of uncompressed page images in front of two small
 * text chapters must parse while retaining only the text and the
 * single cover entry. The pre-v1.0.6 parser inflated and retained
 * every image (heap growth >= 120 MB here); the selective parser
 * inflates only what it reads.
 */
class EpubLazyImageTest {

    private fun usedBytes(): Long {
        System.gc()
        Thread.sleep(30)
        System.gc()
        val rt = Runtime.getRuntime()
        return rt.totalMemory() - rt.freeMemory()
    }

    @Test
    fun imageHeavyEpubParsesWithoutRetainingImages() {
        val coverPayload = ByteArray(4096) { (it % 253).toByte() }
        val imagePayload = ByteArray(4 * 1024 * 1024) { (it % 251).toByte() }

        val container = """<?xml version="1.0"?>
            <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
              <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
            </container>"""
        val manifest = StringBuilder()
        manifest.append("""<item id="c1" href="chap1.xhtml" media-type="application/xhtml+xml"/>""")
        manifest.append("""<item id="c2" href="chap2.xhtml" media-type="application/xhtml+xml"/>""")
        manifest.append("""<item id="cover" href="Images/cover.jpg" media-type="image/jpeg"/>""")
        for (i in 0 until 30) {
            manifest.append("""<item id="img$i" href="Images/img$i.jpg" media-type="image/jpeg"/>""")
        }
        val opf = """<?xml version="1.0" encoding="utf-8"?>
            <package xmlns="http://www.idpf.org/2007/opf" version="2.0">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:title>图多字少</dc:title>
                <dc:creator>测试者</dc:creator>
                <meta name="cover" content="cover"/>
              </metadata>
              <manifest>$manifest</manifest>
              <spine><itemref idref="c1"/><itemref idref="c2"/></spine>
            </package>"""
        val c1 = "<html><head><title>一</title></head><body><h1>第一章 图</h1><p>这一章主要看图。</p></body></html>"
        val c2 = "<html><head><title>二</title></head><body><h1>第二章 还是图</h1><p>图很多，字很少。</p></body></html>"

        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            fun add(name: String, data: ByteArray) {
                z.putNextEntry(ZipEntry(name))
                z.write(data)
                z.closeEntry()
            }
            add("META-INF/container.xml", container.toByteArray(Charsets.UTF_8))
            add("OEBPS/content.opf", opf.toByteArray(Charsets.UTF_8))
            // Images first in stream order, like the real book: the
            // old streaming unzip hit them (and the heap wall) before
            // ever reaching the text.
            add("OEBPS/Images/cover.jpg", coverPayload)
            for (i in 0 until 30) add("OEBPS/Images/img$i.jpg", imagePayload)
            add("OEBPS/chap1.xhtml", c1.toByteArray(Charsets.UTF_8))
            add("OEBPS/chap2.xhtml", c2.toByteArray(Charsets.UTF_8))
        }
        val epubBytes = bos.toByteArray()

        val before = usedBytes()
        val book = EpubParser.parse(epubBytes)
        val growth = usedBytes() - before
        println("LAZY zipBytes=${epubBytes.size} retainedGrowthMB=${growth / 1048576}")

        assertEquals("图多字少", book.title)
        assertEquals("测试者", book.author)
        assertEquals(2, book.chapters.size)
        assertTrue(book.fullText.contains("这一章主要看图"))
        assertTrue(book.fullText.contains("图很多，字很少"))
        // Exactly the cover entry's bytes — fetched on demand.
        assertTrue(coverPayload.contentEquals(book.coverBytes))
        // The 120 MB of page images were not retained.
        assertTrue(
            "parse retained ${growth / 1048576}MB; image entries must not be inflated at open",
            growth < 48L * 1024 * 1024,
        )
    }
}
