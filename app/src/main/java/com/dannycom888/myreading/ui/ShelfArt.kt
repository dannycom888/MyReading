package com.dannycom888.myreading.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import com.dannycom888.myreading.model.ReflectionMath
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Bookshelf graphics (v1.0.2, redesigned v1.0.11). The wall is the
 * user's own wood texture (assets/wood_texture.png, from
 * design/wood-texture-user.png) tiled MIRRORED by the caller so no
 * hard seams show; [boardBitmap] is one shelf board (light wood top
 * face, darker front edge, soft drop shadow) stretched across each
 * row of books so they appear to stand on it, Moon+ style.
 * Folders are 3D school bags and books are 3D standing books, both
 * with reflections, drawn to the proportions of the user-approved
 * samples in design/ (make_backpack_sample3.py,
 * make_book_sample10.py).
 */
object ShelfArt {

    @Volatile
    private var wall: Bitmap? = null

    @Volatile
    private var rootWall: Bitmap? = null

    @Volatile
    private var board: Bitmap? = null

    @Volatile
    private var bag: Bitmap? = null

    /**
     * The user's wood texture as one tile, decoded from assets and
     * scaled so the tile displays at ≈ half the screen width.
     * Callers wrap it in a BitmapDrawable with MIRROR tiling on both
     * axes (alternate tiles flipped — the samples' tiling), which
     * keeps the grain continuous with no hard seams. Shelf screens
     * only; reader paper textures never come through here.
     */
    fun wallBitmap(context: Context): Bitmap {
        wall?.let { return it }
        val tile = (context.resources.displayMetrics.widthPixels / 2).coerceAtLeast(64)
        val decoded = try {
            context.assets.open("wood_texture.png").use { BitmapFactory.decodeStream(it) }
        } catch (t: Throwable) {
            null
        }
        val bmp = if (decoded != null && (decoded.width != tile || decoded.height != tile)) {
            Bitmap.createScaledBitmap(decoded, tile, tile, true)
        } else {
            decoded ?: Bitmap.createBitmap(tile, tile, Bitmap.Config.ARGB_8888).apply {
                eraseColor(0xFF7C5138.toInt())
            }
        }
        // 1:1 pixel mapping in the drawable: tile px == screen px.
        bmp.density = context.resources.displayMetrics.densityDpi
        wall = bmp
        return bmp
    }

