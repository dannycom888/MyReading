package com.dannycom888.myreading.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.documentfile.provider.DocumentFile
import com.dannycom888.myreading.model.BookmarkFile

/**
 * Writes .mrb bookmark files into the phone-side "MyReading"
 * folder (v1.0.10). Two transports, in priority order:
 *
 * 1. MediaStore (API 29+, the normal path — the user's Note10+
 *    included): insert into MediaStore.Files with RELATIVE_PATH
 *    "Documents/MyReading/". Android creates the folder by itself;
 *    NO folder pick, NO storage permission, zero interaction.
 *    Existing entries with the same display name are found by
 *    query first and overwritten in place, so re-export refreshes
 *    instead of duplicating.
 *
 * 2. SAF fallback (pre-API 29 devices, or a MediaStore insert
 *    that failed — OEM quirks): the user picks a parent folder
 *    ONCE (persisted in Settings.bookmarkTreeUri); the app creates
 *    the "MyReading" subfolder inside it via DocumentFile and
 *    writes there. Once a tree is picked it stays the transport
 *    until it breaks, at which point the caller is told to re-pick.
 *
 * Every entry point is Throwable-guarded end to end and meant to
 * run on a background thread: a failed export degrades to a
 * [Result], never an exception, and NEVER blocks or undoes the
 * in-app bookmark save that triggered it.
 */
object BookmarkExporter {

    sealed class Result {
        data class Written(val count: Int) : Result()

        /** No usable folder yet (or the picked one died): ask the user to pick a parent folder. */
        object NeedsFolderPick : Result()

        object Failed : Result()
    }

    /** One bookmark plus its book's display title (drives the filename and the file's title field). */
    data class Item(val bookmark: Bookmark, val title: String)

    fun export(context: Context, settings: Settings, items: List<Item>): Result {
        if (items.isEmpty()) return Result.Written(0)
        val tree = settings.bookmarkTreeUri
        if (tree.isNotEmpty()) {
            return try {
                Result.Written(writeViaSaf(context, Uri.parse(tree), items))
            } catch (t: Throwable) {
                // Picked folder moved / grant lost: a re-pick is
                // the recovery, exactly like the first-run flow.
                Result.NeedsFolderPick
            }
        }
        if (BookmarkFile.preferMediaStore(Build.VERSION.SDK_INT)) {
            return try {
                Result.Written(writeViaMediaStore(context, items))
            } catch (t: Throwable) {
                Result.NeedsFolderPick
            }
        }
        return Result.NeedsFolderPick
    }

    // ---------------------------------------------------------- MediaStore

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun writeViaMediaStore(context: Context, items: List<Item>): Int {
        val resolver = context.contentResolver
        val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        // Snapshot of what's already in Documents/MyReading, so a
        // re-export overwrites our own entry instead of piling up
        // "name (1).mrb" duplicates.
        val existing = HashMap<String, Uri>()
        resolver.query(
            collection,
            arrayOf(
                MediaStore.Files.FileColumns._ID,
                MediaStore.Files.FileColumns.DISPLAY_NAME,
            ),
            "${MediaStore.Files.FileColumns.RELATIVE_PATH} IN (?, ?)",
            arrayOf(BookmarkFile.RELATIVE_PATH, BookmarkFile.RELATIVE_PATH.trimEnd('/')),
            null,
        )?.use { c ->
            val idIdx = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
            val nameIdx = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
            while (c.moveToNext()) {
                val name = c.getString(nameIdx) ?: continue
                existing[name] =
                    Uri.withAppendedPath(collection, c.getLong(idIdx).toString())
            }
        }
        val used = HashSet<String>()
        var written = 0
        for (item in items) {
            val data = BookmarkFile.dataOf(item.bookmark, item.title)
            val name = BookmarkFile.fileNameFor(data, used)
            used.add(name)
            val bytes = BookmarkFile.encode(data).toByteArray(Charsets.UTF_8)
            val target = existing[name] ?: run {
                val values = ContentValues().apply {
                    put(MediaStore.Files.FileColumns.DISPLAY_NAME, name)
                    put(MediaStore.Files.FileColumns.MIME_TYPE, BookmarkFile.MIME_TYPE)
                    put(MediaStore.Files.FileColumns.RELATIVE_PATH, BookmarkFile.RELATIVE_PATH)
                }
                resolver.insert(collection, values)
                    ?: throw IllegalStateException("MediaStore insert returned null")
            }
            resolver.openOutputStream(target, "wt")?.use { it.write(bytes) }
                ?: throw IllegalStateException("MediaStore openOutputStream returned null")
            written++
        }
        return written
    }

    // ---------------------------------------------------------- SAF fallback

    private fun writeViaSaf(context: Context, treeUri: Uri, items: List<Item>): Int {
        val tree = DocumentFile.fromTreeUri(context, treeUri)
            ?: throw IllegalStateException("cannot resolve picked tree")
        val folder = tree.findFile(BookmarkFile.FOLDER_NAME)?.takeIf { it.isDirectory }
            ?: tree.createDirectory(BookmarkFile.FOLDER_NAME)
            ?: throw IllegalStateException("cannot create MyReading folder")
        val used = HashSet<String>()
        var written = 0
        for (item in items) {
            val data = BookmarkFile.dataOf(item.bookmark, item.title)
            val name = BookmarkFile.fileNameFor(data, used)
            used.add(name)
            val bytes = BookmarkFile.encode(data).toByteArray(Charsets.UTF_8)
            val doc = folder.findFile(name)
                ?: folder.createFile(BookmarkFile.MIME_TYPE, name)
                ?: throw IllegalStateException("cannot create bookmark file")
            context.contentResolver.openOutputStream(doc.uri, "wt")?.use { it.write(bytes) }
                ?: throw IllegalStateException("SAF openOutputStream returned null")
            written++
        }
        return written
    }
}
