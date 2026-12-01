package com.dannycom888.myreading.model

import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Pure math for the shelf reflections (v1.0.11) — no Android types,
 * so the geometry is unit-testable on the JVM. A reflection is the
 * source flipped vertically, squashed to a fraction of its height,
 * and faded with a power-curve alpha gradient: strongest at the
 * source's base, gone at the far end. The numbers come from the
 * user-approved design samples (design/make_backpack_sample3.py
 * for the bag, design/make_book_sample10.py for the books):
 *
 * - Bag: reflection height ratio 0.42, per-row alpha
 *   135·(1−t)^1.4 (the stronger fade the user asked for after the
 *   first sample round; the original 89 was too faint on wood).
 * - Book: the reflection is the rendered 3D book's bottom 55%
 *   slice, squashed to 124/402 of the book's front height, alpha
 *   170·(1−t)^1.2, and SLANTED — rows shift right as they descend
 *   (total 34/288 of the book's front width), top row unshifted.
 *   It hangs in the open space under the book and ends before the
 *   shelf board below it; that gap is layout, not math, and lives
 *   in the shelf row (see MainActivity).
 */
object ReflectionMath {

    /** Bag reflection height as a fraction of the flipped region. */
    const val BAG_HEIGHT_RATIO = 0.42f

    /** Bag alpha at the reflection's top edge (the source's base). */
    const val TOP_ALPHA = 135

    /** Bag fade curve exponent: >1 makes the tail vanish faster. */
    const val FADE_EXPONENT = 1.4f

    // ------------------------------------------------------------ books

    /** Book depth (page-block offset) as a fraction of front width. */
    const val BOOK_DEPTH_RATIO = 0.16f

    /** Page-block rise as a fraction of the depth. */
    const val BOOK_RISE_RATIO = 0.55f

    /** Fraction of the rendered book's height used as the slice. */
    const val BOOK_SLICE_RATIO = 0.55f

    /** Book reflection height as a fraction of the FRONT height. */
    const val BOOK_HEIGHT_RATIO = 124f / 402f

    /** Book alpha at the reflection's top edge. */
    const val BOOK_TOP_ALPHA = 170

    /** Book fade curve exponent. */
    const val BOOK_FADE_EXPONENT = 1.2f

    /** Total rightward shear over the reflection, per front width. */
    const val BOOK_SHEAR_RATIO = 34f / 288f

    /**
     * Pixel height of a reflection whose flipped source region is
     * [sourceHeight] px tall. The ratio is clamped to [0, 1];
     * a non-positive source has no reflection.
     */
    fun reflectionHeight(sourceHeight: Int, ratio: Float): Int {
        if (sourceHeight <= 0) return 0
        val r = ratio.coerceIn(0f, 1f)
        return (sourceHeight * r).roundToInt().coerceAtLeast(0)
    }

    /**
     * Alpha (0–255) at [fraction] of the way down a reflection with
     * the given [topAlpha] and fade [exponent]: [topAlpha] at the
     * top (fraction 0), 0 at the bottom (1), following the
     * (1−t)^exponent curve. Out-of-range fractions clamp to the
     * endpoints.
     */
    fun alphaAt(fraction: Float, topAlpha: Int, exponent: Float): Int {
        val t = fraction.coerceIn(0f, 1f)
        return (topAlpha * (1f - t).pow(exponent)).roundToInt().coerceIn(0, 255)
    }

    /** Bag fade: alpha at [fraction] down the bag's reflection. */
    fun alphaAt(fraction: Float): Int = alphaAt(fraction, TOP_ALPHA, FADE_EXPONENT)

    /** Book fade: alpha at [fraction] down a book's reflection. */
    fun bookAlphaAt(fraction: Float): Int =
        alphaAt(fraction, BOOK_TOP_ALPHA, BOOK_FADE_EXPONENT)

    /**
     * Rightward pixel shift of reflection row [row] (0 = top, the
     * row attached to the source's base) out of [height] rows, for
     * a total shear of [totalShift] px at the last row — the
     * sample's `int(k_total · i / height)`: row 0 never shifts,
     * the shift grows linearly, and the last row stays just under
     * [totalShift]. Degenerate heights have no shift.
     */
    fun shearShift(row: Int, height: Int, totalShift: Int): Int {
        if (height <= 0 || totalShift <= 0) return 0
        val r = row.coerceIn(0, height)
        return (totalShift.toFloat() * r / height).toInt().coerceIn(0, totalShift)
    }
}
