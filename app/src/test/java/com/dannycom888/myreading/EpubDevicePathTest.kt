package com.dannycom888.myreading

import com.dannycom888.myreading.model.ChannelZipSource
import com.dannycom888.myreading.model.EpubParser
import com.dannycom888.myreading.model.ZipByteSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Device-path regression for the v1.0.7 museum-book failure.
 *
 * The phone does NOT hand the parser a ByteArray: since v1.0.7 the
 * reader opens the SAF file descriptor and the parser pulls bytes
 * positionally through a [ChannelZipSource]. (Before, the reader
 * materialised the whole 147 MB stream into a ByteArray — a ~2x
 * transient — with no loading UI and an unguarded completion, so
 * the tap looked completely dead even though the v1.0.6 JVM
 * regression, fed by File.readBytes, passed.)
 *
 * These tests feed the parser ONLY through a channel source over a
 * real file, wrapped in a counting decorator: parsing the 147 MB
 * book must pull just a few MB through the source (directory +
 * OPF + spine + cover), retain almost nothing, and produce the
 * same book as the byte path.
 */
class EpubDevicePathTest {

    /** Counts every byte the parser actually pulls from the source. */
    private class CountingSource(private val inner: ZipByteSource) : ZipByteSource {
        var bytesRead = 0L
            private set
        var calls = 0
            private set

        override val size: Long get() = inner.size

        override fun readAt(offset: Long, dest: ByteArray, destOff: Int, len: Int): Int {
            val n = inner.readAt(offset, dest, destOff, len)
            if (n > 0) {
                bytesRead += n
                calls++
            }
            return n
        }
    }

    private fun usedBytes(): Long {
        System.gc()
        Thread.sleep(30)
        System.gc()
        val rt = Runtime.getRuntime()
        return rt.totalMemory() - rt.freeMemory()
    }

    private fun sampleFile(): File? {
        val prop = System.getProperty("myreading.samples.dir")
        val candidates = listOfNotNull(
            prop?.let { "$it/museum-paintings.epub" },
            "../samples/museum-paintings.epub",
            "samples/museum-paintings.epub",
            "/home/hatch/workspace/my-reading/samples/museum-paintings.epub",
        )
        return candidates.map(::File).firstOrNull { it.isFile }
    }

    @Test
    fun museumEpubParsesThroughChannelSource() {
        val file = sampleFile()
        assumeTrue("museum sample epub not present", file != null)

        val before = usedBytes()
        val (book, counting) = FileInputStream(file!!).use { fis ->
            val src = CountingSource(ChannelZipSource(fis.channel))
            EpubParser.parse(src) to src
        }
        val growth = usedBytes() - before

        println(
            "DEVICE-PATH title=${book.title} chapters=${book.chapters.size} " +
                "chars=${book.fullText.length} bytesPulled=${counting.bytesRead} " +
                "readCalls=${counting.calls} retainedGrowthMB=${growth / 1048576}"
        )

        assertEquals("博物馆中的世界名画（小顾聊绘画等4本）", book.title)
        assertEquals("顾爷", book.author)
        assertTrue("chapters=${book.chapters.size}", book.chapters.size >= 130)
        assertTrue("chars=${book.fullText.length}", book.fullText.length in 120_000..450_000)
        assertNotNull(book.coverBytes)
        assertTrue("cover=${book.coverBytes?.size}", book.coverBytes!!.size in 1..600_000)
        // The whole point: the 147 MB archive is never pulled
        // through — only directory + OPF + NCX + spine + cover.
        assertTrue(
            "parser pulled ${counting.bytesRead} bytes from the source; " +
                "the device path must stay lazy",
            counting.bytesRead < 24L * 1024 * 1024,
        )
        assertTrue(
            "parse retained ${growth / 1048576}MB",
            growth < 48L * 1024 * 1024,
        )
    }

    @Test
    fun imageHeavyEpubParsesThroughChannelSource() {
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
            add("OEBPS/Images/cover.jpg", coverPayload)
            for (i in 0 until 30) add("OEBPS/Images/img$i.jpg", imagePayload)
            add("OEBPS/chap1.xhtml", c1.toByteArray(Charsets.UTF_8))
            add("OEBPS/chap2.xhtml", c2.toByteArray(Charsets.UTF_8))
        }
        val epubBytes = bos.toByteArray()
        val tmp = File.createTempFile("device-path", ".epub")
        try {
            tmp.writeBytes(epubBytes)

            val before = usedBytes()
            val (book, counting) = FileInputStream(tmp).use { fis ->
                val src = CountingSource(ChannelZipSource(fis.channel))
                EpubParser.parse(src) to src
            }
            val growth = usedBytes() - before
            println(
                "DEVICE-PATH-SYNTHETIC fileBytes=${epubBytes.size} " +
                    "bytesPulled=${counting.bytesRead} retainedGrowthMB=${growth / 1048576}"
            )

            assertEquals("图多字少", book.title)
            assertEquals(2, book.chapters.size)
            assertTrue(coverPayload.contentEquals(book.coverBytes))
            // Same book as the byte-array path produces.
            assertEquals(EpubParser.parse(epubBytes).fullText, book.fullText)
            // 120+ MB of images in the file; the parser may only
            // pull the small working set.
            assertTrue(
                "parser pulled ${counting.bytesRead} bytes of ${epubBytes.size}",
                counting.bytesRead < 8L * 1024 * 1024,
            )
            assertTrue(
                "parse retained ${growth / 1048576}MB",
                growth < 48L * 1024 * 1024,
            )
            // Cover/author extraction also work through the source.
            FileInputStream(tmp).use { fis ->
                val src = ChannelZipSource(fis.channel)
                assertTrue(coverPayload.contentEquals(EpubParser.extractCover(src)))
                assertEquals("测试者", EpubParser.extractAuthor(src))
            }
        } finally {
            tmp.delete()
        }
    }
}
