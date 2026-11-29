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
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/**
 * Cover thumbnails cached as PNGs in cacheDir/covers. EPUB → embedded
 * cover, PDF → first page, TXT / no cover → generated title cover.
 * Call from a background thread.
 */
object Covers {

    private const val W = 300
    private const val H = 420

    fun coverBitmap(context: Context, book: BookEntry): Bitmap? {
        val file = cacheFile(context, book)
        if (file.exists()) {
            BitmapFactory.decodeFile(file.absolutePath)?.let { return it }
        }
        val bmp = generate(context, book) ?: return null
        try {
            file.parentFile?.mkdirs()
            FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
        } catch (e: Exception) {
            // Cache failure is fine; the bitmap is still returned.
        }
        return bmp
    }

    private fun cacheFile(context: Context, book: BookEntry): File {
        val key = md5(book.uriString + "|" + book.lastModified + "|" + book.size)
        return File(File(context.cacheDir, "covers"), "$key.png")
    }

    private fun md5(s: String): String {
        val d = MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8))
        return d.joinToString("") { "%02x".format(it) }
    }

    private fun generate(context: Context, book: BookEntry): Bitmap? {
        val uri = Uri.parse(book.uriString)
        when (book.format) {
            BookFormat.EPUB -> {
                try {
                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    val cover = bytes?.let { EpubParser.extractCover(it) }
                    if (cover != null) {
                        BitmapFactory.decodeByteArray(cover, 0, cover.size)?.let { return scaleCrop(it) }
                    }
                } catch (e: Exception) {
                    // fall through to generated cover
                }
            }
            BookFormat.MOBI -> {
                try {
                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    val cover = bytes?.let { com.dannycom888.myreading.model.MobiParser.extractCover(it) }
                    if (cover != null) {
                        BitmapFactory.decodeByteArray(cover, 0, cover.size)?.let { return scaleCrop(it) }
                    }
                } catch (e: Exception) {
                    // fall through to generated cover
                }
            }
            BookFormat.UMD -> {
                try {
                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    val cover = bytes?.let { com.dannycom888.myreading.model.UmdParser.extractCover(it) }
                    if (cover != null) {
                        BitmapFactory.decodeByteArray(cover, 0, cover.size)?.let { return scaleCrop(it) }
                    }
                } catch (e: Exception) {
                    // fall through to generated cover
                }
            }
            BookFormat.PDF -> {
                try {
                    context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                        PdfRenderer(pfd).use { renderer ->
                            if (renderer.pageCount > 0) {
                                renderer.openPage(0).use { page ->
                                    val scale = W.toFloat() / page.width
                                    val bmp = Bitmap.createBitmap(W, (page.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                                    bmp.eraseColor(Color.WHITE)
                                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                    return scaleCrop(bmp)
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    // fall through to generated cover
                }
            }
            BookFormat.TXT -> Unit
        }
        return generatedCover(book)
    }

    private fun scaleCrop(src: Bitmap): Bitmap {
        val scale = maxOf(W.toFloat() / src.width, H.toFloat() / src.height)
        val sw = (src.width * scale).toInt()
        val sh = (src.height * scale).toInt()
        val scaled = Bitmap.createScaledBitmap(src, sw, sh, true)
        val x = ((sw - W) / 2).coerceAtLeast(0)
        val y = ((sh - H) / 2).coerceAtLeast(0)
        return Bitmap.createBitmap(scaled, x, y, minOf(W, sw), minOf(H, sh))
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