    /**
     * Root-grid wall WITH shelf boards (v1.0.13): one tile is one
     * grid row tall — the row pitch (cell 190dp + 12dp spacing =
     * 202dp) — with a shelf board drawn across its bottom 21dp,
     * aligned so the board lands exactly under each grid row (the
     * grid's 10dp top padding puts the first row's bottom at
     * 200dp). The caller tiles it MIRROR in X (grain continuity,
     * board is near-symmetric) and REPEAT in Y (boards must never
     * flip). Empty rows below the content therefore still show
     * boards: the bookcase looks complete down the whole screen.
     * Note the grid background does not scroll with the content —
     * with a short shelf (the case this serves) there is no scroll
     * and the boards sit exactly under the rows.
     */
    fun rootWallBitmap(context: Context): Bitmap {
        rootWall?.let { return it }
        val wallBmp = wallBitmap(context)
        val density = context.resources.displayMetrics.density
        val pitch = (202 * density).toInt().coerceAtLeast(1)
        val boardTop = (179 * density).toInt()
        val boardH = (21 * density).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(wallBmp.width, pitch, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        // Fill with the wall texture, mirrored vertically so the
        // grain has no seam inside the tile.
        var y = 0
        var flip = false
        while (y < pitch) {
            if (!flip) {
                c.drawBitmap(wallBmp, 0f, y.toFloat(), null)
            } else {
                val m = Matrix().apply {
                    postScale(1f, -1f)
                    postTranslate(0f, (y + wallBmp.height).toFloat())
                }
                c.drawBitmap(wallBmp, m, null)
            }
            y += wallBmp.height
            flip = !flip
        }
        c.drawBitmap(
            boardBitmap(), null,
            RectF(0f, boardTop.toFloat(), wallBmp.width.toFloat(), (boardTop + boardH).toFloat()),
            null
        )
        bmp.density = context.resources.displayMetrics.densityDpi
        rootWall = bmp
        return bmp
    }

    /**
     * Folder tile for the root shelf (v1.0.11): a 3D school bag —
     * tan/orange body, darker flap, brown straps with gold buckles,
     * front pocket, top handle, and a dark-shade silhouette copied
     * up-right behind the front face so a rim of thickness shows on
     * the top and right — with its reflection underneath (flipped,
     * squashed to [ReflectionMath.BAG_HEIGHT_RATIO], alpha fading
     * 135·(1−t)^1.4 → 0). Drawn in code to the proportions of the
     * user-approved sample (design/make_backpack_sample3.py); the
     * returned bitmap is bag + reflection in one, transparent
     * elsewhere, so the cell labels sit below the reflection.
     */
    fun bagBitmap(): Bitmap {
        bag?.let { return it }
        val bmp = buildBagBitmap()
        bag = bmp
        return bmp
    }

    private fun buildBagBitmap(): Bitmap {
        val w = 360
        val bodyTop = 56
        val bodyH = 382 // 1.06 × width, as in the sample
        val x0 = 0f
        val x1 = w.toFloat()
        val y0 = bodyTop.toFloat()
        val y1 = y0 + bodyH
        val cx = w / 2f
        val r = w * 0.16f
        // 3D offset from the sample: silhouette copied +7.5% of the
        // width right and −4.5% up behind the front face.
        val dep = (w * 0.075f).roundToInt()
        val rise = (w * 0.045f).roundToInt()
        val canvasW = w + dep

        val bagBmp = Bitmap.createBitmap(canvasW, bodyTop + bodyH, Bitmap.Config.ARGB_8888)
        val c = Canvas(bagBmp)
        val bodyPath = Path().apply {
            addRoundRect(RectF(x0, y0, x1, y1), r, r, Path.Direction.CW)
        }
        val strap = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF7A4A21.toInt() }

        // 3D thickness first: the back handle outline and the whole
        // body silhouette in the dark shade (176,102,28), offset
        // up-right; the front face drawn over it leaves the rim.
        val backHandle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF78461A.toInt() // (120,70,26)
            style = Paint.Style.STROKE
            strokeWidth = w * 0.045f
        }
        c.drawRoundRect(
            RectF(
                cx - w * 0.17f + dep, y0 - bodyH * 0.075f - rise,
                cx + w * 0.17f + dep, y0 + bodyH * 0.05f - rise
            ),
            bodyH * 0.05f, bodyH * 0.05f, backHandle
        )
        c.drawRoundRect(
            RectF(x0 + dep, y0 - rise, x1 + dep, y1 - rise), r, r,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFB0661C.toInt() } // (176,102,28)
        )
        // Top handle: outline only.
        val handle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF7A4A21.toInt()
            style = Paint.Style.STROKE
            strokeWidth = w * 0.045f
        }
        c.drawRoundRect(
            RectF(cx - w * 0.17f, y0 - bodyH * 0.075f, cx + w * 0.17f, y0 + bodyH * 0.05f),
            bodyH * 0.05f, bodyH * 0.05f, handle
        )
        // Body.
        c.drawPath(bodyPath, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFF2A93B.toInt()
        })
        // Flap, clipped to the body silhouette.
        c.save()
        c.clipPath(bodyPath)
        val flap = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFE8922C.toInt() }
        c.drawRoundRect(RectF(x0, y0, x1, y0 + bodyH * 0.42f), r, r, flap)
        c.drawRect(x0, y0 + bodyH * 0.30f, x1, y0 + bodyH * 0.42f, flap)
        c.restore()
        // Flap stitch line.
        c.drawLine(
            x0 + w * 0.07f, y0 + bodyH * 0.40f, x1 - w * 0.07f, y0 + bodyH * 0.40f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xA0601E
                alpha = 160
                strokeWidth = w * 0.012f
            }
        )
        // Straps with gold buckles.
        val sw = w * 0.105f
        val buckle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFCD5C.toInt()
            style = Paint.Style.STROKE
            strokeWidth = w * 0.018f
        }
        for (sx in floatArrayOf(x0 + w * 0.20f, x1 - w * 0.20f - sw)) {
            c.drawRoundRect(
                RectF(sx, y0 + bodyH * 0.06f, sx + sw, y0 + bodyH * 0.80f),
                sw / 2, sw / 2, strap
            )
            val by = y0 + bodyH * 0.44f
            c.drawRoundRect(
                RectF(sx - w * 0.012f, by, sx + sw + w * 0.012f, by + bodyH * 0.085f),
                w * 0.02f, w * 0.02f, buckle
            )
        }
        // Front pocket with its zipper line.
        val pw = w * 0.52f
        val ph = bodyH * 0.30f
        val px0 = cx - pw / 2
        val py0 = y1 - bodyH * 0.36f
        c.drawRoundRect(
            RectF(px0, py0, px0 + pw, py0 + ph), w * 0.07f, w * 0.07f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF7B754.toInt() }
        )
        c.drawLine(
            px0 + w * 0.05f, py0 + ph * 0.26f, px0 + pw - w * 0.05f, py0 + ph * 0.26f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xA0601E
                alpha = 200
                strokeWidth = w * 0.014f
            }
        )
        // Soft right-side shade over everything, clipped to the body
        // (in the sample it is composited last, over straps/pocket).
        c.save()
        c.clipPath(bodyPath)
        c.drawRoundRect(
            RectF(x1 - w * 0.20f, y0, x1, y1), r, r,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x2E783C0A }
        )
        c.restore()

        // Reflection: the bag region (a slice above the body takes
        // in the handle) flipped, squashed, and faded with the
        // sample's power-curve gradient via DST_IN. Like the
        // sample, the crop spans the front face (x0..x1) — the 3D
        // rim is part of the bag, not of its reflection.
        val cropTop = (y0 - bodyH * 0.10f).toInt().coerceAtLeast(0)
        val cropH = (y1 - cropTop).toInt()
        val crop = Bitmap.createBitmap(bagBmp, 0, cropTop, w, cropH)
        val flipped = Bitmap.createBitmap(
            crop, 0, 0, w, cropH,
            Matrix().apply { postScale(1f, -1f) }, true
        )
        val reflH = ReflectionMath.reflectionHeight(cropH, ReflectionMath.BAG_HEIGHT_RATIO)
        val squashed = Bitmap.createScaledBitmap(flipped, w, reflH, true)
        val refl = Bitmap.createBitmap(w, reflH, Bitmap.Config.ARGB_8888)
        val rc = Canvas(refl)
        rc.drawBitmap(squashed, 0f, 0f, null)
        val fade = Paint().apply {
            shader = LinearGradient(
                0f, 0f, 0f, reflH.toFloat(),
                intArrayOf(
                    Color.argb(ReflectionMath.alphaAt(0f), 0, 0, 0),
                    Color.argb(ReflectionMath.alphaAt(0.5f), 0, 0, 0),
                    Color.argb(ReflectionMath.alphaAt(1f), 0, 0, 0)
                ),
                floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
            )
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        }
        rc.drawRect(0f, 0f, w.toFloat(), reflH.toFloat(), fade)

        val gap = (w * 0.02f).toInt()
        val out = Bitmap.createBitmap(
            canvasW, bodyTop + bodyH + gap + reflH, Bitmap.Config.ARGB_8888
        )
        val oc = Canvas(out)
        oc.drawBitmap(bagBmp, 0f, 0f, null)
        oc.drawBitmap(refl, 0f, (bodyTop + bodyH + gap).toFloat(), null)
        return out
    }

    /**
     * One in-folder book (v1.0.11): [cover] as the front face of a
     * 3D standing book — cream page block on the top and right
     * (offset up-right, depth 16% of the width, rise 55% of the
     * depth), a spine-shading strip on the cover's left edge, the
     * WHOLE silhouette's corners rounded — plus its reflection
     * below: the book's bottom 55% flipped, squashed to 124/402 of
     * the front height, faded 170·(1−t)^1.2, and slanted (rows
     * shift right, total 34/288 of the width). The reflection hangs
     * in the open space under the book; the shelf row leaves a gap
     * under it before the board, so it never touches the board.
     * Real covers and drawn placeholders both come through here.
     * Never throws: any failure returns [cover] unchanged.
     */
    fun bookBitmap(cover: Bitmap): Bitmap {
        try {
            val w = cover.width
            val h = cover.height
            if (w < 8 || h < 8) return cover
            val dep = (w * ReflectionMath.BOOK_DEPTH_RATIO).roundToInt().coerceAtLeast(1)
            val rise = (dep * ReflectionMath.BOOK_RISE_RATIO).roundToInt().coerceAtLeast(1)
            val layerW = w + dep
            val layerH = h + rise
            val unit = w / 288f // the sample's scale: front width 288

            val layer = Bitmap.createBitmap(layerW, layerH, Bitmap.Config.ARGB_8888)
            val c = Canvas(layer)
            val page = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFEEE4C6.toInt() }
            val pageLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFFD6CAA8.toInt()
                strokeWidth = (2 * unit).coerceAtLeast(1f)
            }
            // Top page face: (0,rise) (w,rise) (w+dep,0) (dep,0).
            val top = Path().apply {
                moveTo(0f, rise.toFloat())
                lineTo(w.toFloat(), rise.toFloat())
                lineTo(layerW.toFloat(), 0f)
                lineTo(dep.toFloat(), 0f)
                close()
            }
            c.drawPath(top, page)
            for (i in 1..3) {
                val t = i / 4f
                val y = rise * (1 - t)
                c.drawLine(dep * t, y, w + dep * t, y, pageLine)
            }
            // Right page face: (w,rise) (w,rise+h) (w+dep,h) (w+dep,0).
            val right = Path().apply {
                moveTo(w.toFloat(), rise.toFloat())
                lineTo(w.toFloat(), layerH.toFloat())
                lineTo(layerW.toFloat(), h.toFloat())
                lineTo(layerW.toFloat(), 0f)
                close()
            }
            c.drawPath(right, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFFE4D8B6.toInt()
            })
            for (i in 1..6) {
                val t = i / 6f
                val ya = rise + h * t
                c.drawLine(w.toFloat(), ya, layerW.toFloat(), ya - rise, pageLine)
            }
            // Cover wrap shadow along the right face's left edge.
            val wrapW = 5 * unit
            val wrap = Path().apply {
                moveTo(w.toFloat(), rise.toFloat())
                lineTo(w.toFloat(), layerH.toFloat())
                lineTo(w + wrapW, layerH - rise * wrapW / dep)
                lineTo(w + wrapW, rise - rise * wrapW / dep)
                close()
            }
            c.drawPath(wrap, Paint().apply { color = 0x28000000 })

            // Front cover, clipped to its rounded rect (radius
            // 21/288 of the width in the sample).
            val frontRadius = 21 * unit
            c.save()
            c.clipPath(Path().apply {
                addRoundRect(
                    RectF(0f, rise.toFloat(), w.toFloat(), layerH.toFloat()),
                    frontRadius, frontRadius, Path.Direction.CW
                )
            })
            c.drawBitmap(cover, null, RectF(0f, rise.toFloat(), w.toFloat(), layerH.toFloat()), null)
            // Spine shading strip on the left edge + top highlight.
            c.drawRect(
                0f, rise.toFloat(), 7 * unit, layerH.toFloat(),
                Paint().apply { color = 0x2A000000 }
            )
            c.drawLine(
                0f, rise.toFloat(), w.toFloat(), rise.toFloat(),
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = 0x46FFFFFF
                    strokeWidth = (2 * unit).coerceAtLeast(1f)
                }
            )
            c.restore()

            // Round the WHOLE silhouette (radius 19/334 of the
            // layer width in the sample) via a DST_IN mask.
            val mask = Bitmap.createBitmap(layerW, layerH, Bitmap.Config.ARGB_8888)
            val mc = Canvas(mask)
            mc.drawRoundRect(
                RectF(0f, 0f, layerW.toFloat(), layerH.toFloat()),
                19f / 334f * layerW, 19f / 334f * layerW,
                Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
            )
            val lc = Canvas(layer)
            lc.drawBitmap(
                mask, 0f, 0f,
                Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
            )

            // Reflection: bottom slice flipped, squashed, sheared,
            // faded — all driven by ReflectionMath (unit-tested).
            val sliceH = (layerH * ReflectionMath.BOOK_SLICE_RATIO).roundToInt()
                .coerceIn(1, layerH)
            val slice = Bitmap.createBitmap(layer, 0, layerH - sliceH, layerW, sliceH)
            val flipped = Bitmap.createBitmap(
                slice, 0, 0, layerW, sliceH,
                Matrix().apply { postScale(1f, -1f) }, true
            )
            val reflH = ReflectionMath.reflectionHeight(h, ReflectionMath.BOOK_HEIGHT_RATIO)
                .coerceAtLeast(1)
            val squashed = Bitmap.createScaledBitmap(flipped, layerW, reflH, true)
            val totalShift = (w * ReflectionMath.BOOK_SHEAR_RATIO).roundToInt()
            val refl = Bitmap.createBitmap(layerW + totalShift, reflH, Bitmap.Config.ARGB_8888)
            val rc = Canvas(refl)
            val rowPaint = Paint().apply { isFilterBitmap = true }
            for (i in 0 until reflH) {
                val shift = ReflectionMath.shearShift(i, reflH, totalShift)
                rc.drawBitmap(
                    squashed,
                    Rect(0, i, layerW, i + 1),
                    Rect(shift, i, shift + layerW, i + 1),
                    rowPaint
                )
            }
            val fade = Paint().apply {
                shader = LinearGradient(
                    0f, 0f, 0f, reflH.toFloat(),
                    intArrayOf(
                        Color.argb(ReflectionMath.bookAlphaAt(0f), 0, 0, 0),
                        Color.argb(ReflectionMath.bookAlphaAt(0.25f), 0, 0, 0),
                        Color.argb(ReflectionMath.bookAlphaAt(0.5f), 0, 0, 0),
                        Color.argb(ReflectionMath.bookAlphaAt(0.75f), 0, 0, 0),
                        Color.argb(ReflectionMath.bookAlphaAt(1f), 0, 0, 0)
                    ),
                    floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f), Shader.TileMode.CLAMP
                )
                xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
            }
            rc.drawRect(0f, 0f, refl.width.toFloat(), reflH.toFloat(), fade)

            // Composite: soft base shadow (drawn first, as in the
            // sample), the book, then the reflection 2px under the
            // book's base.
            val out = Bitmap.createBitmap(
                layerW + totalShift, layerH + 2 + reflH, Bitmap.Config.ARGB_8888
            )
            val oc = Canvas(out)
            val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x5A000000 }
            oc.drawOval(
                RectF(6 * unit, layerH - 8 * unit, layerW - 2 * unit, layerH + 12 * unit),
                shadow
            )
            oc.drawBitmap(layer, 0f, 0f, null)
            oc.drawBitmap(refl, 0f, (layerH + 2).toFloat(), null)
            return out
        } catch (t: Throwable) {
            return cover
        }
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
