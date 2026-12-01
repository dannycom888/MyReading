package com.dannycom888.myreading.data

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.dannycom888.myreading.model.ImageBooks

/**
 * Shared access to scanner directory URIs (v1.0.14).
 *
 * PINNED RULE: directory URIs stored by the scanner are TREE-form
 * (`content://…/tree/<treeId>/document/<docId>`, from the SAF tree
 * walk). Always open them with [DocumentFile.fromTreeUri] — NEVER
 * [DocumentFile.fromSingleUri]: a single-document handle's
 * `listFiles()` throws UnsupportedOperationException by design,
 * which in v1.0.13 silently cost folder-of-images books their real
 * covers (swallowed → placeholder) and made them fail to open at
 * all (thrown in the reader's provider constructor). Both consumers
 * of an IMAGES entry — the cover loader and the image reader —
 * come through here so they cannot diverge again.
 */
object TreeDocs {

    /**
     * The directory's direct image-file children, in the natural
     * (numeric-aware) filename order the image reader pages in.
     * Empty when the directory cannot be listed.
     */
    fun listImageChildren(context: Context, dirUri: Uri): List<DocumentFile> =
        (DocumentFile.fromTreeUri(context, dirUri)?.listFiles()?.toList()
            ?: emptyList())
            .filter { it.isFile && ImageBooks.isImageFile(it.name ?: "") }
            .sortedWith(compareBy(ImageBooks.NATURAL_ORDER) { it.name ?: "" })
}
