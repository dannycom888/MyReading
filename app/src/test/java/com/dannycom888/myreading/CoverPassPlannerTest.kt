package com.dannycom888.myreading

import com.dannycom888.myreading.model.BookEntry
import com.dannycom888.myreading.model.BookFormat
import com.dannycom888.myreading.model.CoverPassPlanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Full-library cover pass planning (v1.0.8): which books are still
 * owed a fingerprint attempt. The pass must (a) skip everything the
 * registry or a previous pass already settled — on the user's phone
 * the registry is complete, so the upgrade pass is a no-op — (b)
 * re-enter exactly one book when its file is replaced, and (c)
 * never re-extract coverless books, which can never enter the
 * registry and are held back only by the attempted set.
 */
class CoverPassPlannerTest {

    private fun book(
        name: String,
        folder: String = "",
        size: Long = 1000L,
        mtime: Long = 42L,
    ): BookEntry = BookEntry(
        uriString = "content://books/$name",
        title = name,
        format = BookFormat.UMD,
        folder = folder,
        size = size,
        lastModified = mtime,
    )

    private fun ids(books: List<BookEntry>): Set<String> =
        books.map { CoverPassPlanner.identityOf(it) }.toSet()

    @Test
    fun identityMatchesRegistryKeyFormat() {
        val b = book("a.umd", size = 123L, mtime = 456L)
        assertEquals("content://books/a.umd|456|123", CoverPassPlanner.identityOf(b))
    }

    @Test
    fun freshLibraryEverythingIsPending() {
        val books = listOf(book("a"), book("b"), book("c"))
        assertEquals(books, CoverPassPlanner.pending(books, emptySet()))
        assertFalse(CoverPassPlanner.isComplete(books, emptySet()))
    }

    @Test
    fun completeRegistryMakesThePassANoOp() {
        // The upgrade case: every book already fingerprinted by
        // browsing under v1.0.7. Planning must yield no work at all.
        val books = listOf(book("a", "恐怖"), book("b", "恐怖"), book("c", "教学"))
        assertTrue(CoverPassPlanner.pending(books, ids(books)).isEmpty())
        assertTrue(CoverPassPlanner.isComplete(books, ids(books)))
    }

    @Test
    fun attemptedCoverlessBooksAreSkippedToo() {
        // A TXT (or any coverless book) never lands in the registry;
        // the attempted set alone holds it back on later launches.
        val coverless = book("notes")
        val fresh = book("new")
        val pending = CoverPassPlanner.pending(
            listOf(coverless, fresh),
            setOf(CoverPassPlanner.identityOf(coverless)),
        )
        assertEquals(listOf(fresh), pending)
    }

    @Test
    fun onlyTheUnsettledBooksArePendingInScanOrder() {
        val a = book("a", "恐怖")
        val b = book("b", "恐怖")
        val c = book("c", "教学")
        val d = book("d", "教学")
        val done = ids(listOf(b, d))
        assertEquals(listOf(a, c), CoverPassPlanner.pending(listOf(a, b, c, d), done))
    }

    @Test
    fun replacedFileReentersExactlyOnce() {
        // Same uri, new size or new mtime: a different identity,
        // so the book is owed one fresh attempt — and only that one.
        val old = book("a", size = 100L, mtime = 1L)
        val resized = book("a", size = 200L, mtime = 1L)
        val retimed = book("a", size = 100L, mtime = 2L)
        val done = ids(listOf(old))
        assertEquals(listOf(resized), CoverPassPlanner.pending(listOf(resized), done))
        assertEquals(listOf(retimed), CoverPassPlanner.pending(listOf(retimed), done))
        assertTrue(CoverPassPlanner.pending(listOf(old), done).isEmpty())
    }

    @Test
    fun duplicateIdentitiesCollapseToFirstOccurrence() {
        val a = book("a")
        val pending = CoverPassPlanner.pending(listOf(a, a, a), emptySet())
        assertEquals(listOf(a), pending)
    }

    @Test
    fun emptyLibraryIsComplete() {
        assertTrue(CoverPassPlanner.isComplete(emptyList(), emptySet()))
        assertTrue(CoverPassPlanner.pending(emptyList(), emptySet()).isEmpty())
    }

    @Test
    fun chunkByFolderGroupsConsecutiveBooks() {
        val a1 = book("a1", "恐怖")
        val a2 = book("a2", "恐怖")
        val b1 = book("b1", "教学")
        val root = book("loose", "")
        val chunks = CoverPassPlanner.chunkByFolder(listOf(a1, a2, b1, root))
        assertEquals(
            listOf(listOf(a1, a2), listOf(b1), listOf(root)),
            chunks,
        )
    }

    @Test
    fun chunkByFolderOfEmptyIsEmpty() {
        assertTrue(CoverPassPlanner.chunkByFolder(emptyList()).isEmpty())
    }

    @Test
    fun resumedPassOnlyOwesTheUnfinishedFolders() {
        // Mid-pass kill simulation: folders 恐怖 done (registered +
        // attempted flushed), 教学 untouched. The resumed plan owes
        // exactly the 教学 books.
        val doneBooks = listOf(book("a", "恐怖"), book("b", "恐怖"))
        val owedBooks = listOf(book("c", "教学"), book("d", "教学"))
        val all = doneBooks + owedBooks
        assertEquals(owedBooks, CoverPassPlanner.pending(all, ids(doneBooks)))
        assertEquals(
            listOf(owedBooks),
            CoverPassPlanner.chunkByFolder(CoverPassPlanner.pending(all, ids(doneBooks))),
        )
    }
}
