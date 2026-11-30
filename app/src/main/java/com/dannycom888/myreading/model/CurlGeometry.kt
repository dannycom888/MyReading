package com.dannycom888.myreading.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sin

/** A 2D point in view pixels. */
data class CurlPoint(val x: Float, val y: Float)

/**
 * A straight line through ([mx], [my]) with unit direction
 * ([ux], [uy]) and unit normal ([nx], [ny]). Used for the curl's
 * tangent (fold) line: the sheet leaves the page plane along it,
 * [nx]/[ny] pointing toward the grabbed (lifting) side.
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
 * One solved curl state.
 *
 * The page is a flexible sheet that wraps a cylindrical roll of
 * radius [radius]. The roll's tangent line (where the sheet leaves
 * the plane) passes through ([fx], [fy]) with direction
 * ([ux], [uy]); [nx]/[ny] is the unit normal pointing toward the
 * grabbed side. [anchor] is the grabbed point on the page (a corner
 * or an edge point, by grab height); [anchorDist] is the arc length
 * of sheet between the tangent line and the anchor — the anchor's
 * rendered position lands exactly on the finger (see [project]).
 */
data class CurlFrame(
    val anchor: CurlPoint,
    val fx: Float,
    val fy: Float,
    val ux: Float,
    val uy: Float,
    val nx: Float,
    val ny: Float,
    val anchorDist: Float,
    val radius: Float,
)

/**
 * Pure geometry for the simulated page turn (no Android classes, so
 * it is unit-testable).
 *
 * Touch-anchored soft curl, modelled after Moon+ Reader: the sheet
 * is grabbed at an anchor chosen by WHERE the finger went down —
 * near the top/bottom of an edge it peels from that corner, mid-edge
 * it rolls from the edge point at the grab height. The roll axis is
 * perpendicular to the live drag vector, so the fold tilts as the
 * finger pushes diagonally and stays near-vertical for a straight
 * sideways push. The sheet does not fold flat: it wraps a cylinder
 * of radius [rollRadius], so the far side of the roll shows the
 * page's back and any sheet past a half-wrap lies flat again as a
 * "tail" on the revealed page. That arc mapping is what makes the
 * turn read as soft paper instead of a rigid board.
 */
object CurlGeometry {

    /** Roll radius for a page of this size: a soft, thick roll. */
    fun rollRadius(width: Float, height: Float): Float =
        minOf(0.13f * width, 0.25f * height).coerceAtLeast(1f)

    /**
     * The anchor for a turn in direction [dir] (+1 = next page, the
     * sheet peels from the right edge; −1 = previous, from the left)
     * when the finger went down at height [grabY]: top/bottom corner
     * in the outer 30% bands, the edge point itself in between.
     */
    fun anchorPoint(width: Float, height: Float, dir: Int, grabY: Float): CurlPoint {
        val x = if (dir > 0) width else 0f
        return when {
            grabY <= height * 0.30f -> CurlPoint(x, 0f)
            grabY >= height * 0.70f -> CurlPoint(x, height)
            else -> CurlPoint(x, grabY)
        }
    }

    /**
     * Solve the curl for [anchor] pulled to [touch]. The pull vector
     * (anchor − touch) sets the roll axis (perpendicular to it) and,
     * through [solveAnchorDist], how much sheet has been drawn into
     * the roll. Pull components pointing back OUT of the grabbed
     * edge are discarded — the sheet can only peel into the page.
     * Null when the pull is degenerate (finger still on the anchor).
     */
    fun solveCurl(
        width: Float,
        height: Float,
        anchor: CurlPoint,
        touch: CurlPoint,
        radius: Float,
    ): CurlFrame? {
        var vx = anchor.x - touch.x
        val vy = anchor.y - touch.y
        val rightSide = anchor.x >= width / 2f
        if (rightSide && vx < 0f) vx = 0f
        if (!rightSide && vx > 0f) vx = 0f
        val travel = hypot(vx, vy)
        if (travel < 2f || radius <= 0f) return null
        val nx = vx / travel
        val ny = vy / travel
        val sA = solveAnchorDist(travel, radius)
        return CurlFrame(
            anchor = anchor,
            fx = anchor.x - nx * sA,
            fy = anchor.y - ny * sA,
            ux = -ny,
            uy = nx,
            nx = nx,
            ny = ny,
            anchorDist = sA,
            radius = radius,
        )
    }

    /**
     * Inverse of the arc projection: given the straight-line travel
     * [travel] of the anchor away from its rest position, how much
     * sheet (arc length from the tangent line) has been pulled into
     * the roll. With f(s) = R·sin(s/R) for s ≤ πR (wrapping) and
     * f(s) = −(s − πR) past the half-wrap (flat tail), the anchor's
     * rendered displacement is g(s) = s − f(s); this returns g⁻¹.
     * g is monotonic (g′ = 1 − cos ≥ 0 on the wrap, 2 on the tail),
     * so the solution is unique.
     */
    fun solveAnchorDist(travel: Float, radius: Float): Float {
        if (travel <= 0f || radius <= 0f) return 0f
        val half = (PI * radius).toFloat()
        if (travel > half) return (travel + half) / 2f
        var lo = 0f
        var hi = half
        repeat(28) {
            val mid = (lo + hi) / 2f
            val g = mid - radius * sin(mid / radius)
            if (g < travel) lo = mid else hi = mid
        }
        return (lo + hi) / 2f
    }

