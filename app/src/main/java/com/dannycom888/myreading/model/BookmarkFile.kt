package com.dannycom888.myreading.model

import com.dannycom888.myreading.data.Bookmark
import java.util.Locale

/**
 * Bookmark FILES (v1.0.10): every in-app bookmark also exists as a
 * small file in a phone-side "MyReading" folder, so the user can
 * tap the file in a file manager and land back in the app at that
 * exact position. This object is the pure half — the file format,
 * the human-readable filename, and the open-intent resolution —
 * JVM-tested; the Android half (MediaStore / SAF writes, intent
 * plumbing) lives in data/BookmarkExporter and the activities.
 *
 * The file is a single JSON object (parsed with [MiniJson], the
 * same dependency-free parser Translate uses):
 *   {"v":1, "book":<library uri>, "title":..., "chapter":N,
 *    "offset":N, "pdfPage":N, "percent":D, "chapterTitle":...,
 *    "snippet":..., "created":epochMillis}
 * Only "book" is load-bearing; every other field defaults, so a
 * hand-trimmed or future-version file still resolves.
 *
 * The files are INDEPENDENT copies: deleting a .mrb never deletes
 * the in-app bookmark, and deleting the bookmark never touches
 * the file (it just stops being refreshed on re-export).
 */
object BookmarkFile {

    const val EXTENSION = ".mrb"

    /** MIME recorded in MediaStore for files we write; the VIEW intent filter matches on it. */
    const val MIME_TYPE = "application/x-myreading-bookmark"

    const val FOLDER_NAME = "MyReading"

    /** MediaStore RELATIVE_PATH for the zero-interaction write path. */
    const val RELATIVE_PATH = "Documents/MyReading/"

    /** MediaStore.Files + RELATIVE_PATH writes need API 29 (Android 10). */
    const val MEDIASTORE_MIN_SDK = 29

    /**
     * True when the zero-interaction MediaStore path is available
     * on this device. The user's Note10+ (Android 10–12) always
     * qualifies; anything older — or a failed MediaStore insert —
     * falls back to the one-time SAF folder pick.
     */
    fun preferMediaStore(sdkInt: Int): Boolean = sdkInt >= MEDIASTORE_MIN_SDK

    data class Data(
        val bookUri: String,
        val title: String,
        val chapterIndex: Int,
        val charOffset: Int,
        val pdfPage: Int,
        val percent: Double,
        val chapterTitle: String,
        val snippet: String,
        val createdAt: Long,
    )

    fun dataOf(b: Bookmark, title: String): Data = Data(
        bookUri = b.bookId,
        title = title,
        chapterIndex = b.chapterIndex,
        charOffset = b.charOffset,
        pdfPage = b.pdfPage,
        percent = b.percent,
        chapterTitle = b.chapterTitle,
        snippet = b.snippet,
        createdAt = b.createdAt,
    )

    // ------------------------------------------------------------ format

    private fun esc(s: String): String {
        val sb = StringBuilder(s.length + 8)
        for (c in s) when (c) {
            '"' -> sb.append("\\\"")
            '\\' -> sb.append("\\\\")
            '\n' -> sb.append("\\n")
            '\r' -> sb.append("\\r")
            '\t' -> sb.append("\\t")
            else -> if (c < ' ') sb.append("\\u%04x".format(c.code)) else sb.append(c)
        }
        return sb.toString()
    }

    fun encode(d: Data): String {
        val sb = StringBuilder(256)
        sb.append("{\"v\":1")
        sb.append(",\"book\":\"").append(esc(d.bookUri)).append('"')
        sb.append(",\"title\":\"").append(esc(d.title)).append('"')
        sb.append(",\"chapter\":").append(d.chapterIndex)
        sb.append(",\"offset\":").append(d.charOffset)
        sb.append(",\"pdfPage\":").append(d.pdfPage)
        sb.append(",\"percent\":").append(d.percent)
        sb.append(",\"chapterTitle\":\"").append(esc(d.chapterTitle)).append('"')
        sb.append(",\"snippet\":\"").append(esc(d.snippet)).append('"')
        sb.append(",\"created\":").append(d.createdAt)
        sb.append('}')
        return sb.toString()
    }

    /** Parse a bookmark file's text; null when it isn't one of ours. */
    fun decode(text: String): Data? {
        val root = MiniJson.parse(text) as? Map<*, *> ?: return null
        fun str(k: String): String? = root[k] as? String
        fun num(k: String): Double? = (root[k] as? Number)?.toDouble()
        val book = str("book")?.takeIf { it.isNotEmpty() } ?: return null
        return Data(
            bookUri = book,
            title = str("title") ?: "",
            chapterIndex = num("chapter")?.toInt() ?: 0,
            charOffset = num("offset")?.toInt() ?: 0,
            pdfPage = num("pdfPage")?.toInt() ?: 0,
            percent = num("percent") ?: 0.0,
            chapterTitle = str("chapterTitle") ?: "",
            snippet = str("snippet") ?: "",
            createdAt = num("created")?.toLong() ?: 0L,
        )
    }

    // ------------------------------------------------------------ filename

    private val ILLEGAL = "\\/:*?\"<>|"

    /**
     * Make one filename part filesystem-safe: illegal and control
     * characters become spaces, runs of whitespace collapse, and
     * leading/trailing dots and spaces (hostile on FAT/exFAT and
     * Windows shares) are stripped.
     */
    fun sanitize(part: String): String {
        val sb = StringBuilder(part.length)
        for (c in part) {
            sb.append(if (c in ILLEGAL || c.isISOControl()) ' ' else c)
        }
        return sb.toString()
            .replace(Regex("\\s+"), " ")
            .trim()
            .trim('.', ' ')
    }

    /**
     * 《书名》-章节-百分比.mrb — recognisable at a glance in a file
     * manager. [usedNames] are the names already handed out in this
     * export batch; collisions get a " (2)", " (3)"… suffix. (A
     * name that exists in the folder from an EARLIER export is not
     * in [usedNames] and is deliberately reused — the writer
     * overwrites that entry, which is what makes re-export a
     * refresh instead of a pile of duplicates.)
     */
    fun fileNameFor(d: Data, usedNames: Set<String>): String {
        val title = sanitize(d.title).ifEmpty { "书签" }
        val chapter = sanitize(d.chapterTitle)
        val pct = String.format(Locale.US, "%.1f%%", d.percent)
        var base = "《$title》"
        if (chapter.isNotEmpty()) base += "-$chapter"
        base += "-$pct"
        if (base.length > 90) base = base.substring(0, 90).trimEnd().trimEnd('-')
        var name = base + EXTENSION
        var n = 2
        while (name in usedNames) {
            name = "$base (${n++})$EXTENSION"
        }
        return name
    }

    // ------------------------------------------------------------ opening

    /**
     * Open-intent resolution: the book a bookmark file points at,
     * or null when it has left the library index (deleted, moved,
     * removed from the shelf). The caller stamps the file's
     * position into the book's saved progress — the same contract
     * as tapping the bookmark inside the app — and opens it.
     */
    fun resolve(d: Data, books: List<BookEntry>): BookEntry? =
        books.firstOrNull { it.uriString == d.bookUri }
}
