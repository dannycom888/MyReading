package com.dannycom888.myreading

import com.dannycom888.myreading.data.Bookmark
import com.dannycom888.myreading.data.Progress
import com.dannycom888.myreading.data.Store
import com.dannycom888.myreading.model.BookEntry
import com.dannycom888.myreading.model.BookFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class StoreTest {

    @Test
    fun chineseNamesAndStateRoundTrip() {
        val dir = Files.createTempDirectory("myreading-store").toFile()
        try {
            val s1 = Store(dir)
            s1.settings.lang = "en"
            s1.settings.rootUri = "content://com.android.externalstorage.documents/tree/primary%3A书架"
            s1.saveSettings()
            val book = BookEntry(
                uriString = "content://tree/primary%3A书架/小说/第九个寡妇.txt",
                title = "第九个寡妇",
                format = BookFormat.TXT,
                folder = "小说",
                size = 12345,
                lastModified = 999,
            )
            s1.setBooks(listOf(book))
            s1.progress[book.uriString] = Progress(chapterIndex = 2, charOffset = 5000, percent = 42.5)
            s1.saveProgress()
            s1.bookmarks.add(
                Bookmark(book.uriString, 2, 5000, 0, "第二章 继续", "寡妇走进了村口", 42.5, 123L)
            )
            s1.saveBookmarks()

            val s2 = Store(dir)
            assertEquals("en", s2.settings.lang)
            assertTrue(s2.settings.rootUri.contains("书架"))
            assertEquals(1, s2.books.size)
            assertEquals("第九个寡妇", s2.books[0].title)
            assertEquals("小说", s2.books[0].folder)
            assertEquals(5000, s2.progress[book.uriString]?.charOffset)
            assertEquals(1, s2.bookmarksOf(book.uriString).size)
            assertEquals("第二章 继续", s2.bookmarksOf(book.uriString)[0].chapterTitle)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun pageTurnModeAndTtsVoiceRoundTrip() {
        val dir = Files.createTempDirectory("myreading-store3").toFile()
        try {
            val s1 = Store(dir)
            // Defaults for a fresh install / an upgrade without the keys.
            assertEquals("curl", s1.settings.pageTurnMode)
            assertEquals("", s1.settings.ttsVoiceName)
            s1.settings.pageTurnMode = "slide"
            s1.settings.ttsVoiceName = "zh-cn-x-cmn-network"
            s1.saveSettings()
            val s2 = Store(dir)
            assertEquals("slide", s2.settings.pageTurnMode)
            assertEquals("zh-cn-x-cmn-network", s2.settings.ttsVoiceName)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun unknownPageTurnModeFallsBackToCurl() {
        val dir = Files.createTempDirectory("myreading-store4").toFile()
        try {
            File(dir, "settings.txt").writeText("pageTurn\tbogus\n")
            val s = Store(dir)
            assertEquals("curl", s.settings.pageTurnMode)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun removedBooksStayRemoved() {
        val dir = Files.createTempDirectory("myreading-store2").toFile()
        try {
            val s1 = Store(dir)
            s1.removed.add("content://tree/已移除的书.txt")
            s1.setBooks(emptyList())
            val s2 = Store(dir)
            assertTrue(s2.removed.contains("content://tree/已移除的书.txt"))
        } finally {
            dir.deleteRecursively()
        }
    }
}
