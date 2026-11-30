package com.dannycom888.myreading

import com.dannycom888.myreading.model.CurlFrame
import com.dannycom888.myreading.model.CurlGeometry
import com.dannycom888.myreading.model.CurlPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Invariants of the touch-anchored cylindrical curl model:
 * the anchor renders exactly onto the finger, the wrap is
 * continuous, flat points never move, shading stays in range,
 * and degenerate pulls solve to nothing.
 */
class CurlGeometryTest {

    private val w = 1000f
    private val h = 1600f
    private val eps = 1.0f
    private val radius = CurlGeometry.rollRadius(w, h)

    private fun assertPointNear(expected: CurlPoint, actual: CurlPoint, tol: Float = eps) {
        assertTrue(
            "expected $expected near $actual",
            hypot(expected.x - actual.x, expected.y - actual.y) < tol
        )
    }

    private fun frame(anchor: CurlPoint, touch: CurlPoint): CurlFrame {
        val f = CurlGeometry.solveCurl(w, h, anchor, touch, radius)
        assertNotNull("curl for $anchor -> $touch", f)
        return f!!
    }

    // ---------------------------------------------------------- anchors

    @Test
    fun anchorModesByGrabHeight() {
        // Next page (peels from the right edge).
        assertEquals(CurlPoint(w, 0f), CurlGeometry.anchorPoint(w, h, 1, 0f))
        assertEquals(CurlPoint(w, 0f), CurlGeometry.anchorPoint(w, h, 1, h * 0.29f))
        assertEquals(CurlPoint(w, h * 0.5f), CurlGeometry.anchorPoint(w, h, 1, h * 0.5f))
        assertEquals(CurlPoint(w, h), CurlGeometry.anchorPoint(w, h, 1, h * 0.71f))
        assertEquals(CurlPoint(w, h), CurlGeometry.anchorPoint(w, h, 1, h))
        // Previous page (left edge).
        assertEquals(CurlPoint(0f, 0f), CurlGeometry.anchorPoint(w, h, -1, 10f))
        assertEquals(CurlPoint(0f, h * 0.5f), CurlGeometry.anchorPoint(w, h, -1, h * 0.5f))
        assertEquals(CurlPoint(0f, h), CurlGeometry.anchorPoint(w, h, -1, h - 10f))
    }

    // --------------------------------------------- anchor tracks finger

    @Test
    fun anchorProjectsExactlyOntoTouch() {
        val cases = listOf(
            // Corner anchor, diagonal drag.
            CurlPoint(w, h) to CurlPoint(620f, 1250f),
            CurlPoint(w, 0f) to CurlPoint(450f, 380f),
            // Edge anchor, near-straight sideways drag.
            CurlPoint(w, 800f) to CurlPoint(400f, 820f),
            // Left-side anchors.
            CurlPoint(0f, 800f) to CurlPoint(600f, 700f),
            CurlPoint(0f, h) to CurlPoint(380f, 1400f),
            // Travel beyond the half-wrap (flat tail regime).
            CurlPoint(w, h) to CurlPoint(-200f, 1500f),
            CurlPoint(w, 800f) to CurlPoint(-500f, 300f),
        )
        for ((anchor, touch) in cases) {
            val f = frame(anchor, touch)
            assertPointNear(touch, CurlGeometry.project(f, anchor), 1.5f)
        }
    }

    @Test
    fun straightSidewaysDragGivesNearVerticalFold() {
        val f = frame(CurlPoint(w, 800f), CurlPoint(400f, 815f))
        // Axis (fold direction) is near-vertical: |ux| small, |uy| ~ 1.
        assertTrue("axis ux=${f.ux}", abs(f.ux) < 0.1f)
        assertTrue("axis uy=${f.uy}", abs(f.uy) > 0.99f)
        // Normal points back toward the grabbed (right) side.
        assertTrue(f.nx > 0.99f)
    }

