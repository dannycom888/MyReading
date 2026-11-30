package com.dannycom888.myreading.model

/**
 * Auto-open decision (v1.0.8): on a fresh launch, reopen the book
 * the user was last reading instead of landing on the bookshelf.
 * The reader restores the saved position from progress exactly as
 * when the book is tapped on the shelf, so this object only decides
 * WHETHER and WHICH — pure, JVM-tested; the activity and the
 * readers supply the persisted marker and the library index.
 */
object AutoOpen {

    /**
     * The book to auto-open, or null to land on the shelf:
     * - no marker (first-ever launch, or nothing read yet), or
     * - the marked book is no longer in the library index — deleted
     *   or moved on disk, or removed from the shelf in-app.
     * Either way the shelf is the landing: never a dead end. (If the
     * file vanished but a stale index entry remains, the reader's
     * own load-failure path shows 打开失败 and finishes back to the
     * shelf, and the next rescan drops the entry for good.)
     */
    fun target(lastReadUri: String, books: List<BookEntry>): BookEntry? {
        if (lastReadUri.isEmpty()) return null
        return books.firstOrNull { it.uriString == lastReadUri }
    }
}