    /** The tangent (fold) line of a solved curl, as a [FoldLine]. */
    fun frameLine(frame: CurlFrame): FoldLine =
        FoldLine(frame.fx, frame.fy, frame.ux, frame.uy, frame.nx, frame.ny)

    /**
     * Arc-length coordinate of a source point: its signed distance
     * from the tangent line, positive on the grabbed side. This is
     * the point's distance along the sheet from where it leaves the
     * plane — the input to the cylindrical wrap.
     */
    fun sheetDistance(frame: CurlFrame, p: CurlPoint): Float =
        (p.x - frame.fx) * frame.nx + (p.y - frame.fy) * frame.ny

    /**
     * Where a source point of the turning page is rendered. Points
     * on the flat side (s ≤ 0) stay put. Points in the roll wrap a
     * cylinder of radius R tangent at the fold line: rendered offset
     * along the normal is R·sin(s/R). Past the half-wrap (s > πR)
     * the sheet lies flat again, extending back across the fold:
     * offset −(s − πR). Continuous everywhere; the anchor projects
     * exactly onto the touch point by construction of [solveCurl].
     */
    fun project(frame: CurlFrame, p: CurlPoint): CurlPoint {
        val s = sheetDistance(frame, p)
        if (s <= 0f) return p
        val r = frame.radius
        val half = (PI * r).toFloat()
        val v = if (s <= half) r * sin(s / r) else -(s - half)
        val t = (p.x - frame.fx) * frame.ux + (p.y - frame.fy) * frame.uy
        return CurlPoint(
            frame.fx + frame.ux * t + frame.nx * v,
            frame.fy + frame.uy * t + frame.ny * v,
        )
    }

    /**
     * Brightness multiplier (0.55..1) for a source point of the
     * turning page, for mesh vertex colours: flat page 1.0; the roll
     * dips at its base, peaks at the crest (θ = π/2), and darkens
     * toward the far side (θ → π); the flat tail sits at 0.80 (it is
     * the page's back, drawn over by the back overlay anyway).
     */
    fun shade(frame: CurlFrame, p: CurlPoint): Float {
        val s = sheetDistance(frame, p)
        if (s <= 0f) return 1f
        val r = frame.radius
        val half = (PI * r).toFloat()
        if (s > half) return 0.80f
        val theta = s / r
        val q = maxOf(0f, (theta - (PI / 2).toFloat()) / (PI / 2).toFloat())
        return (0.88f + 0.12f * sin(theta) - 0.25f * q * q).coerceIn(0.55f, 1f)
    }

    /** Largest sheet distance among the page's corners. */
    fun maxSheetDistance(width: Float, height: Float, frame: CurlFrame): Float =
        rect(width, height).maxOf { sheetDistance(frame, it) }

    /**
     * Source-space polygon of the band of page whose sheet distance
     * lies in [s0, s1] — used to build the page-back overlay region
     * strip by strip.
     */
    fun bandPolygon(
        width: Float,
        height: Float,
        frame: CurlFrame,
        s0: Float,
        s1: Float,
    ): List<CurlPoint> {
        val atS0 = FoldLine(
            frame.fx + frame.nx * s0, frame.fy + frame.ny * s0,
            frame.ux, frame.uy, frame.nx, frame.ny,
        )
        val atS1 = FoldLine(
            frame.fx + frame.nx * s1, frame.fy + frame.ny * s1,
            frame.ux, frame.uy, frame.nx, frame.ny,
        )
        val outer = clipHalfPlane(rect(width, height), atS0, keepCornerSide = true)
        return clipHalfPlane(outer, atS1, keepCornerSide = false)
    }

    /**
     * Affine coefficients for drawing the page's BACK where the
     * sheet has rolled past vertical: the front bitmap reflected
     * across the tangent line, then shifted by πR along the normal
     * so the print registers with the wrapped tail (whose rendered
     * offset is −(s − πR), not the flat reflection's −s). Layout
     * matches android.graphics.Matrix's values array.
     */
    fun backCoefficients(frame: CurlFrame): FloatArray {
        val coef = reflectionCoefficients(frameLine(frame))
        val shift = (PI * frame.radius).toFloat()
        coef[2] += frame.nx * shift
        coef[5] += frame.ny * shift
        return coef
    }

    // ------------------------------------------------- line helpers

    /** Signed distance from a line; positive on the normal side. */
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

    /** Part of the page on the grabbed side of [line] (it lifts). */
    fun flapPolygon(width: Float, height: Float, line: FoldLine): List<CurlPoint> =
        clipHalfPlane(rect(width, height), line, keepCornerSide = true)

    /** Part of the page that stays flat (far side of [line]). */
    fun frontPolygon(width: Float, height: Float, line: FoldLine): List<CurlPoint> =
        clipHalfPlane(rect(width, height), line, keepCornerSide = false)

    /** Reflect [p] across [line]. */
    fun reflect(line: FoldLine, p: CurlPoint): CurlPoint {
        val d = signedDistance(line, p)
        return CurlPoint(p.x - 2f * d * line.nx, p.y - 2f * d * line.ny)
    }

    /**
     * Affine coefficients [a, b, tx, b, c, ty] of the reflection
     * across [line]: x' = a·x + b·y + tx, y' = b·x + c·y + ty.
     * Matches the layout android.graphics.Matrix expects.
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
     * The chord where [line] crosses the page rectangle, or null if
     * it misses the page.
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
