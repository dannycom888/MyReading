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
 *
 * The scan is also the PRIMARY source of the entry's page list
 * (v1.0.16): the walk holds live DocumentFile handles whose
 * listing is known-good (it just counted the images), so the
 * ordered child URIs are written into [ImagePageCache] right here.
 * Reconstructing the listing later from the stored URI string is
 * only a fallback — that round trip is what broke folder books in
 * v1.0.13–v1.0.15 (see TreeDocs).
 */
object LibraryScanner {

    fun scan(context: Context, rootUri: Uri, removed: Set<String>): List<BookEntry> {
        val root = try {
            DocumentFile.fromTreeUri(context, rootUri)
        } catch (t: Throwable) {
            null
        } ?: return emptyList()
        val out = ArrayList<BookEntry>()
        val pageCache = ImagePageCache(context.filesDir)
        try {
            walk(root, "", out, removed, pageCache)
        } catch (t: Throwable) {
            // Return whatever was collected before the failure.
        }
        return out.sortedWith(compareBy({ it.folder }, { it.title.lowercase() }))
    }

    private fun walk(
        dir: DocumentFile,
        folder: String,
        out: MutableList<BookEntry>,
        removed: Set<String>,
        pageCache: ImagePageCache,
    ) {
        val children = try {
            dir.listFiles()
        } catch (t: Throwable) {
            return
        }
        var imageCount = 0
        var imageBytes = 0L
        var imageModified = 0L
        var bookCount = 0
        // (name, uri) of this directory's image children — the page
        // list of the IMAGES entry synthesised below, in walk order
        // for now; sorted into page order when primed.
        val imageChildren = ArrayList<Pair<String, String>>()
        for (child in children) {
            try {
                if (child.isDirectory) {
                    val name = child.name ?: continue
                    val sub = if (folder.isEmpty()) name else "$folder/$name"
                    walk(child, sub, out, removed, pageCache)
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
                        imageChildren.add(name to child.uri.toString())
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
                // Prime the page table with the SAME identity the
                // entry carries (uri | total image bytes | newest
                // image mtime), so the reader and the cover loader
                // serve this exact list and never re-derive it from
                // the stored URI. putFolderChildren refuses empty
                // lists; qualifying means ≥3 images were counted.
                val ordered = imageChildren
                    .sortedWith(compareBy(ImageBooks.NATURAL_ORDER) { it.first })
                    .map { it.second }
                pageCache.putFolderChildren(dirUri, imageBytes, imageModified, ordered)
            }
        }
    }
}
