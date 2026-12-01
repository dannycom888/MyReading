package com.dannycom888.myreading.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.dannycom888.myreading.model.ImageBooks

/**
 * Shared live enumeration of a scanner directory URI — the LAST
 * resort behind the scanner-primed [ImagePageCache] list, used by
 * both consumers of an IMAGES entry (the cover loader and the image
 * reader) so they cannot diverge.
 *
 * History, and why this looks the way it does:
 *  - v1.0.13 opened stored directory URIs with
 *    DocumentFile.fromSingleUri; a single-document handle's
 *    listFiles() throws UnsupportedOperationException by design
 *    (verified in the 1.0.1 bytecode), which cost folder books
 *    their covers and made them fail to open at all.
 *  - v1.0.14 switched to DocumentFile.fromTreeUri — still broken
 *    on device. Reading the androidx.documentfile 1.0.1 bytecode
 *    (DocumentFile.fromTreeUri; there is no DocumentsContractApi21
 *    / prepareTreeUri indirection in 1.0.1) shows why it cannot be
 *    trusted with a stored URI: it starts from
 *    getTreeDocumentId(uri) — the TREE ROOT — and adopts the
 *    /document/ id ONLY if the framework's
 *    DocumentsContract.isDocumentUri(context, uri) recognises the
 *    URI; when it doesn't, the handle silently points at the tree
 *    root and TreeDocumentFile.listFiles() enumerates the root
 *    instead of the target folder. listFiles() also swallows every
 *    query exception into an empty result, so the wrong-directory
 *    enumeration is indistinguishable from "no images here": the
 *    root's children are subdirectories, the image filter drops
 *    them all, and the book opens with zero pages.
 *
 * PINNED RULE (v1.0.16): never reconstruct a directory handle from
 * a stored URI through DocumentFile tree semantics. Parse BOTH ids
 * out of the URI ourselves ([ImageBooks.docIdsOf]) and enumerate
 * with DocumentsContract.buildChildDocumentsUriUsingTree(treeUri,
 * folderDocId) + a ContentResolver query — the same children URI
 * the framework itself builds, with the parent id explicit.
 */
object TreeDocs {

    /**
     * The directory's direct image-file children as URIs, in the
     * natural (numeric-aware) filename order the image reader pages
     * in. Empty when the directory cannot be listed (unparseable
     * URI, provider error) — callers treat an empty live listing as
     * an error, never as a cacheable result.
     */
    fun listImageChildren(context: Context, dirUri: Uri): List<Uri> {
        val ids = ImageBooks.docIdsOf(dirUri.pathSegments) ?: return emptyList()
        val childrenUri = if (ids.treeId != null) {
            DocumentsContract.buildChildDocumentsUriUsingTree(dirUri, ids.documentId)
        } else {
            DocumentsContract.buildChildDocumentsUri(dirUri.authority, ids.documentId)
        }
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        val found = ArrayList<Pair<String, Uri>>()
        try {
            context.contentResolver.query(childrenUri, projection, null, null, null)
                ?.use { cursor ->
                    val idCol =
                        cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    if (idCol < 0) return emptyList()
                    val nameCol =
                        cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeCol =
                        cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    while (cursor.moveToNext()) {
                        val childId = cursor.getString(idCol) ?: continue
                        val mime = if (mimeCol >= 0) {
                            cursor.getString(mimeCol) ?: ""
                        } else {
                            ""
                        }
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) continue
                        val name = if (nameCol >= 0) {
                            cursor.getString(nameCol) ?: ""
                        } else {
                            ""
                        }
                        if (!ImageBooks.isImageFile(name)) continue
                        val childUri = if (ids.treeId != null) {
                            DocumentsContract.buildDocumentUriUsingTree(dirUri, childId)
                        } else {
                            DocumentsContract.buildDocumentUri(dirUri.authority, childId)
                        }
                        found.add(name to childUri)
                    }
                }
        } catch (t: Throwable) {
            return emptyList()
        }
        return found
            .sortedWith(compareBy(ImageBooks.NATURAL_ORDER) { it.first })
            .map { it.second }
    }
}
