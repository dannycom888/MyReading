package com.dannycom888.myreading.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import com.dannycom888.myreading.model.BookEntry
import com.dannycom888.myreading.model.BookFormat
import com.dannycom888.myreading.model.EpubParser
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest

/**
 * Cover thumbnails cached as PNGs in cacheDir/covers. EPUB/MOBI/UMD →
 * embedded cover, PDF → first page, TXT / no cover → generated
 * placeholder (big title + author from the format's metadata, itself
 * disk-cached under a separate key). Covers keep their natural aspect
 * ratio, fitted inside [W]×[H]. Call from a background thread.
 *
 * Crash-hardened (v1.0.2): every entry point catches [Throwable] — not
 * just [Exception] — because the original folder-open crash was an
 * [OutOfMemoryError] escaping `catch (Exception)` on a pool thread.
 * File reads and bitmap decodes are size-capped so one huge or
 * malformed book can never take the shelf down with it; worst case it
 * shows the generated placeholder.
 */
object Covers {

    private const val W = 300
    private const val H = 420

    /** Books larger than this are not read into memory for a cover. */
    private const val MAX_BOOK_BYTES = 128 * 1024 * 1024

    /** A folder-of-images cover reads its first page whole; cap it. */
    private const val MAX_IMAGE_COVER_BYTES = 32 * 1024 * 1024

    /** Decoded covers are sampled down to at most this multiple of target. */
    private const val DECODE_OVERSAMPLE = 2

    data class CoverResult(val bitmap: Bitmap?, val isReal: Boolean)

    /**
     * Never throws. Falls back: disk cache → extracted cover →
     * generated placeholder. Template covers (v1.0.7): when several
     * different books share a near-identical cover picture — a
     * publisher template with no title on it — those books are
     * treated as coverless and get the title+author placeholder, so
     * a shelf of identical red books becomes readable again. The
     * decision is persisted by [TemplateCovers]; once flagged, a
     * book short-circuits to its placeholder before the real-cover
     * cache is even consulted, so it can never flip back.
     */
    fun loadCover(context: Context, book: BookEntry): CoverResult {
        try {
            val identity = TemplateCovers.identityOf(book)
            if (TemplateCovers.isTemplate(context, identity)) {
                return placeholderResult(context, book, template = true)
            }
            val file = cacheFile(context, book)
            if (file.exists()) {
                val cached = decodeFileCapped(file)
                if (cached != null) {
                    if (registerCover(context, identity, cached)) {
                        return placeholderResult(context, book, template = true)
                    }
                    return CoverResult(cached, isReal = true)
                }
            }
            val real = try {
                generateReal(context, book)
            } catch (t: Throwable) {
                null
            }
            if (real != null) {
                if (registerCover(context, identity, real)) {
                    return placeholderResult(context, book, template = true)
                }
                try {
                    file.parentFile?.mkdirs()
                    FileOutputStream(file).use { real.compress(Bitmap.CompressFormat.PNG, 90, it) }
                } catch (t: Throwable) {
                    // Cache failure is fine; the bitmap is still returned.
                }
                return CoverResult(real, isReal = true)
            }
            return placeholderResult(context, book, template = false)
        } catch (t: Throwable) {
            // Even cache lookup / placeholder prep must not kill the caller.
        }
        val generated = try {
            generatedCover(book)
        } catch (t: Throwable) {
            null
        }
        return CoverResult(generated, isReal = false)
    }

    /**
     * Fingerprint a decoded real cover and record it in the
     * template registry. True when the book is part of a template
     * group (its cover has a near-twin on another book).
     */
    private fun registerCover(context: Context, identity: String, bitmap: Bitmap): Boolean {
        val fp = CoverHashing.fingerprintOf(bitmap) ?: return false
        return TemplateCovers.record(context, identity, fp.first, fp.second)
    }

