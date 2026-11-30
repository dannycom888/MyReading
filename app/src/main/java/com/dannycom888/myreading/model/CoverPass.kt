package com.dannycom888.myreading.model

/**
 * Planning for the full-library cover fingerprint pass (v1.0.8).
 *
 * v1.0.7's template detection was correct but only ever ran as a
 * side effect of the user browsing: a book's cover was fingerprinted
 * when its shelf cell happened to load, so on first use the
 * library-wide template groups took as long as the user's browsing
 * took to reach every folder (on the user's phone: many UMD books
 * sat on their red template cover, title-less, for up to an hour).
 * The pass fixes the TRIGGER, not the grouping: it walks the whole
 * library once in the background and fingerprints every book, so
 * the groups form within minutes of first launch.
 *
 * This object is the pass's pure decision logic — which books are
 * still owed a fingerprint attempt, and how the work chunks by
 * folder — kept Android-free so it is JVM-tested. The runner lives
 * in data/CoverLibraryPass.kt.
 */
object CoverPassPlanner {

    /**
     * Identity of one physical book file: the same key the cover
     * caches and the template registry use (uri | lastModified |
     * size). Replace the file and the identity changes, so the book
     * re-enters the pass exactly once; leave it alone and it never
     * re-enters.
     */
    fun identityOf(book: BookEntry): String =
        book.uriString + "|" + book.lastModified + "|" + book.size

    /**
     * Books still needing a fingerprint attempt, in input (scan)
     * order: those whose identity is in NEITHER the fingerprint
     * registry NOR the pass's attempted set. The attempted set is
     * what makes the pass idempotent for coverless books (TXT, or a
     * book whose cover extraction yields nothing): they can never
     * enter the registry, so without it they would be re-extracted
     * on every launch forever. Duplicate identities in the input
     * collapse to their first occurrence.
     */
    fun pending(books: List<BookEntry>, doneIdentities: Set<String>): List<BookEntry> {
        val seen = HashSet<String>()
        val out = ArrayList<BookEntry>()
        for (b in books) {
            val id = identityOf(b)
            if (id in doneIdentities) continue
            if (!seen.add(id)) continue
            out.add(b)
        }
        return out
    }

    /** True when a pass over [books] would have nothing to do. */
    fun isComplete(books: List<BookEntry>, doneIdentities: Set<String>): Boolean =
        pending(books, doneIdentities).isEmpty()

    /**
     * Split [pending] into consecutive same-folder chunks, so the
     * runner can persist progress and refresh the shelf one
     * folder's worth of books at a time. (Scan order is folder-major,
     * so in practice each chunk is exactly one folder.)
     */
    fun chunkByFolder(pending: List<BookEntry>): List<List<BookEntry>> {
        val out = ArrayList<List<BookEntry>>()
        var current = ArrayList<BookEntry>()
        var folder: String? = null
        for (b in pending) {
            if (folder != null && b.folder != folder) {
                out.add(current)
                current = ArrayList()
            }
            current.add(b)
            folder = b.folder
        }
        if (current.isNotEmpty()) out.add(current)
        return out
    }
}
