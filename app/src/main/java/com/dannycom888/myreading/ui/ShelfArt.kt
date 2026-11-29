package com.dannycom888.myreading.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import kotlin.random.Random

/**
 * Procedurally drawn bookshelf graphics (v1.0.2) — no image assets.
 * [wallBitmap] is a warm wood-panel tile for the folder view
 * background; [boardBitmap] is one shelf board (light wood top face,
 * darker front edge, soft drop shadow) stretched across each row of
 * books so they appear to stand on it, Moon+ style.
 */
object ShelfArt {

    @Volatile
    private var wall: Bitmap? = null

    @Volatile
    private var board: Bitmap? = null

    /** 512×512 warm wood wall tile; wraps seamlessly on both axes. */
    fun wallBitmap(): Bitmap {
        wall?.let { return it }
        val s = 512
        val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val base = Paint().apply {
            shader = LinearGradient(
                0f, 0f, s.toFloat(), 0f,
                intArrayOf(0xFF8A5F43.toInt(), 0xFF7C5138.toInt(), 0xFF86593F.toInt()),
                floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
            )
        }
        c.drawRect(0f, 0f, s.toFloat(), s.toFloat(), base)
        // Vertical grain streaks, full height so the tile wraps in Y;
        // each streak is drawn at x and x±s so it also wraps in X.
        val rnd = Random(20261129)
        val dark = Paint().apply { color = 0x2A4A2E1C.toInt(); strokeWidth = 2f }
        val light = Paint().apply { color = 0x22E8C39A.toInt(); strokeWidth = 2f }
        repeat(90) {
            val x = rnd.nextFloat() * s
            val paint = if (rnd.nextBoolean()) dark else light
            paint.strokeWidth = 1f + rnd.nextFloat() * 2.5f
            for (dx in intArrayOf(-s, 0, s)) {
                var px = x + dx
                var y = 0f
                while (y < s) {
                    val ny = y + 32f
                    c.drawLine(px, y, px + (rnd.nextFloat() * 4 - 2), ny, paint)
                    px += rnd.nextFloat() * 4 - 2
                    y = ny
                }
            }
        }
        // Panel seams every 128 px (512 % 128 == 0, so tiling is clean).
        val seam = Paint().apply { color = 0xFF5E3D28.toInt() }
        val seamHi = Paint().apply { color = 0x33F0CD9E.toInt() }
        var x = 0
        while (x < s) {
            c.drawRect(x.toFloat(), 0f, x + 3f, s.toFloat(), seam)
            c.drawRect(x + 3f, 0f, x + 4f, s.toFloat(), seamHi)
            x += 128
        }
        wall = bmp
        return bmp
    }

    /**
     * 1024×80 shelf board, meant to be stretched to full row width:
     * light wood top face (books stand on its top edge), a brighter
     * front lip, a darker front edge, then a soft shadow fading to
     * transparent so the board floats over the wall tile.
     */
    fun boardBitmap(): Bitmap {
        board?.let { return it }
        val w = 1024
        val h = 80
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        // Top face: light warm wood.
        val top = Paint().apply {
            shader = LinearGradient(
                0f, 0f, 0f, 40f,
                intArrayOf(0xFFE3BC85.toInt(), 0xFFD3A566.toInt(), 0xFFC08D4E.toInt()),
                floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP
            )
        }
        c.drawRect(0f, 0f, w.toFloat(), 40f, top)
        // Horizontal grain on the top face.
        val rnd = Random(1129)
        val grain = Paint().apply { color = 0x2E8A5A22.toInt(); strokeWidth = 1.5f }
        repeat(26) {
            val y = 3f + rnd.nextFloat() * 34f
            grain.alpha = 30 + rnd.nextInt(50)
            c.drawLine(0f, y, w.toFloat(), y + (rnd.nextFloat() * 2 - 1), grain)
        }
        // Front lip highlight, then the darker front edge.
        val lip = Paint().apply { color = 0xFFF2D5A0.toInt() }
        c.drawRect(0f, 40f, w.toFloat(), 44f, lip)
        val front = Paint().apply {
            shader = LinearGradient(
                0f, 44f, 0f, 62f,
                intArrayOf(0xFFA9763F.toInt(), 0xFF8A5A2B.toInt()),
                floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
            )
        }
        c.drawRect(0f, 44f, w.toFloat(), 62f, front)
        // Soft drop shadow fading out.
        val shadow = Paint().apply {
            shader = LinearGradient(
                0f, 62f, 0f, h.toFloat(),
                intArrayOf(0x66000000, 0x00000000),
                floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
            )
        }
        c.drawRect(0f, 62f, w.toFloat(), h.toFloat(), shadow)
        board = bmp
        return bmp
    }
}
