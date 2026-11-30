package com.dannycom888.myreading.model

import kotlin.math.abs
import kotlin.math.hypot

/** Which corner of the page a curl peels from. */
enum class CurlCorner { TOP_LEFT, BOTTOM_LEFT, TOP_RIGHT, BOTTOM_RIGHT }

/** A 2D point in view pixels. */
data class CurlPoint(val x: Float, val y: Float)

/**
 * The fold line of a page curl: it passes through ([mx], [my]) — the
 * midpoint of the corner→touch segment — with unit direction
 * ([ux], [uy]) along the line and unit normal ([nx], [ny]) pointing
 * toward the corner side. By construction the fold is the perpendicular
 * bisector of corner→touch, so reflecting the corner across the line
 * lands exactly on the touch point.
 */
data class FoldLine(
    val mx: Float,
    val my: Float,
    val ux: Float,
    val uy: Float,
    val nx: Float,
    val ny: Float,
)

/**
 * Pure geometry for the simulated page turn (no Android classes, so it
 * is unit-testable). The page is modelled as a rigid sheet folding along
 * [FoldLine]: the corner-side part of the sheet flips over the line and
 * shows its back; the rest stays flat showing its front; whatever the
 * flipped part used to cover is revealed underneath.
 */
object CurlGeometry {

    fun cornerPoint(width: Float, height: Float, corner: CurlCorner): CurlPoint =
        when (corner) {
            CurlCorner.TOP_LEFT -> CurlPoint(0f, 0f)
            CurlCorner.BOTTOM_LEFT -> CurlPoint(0f, height)
            CurlCorner.TOP_RIGHT -> CurlPoint(width, 0f)
            CurlCorner.BOTTOM_RIGHT -> CurlPoint(width, height)
        }

    /**
     * Fold line for [corner] dragged to [touch]. Returns null when the
     * drag is degenerate (touch essentially on the corner).
     */
    fun foldLine(
        width: Float,
        height: Float,
        corner: CurlCorner,
        touch: CurlPoint,
    ): FoldLine? {
        val c = cornerPoint(width, height, corner)
        val dx = touch.x - c.x
        val dy = touch.y - c.y
        val len = hypot(dx, dy)
        if (len < 2f) return null
        // Normal points from the fold toward the corner, so the corner
        // has signed distance +len/2 and the touch point −len/2.
        val nx = -dx / len
        val ny = -dy / len
        return FoldLine(
            mx = (c.x + touch.x) / 2f,
            my = (c.y + touch.y) / 2f,
            ux = -ny,
            uy = nx,
            nx = nx,
            ny = ny,
        )
    }

    /** Signed distance from the fold line; positive on the corner side. */
    fun signedDistance(line: FoldLine, p: CurlPoint): Float =
        (p.x - line.mx) * line.nx + (p.y - line.my) * line.ny

    fun rect(width: Float, height: Float): List<CurlPoint> = listOf(
        CurlPoint(0f, 0f),
        CurlPoint(width, 0f),
        CurlPoint(width, height),
        CurlPoint(0f, height),
    )

    /** Sutherland–Hodgman clip of [poly] against one half-plane of [line]. */
    fun clipHalfPlane(
        poly: List<CurlPoint>,
        line: FoldLine,
        keepCornerSide: Boolean,
    ): List<CurlPoint> {
        if (poly.isEmpty()) return emptyList()
        val out = ArrayList<CurlPoint>()
        fun inside(p: CurlPoint): Boolean {
            val d = signedDistance(line, p)
            return if (keepCornerSide) d >= -0.001f else d <= 0.001f
        }
        fun intersect(a: CurlPoint, b: CurlPoint): CurlPoint {
            val da = signedDistance(line, a)
            val db = signedDistance(line, b)
            val t = if (abs(da - db) < 1e-6f) 0f else da / (da - db)
            return CurlPoint(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
        }
        var prev = poly.last()
        var prevIn = inside(prev)
        for (cur in poly) {
            val curIn = inside(cur)
            if (curIn) {
                if (!prevIn) out.add(intersect(prev, cur))
                out.add(cur)
            } else if (prevIn) {
                out.add(intersect(prev, cur))
            }
            prev = cur
            prevIn = curIn
        }
        return out
    }

    /** Part of the page that flips over (corner side of the fold). */
    fun flapPolygon(width: Float, height: Float, line: FoldLine): List<CurlPoint> =
        clipHalfPlane(rect(width, height), line, keepCornerSide = true)

    /** Part of the page that stays flat (far side of the fold). */
    fun frontPolygon(width: Float, height: Float, line: FoldLine): List<CurlPoint> =
        clipHalfPlane(rect(width, height), line, keepCornerSide = false)

    /** Reflect [p] across the fold line. */
    fun reflect(line: FoldLine, p: CurlPoint): CurlPoint {
        val d = signedDistance(line, p)
        return CurlPoint(p.x - 2f * d * line.nx, p.y - 2f * d * line.ny)
    }

    /**
     * Affine coefficients [a, b, tx, b, c, ty] of the reflection:
     * x' = a·x + b·y + tx, y' = b·x + c·y + ty. Matches the layout
     * android.graphics.Matrix expects in its 3×3 values array.
     */
    fun reflectionCoefficients(line: FoldLine): FloatArray {
        val a = 2f * line.ux * line.ux - 1f
        val b = 2f * line.ux * line.uy
        val c = 2f * line.uy * line.uy - 1f
        val tx = line.mx - a * line.mx - b * line.my
        val ty = line.my - b * line.mx - c * line.my
        return floatArrayOf(a, b, tx, b, c, ty)
    }

    /**
     * The chord where the fold line crosses the page rectangle (the two
     * boundary intersection points), or null if it misses the page.
     */
    fun foldSegment(
        width: Float,
        height: Float,
        line: FoldLine,
    ): Pair<CurlPoint, CurlPoint>? {
        val pts = ArrayList<CurlPoint>()
        fun add(p: CurlPoint) {
            if (pts.all { hypot(it.x - p.x, it.y - p.y) > 0.5f }) pts.add(p)
        }
        val edges = listOf(
            CurlPoint(0f, 0f) to CurlPoint(width, 0f),
            CurlPoint(width, 0f) to CurlPoint(width, height),
            CurlPoint(width, height) to CurlPoint(0f, height),
            CurlPoint(0f, height) to CurlPoint(0f, 0f),
        )
        for ((a, b) in edges) {
            val da = signedDistance(line, a)
            val db = signedDistance(line, b)
            if ((da <= 0f && db >= 0f) || (da >= 0f && db <= 0f)) {
                if (abs(da - db) < 1e-6f) continue
                val t = da / (da - db)
                if (t in 0f..1f) {
                    add(CurlPoint(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t))
                }
            }
        }
        return if (pts.size >= 2) pts[0] to pts[1] else null
    }

    /** Polygon area (absolute), for tests and sanity checks. */
    fun polygonArea(poly: List<CurlPoint>): Float {
        var sum = 0f
        for (i in poly.indices) {
            val a = poly[i]
            val b = poly[(i + 1) % poly.size]
            sum += a.x * b.y - b.x * a.y
        }
        return abs(sum) / 2f
    }
}
