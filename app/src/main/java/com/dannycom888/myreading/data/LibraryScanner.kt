package com.dannycom888.myreading.data

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.dannycom888.myreading.model.BookEntry
import com.dannycom888.myreading.model.BookFormat
import com.dannycom888.myreading.model.ImageBooks

/**
 * Recursive SAF scan of the picked books root. Incremental by design:
 * entries whose uri/size/lastModified match the cached index are reused
 * as-is, and the caller shows the cached shelf immediately while this
 * runs in the background. Read-only — files are never written or deleted.
 *
 * Folder-of-images (v1.0.13): a directory whose DIRECT contents are
 * ≥ [ImageBooks.MIN_FOLDER_IMAGES] image files and zero supported
 * book files additionally yields ONE synthesised
 * [BookFormat.IMAGES] entry for the directory itself (folder = the
 * directory's own path, uri = the directory's uri, title = the
 * directory name). The shelf collapses such a child into a book
 * (see ShelfGrouping.collapsedImageBook); the reader opens the
 * directory's images in natural filename order. Recursion into
 * subdirectories is unchanged — a mixed folder stays a folder and
 * any image-only grandchild still collapses at its own level.
 */
object LibraryScanner {

    fun scan(context: Context, rootUri: Uri, removed: Set<String>): List<BookEntry> {
        val root = try {
            DocumentFile.fromTreeUri(context, rootUri)
        } catch (t: Throwable) {
            null
        } ?: return emptyList()
        val out = ArrayList<BookEntry>()
        try {
            walk(root, "", out, removed)
        } catch (t: Throwable) {
            // Return whatever was collected before the failure.
        }
        return out.sortedWith(compareBy({ it.folder }, { it.title.lowercase() }))
    }

    private fun walk(dir: DocumentFile, folder: String, out: MutableList<BookEntry>, removed: Set<String>) {
        val children = try {
            dir.listFiles()
        } catch (t: Throwable) {
            return
        }
        var imageCount = 0
        var imageBytes = 0L
        var imageModified = 0L
        var bookCount = 0
        for (child in children) {
            try {
                if (child.isDirectory) {
                    val name = child.name ?: continue
                    val sub = if (folder.isEmpty()) name else "$folder/$name"
                    walk(child, sub, out, removed)
                } else if (child.isFile) {
                    val name = child.name ?: continue
                    val format = BookEntry.formatOf(name)
                    if (format != null) {
                        bookCount++
                        val uriString = child.uri.toString()
                        if (uriString in removed) continue
                        out.add(
                            BookEntry(
                                uriString = uriString,
                                title = BookEntry.titleOf(name),
                                format = format,
                                folder = folder,
                                size = child.length(),
                                lastModified = child.lastModified(),
                            )
                        )
                    } else if (ImageBooks.isImageFile(name)) {
                        imageCount++
                        imageBytes += child.length()
                        imageModified = maxOf(imageModified, child.lastModified())
                    }
                }
            } catch (t: Throwable) {
                // One unreadable entry must not kill the whole scan.
            }
        }
        // This directory itself, as one image book.
        if (ImageBooks.qualifiesAsImageBook(imageCount, bookCount)) {
            val dirUri = dir.uri.toString()
            if (dirUri !in removed) {
                out.add(
                    BookEntry(
                        uriString = dirUri,
                        title = dir.name ?: folder.substringAfterLast('/'),
                        format = BookFormat.IMAGES,
                        folder = folder,
                        size = imageBytes,
                        lastModified = imageModified,
                    )
                )
            }
        }
    }
}
