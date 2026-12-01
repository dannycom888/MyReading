package com.dannycom888.myreading.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import com.dannycom888.myreading.model.BookmarkFile
import java.io.File
import java.io.FileOutputStream

/**
 * Appends an image-book open-failure record (v1.0.17, see
 * model/OpenDiagnostic) to 打开失败日志.txt where the user can
 * find and send it: Documents/MyReading/ — the same MediaStore
 * route the .mrb bookmark files use (MediaStore.Files +
 * RELATIVE_PATH, API 29+, no folder pick, no storage permission).
 * An existing log is appended to ("wa"); the first failure
 * inserts it. Any failure of that route falls back to a
 * same-named file in filesDir. Throwable-guarded end to end and
 * meant for a background thread: a failed log write degrades to
 * a marker string, never an exception — the failure dialog must
 * still show.
 *
 * Returns a human-readable description of where the record
 * landed, for the dialog and the caller's own reporting.
 */
object OpenFailureLog {

    const val FILE_NAME = "打开失败日志.txt"

    fun append(context: Context, filesDir: File, record: String): String {
        if (BookmarkFile.preferMediaStore(Build.VERSION.SDK_INT)) {
            try {
                return appendViaMediaStore(context, record)
            } catch (t: Throwable) {
                // OEM MediaStore quirk: fall through to filesDir.
            }
        }
        return try {
            val f = File(filesDir, FILE_NAME)
            FileOutputStream(f, true).use {
                it.write(record.toByteArray(Charsets.UTF_8))
            }
            "App 内部存储/$FILE_NAME"
        } catch (t: Throwable) {
            "日志写入失败"
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun appendViaMediaStore(context: Context, record: String): String {
        val resolver = context.contentResolver
        val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        var existing: Uri? = null
        resolver.query(
            collection,
            arrayOf(MediaStore.Files.FileColumns._ID),
            "${MediaStore.Files.FileColumns.RELATIVE_PATH} IN (?, ?) AND " +
                "${MediaStore.Files.FileColumns.DISPLAY_NAME} = ?",
            arrayOf(
                BookmarkFile.RELATIVE_PATH,
                BookmarkFile.RELATIVE_PATH.trimEnd('/'),
                FILE_NAME,
            ),
            null,
        )?.use { c ->
            if (c.moveToFirst()) {
                existing = Uri.withAppendedPath(
                    collection,
                    c.getLong(0).toString(),
                )
            }
        }
        val target = existing ?: run {
            val values = ContentValues().apply {
                put(MediaStore.Files.FileColumns.DISPLAY_NAME, FILE_NAME)
                put(MediaStore.Files.FileColumns.MIME_TYPE, "text/plain")
                put(MediaStore.Files.FileColumns.RELATIVE_PATH, BookmarkFile.RELATIVE_PATH)
            }
            resolver.insert(collection, values)
                ?: throw IllegalStateException("MediaStore insert returned null")
        }
        // "wa": append when the entry already exists; on a fresh
        // insert it writes at offset 0, which is the same thing.
        resolver.openOutputStream(target, "wa")?.use {
            it.write(record.toByteArray(Charsets.UTF_8))
        } ?: throw IllegalStateException("MediaStore openOutputStream returned null")
        return "Documents/MyReading/$FILE_NAME"
    }
}
