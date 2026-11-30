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
    fun scrollPageTurnModeRoundTrips() {
        val dir = Files.createTempDirectory("myreading-store6").toFile()
        try {
            val s1 = Store(dir)
            s1.settings.pageTurnMode = "scroll"
            s1.saveSettings()
            assertEquals("scroll", Store(dir).settings.pageTurnMode)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun fontChoiceRoundTrips() {
        val dir = Files.createTempDirectory("myreading-store7").toFile()
        try {
            val s1 = Store(dir)
            // Fresh install: bundled Kai is the default mode.
            assertEquals("kai", s1.settings.fontMode)
            assertEquals("", s1.settings.externalFontName)
            s1.settings.fontMode = "external"
            s1.settings.externalFontName = "方正楷体.ttf"
            s1.saveSettings()
            val s2 = Store(dir)
            assertEquals("external", s2.settings.fontMode)
            assertEquals("方正楷体.ttf", s2.settings.externalFontName)
            // The legacy mirror follows the mode.
            assertEquals(false, s2.settings.useKaiFont)
            s2.settings.fontMode = "system"
            s2.saveSettings()
            val s3 = Store(dir)
            assertEquals("system", s3.settings.fontMode)
            assertEquals(false, s3.settings.useKaiFont)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun fontModeMigratesFromLegacyFlag() {
        val dir = Files.createTempDirectory("myreading-store8").toFile()
        try {
            // A pre-v1.0.8 settings file: only the useKaiFont flag.
            File(dir, "settings.txt").writeText("useKaiFont\t0\n")
            assertEquals("system", Store(dir).settings.fontMode)
            File(dir, "settings.txt").writeText("useKaiFont\t1\n")
            assertEquals("kai", Store(dir).settings.fontMode)
            // An unknown stored mode is ignored, migration applies.
            File(dir, "settings.txt").writeText("useKaiFont\t0\nfontMode\tbogus\n")
            assertEquals("system", Store(dir).settings.fontMode)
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
    fun lastReadMarkerRoundTrips() {
        val dir = Files.createTempDirectory("myreading-store5").toFile()
        try {
            val uri = "content://tree/primary%3ABook/恐怖/鬼葬.umd"
            val s1 = Store(dir)
            assertEquals("", s1.settings.lastReadUri)
            s1.markLastRead(uri)
            assertEquals(uri, s1.settings.lastReadUri)
            // Persisted: a fresh Store (next launch) sees the marker.
            val s2 = Store(dir)
            assertEquals(uri, s2.settings.lastReadUri)
            // Re-marking the same book and marking "nothing" are no-ops.
            s2.markLastRead(uri)
            s2.markLastRead("")
            assertEquals(uri, Store(dir).settings.lastReadUri)
            // A different book takes over as last read.
            val other = "content://tree/primary%3ABook/教学/手册.pdf"
            s2.markLastRead(other)
            assertEquals(other, Store(dir).settings.lastReadUri)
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