    @Test
    fun diagonalDragTiltsTheFold() {
        // Pulling the bottom-right corner up-left at 45°: the fold
        // axis is perpendicular to the pull, i.e. at 45° the other way.
        val f = frame(CurlPoint(w, h), CurlPoint(w - 300f, h - 300f))
        assertTrue("axis ux=${f.ux}", abs(abs(f.ux) - 0.7071f) < 0.02f)
        assertTrue("axis uy=${f.uy}", abs(abs(f.uy) - 0.7071f) < 0.02f)
        assertTrue("normal nx=${f.nx}", abs(f.nx - 0.7071f) < 0.02f)
        assertTrue("normal ny=${f.ny}", abs(f.ny - 0.7071f) < 0.02f)
    }

    // --------------------------------------------------------- the wrap

    @Test
    fun flatSidePointsDoNotMove() {
        val f = frame(CurlPoint(w, h), CurlPoint(500f, 1200f))
        for (p in listOf(CurlPoint(0f, 0f), CurlPoint(0f, h), CurlPoint(120f, 800f))) {
            assertTrue(CurlGeometry.sheetDistance(f, p) <= 0f)
            assertPointNear(p, CurlGeometry.project(f, p), 0.01f)
            assertEquals(1f, CurlGeometry.shade(f, p), 0.001f)
        }
    }

    @Test
    fun projectionIsContinuousAcrossTheHalfWrap() {
        val f = frame(CurlPoint(w, 800f), CurlPoint(300f, 800f))
        val half = (PI * f.radius).toFloat()
        fun atS(s: Float) = CurlPoint(f.fx + f.nx * s, f.fy + f.ny * s)
        val before = CurlGeometry.project(f, atS(half - 0.5f))
        val after = CurlGeometry.project(f, atS(half + 0.5f))
        assertPointNear(before, after, 2f)
        // And the crest (s = πR/2) projects R away from the fold.
        val crest = CurlGeometry.project(f, atS(half / 2f))
        val crestDist = hypot(crest.x - f.fx, crest.y - f.fy)
        assertEquals(f.radius, crestDist, 1.5f)
    }

    @Test
    fun shadePeaksAtCrestAndDarkensPastIt() {
        val f = frame(CurlPoint(w, 800f), CurlPoint(300f, 800f))
        fun atS(s: Float) = CurlPoint(f.fx + f.nx * s, f.fy + f.ny * s)
        val half = (PI * f.radius).toFloat()
        val base = CurlGeometry.shade(f, atS(1f))
        val crest = CurlGeometry.shade(f, atS(half / 2f))
        val farSide = CurlGeometry.shade(f, atS(half))
        val tail = CurlGeometry.shade(f, atS(half + 50f))
        assertTrue("crest $crest > base $base", crest > base)
        assertTrue("crest $crest > far $farSide", crest > farSide)
        assertEquals(0.80f, tail, 0.001f)
        // Everything stays in a sane multiplier range.
        var s = 0f
        while (s < half + 200f) {
            val v = CurlGeometry.shade(f, atS(s))
            assertTrue("shade $v at s=$s", v in 0.55f..1f)
            s += 7f
        }
    }

    @Test
    fun solveAnchorDistRoundTrips() {
        // g(s) computed independently from the projection definition.
        fun g(s: Float, r: Float): Float {
            val half = (PI * r).toFloat()
            return if (s <= half) s - r * kotlin.math.sin(s / r) else 2f * s - half
        }
        for (r in listOf(40f, 130f, 260f)) {
            var travel = 0.5f
            while (travel < 1500f) {
                val s = CurlGeometry.solveAnchorDist(travel, r)
                assertEquals("r=$r travel=$travel", travel, g(s, r), travel * 0.01f + 0.6f)
                travel *= 1.7f
            }
        }
        assertEquals(0f, CurlGeometry.solveAnchorDist(0f, radius), 0.001f)
    }

    // ------------------------------------------------------ page regions

