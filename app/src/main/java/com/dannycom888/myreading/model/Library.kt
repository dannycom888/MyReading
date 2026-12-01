package com.dannycom888.myreading.model

enum class BookFormat {
    TXT, EPUB, PDF, MOBI, UMD,

    /** BUKA comic package (v1.0.13): a "buka2" container of raw page images. */
    BUKA,

    /**
     * A folder whose direct contents are page images (v1.0.13): the
     * folder itself is the book, its images the pages. Has no file
     * extension — [BookEntry.formatOf] never returns it; the scanner
     * synthesises these entries from folder contents.
     */
    IMAGES,

    /** Word document, OOXML zip package (v1.0.13): a text book. */
    DOCX,

    /** Legacy Word document, OLE2 binary (v1.0.13): a text book. */
    DOC,

    /** Photoshop document (v1.0.13): its merged composite is one image page. */
    PSD,
}

data class BookEntry(
    val uriString: String,
    val title: String,
    val format: BookFormat,
    /** Folder of the book relative to the books root; "" = loose in root. */
    val folder: String,
    val size: Long,
    val lastModified: Long,
) {
    val id: String get() = uriString

    companion object {
        fun formatOf(name: String): BookFormat? = when (name.substringAfterLast('.', "").lowercase()) {
            "txt" -> BookFormat.TXT
            "epub" -> BookFormat.EPUB
            "pdf" -> BookFormat.PDF
            "mobi" -> BookFormat.MOBI
            "umd" -> BookFormat.UMD
            "buka" -> BookFormat.BUKA
            "docx" -> BookFormat.DOCX
            "doc" -> BookFormat.DOC
            "psd" -> BookFormat.PSD
            else -> null
        }

        fun titleOf(name: String): String = name.substringBeforeLast('.', name)
    }
}

/**
 * Shelf grouping by folder — the user's own on-disk organisation IS the
 * classification. Pure functions so they are unit-testable.
 */
object ShelfGrouping {

    /** Immediate subfolders of [folder] that contain books (directly or deeper). */
    fun childFolders(books: List<BookEntry>, folder: String): List<String> {
        val prefix = if (folder.isEmpty()) "" else "$folder/"
        val out = sortedSetOf<String>()
        for (b in books) {
            if (b.folder == folder) continue
            if (b.folder.startsWith(prefix)) {
                val rest = b.folder.removePrefix(prefix)
                out.add(prefix + rest.substringBefore('/'))
            }
        }
        return out.toList()
    }

    /** Books sitting directly in [folder]. */
    fun booksIn(books: List<BookEntry>, folder: String): List<BookEntry> =
        books.filter { it.folder == folder }.sortedBy { it.title.lowercase() }

    /**
     * Folder-of-images collapse (v1.0.13): when the ONLY book under
     * child folder [childPath] is that folder's own [BookFormat.IMAGES]
     * entry, the parent listing presents the child as that book (its
     * first-image cover) instead of as a folder tile — one thing, one
     * tile. Any other content under the child (real books, deeper
     * folders with books, more than the single images entry) keeps it
     * a folder. Applies at every depth, since it is evaluated per
     * listing from the flat book list.
     */
    fun collapsedImageBook(books: List<BookEntry>, childPath: String): BookEntry? {
        var only: BookEntry? = null
        for (b in books) {
            if (b.folder == childPath || b.folder.startsWith("$childPath/")) {
                if (only != null) return null
                only = b
            }
        }
        val entry = only ?: return null
        return if (entry.format == BookFormat.IMAGES && entry.folder == childPath) entry else null
    }

    /** Total book count under [folder], including nested folders. */
    fun countUnder(books: List<BookEntry>, folder: String): Int {
        if (folder.isEmpty()) return books.size
        return books.count { it.folder == folder || it.folder.startsWith("$folder/") }
    }

    fun displayName(folder: String): String = folder.substringAfterLast('/')

    fun parentOf(folder: String): String = folder.substringBeforeLast('/', "")
}
