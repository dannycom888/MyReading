package com.dannycom888.myreading

import com.dannycom888.myreading.model.BookEntry
import com.dannycom888.myreading.model.BookFormat
import com.dannycom888.myreading.model.ShelfGrouping
import org.junit.Assert.assertEquals
import org.junit.Test

class ShelfGroupingTest {

    private fun book(title: String, folder: String, format: BookFormat = BookFormat.TXT) =
        BookEntry(
            uriString = "content://tree/书架/$folder/$title",
            title = title,
            format = format,
            folder = folder,
            size = 1000,
            lastModified = 1,
        )

    private val books = listOf(
        book("金刚经", ""),
        book("第九个寡妇", "小说"),
        book("红楼梦第一册", "小说/古典"),
        book("红楼梦第二册", "小说/古典"),
        book("Different Seasons", "English", BookFormat.EPUB),
        book("手册", "English", BookFormat.PDF),
    )

    @Test
    fun rootShowsSubfoldersAndLooseBooks() {
        val folders = ShelfGrouping.childFolders(books, "")
        assertEquals(listOf("English", "小说"), folders)
        val loose = ShelfGrouping.booksIn(books, "")
        assertEquals(listOf("金刚经"), loose.map { it.title })
    }

    @Test
    fun nestedFolderNavigation() {
        val folders = ShelfGrouping.childFolders(books, "小说")
        assertEquals(listOf("小说/古典"), folders)
        assertEquals("古典", ShelfGrouping.displayName("小说/古典"))
        assertEquals(listOf("第九个寡妇"), ShelfGrouping.booksIn(books, "小说").map { it.title })
        assertEquals(2, ShelfGrouping.booksIn(books, "小说/古典").size)
        assertEquals("小说", ShelfGrouping.parentOf("小说/古典"))
        assertEquals("", ShelfGrouping.parentOf("小说"))
    }

    @Test
    fun countsIncludeNested() {
        assertEquals(6, ShelfGrouping.countUnder(books, ""))
        assertEquals(3, ShelfGrouping.countUnder(books, "小说"))
        assertEquals(2, ShelfGrouping.countUnder(books, "English"))
    }

    @Test
    fun fullWidthPunctuationFileNames() {
        // The user's real shelf: Book/现代文学/1988：我想和这个世界谈谈.mobi etc.
        assertEquals(BookFormat.MOBI, BookEntry.formatOf("1988：我想和这个世界谈谈.mobi"))
        assertEquals("1988：我想和这个世界谈谈", BookEntry.titleOf("1988：我想和这个世界谈谈.mobi"))
        assertEquals(BookFormat.MOBI, BookEntry.formatOf("宝贝，宝贝.mobi"))
        assertEquals("宝贝，宝贝", BookEntry.titleOf("宝贝，宝贝.mobi"))
        assertEquals(BookFormat.MOBI, BookEntry.formatOf("30而励.mobi"))
        assertEquals(BookFormat.EPUB, BookEntry.formatOf("白鹿原.epub"))
        assertEquals(BookFormat.UMD, BookEntry.formatOf("老书.umd"))
        val b = book("1988：我想和这个世界谈谈", "现代文学", BookFormat.MOBI)
        assertEquals("现代文学", b.folder)
        assertEquals("1988：我想和这个世界谈谈", b.title)
    }

    @Test
    fun chineseFolderNamesSurvive() {
        // Non-ASCII folder and book names pass through grouping untouched.
        val names = ShelfGrouping.childFolders(books, "").map { ShelfGrouping.displayName(it) }
        assertEquals(true, names.contains("小说"))
        assertEquals("小说/古典", ShelfGrouping.childFolders(books, "小说").first())
    }
}