    @Test
    fun flapAndFrontAreasSumToPageArea() {
        val f = frame(CurlPoint(w, h), CurlPoint(350f, 1100f))
        val line = CurlGeometry.frameLine(f)
        val flap = CurlGeometry.flapPolygon(w, h, line)
        val front = CurlGeometry.frontPolygon(w, h, line)
        val total = CurlGeometry.polygonArea(flap) + CurlGeometry.polygonArea(front)
        assertEquals(w * h, total, w * h * 0.01f)
        assertTrue(CurlGeometry.polygonArea(flap) > 0f)
        assertTrue(CurlGeometry.polygonArea(front) > 0f)
    }

    @Test
    fun bandPolygonsTileTheFlap() {
        val f = frame(CurlPoint(w, h), CurlPoint(350f, 1100f))
        val line = CurlGeometry.frameLine(f)
        val flapArea = CurlGeometry.polygonArea(CurlGeometry.flapPolygon(w, h, line))
        val sMax = CurlGeometry.maxSheetDistance(w, h, f)
        var bandArea = 0f
        val strips = 8
        for (k in 0 until strips) {
            val s0 = sMax * k / strips
            val s1 = sMax * (k + 1) / strips
            val band = CurlGeometry.bandPolygon(w, h, f, s0, s1)
            bandArea += CurlGeometry.polygonArea(band)
            for (p in band) {
                val s = CurlGeometry.sheetDistance(f, p)
                assertTrue("band point s=$s outside [$s0,$s1]", s >= s0 - eps && s <= s1 + eps)
            }
        }
        assertEquals(flapArea, bandArea, flapArea * 0.02f)
    }

    @Test
    fun backCoefficientsRegisterTheTail() {
        // Big pull: the anchor is in the flat-tail regime, where the
        // back transform must agree with the arc projection exactly.
        val anchor = CurlPoint(w, h)
        val touch = CurlPoint(-200f, 1500f)
        val f = frame(anchor, touch)
        assertTrue(f.anchorDist > (PI * f.radius).toFloat())
        val coef = CurlGeometry.backCoefficients(f)
        val viaMatrix = CurlPoint(
            coef[0] * anchor.x + coef[1] * anchor.y + coef[2],
            coef[3] * anchor.x + coef[4] * anchor.y + coef[5],
        )
        assertPointNear(CurlGeometry.project(f, anchor), viaMatrix, 1.5f)
        assertPointNear(touch, viaMatrix, 1.5f)
    }

    @Test
    fun reflectionCoefficientsMatchReflect() {
        val f = frame(CurlPoint(w, h), CurlPoint(400f, 1000f))
        val line = CurlGeometry.frameLine(f)
        val coef = CurlGeometry.reflectionCoefficients(line)
        for (p in listOf(CurlPoint(0f, 0f), CurlPoint(1000f, 1600f), CurlPoint(123f, 456f))) {
            val viaMatrix = CurlPoint(
                coef[0] * p.x + coef[1] * p.y + coef[2],
                coef[3] * p.x + coef[4] * p.y + coef[5],
            )
            assertPointNear(CurlGeometry.reflect(line, p), viaMatrix)
        }
    }

    // ------------------------------------------------------- degenerate

    @Test
    fun degeneratePullsHaveNoCurl() {
        val anchor = CurlPoint(w, h)
        assertNull(CurlGeometry.solveCurl(w, h, anchor, anchor, radius))
        assertNull(CurlGeometry.solveCurl(w, h, anchor, CurlPoint(w - 1f, h), radius))
        // Pulling straight back out of the grabbed edge: nothing peels.
        assertNull(CurlGeometry.solveCurl(w, h, anchor, CurlPoint(w + 200f, h), radius))
        assertNull(
            CurlGeometry.solveCurl(w, h, CurlPoint(0f, 800f), CurlPoint(-200f, 800f), radius)
        )
    }
}
