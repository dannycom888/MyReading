package com.dannycom888.myreading

import com.dannycom888.myreading.data.Bookmark
import com.dannycom888.myreading.model.BookEntry
import com.dannycom888.myreading.model.BookFormat
import com.dannycom888.myreading.model.BookmarkFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Bookmark files (v1.0.10): the pure half — JSON format round
 * trip, filename sanitising + de-duplication, open-intent
 * resolution, and the MediaStore API gate. The Android half
 * (MediaStore / SAF writes) is guarded plumbing around these.
 */
class BookmarkFileTest {

    private fun data(
        title: String = "三少爷的剑",
        chapterTitle: String = "第一回 一剑穿心",
        percent: Double = 12.34,
    ) = BookmarkFile.Data(
        bookUri = "content://books/sanshaoye",
        title = title,
        chapterIndex = 3,
        charOffset = 45678,
        pdfPage = 0,
        percent = percent,
        chapterTitle = chapterTitle,
        snippet = "剑气纵横三万里。",
        createdAt = 1_730_000_000_000L,
    )

    // ---------------------------------------------------------- format

    @Test
    fun roundTripPreservesEverything() {
        val d = data()
        assertEquals(d, BookmarkFile.decode(BookmarkFile.encode(d)))
    }

    @Test
    fun roundTripSurvivesQuotesBackslashesAndNewlines() {
        val d = data().copy(
            title = "The \"Da Vinci\" Code\\试验",
            snippet = "第一行\n第二行\t制表 \"引号\" \\ 反斜杠",
        )
        assertEquals(d, BookmarkFile.decode(BookmarkFile.encode(d)))
    }

    @Test
    fun roundTripPdfBookmark() {
        val d = data().copy(chapterIndex = 0, charOffset = 0, pdfPage = 41)
        val back = BookmarkFile.decode(BookmarkFile.encode(d))
        assertEquals(d, back)
        assertEquals(41, back?.pdfPage)
    }

    @Test
    fun decodeRejectsNonBookmarkFiles() {
        assertNull(BookmarkFile.decode(""))
        assertNull(BookmarkFile.decode("not json at all"))
        assertNull(BookmarkFile.decode("{}"))
        assertNull(BookmarkFile.decode("{\"book\":\"\"}"))
        assertNull(BookmarkFile.decode("[1,2,3]"))
    }

    @Test
    fun decodeDefaultsMissingOptionalFields() {
        val d = BookmarkFile.decode("{\"book\":\"content://books/x\"}")
        assertEquals("content://books/x", d?.bookUri)
        assertEquals("", d?.title)
        assertEquals(0, d?.chapterIndex)
        assertEquals(0, d?.charOffset)
        assertEquals(0.0, d?.percent ?: -1.0, 0.0)
    }

    @Test
    fun dataOfMapsBookmarkFields() {
        val b = Bookmark(
            bookId = "content://books/x",
            chapterIndex = 2,
            charOffset = 999,
            pdfPage = 7,
            chapterTitle = "第二回",
            snippet = "片段",
            percent = 3.5,
            createdAt = 42L,
        )
        val d = BookmarkFile.dataOf(b, "书名")
        assertEquals("content://books/x", d.bookUri)
        assertEquals("书名", d.title)
        assertEquals(2, d.chapterIndex)
        assertEquals(999, d.charOffset)
        assertEquals(7, d.pdfPage)
        assertEquals("第二回", d.chapterTitle)
        assertEquals(42L, d.createdAt)
    }

    // ---------------------------------------------------------- filename

    @Test
    fun sanitizeStripsIllegalAndControlChars() {
        val s = BookmarkFile.sanitize("a/b\\c:d*e?f\"g<h>i|jk")
        assertFalse(s.contains('/'))
        assertFalse(s.contains('\\'))
        assertFalse(s.contains(':'))
        assertFalse(s.contains('*'))
        assertFalse(s.contains('?'))
        assertFalse(s.contains('"'))
        assertFalse(s.contains('<'))
        assertFalse(s.contains('>'))
        assertFalse(s.contains('|'))
    }

    @Test
    fun sanitizeCollapsesWhitespaceAndTrimsDots() {
        assertEquals("第 3 页", BookmarkFile.sanitize("  第   3  页  "))
        assertEquals("abc", BookmarkFile.sanitize("..abc.."))
        assertEquals("", BookmarkFile.sanitize("///"))
    }

    @Test
    fun fileNameIsReadableAndCarriesPosition() {
        val name = BookmarkFile.fileNameFor(data(), emptySet())
        assertTrue(name.startsWith("《三少爷的剑》-第一回 一剑穿心-"))
        assertTrue(name.contains("12.3%"))
        assertTrue(name.endsWith(".mrb"))
    }

    @Test
    fun fileNameSanitisesPdfChapterLabel() {
        // PDF bookmarks carry the page label "第 3 / 90 页" — the
        // slash must not become a path separator in the filename.
        val name = BookmarkFile.fileNameFor(
            data(chapterTitle = "第 3 / 90 页"), emptySet(),
        )
        assertFalse(name.contains('/'))
        assertTrue(name.endsWith(".mrb"))
    }

    @Test
    fun fileNameDeduplicatesWithinBatch() {
        val d = data()
        val first = BookmarkFile.fileNameFor(d, emptySet())
        val second = BookmarkFile.fileNameFor(d, setOf(first))
        val third = BookmarkFile.fileNameFor(d, setOf(first, second))
        assertTrue(second.endsWith(" (2).mrb"))
        assertTrue(third.endsWith(" (3).mrb"))
    }

    @Test
    fun fileNameFallsBackWhenTitleMissing() {
        val name = BookmarkFile.fileNameFor(data(title = "  "), emptySet())
        assertTrue(name.startsWith("《书签》"))
    }

    // ---------------------------------------------------------- opening

    private fun book(uri: String) = BookEntry(
        uriString = uri,
        title = "书",
        format = BookFormat.EPUB,
        folder = "",
        size = 1L,
        lastModified = 1L,
    )

    @Test
    fun resolveFindsTheBook() {
        val books = listOf(book("content://books/a"), book("content://books/sanshaoye"))
        assertEquals(books[1], BookmarkFile.resolve(data(), books))
    }

    @Test
    fun resolveReturnsNullWhenBookLeftTheLibrary() {
        assertNull(BookmarkFile.resolve(data(), listOf(book("content://books/other"))))
        assertNull(BookmarkFile.resolve(data(), emptyList()))
    }

    // ---------------------------------------------------------- transport gate

    @Test
    fun mediaStorePathStartsAtApi29() {
        assertFalse(BookmarkFile.preferMediaStore(26))
        assertFalse(BookmarkFile.preferMediaStore(28))
        assertTrue(BookmarkFile.preferMediaStore(29))
        assertTrue(BookmarkFile.preferMediaStore(35))
    }
}
