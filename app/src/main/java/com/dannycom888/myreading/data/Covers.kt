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
 * embedded cover, PDF → first page, TXT / no cover → generated title
 * cover. Covers keep their natural aspect ratio, fitted inside
 * [W]×[H]. Call from a background thread.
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

    /** Decoded covers are sampled down to at most this multiple of target. */
    private const val DECODE_OVERSAMPLE = 2

    data class CoverResult(val bitmap: Bitmap?, val isReal: Boolean)

    /** Never throws. Falls back: disk cache → extracted cover → generated. */
    fun loadCover(context: Context, book: BookEntry): CoverResult {
        try {
            val file = cacheFile(context, book)
            if (file.exists()) {
                val cached = decodeFileCapped(file)
                if (cached != null) return CoverResult(cached, isReal = true)
            }
            val real = try {
                generateReal(context, book)
            } catch (t: Throwable) {
                null
            }
            if (real != null) {
                try {
                    file.parentFile?.mkdirs()
                    FileOutputStream(file).use { real.compress(Bitmap.CompressFormat.PNG, 90, it) }
                } catch (t: Throwable) {
                    // Cache failure is fine; the bitmap is still returned.
                }
                return CoverResult(real, isReal = true)
            }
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

    /** Back-compat wrapper: bitmap only, generated placeholder included. */
    fun coverBitmap(context: Context, book: BookEntry): Bitmap? =
        loadCover(context, book).bitmap

    private fun cacheFile(context: Context, book: BookEntry): File {
        // "fit2": v1.0.2 switched from centre-crop to aspect-fit; old
        // cropped cache entries must not be reused.
        val key = md5(book.uriString + "|" + book.lastModified + "|" + book.size + "|fit2")
        return File(File(context.cacheDir, "covers"), "$key.png")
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
                    val bytes = readBookBytes(context, uri)
                    val cover = bytes?.let { EpubParser.extractCover(it) }
                    if (cover != null) decodeBytesCapped(cover)?.let { return it }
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

    private val PALETTE = intArrayOf(
        0xFF8D6E63.toInt(), 0xFF6D4C41.toInt(), 0xFF546E7A.toInt(), 0xFF5C6BC0.toInt(),
        0xFF7E57C2.toInt(), 0xFF26A69A.toInt(), 0xFF9CCC65.toInt(), 0xFFFFA726.toInt(),
        0xFFEF5350.toInt(), 0xFF78909C.toInt(),
    )

    /** Plain generated cover: book title (wrapped, centred) on a colour. */
    fun generatedCover(book: BookEntry): Bitmap {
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
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = Color.WHITE
            textAlign = Paint.Align.CENTER
            textSize = 44f
            isFakeBoldText = true
        }
        // Greedy per-character wrap for CJK titles.
        val lines = ArrayList<String>()
        var line = ""
        for (ch in book.title) {
            if (paint.measureText(line + ch) > W - 70 && line.isNotEmpty()) {
                lines.add(line); line = ch.toString()
            } else line += ch
            if (lines.size >= 6) break
        }
        if (line.isNotEmpty() && lines.size < 6) lines.add(line)
        var y = H / 2f - (lines.size - 1) * 30f
        for (l in lines) {
            canvas.drawText(l, W / 2f, y, paint)
            y += 60f
        }
        val fmt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = 0xCCFFFFFF.toInt()
            textAlign = Paint.Align.CENTER
            textSize = 26f
        }
        canvas.drawText(book.format.name, W / 2f, H - 44f, fmt)
        return bmp
    }
}
