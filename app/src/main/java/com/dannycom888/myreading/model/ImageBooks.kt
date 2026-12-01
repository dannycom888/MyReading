package com.dannycom888.myreading.model

/**
 * The ids parsed out of a SAF documents URI by
 * [ImageBooks.docIdsOf]: the tree id (null for a bare document URI)
 * and the document id of the directory itself.
 */
data class DocIds(val treeId: String?, val documentId: String)

/**
 * Image-content book support (v1.0.13) — the pure decisions behind
 * the image-page reader, kept Android-free so they are unit-tested:
 *
 *  - which file names count as page images;
 *  - when a folder of images is ONE book (feature: folder-of-images);
 *  - the natural (numeric-aware) filename ordering comic pages use
 *    (page2 before page10);
 *  - the text-starvation floor: below it a "text" book is a blank
 *    book and must fail loudly instead of opening empty;
 *  - decode sampling for page bitmaps (width-driven, pixel-capped).
 */
object ImageBooks {

    val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif")

    fun isImageFile(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase() in IMAGE_EXTENSIONS

    /** Minimum direct image files for a folder to count as an image book. */
    const val MIN_FOLDER_IMAGES = 3

    /**
     * A folder whose direct contents are at least [MIN_FOLDER_IMAGES]
     * image files and ZERO supported book files is presented as one
     * image book (title = folder name, cover = first image). Real
     * book files or fewer images leave the folder a folder.
     */
    fun qualifiesAsImageBook(imageCount: Int, bookFileCount: Int): Boolean =
        imageCount >= MIN_FOLDER_IMAGES && bookFileCount == 0

    /** Extracted-text floor for the text reader, in trimmed chars. */
    const val MIN_READABLE_CHARS = 50

    /**
     * The ids inside a SAF documents URI, parsed from its DECODED
     * path segments (v1.0.16). The folder-of-images fix enumerates a
     * directory with DocumentsContract directly, which needs BOTH
     * ids spelled out — the tree id and the target folder's own
     * document id. Reconstructing them via DocumentFile.fromTreeUri
     * proved unreliable on device: in androidx.documentfile 1.0.1
     * fromTreeUri keeps the /document/ id ONLY when the framework's
     * DocumentsContract.isDocumentUri() recognises the stored URI,
     * and silently falls back to the TREE ROOT id otherwise, so
     * listFiles() enumerated the wrong directory and every folder
     * book came up empty. Parsing the segments ourselves removes
     * that branch entirely.
     *
     * Forms:
     *  - [tree, treeId, document, docId] → the scanner's stored
     *    form: treeId + the folder's docId;
     *  - [tree, treeId] → a plain tree URI: the folder IS the tree
     *    root, so docId = treeId;
     *  - [document, docId] → a bare document URI: no tree, docId
     *    only (treeId null);
     *  - anything else → null (not a documents URI we can list).
     */
    fun docIdsOf(pathSegments: List<String>): DocIds? = when {
        pathSegments.size == 4 && pathSegments[0] == "tree" &&
            pathSegments[2] == "document" ->
            DocIds(treeId = pathSegments[1], documentId = pathSegments[3])
        pathSegments.size == 2 && pathSegments[0] == "tree" ->
            DocIds(treeId = pathSegments[1], documentId = pathSegments[1])
        pathSegments.size == 2 && pathSegments[0] == "document" ->
            DocIds(treeId = null, documentId = pathSegments[1])
        else -> null
    }

    /**
     * True when a parsed text book has essentially no text — the
     * silent blank-book shape (an image comic routed to the text
     * reader, an empty TXT). Such books fail through the load-fail
     * funnel with a clear message instead of opening as one blank
     * page. Comic UMD's explicit-unsupported message is the model.
     */
    fun isTextStarved(text: String): Boolean =
        text.trim().length < MIN_READABLE_CHARS

    /**
     * Numeric-aware filename comparison: maximal digit runs compare
     * by numeric value (leading zeros ignored, longer run wins on
     * value ties broken by fewer leading zeros last), everything
     * else compares case-insensitively char by char. "p2.jpg" sorts
     * before "p10.jpg"; "001" before "01" before "1" at equal value
     * is NOT forced — equal-value runs fall through to the rest of
     * the string, then to a plain compare for total order.
     */
    fun naturalCompare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                var iEnd = i
                while (iEnd < a.length && a[iEnd].isDigit()) iEnd++
                var jEnd = j
                while (jEnd < b.length && b[jEnd].isDigit()) jEnd++
                val runA = a.substring(i, iEnd).trimStart('0')
                val runB = b.substring(j, jEnd).trimStart('0')
                if (runA.length != runB.length) return runA.length - runB.length
                val byValue = runA.compareTo(runB)
                if (byValue != 0) return byValue
                i = iEnd
                j = jEnd
            } else {
                val la = ca.lowercaseChar()
                val lb = cb.lowercaseChar()
                if (la != lb) return la - lb
                i++
                j++
            }
        }
        val rest = (a.length - i) - (b.length - j)
        if (rest != 0) return rest
        return a.compareTo(b)
    }

    val NATURAL_ORDER: Comparator<String> = Comparator { a, b -> naturalCompare(a, b) }

    fun sortedNames(names: List<String>): List<String> = names.sortedWith(NATURAL_ORDER)

    /**
     * Power-of-two decode sample for a page image of [srcW]×[srcH]
     * shown at [targetW] px wide: the largest sample whose width
     * still covers the target, then doubled further while the
     * sampled bitmap would exceed [MAX_PAGE_PIXELS] — a 100 MP scan
     * must not decode anywhere near full size. Returns 1 for
     * invalid input.
     */
    fun sampleForWidth(srcW: Int, srcH: Int, targetW: Int): Int {
        if (srcW <= 0 || srcH <= 0 || targetW <= 0) return 1
        var sample = 1
        while (sample <= (1 shl 19) && srcW / (sample * 2) >= targetW) {
            sample *= 2
        }
        while (sample <= (1 shl 19) &&
            (srcW / sample).toLong() * (srcH / sample) > MAX_PAGE_PIXELS
        ) {
            sample *= 2
        }
        return sample
    }

    /** ~12 MP: a 1800×6800 decoded page is already generous. */
    private const val MAX_PAGE_PIXELS = 12_000_000L
}
