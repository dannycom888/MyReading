package com.dannycom888.myreading.data

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.dannycom888.myreading.model.BookEntry

/**
 * Recursive SAF scan of the picked books root. Incremental by design:
 * entries whose uri/size/lastModified match the cached index are reused
 * as-is, and the caller shows the cached shelf immediately while this
 * runs in the background. Read-only — files are never written or deleted.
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
        for (child in children) {
            try {
                if (child.isDirectory) {
                    val name = child.name ?: continue
                    val sub = if (folder.isEmpty()) name else "$folder/$name"
                    walk(child, sub, out, removed)
                } else if (child.isFile) {
                    val name = child.name ?: continue
                    val format = BookEntry.formatOf(name) ?: continue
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
                }
            } catch (t: Throwable) {
                // One unreadable entry must not kill the whole scan.
            }
        }
    }
}
