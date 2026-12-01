package com.dannycom888.myreading

import com.dannycom888.myreading.data.ImagePageCache
import com.dannycom888.myreading.model.BukaBook
import com.dannycom888.myreading.model.BukaPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The persisted image page tables (v1.0.15): round trips per kind,
 * and the keying contract — uri|size|lastModified is the identity,
 * so any change to the book file is a miss (the parse/list cost is
 * re-paid exactly once), and a damaged table file is a miss, never
 * a wrong table.
 */
class ImagePageCacheTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun cache() = ImagePageCache(tmp.root)

    private val uri = "content://com.android.externalstorage.documents/tree/primary%3ABook/document/primary%3ABook%2Fcomic.buka"

    @Test
    fun bukaRoundTripPreservesTable() {
        val book = BukaBook(
            title = "抓狂一族（爱生事家庭）",
            cover = BukaPage(57_876_538L, 7412),
            pages = listOf(
                BukaPage(10201L, 82185),
                BukaPage(92386L, 194774),
                BukaPage(2_500_000_000L, 123456),
            ),
        )
        val c = cache()
        assertNull(c.buka(uri, 100L, 7L))
        c.putBuka(uri, 100L, 7L, book)
        assertEquals(book, c.buka(uri, 100L, 7L))
    }

    @Test
    fun bukaWithoutCoverRoundTrips() {
        // The scan-fallback shape: no title, no cover member.
        val book = BukaBook("", null, listOf(BukaPage(0L, 2048), BukaPage(2048L, 4096)))
        val c = cache()
        c.putBuka(uri, 55L, 3L, book)
        assertEquals(book, c.buka(uri, 55L, 3L))
    }

    @Test
    fun keyMismatchIsAMiss() {
        val c = cache()
        val book = BukaBook("t", null, listOf(BukaPage(0L, 10)))
        c.putBuka(uri, 100L, 7L, book)
        assertNull(c.buka(uri, 101L, 7L)) // size changed
        assertNull(c.buka(uri, 100L, 8L)) // mtime changed
        assertNull(c.buka("$uri/other", 100L, 7L)) // different book
        assertNull(c.epubImage(uri, 100L, 7L)) // different kind, same key fields
        assertNull(c.folderChildren(uri, 100L, 7L))
    }

    @Test
    fun epubRoundTripPreservesOrderAndTitle() {
        val c = cache()
        val entries = listOf("OEBPS/img/p10.jpg", "OEBPS/img/p2.jpg", "OEBPS/img/p1.jpg")
        assertNull(c.epubImage(uri, 9L, 9L))
        c.putEpubImage(uri, 9L, 9L, "蔡志忠系列-孔子说", entries)
        val got = c.epubImage(uri, 9L, 9L)
        assertEquals("蔡志忠系列-孔子说", got!!.first)
        assertEquals(entries, got.second)
        assertNull(c.epubImage(uri, 10L, 9L))
    }

    @Test
    fun folderRoundTripPreservesOrder() {
        val c = cache()
        val children = listOf(
            "content://x/document/001.jpg",
            "content://x/document/002.jpg",
            "content://x/document/010.jpg",
        )
        assertNull(c.folderChildren(uri, 3L, 4L))
        c.putFolderChildren(uri, 3L, 4L, children)
        assertEquals(children, c.folderChildren(uri, 3L, 4L))
        assertNull(c.folderChildren(uri, 3L, 5L))
    }

    @Test
    fun emptyTablesAreNotStoredAsHits() {
        val c = cache()
        c.putFolderChildren(uri, 1L, 1L, emptyList())
        assertNull(c.folderChildren(uri, 1L, 1L))
        c.putEpubImage(uri, 1L, 1L, "t", emptyList())
        assertNull(c.epubImage(uri, 1L, 1L))
    }

    @Test
    fun corruptTableFileIsAMiss() {
        val c = cache()
        c.putBuka(uri, 100L, 7L, BukaBook("t", null, listOf(BukaPage(0L, 10))))
        val dir = File(tmp.root, "imagepages")
        val files = dir.listFiles()!!.filter { it.name.endsWith(".txt") }
        assertEquals(1, files.size)
        files[0].writeText("garbage\nmore garbage\n")
        assertNull(c.buka(uri, 100L, 7L))
        // And a fresh put repairs it.
        val book = BukaBook("t2", null, listOf(BukaPage(5L, 10)))
        c.putBuka(uri, 100L, 7L, book)
        assertEquals(book, c.buka(uri, 100L, 7L))
    }

    @Test
    fun tablesForDifferentBooksCoexist() {
        val c = cache()
        val a = BukaBook("a", null, listOf(BukaPage(0L, 1)))
        val b = BukaBook("b", null, listOf(BukaPage(0L, 2)))
        c.putBuka(uri, 1L, 1L, a)
        c.putBuka("$uri/2", 1L, 1L, b)
        assertEquals(a, c.buka(uri, 1L, 1L))
        assertEquals(b, c.buka("$uri/2", 1L, 1L))
        assertTrue(File(tmp.root, "imagepages").listFiles()!!.isNotEmpty())
    }
}