    /**
     * The author-bearing placeholder (v1.0.5), disk-cached under its
     * own key so the author lookup happens once per book, not on
     * every cold start. [template] books (a shared template cover
     * was suppressed) use a separate key token, so their
     * placeholders are regenerated under the template regime and
     * never confused with a pre-flag render.
     */
    private fun placeholderResult(
        context: Context,
        book: BookEntry,
        template: Boolean,
    ): CoverResult {
        val phFile = placeholderCacheFile(context, book, template)
        if (phFile.exists()) {
            val cachedPh = decodeFileCapped(phFile)
            if (cachedPh != null) return CoverResult(cachedPh, isReal = false)
        }
        val generated = generatedCover(book, extractAuthor(context, book))
        try {
            phFile.parentFile?.mkdirs()
            FileOutputStream(phFile).use { generated.compress(Bitmap.CompressFormat.PNG, 90, it) }
        } catch (t: Throwable) {
            // Cache failure is fine; the bitmap is still returned.
        }
        return CoverResult(generated, isReal = false)
    }

    /** Back-compat wrapper: bitmap only, generated placeholder included. */
    fun coverBitmap(context: Context, book: BookEntry): Bitmap? =
        loadCover(context, book).bitmap

    /**
     * The in-folder shelf rendering (v1.0.11): the book's cover —
     * real or placeholder, via [loadCover] so the template-cover
     * rules apply unchanged — composited into a 3D standing book
     * with its reflection by [ShelfArt.bookBitmap]. The composite
     * is disk-cached under its own suffixed key ("bk3d1") with the
     * same identity (uri | lastModified | size) and invalidation
     * rules as the flat covers; bump the token when the 3D
     * rendering changes. Never throws: any failure degrades to the
     * flat cover result.
     */
    fun loadShelfBook(context: Context, book: BookEntry): CoverResult {
        try {
            val identity = TemplateCovers.identityOf(book)
            // Same lineage trick as the placeholder cache ("ph1" /
            // "ph1tpl"): the composite's key token follows the
            // book's CURRENT template state, so a book that joins a
            // template group can never be served its old real-cover
            // composite — it misses, rebuilds from the placeholder
            // [loadCover] now returns, and the stale file is simply
            // orphaned like the flat caches' stale entries.
            val file = shelfCacheFile(context, book, TemplateCovers.isTemplate(context, identity))
            if (file.exists()) {
                val cached = decodeCompositeCapped(file)
                if (cached != null) {
                    return CoverResult(
                        cached,
                        isReal = !TemplateCovers.isTemplate(context, identity)
                    )
                }
            }
            val base = loadCover(context, book)
            val flat = base.bitmap ?: return base
            val composite = com.dannycom888.myreading.ui.ShelfArt.bookBitmap(flat)
            if (composite !== flat) {
                try {
                    // loadCover may have just registered this cover
                    // and flipped the book to template (base is then
                    // the placeholder); file under the token that
                    // matches the state loadCover settled on.
                    val settled = shelfCacheFile(
                        context, book, TemplateCovers.isTemplate(context, identity)
                    )
                    settled.parentFile?.mkdirs()
                    FileOutputStream(settled).use {
                        composite.compress(Bitmap.CompressFormat.PNG, 90, it)
                    }
                } catch (t: Throwable) {
                    // Cache failure is fine; the bitmap is still returned.
                }
            }
            return CoverResult(composite, base.isReal)
        } catch (t: Throwable) {
            return try {
                loadCover(context, book)
            } catch (t2: Throwable) {
                CoverResult(null, isReal = false)
            }
        }
    }

