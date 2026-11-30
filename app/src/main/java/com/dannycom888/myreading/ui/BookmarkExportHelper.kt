package com.dannycom888.myreading.ui

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.widget.Toast
import com.dannycom888.myreading.R
import com.dannycom888.myreading.data.Bookmark
import com.dannycom888.myreading.data.BookmarkExporter
import com.dannycom888.myreading.data.Store
import com.dannycom888.myreading.model.BookmarkFile
import kotlin.concurrent.thread

/**
 * The reader-side flow around [BookmarkExporter] (v1.0.10),
 * shared by both reader activities:
 *
 * - after a bookmark is added: file it SILENTLY — on API 29+ the
 *   MediaStore path needs no interaction at all;
 * - 「导出全部书签」: backfill files for every bookmark in the app
 *   (all books — the button lives in a per-book dialog, but the
 *   point of the folder is a complete shelf-side set, and one tap
 *   should sync it whole), with a count toast;
 * - only when no transport works (pre-API 29 device, a failed
 *   MediaStore insert, or a picked folder that has since died)
 *   does it fall back to the one-time SAF parent-folder pick. If
 *   the user cancels the pick, the in-app bookmarks stand and the
 *   export is skipped quietly — the bookmarks dialog keeps a
 *   status line saying the folder isn't set.
 *
 * A pick is launched at most once per export batch: a batch that
 * still fails after a successful pick reports failure instead of
 * looping the picker.
 */
class BookmarkExportHelper(
    private val activity: Activity,
    private val store: Store,
) {

    private var pending: List<BookmarkExporter.Item> = emptyList()
    private var pendingToastOnDone = false
    private var pickLaunched = false

    /** File one freshly added bookmark; no UI unless a folder pick becomes necessary. */
    fun afterBookmarkAdded(bookmark: Bookmark, currentBookTitle: String) {
        enqueue(listOf(BookmarkExporter.Item(bookmark, currentBookTitle)), toastOnDone = false)
    }

    /** Backfill: one file per bookmark in the whole app. */
    fun exportAll() {
        if (store.bookmarks.isEmpty()) {
            Toast.makeText(activity, R.string.no_bookmarks, Toast.LENGTH_SHORT).show()
            return
        }
        val items = store.bookmarks.map { b ->
            BookmarkExporter.Item(
                b,
                store.books.firstOrNull { it.uriString == b.bookId }?.title ?: "",
            )
        }
        enqueue(items, toastOnDone = true)
    }

    private fun enqueue(items: List<BookmarkExporter.Item>, toastOnDone: Boolean) {
        if (items.isEmpty()) return
        pickLaunched = false
        runExport(items, toastOnDone)
    }

    private fun runExport(items: List<BookmarkExporter.Item>, toastOnDone: Boolean) {
        thread {
            val result = try {
                BookmarkExporter.export(activity, store.settings, items)
            } catch (t: Throwable) {
                BookmarkExporter.Result.Failed
            }
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                when (result) {
                    is BookmarkExporter.Result.Written ->
                        if (toastOnDone) {
                            Toast.makeText(
                                activity,
                                activity.getString(R.string.bookmark_exported, result.count),
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    BookmarkExporter.Result.NeedsFolderPick ->
                        if (!pickLaunched) {
                            pickLaunched = true
                            pending = items
                            pendingToastOnDone = toastOnDone
                            Toast.makeText(
                                activity, R.string.bookmark_pick_folder,
                                Toast.LENGTH_LONG,
                            ).show()
                            pickFolder()
                        } else if (toastOnDone) {
                            Toast.makeText(
                                activity, R.string.bookmark_export_failed,
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    BookmarkExporter.Result.Failed ->
                        if (toastOnDone) {
                            Toast.makeText(
                                activity, R.string.bookmark_export_failed,
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                }
            }
        }
    }

    /** Launch the one-time SAF parent-folder pick (fallback transport only). */
    fun pickFolder() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            )
        }
        try {
            @Suppress("DEPRECATION")
            activity.startActivityForResult(intent, REQ_PICK_BOOKMARK_TREE)
        } catch (t: Throwable) {
            Toast.makeText(activity, R.string.bookmark_export_failed, Toast.LENGTH_SHORT)
                .show()
        }
    }

    /** Forward from the host activity's onActivityResult; true when consumed. */
    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (requestCode != REQ_PICK_BOOKMARK_TREE) return false
        if (resultCode == Activity.RESULT_OK) {
            val uri = data?.data
            if (uri != null) {
                try {
                    activity.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    )
                } catch (t: Throwable) {
                    // Grant may already be held; the write attempt decides.
                }
                store.settings.bookmarkTreeUri = uri.toString()
                store.saveSettings()
                val items = pending
                val toastOnDone = pendingToastOnDone
                pending = emptyList()
                if (items.isNotEmpty()) runExport(items, toastOnDone)
            }
        } else {
            // Cancelled: in-app bookmarks stand; files are skipped.
            pending = emptyList()
        }
        return true
    }

    // ---------------------------------------------------------- dialog status

    /** True when the SAF fallback folder is the active transport. */
    fun usesSafFolder(): Boolean = store.settings.bookmarkTreeUri.isNotEmpty()

    /** True when files land in Documents/MyReading automatically (API 29+, no SAF pick). */
    fun usesAutoFolder(): Boolean =
        !usesSafFolder() && BookmarkFile.preferMediaStore(Build.VERSION.SDK_INT)

    /** Status line for the bookmarks dialogs. */
    fun folderStatusRes(): Int = when {
        usesSafFolder() -> R.string.bookmark_folder_saf
        usesAutoFolder() -> R.string.bookmark_folder_auto
        else -> R.string.bookmark_folder_unset
    }

    /** The status line is tappable whenever (re)picking a folder is meaningful. */
    fun folderStatusTappable(): Boolean = !usesAutoFolder()

    companion object {
        const val REQ_PICK_BOOKMARK_TREE = 7332
    }
}
