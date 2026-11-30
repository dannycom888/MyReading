package com.dannycom888.myreading

import com.dannycom888.myreading.model.EpubParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Regression for the v1.0.4/v1.0.5 crash on the user's real book
 * 《博物馆中的世界名画（小顾聊绘画等4本）》: a 147 MB EPUB whose archive
 * holds 1,504 images (148 MB uncompressed) in front of its 137 text
 * documents (1.1 MB). The old parser inflated and retained EVERY
 * entry at open (~150 MB on top of the 140 MB file bytes), which
 * OOM'd the phone — and the OOM was swallowed by unzip's
 * catch-Throwable, leaving a partial entry map with none of the
 * spine documents, so the book "had no readable text".
 *
 * This test parses exactly the way the phone does (file bytes ->
 * EpubParser.parse) and asserts the book opens with sane stats and
 * that parsing retains only a few MB — image entries must never be
 * inflated at open. It also passes with the test JVM capped at
 * -Xmx256m (phone-like heap). Skipped when the sample is absent
 * (it is a 147 MB user file, not committed to git).
 */
class MuseumEpubTest {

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

    private fun usedBytes(): Long {
        System.gc()
        Thread.sleep(30)
        System.gc()
        val rt = Runtime.getRuntime()
        return rt.totalMemory() - rt.freeMemory()
    }

    @Test
    fun museumEpubOpensAndRetainsAlmostNothing() {
        val file = sampleFile()
        assumeTrue("museum sample epub not present", file != null)
        val bytes = file!!.readBytes()

        val before = usedBytes()
        val book = EpubParser.parse(bytes)
        val growth = usedBytes() - before

        println(
            "MUSEUM title=${book.title} author=${book.author} " +
                "chapters=${book.chapters.size} chars=${book.fullText.length} " +
                "coverBytes=${book.coverBytes?.size} retainedGrowthMB=${growth / 1048576}"
        )

        assertEquals("博物馆中的世界名画（小顾聊绘画等4本）", book.title)
        assertEquals("顾爷", book.author)
        // 137 spine documents, all carrying text.
        assertTrue("chapters=${book.chapters.size}", book.chapters.size >= 130)
        assertTrue("chars=${book.fullText.length}", book.fullText.length in 120_000..450_000)
        // Chapter ranges tile the text in order.
        assertEquals(0, book.chapters.first().start)
        assertEquals(book.fullText.length, book.chapters.last().end)
        for (i in 1 until book.chapters.size) {
            assertTrue(book.chapters[i].start >= book.chapters[i - 1].end)
        }
        // The single cover entry is fetched; the 148 MB of page
        // images are not (largest image in the book is ~0.5 MB).
        assertNotNull(book.coverBytes)
        assertTrue("cover=${book.coverBytes?.size}", book.coverBytes!!.size in 1..600_000)
        // Laziness: parsing must retain text + cover only — a few MB,
        // nowhere near the 148 MB of image data in the archive.
        assertTrue(
            "parse retained ${growth / 1048576}MB; image entries must not be inflated at open",
            growth < 48L * 1024 * 1024,
        )
    }
}