    private fun shelfCacheFile(
        context: Context,
        book: BookEntry,
        template: Boolean = false,
    ): File {
        // "bk3d1": the v1.0.11 3D book + reflection composite;
        // "bk3d1tpl": the same composite over the title+author
        // placeholder of a template-suppressed book.
        // IMAGES books get an "i2" lineage bump (v1.0.14): before
        // the fromTreeUri fix, their composites were built over the
        // generated PLACEHOLDER (the real first-image cover never
        // loaded), and loadShelfBook serves the cached composite
        // before loadCover ever runs — without the bump the stale
        // placeholder composite would shadow the real cover forever.
        val base = if (template) "bk3d1tpl" else "bk3d1"
        val token = if (book.format == BookFormat.IMAGES) base + "i2" else base
        val key = md5(book.uriString + "|" + book.lastModified + "|" + book.size + "|" + token)
        return File(File(context.cacheDir, "covers"), "$key.png")
    }

    /**
     * Decode a cached composite PNG. Unlike [decodeFileCapped]
     * there is NO fit-to-300×420: the composite is larger than the
     * flat cover box by design (page block + reflection), so it is
     * only sampled down against a generous cap.
     */
    private fun decodeCompositeCapped(file: File): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val opts = BitmapFactory.Options().apply {
                inSampleSize = CoverMath.sampleSize(bounds.outWidth, bounds.outHeight, 900, 1300)
            }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        } catch (t: Throwable) {
            null
        }
    }

    private fun cacheFile(context: Context, book: BookEntry): File {
        // "fit2": v1.0.2 switched from centre-crop to aspect-fit; old
        // cropped cache entries must not be reused.
        val key = md5(book.uriString + "|" + book.lastModified + "|" + book.size + "|fit2")
        return File(File(context.cacheDir, "covers"), "$key.png")
    }

    private fun placeholderCacheFile(
        context: Context,
        book: BookEntry,
        template: Boolean = false,
    ): File {
        // "ph1": the v1.0.5 author-bearing placeholder (big title +
        // author). Placeholders get their OWN key namespace, separate
        // from the real-cover "fit2" key, so a placeholder can never be
        // served as a real cover or vice versa; bump the token whenever
        // the placeholder rendering changes and stale ones regenerate.
        // "ph1tpl": the same rendering for a book whose real cover was
        // suppressed as a shared template (v1.0.7) — a distinct key so
        // the template decision has its own cache lineage.
        val token = if (template) "ph1tpl" else "ph1"
        val key = md5(book.uriString + "|" + book.lastModified + "|" + book.size + "|" + token)
        return File(File(context.cacheDir, "covers"), "$key.png")
    }

    /**
     * Author for the placeholder, from each format's own metadata:
     * MOBI EXTH 100, EPUB dc:creator, UMD 0x03 section, PDF Info
     * /Author. TXT has no metadata — empty. Never throws.
     */
    private fun extractAuthor(context: Context, book: BookEntry): String {
        return try {
            val uri = Uri.parse(book.uriString)
            if (book.format == BookFormat.DOCX) {
                // docProps/core.xml dc:creator, random access.
                val fromSource = withEpubSource(context, uri) {
                    com.dannycom888.myreading.model.DocxParser.extractAuthor(it)
                }
                if (!fromSource.isNullOrBlank()) return fromSource.trim()
            }
            if (book.format == BookFormat.EPUB) {
                // Random access through the descriptor: only the
                // container + OPF are read, however big the book is
                // (the whole-file byte path caps out at 128 MB and
                // silently gave up on giant EPUBs).
                val fromSource = withEpubSource(context, uri) {
                    EpubParser.extractAuthor(it)
                }
                if (!fromSource.isNullOrBlank()) return fromSource.trim()
            }
            val bytes = when (book.format) {
                BookFormat.TXT -> null
                else -> readBookBytes(context, uri)
            } ?: return ""
            when (book.format) {
                BookFormat.EPUB -> EpubParser.extractAuthor(bytes)
                BookFormat.MOBI ->
                    com.dannycom888.myreading.model.MobiParser.extractAuthor(bytes)
                BookFormat.UMD ->
                    com.dannycom888.myreading.model.UmdParser.extractAuthor(bytes)
                BookFormat.PDF ->
                    com.dannycom888.myreading.model.PdfMetadata.author(bytes)
                // BUKA carries an author inside its metadata blob,
                // but the placeholder never needs it (the real cover
                // is the first page); folder-of-images has no
                // metadata at all; DOC/PSD carry none we read. All
                // read as authorless here (DOCX goes through the
                // source path above, like EPUB).
                BookFormat.BUKA, BookFormat.IMAGES, BookFormat.DOCX,
                BookFormat.DOC, BookFormat.PSD -> null
                BookFormat.TXT -> null
            }.orEmpty().trim()
        } catch (t: Throwable) {
            ""
        }
    }

    /**
     * Run [block] against a random-access source over the book's
     * file descriptor (the same device path the reader uses), or
     * null when the provider offers no seekable descriptor.
     */
    private fun <T> withEpubSource(
        context: Context,
        uri: Uri,
        block: (com.dannycom888.myreading.model.ZipByteSource) -> T?,
    ): T? {
        return try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                val channel = java.io.FileInputStream(pfd.fileDescriptor).channel
                block(com.dannycom888.myreading.model.ChannelZipSource(channel))
            }
        } catch (t: Throwable) {
            null
        }
    }

    private fun md5(s: String): String {
        val d = MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8))
        return d.joinToString("") { "%02x".format(it) }
    }

    /** Decode a cached PNG, downsampling if it is somehow oversized. */
    private fun decodeFileCapped(file: File): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val opts = BitmapFactory.Options().apply {
                inSampleSize = CoverMath.sampleSize(
                    bounds.outWidth, bounds.outHeight, W * DECODE_OVERSAMPLE, H * DECODE_OVERSAMPLE
                )
            }
            BitmapFactory.decodeFile(file.absolutePath, opts)?.let { scaleFit(it) }
        } catch (t: Throwable) {
            null
        }
    }

    /**
     * Decode embedded cover bytes with bounds-checked downsampling:
     * the full-resolution bitmap is never materialised, so a
     * multi-thousand-pixel cover costs ~600×840 px, not ~50 MB.
     */
    private fun decodeBytesCapped(bytes: ByteArray): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val opts = BitmapFactory.Options().apply {
                inSampleSize = CoverMath.sampleSize(
                    bounds.outWidth, bounds.outHeight, W * DECODE_OVERSAMPLE, H * DECODE_OVERSAMPLE
                )
            }
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
            scaleFit(decoded)
        } catch (t: Throwable) {
            null
        }
    }

    /** Read a whole book file, refusing anything over [MAX_BOOK_BYTES]. */
    private fun readBookBytes(context: Context, uri: Uri): ByteArray? {
        return try {
            context.contentResolver.openInputStream(uri)?.use { readCapped(it, MAX_BOOK_BYTES) }
        } catch (t: Throwable) {
            null
        }
    }

    private fun readCapped(input: InputStream, cap: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (out.size() + n > cap) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /** Extracted (real) cover only; null when the book has none / fails. */
    private fun generateReal(context: Context, book: BookEntry): Bitmap? {
        val uri = Uri.parse(book.uriString)
        when (book.format) {
            BookFormat.EPUB -> {
                try {
                    // Descriptor source first (reads only the cover
                    // entry, any book size); whole-file bytes as the
                    // fallback for providers without one.
                    val fromSource = withEpubSource(context, uri) {
                        EpubParser.extractCover(it)
                    }
                    val cover = fromSource
                        ?: readBookBytes(context, uri)?.let { EpubParser.extractCover(it) }
                    if (cover != null) decodeBytesCapped(cover)?.let { return it }
                    // v1.0.14: an image EPUB without an OPF cover
                    // uses its first page image as the cover (the
                    // image-book rule), via the descriptor source.
                    // v1.0.15: same result as
                    // EpubParser.extractImageBookCover, but the
                    // classification goes through ImagePageCache —
                    // a hit serves the first page entry directly, a
                    // miss stores the entry list so neither covers
                    // nor the reader re-walk the spine per open.
                    val pageCache = ImagePageCache(context.filesDir)
                    val pageCover = withEpubSource(context, uri) { src ->
                        val cached = pageCache.epubImage(
                            book.uriString, book.size, book.lastModified
                        )
                        if (cached != null) {
                            cached.second.firstOrNull()
                                ?.let { EpubParser.entryBytes(src, it) }
                        } else {
                            when (val result = EpubParser.parseBook(src)) {
                                is EpubParser.EpubResult.Image -> {
                                    pageCache.putEpubImage(
                                        book.uriString, book.size,
                                        book.lastModified, result.title,
                                        result.pageEntries,
                                    )
                                    result.pageEntries.firstOrNull()
                                        ?.let { EpubParser.entryBytes(src, it) }
                                        ?: result.coverBytes
                                }
                                is EpubParser.EpubResult.Text -> null
                            }
                        }
                    }
                    if (pageCover != null) decodeBytesCapped(pageCover)?.let { return it }
                } catch (t: Throwable) {
                    // fall through: no real cover
                }
            }
            BookFormat.MOBI -> {
                try {
                    val bytes = readBookBytes(context, uri)
                    val cover = bytes?.let { com.dannycom888.myreading.model.MobiParser.extractCover(it) }
                    if (cover != null) decodeBytesCapped(cover)?.let { return it }
                } catch (t: Throwable) {
                    // fall through: no real cover
                }
            }
            BookFormat.UMD -> {
                try {
                    val bytes = readBookBytes(context, uri)
                    val cover = bytes?.let { com.dannycom888.myreading.model.UmdParser.extractCover(it) }
                    if (cover != null) decodeBytesCapped(cover)?.let { return it }
                } catch (t: Throwable) {
                    // fall through: no real cover
                }
            }
            BookFormat.PDF -> {
                try {
                    context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                        PdfRenderer(pfd).use { renderer ->
                            if (renderer.pageCount > 0) {
                                renderer.openPage(0).use { page ->
                                    if (page.width > 0 && page.height > 0) {
                                        // Fit inside W×H — an extreme-aspect
                                        // page can no longer request a giant
                                        // bitmap (that was an OOM source).
                                        val dims = CoverMath.fitWithin(page.width, page.height, W, H)
                                        if (dims != null) {
                                            val bmp = Bitmap.createBitmap(
                                                dims.first, dims.second, Bitmap.Config.ARGB_8888
                                            )
                                            bmp.eraseColor(Color.WHITE)
                                            page.render(
                                                bmp, null, null,
                                                PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY
                                            )
                                            return bmp
                                        }
                                    }
                                }
                            }
                        }
                    }
                } catch (t: Throwable) {
                    // fall through: no real cover
                }
            }
            BookFormat.BUKA -> {
                try {
                    // Random access over the descriptor (the helper
                    // is named for EPUB but is a generic fd source):
                    // the parser reads the header + directory only,
                    // then exactly the cover member's bytes — a
                    // 58 MB comic costs a few KB of IO. v1.0.15: the
                    // page table comes from ImagePageCache when this
                    // book version was parsed before (by the reader
                    // or an earlier cover load) — a shelf scroll no
                    // longer re-pays the parse, or the FFD8 scan, per
                    // BUKA book.
                    val pageCache = ImagePageCache(context.filesDir)
                    val coverBytes = withEpubSource(context, uri) { src ->
                        val buka = pageCache.buka(book.uriString, book.size, book.lastModified)
                            ?: com.dannycom888.myreading.model.BukaParser.parse(src)
                                .also {
                                    pageCache.putBuka(
                                        book.uriString, book.size, book.lastModified, it
                                    )
                                }
                        val member = buka.cover ?: buka.pages.firstOrNull()
                        member?.let {
                            com.dannycom888.myreading.model.BukaParser.pageBytes(src, it)
                        }
                    }
                    if (coverBytes != null) decodeBytesCapped(coverBytes)?.let { return it }
                } catch (t: Throwable) {
                    // fall through: no real cover
                }
            }
            BookFormat.IMAGES -> {
                try {
                    // Cover = the folder's first image in natural
                    // filename order (same order the reader uses).
                    // The child list comes from ImagePageCache when
                    // present (primed by the scanner itself since
                    // v1.0.16); a miss enumerates live via
                    // TreeDocs.listImageChildren (DocumentsContract
                    // with both ids parsed from the stored URI —
                    // the DocumentFile round trip broke in
                    // v1.0.13–15, see TreeDocs) and stores the list
                    // for the reader and later covers.
                    val pageCache = ImagePageCache(context.filesDir)
                    val firstUri = pageCache
                        .folderChildren(book.uriString, book.size, book.lastModified)
                        ?.firstOrNull()
                        ?: TreeDocs.listImageChildren(context, uri)
                            .map { it.toString() }
                            .also {
                                pageCache.putFolderChildren(
                                    book.uriString, book.size, book.lastModified, it
                                )
                            }
                            .firstOrNull()
                    if (firstUri != null) {
                        val bytes = context.contentResolver.openInputStream(Uri.parse(firstUri))
                            ?.use { readCapped(it, MAX_IMAGE_COVER_BYTES) }
                        if (bytes != null) decodeBytesCapped(bytes)?.let { return it }
                    }
                } catch (t: Throwable) {
                    // fall through: no real cover
                }
            }
            BookFormat.DOCX -> {
                try {
                    // First embedded media image, via random access.
                    val coverBytes = withEpubSource(context, uri) {
                        com.dannycom888.myreading.model.DocxParser.extractCover(it)
                    }
                    if (coverBytes != null) decodeBytesCapped(coverBytes)?.let { return it }
                } catch (t: Throwable) {
                    // fall through: no real cover
                }
            }
            BookFormat.PSD -> {
                try {
                    // The merged composite IS the cover (and the
                    // book's only page). A PSD saved without one
                    // throws in the parser → placeholder.
                    val composite = withEpubSource(context, uri) {
                        com.dannycom888.myreading.model.PsdParser.parse(it, W * DECODE_OVERSAMPLE)
                    }
                    if (composite != null) {
                        val bmp = Bitmap.createBitmap(
                            composite.pixels, composite.width, composite.height,
                            Bitmap.Config.ARGB_8888
                        )
                        return scaleFit(bmp)
                    }
                } catch (t: Throwable) {
                    // fall through: no real cover
                }
            }
            BookFormat.DOC -> Unit
            BookFormat.TXT -> Unit
        }
        return null
    }

    /** Scale to fit inside W×H preserving aspect; never crops. */
    private fun scaleFit(src: Bitmap): Bitmap {
        val dims = CoverMath.fitWithin(src.width, src.height, W, H) ?: return src
        if (dims.first == src.width && dims.second == src.height) return src
        return Bitmap.createScaledBitmap(src, dims.first, dims.second, true)
    }

    // Mid-to-deep tones only: white bold text must keep strong contrast
    // on every entry (the old light green / orange washed the title out
    // at thumbnail size).
    private val PALETTE = intArrayOf(
        0xFF8D6E63.toInt(), 0xFF6D4C41.toInt(), 0xFF546E7A.toInt(), 0xFF5C6BC0.toInt(),
        0xFF7E57C2.toInt(), 0xFF00897B.toInt(), 0xFF7CB342.toInt(), 0xFFEF6C00.toInt(),
        0xFFEF5350.toInt(), 0xFF78909C.toInt(),
    )

    /** Greedy per-character wrap (CJK-friendly) under [maxWidth]. */
    private fun wrapText(text: String, paint: Paint, maxWidth: Float, maxLines: Int): List<String> {
        val lines = ArrayList<String>()
        var line = ""
        var truncated = false
        for (ch in text) {
            if (paint.measureText(line + ch) > maxWidth && line.isNotEmpty()) {
                lines.add(line)
                line = ch.toString()
                if (lines.size >= maxLines) {
                    truncated = true
                    break
                }
            } else {
                line += ch
            }
        }
        if (!truncated && line.isNotEmpty() && lines.size < maxLines) lines.add(line)
        if (truncated && lines.isNotEmpty()) {
            var last = lines[lines.size - 1]
            while (last.isNotEmpty() && paint.measureText(last + "…") > maxWidth) {
                last = last.dropLast(1)
            }
            lines[lines.size - 1] = last + "…"
        }
        return lines
    }

    /**
     * Generated placeholder cover: BIG bold title (sized to fill the
     * cover, wrapped) with a soft dark shadow for contrast, the author
     * clearly smaller beneath it, and the format label at the bottom.
     * [author] empty (e.g. TXT) → title only, as before.
     */
    fun generatedCover(book: BookEntry, author: String = ""): Bitmap {
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val color = PALETTE[(book.title.hashCode() and Int.MAX_VALUE) % PALETTE.size]
        canvas.drawColor(color)
        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = 0x55FFFFFF
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }
        canvas.drawRect(RectF(14f, 14f, W - 14f, H - 14f), border)

        val authorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = 0xE6FFFFFF.toInt()
            textAlign = Paint.Align.CENTER
            textSize = 29f
            setShadowLayer(5f, 0f, 2f, 0x88000000.toInt())
        }
        val authorLines = if (author.isBlank()) emptyList()
        else wrapText(author.trim(), authorPaint, W - 64f, 2)
        val authorLineH = 38f
        val authorBlockH = if (authorLines.isNotEmpty()) {
            14f + authorLines.size * authorLineH
        } else 0f

        // The format label owns the bottom LABEL_ZONE px; the title +
        // author block must fit entirely in the area above it. Title
        // auto-fits: start large and shrink (down to MIN_TITLE) until
        // the wrapped block fits; a pathological title is ellipsised
        // by wrapText at MAX_TITLE_LINES rather than overflowing.
        val labelZone = 76f
        val topZone = 28f
        val maxBlockH = (H - labelZone) - topZone
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = Color.WHITE
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
            setShadowLayer(7f, 0f, 3f, 0x99000000.toInt())
        }
        var titleSize = 78f
        var titleLines: List<String>
        while (true) {
            titlePaint.textSize = titleSize
            titleLines = wrapText(book.title, titlePaint, W - 52f, 5)
            val blockFits = titleLines.size * titleSize * 1.28f + authorBlockH <= maxBlockH
            if (blockFits || titleSize <= 26f) break
            titleSize -= 4f
        }
        val titleLineH = titleSize * 1.28f

        // Centre the block inside [topZone, H - labelZone] and clip to
        // above the label zone as a hard guarantee: no title or author
        // glyph can ever reach the format label.
        val blockH = titleLines.size * titleLineH + authorBlockH
        val areaCentre = (topZone + (H - labelZone)) / 2f
        canvas.save()
        canvas.clipRect(0f, 0f, W.toFloat(), H - labelZone + 6f)
        var baseline = areaCentre - blockH / 2f + titleSize * 0.92f
        for (l in titleLines) {
            canvas.drawText(l, W / 2f, baseline, titlePaint)
            baseline += titleLineH
        }
        if (authorLines.isNotEmpty()) {
            baseline += 14f - titleLineH + 29f * 0.92f
            for (l in authorLines) {
                canvas.drawText(l, W / 2f, baseline, authorPaint)
                baseline += authorLineH
            }
        }
        canvas.restore()

        val fmt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = 0xCCFFFFFF.toInt()
            textAlign = Paint.Align.CENTER
            textSize = 26f
        }
        canvas.drawText(book.format.name, W / 2f, H - 44f, fmt)
        return bmp
    }
}
