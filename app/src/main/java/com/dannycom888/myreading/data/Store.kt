package com.dannycom888.myreading.data

import com.dannycom888.myreading.model.BookEntry
import com.dannycom888.myreading.model.BookFormat
import com.dannycom888.myreading.model.FontChoice
import com.dannycom888.myreading.model.ReadingLayout
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder

data class Progress(
    val chapterIndex: Int = 0,
    val charOffset: Int = 0,
    val pdfPage: Int = 0,
    val percent: Double = 0.0,
)

data class Bookmark(
    val bookId: String,
    val chapterIndex: Int,
    val charOffset: Int,
    val pdfPage: Int,
    val chapterTitle: String,
    val snippet: String,
    val percent: Double,
    val createdAt: Long,
)

data class Settings(
    var lang: String = "zh",
    var rootUri: String = "",
    var useKaiFont: Boolean = true, // legacy mirror of fontMode == "kai"
    var fontMode: String = "kai", // kai / system / external / dual (FontChoice)
    var externalFontName: String = "", // display name of the picked external font
    var fontSizeSp: Float = 20f,
    var lineSpacing: Float = 1.5f,
    var marginDp: Int = 20,
    var theme: String = "beige",
    var brightness: Float = -1f, // -1 = follow system
    var pageTurnMode: String = "curl", // curl = 仿真 / slide = 平移 / none = 无 / scroll = 滚动
    var ttsVoiceName: String = "", // engine voice id; "" = engine default
    var lastReadUri: String = "", // last book opened in a reader; "" = none yet
    // v1.0.10 bookmark files: SAF tree the user picked as the
    // FALLBACK bookmark-folder parent ("" = not picked). Only used
    // when the zero-interaction MediaStore path is unavailable
    // (pre-Android 10 or a failed insert); on API 29+ the files go
    // to Documents/MyReading via MediaStore with no pick at all.
    var bookmarkTreeUri: String = "",
)

/**
 * All app-owned state (library index, progress, bookmarks, settings) in
 * plain line-based files under filesDir. Book files themselves are never
 * touched — only their SAF URIs are remembered.
 */
class Store(private val dir: File) {

    var settings: Settings = Settings()
        private set
    var books: List<BookEntry> = emptyList()
        private set
    val removed: MutableSet<String> = LinkedHashSet()
    val progress: MutableMap<String, Progress> = LinkedHashMap()
    val bookmarks: MutableList<Bookmark> = ArrayList()

