package com.dannycom888.myreading.model

enum class BookFormat { TXT, EPUB, PDF, MOBI, UMD }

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

    /** Total book count under [folder], including nested folders. */
    fun countUnder(books: List<BookEntry>, folder: String): Int {
        if (folder.isEmpty()) return books.size
        return books.count { it.folder == folder || it.folder.startsWith("$folder/") }
    }

    fun displayName(folder: String): String = folder.substringAfterLast('/')

    fun parentOf(folder: String): String = folder.substringBeforeLast('/', "")
}