    init {
        dir.mkdirs()
        load()
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
    private fun dec(s: String): String = URLDecoder.decode(s, "UTF-8")

    private fun readLines(name: String): List<String> {
        val f = File(dir, name)
        if (!f.exists()) return emptyList()
        return f.readLines(Charsets.UTF_8).filter { it.isNotEmpty() }
    }

    private fun writeLines(name: String, lines: List<String>) {
        val tmp = File(dir, "$name.tmp")
        tmp.writeText(lines.joinToString("\n"), Charsets.UTF_8)
        tmp.renameTo(File(dir, name))
    }

    fun load() {
        var sawFontMode = false
        readLines("settings.txt").forEach { line ->
            val p = line.split("\t", limit = 2)
            if (p.size == 2) when (p[0]) {
                "lang" -> settings.lang = p[1]
                "rootUri" -> settings.rootUri = dec(p[1])
                "useKaiFont" -> settings.useKaiFont = p[1] == "1"
                "fontMode" -> if (FontChoice.isKnown(p[1])) {
                    settings.fontMode = p[1]
                    sawFontMode = true
                }
                "fontName" -> settings.externalFontName = dec(p[1])
                "fontSizeSp" -> settings.fontSizeSp = p[1].toFloatOrNull() ?: 20f
                "lineSpacing" -> settings.lineSpacing = p[1].toFloatOrNull() ?: 1.5f
                "marginDp" -> settings.marginDp = p[1].toIntOrNull() ?: 20
                "theme" -> settings.theme = p[1]
                "brightness" -> settings.brightness = p[1].toFloatOrNull() ?: -1f
                "pageTurn" -> settings.pageTurnMode =
                    p[1].takeIf {
                        it == "curl" || it == "slide" || it == "none" ||
                            it == ReadingLayout.MODE_SCROLL
                    } ?: "curl"
                "ttsVoice" -> settings.ttsVoiceName = dec(p[1])
                "lastRead" -> settings.lastReadUri = dec(p[1])
                "bookmarkTree" -> settings.bookmarkTreeUri = dec(p[1])
            }
        }
        // Font-mode migration: pre-v1.0.8 settings carry only the
        // useKaiFont flag; the first load with no fontMode key
        // derives the mode from it. The legacy flag then stays
        // synced as a mirror (fontMode == "kai").
        if (!sawFontMode) {
            settings.fontMode =
                FontChoice.modeFromLegacy(settings.useKaiFont)
        }
        settings.useKaiFont = settings.fontMode == FontChoice.KAI
        books = readLines("library.txt").mapNotNull { line ->
            val p = line.split("\t")
            if (p.size < 6) null else try {
                BookEntry(
                    uriString = dec(p[0]),
                    title = dec(p[1]),
                    format = BookFormat.valueOf(p[2]),
                    folder = dec(p[3]),
                    size = p[4].toLongOrNull() ?: 0,
                    lastModified = p[5].toLongOrNull() ?: 0,
                )
            } catch (e: Exception) {
                null
            }
        }
        removed.clear()
        removed.addAll(readLines("removed.txt").map { dec(it) })
        progress.clear()
        readLines("progress.txt").forEach { line ->
            val p = line.split("\t")
            if (p.size >= 5) progress[dec(p[0])] = Progress(
                chapterIndex = p[1].toIntOrNull() ?: 0,
                charOffset = p[2].toIntOrNull() ?: 0,
                pdfPage = p[3].toIntOrNull() ?: 0,
                percent = p[4].toDoubleOrNull() ?: 0.0,
            )
        }
        bookmarks.clear()
        readLines("bookmarks.txt").forEach { line ->
            val p = line.split("\t")
            if (p.size >= 8) bookmarks.add(
                Bookmark(
                    bookId = dec(p[0]),
                    chapterIndex = p[1].toIntOrNull() ?: 0,
                    charOffset = p[2].toIntOrNull() ?: 0,
                    pdfPage = p[3].toIntOrNull() ?: 0,
                    chapterTitle = dec(p[4]),
                    snippet = dec(p[5]),
                    percent = p[6].toDoubleOrNull() ?: 0.0,
                    createdAt = p[7].toLongOrNull() ?: 0,
                )
            )
        }
    }

    fun saveSettings() {
        val s = settings
        // Keep the legacy flag a faithful mirror of the mode.
        s.useKaiFont = s.fontMode == FontChoice.KAI
        writeLines(
            "settings.txt",
            listOf(
                "lang\t${s.lang}",
                "rootUri\t${enc(s.rootUri)}",
                "useKaiFont\t${if (s.useKaiFont) "1" else "0"}",
                "fontMode\t${s.fontMode}",
                "fontName\t${enc(s.externalFontName)}",
                "fontSizeSp\t${s.fontSizeSp}",
                "lineSpacing\t${s.lineSpacing}",
                "marginDp\t${s.marginDp}",
                "theme\t${s.theme}",
                "brightness\t${s.brightness}",
                "pageTurn\t${s.pageTurnMode}",
                "ttsVoice\t${enc(s.ttsVoiceName)}",
                "lastRead\t${enc(s.lastReadUri)}",
                "bookmarkTree\t${enc(s.bookmarkTreeUri)}",
            )
        )
    }

    /**
     * Record the book most recently opened in a reader (v1.0.8
     * auto-open). Called by both reader activities once a book has
     * actually loaded — a book that fails to open never becomes the
     * marker, so a deleted file can't trap the next launch.
     */
    fun markLastRead(uri: String) {
        if (uri.isEmpty() || settings.lastReadUri == uri) return
        settings.lastReadUri = uri
        saveSettings()
    }

    fun saveLibrary() {
        writeLines("library.txt", books.map { b ->
            listOf(enc(b.uriString), enc(b.title), b.format.name, enc(b.folder), b.size.toString(), b.lastModified.toString())
                .joinToString("\t")
        })
        writeLines("removed.txt", removed.map { enc(it) })
    }

    fun setBooks(list: List<BookEntry>) {
        books = list
        saveLibrary()
    }

    fun saveProgress() {
        writeLines("progress.txt", progress.map { (id, p) ->
            listOf(enc(id), p.chapterIndex.toString(), p.charOffset.toString(), p.pdfPage.toString(), p.percent.toString())
                .joinToString("\t")
        })
    }

    fun saveBookmarks() {
        writeLines("bookmarks.txt", bookmarks.map { b ->
            listOf(
                enc(b.bookId), b.chapterIndex.toString(), b.charOffset.toString(), b.pdfPage.toString(),
                enc(b.chapterTitle), enc(b.snippet), b.percent.toString(), b.createdAt.toString()
            ).joinToString("\t")
        })
    }

    fun bookmarksOf(bookId: String): List<Bookmark> = bookmarks.filter { it.bookId == bookId }
}
