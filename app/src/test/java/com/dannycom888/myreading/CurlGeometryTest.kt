package com.dannycom888.myreading

import com.dannycom888.myreading.model.CurlCorner
import com.dannycom888.myreading.model.CurlGeometry
import com.dannycom888.myreading.model.CurlPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class CurlGeometryTest {

    private val w = 1000f
    private val h = 1600f
    private val eps = 0.75f

    private fun assertPointNear(expected: CurlPoint, actual: CurlPoint) {
        assertTrue(
            "expected $expected near $actual",
            hypot(expected.x - actual.x, expected.y - actual.y) < eps
        )
    }

    @Test
    fun cornerPoints() {
        assertEquals(CurlPoint(0f, 0f), CurlGeometry.cornerPoint(w, h, CurlCorner.TOP_LEFT))
        assertEquals(CurlPoint(0f, h), CurlGeometry.cornerPoint(w, h, CurlCorner.BOTTOM_LEFT))
        assertEquals(CurlPoint(w, 0f), CurlGeometry.cornerPoint(w, h, CurlCorner.TOP_RIGHT))
        assertEquals(CurlPoint(w, h), CurlGeometry.cornerPoint(w, h, CurlCorner.BOTTOM_RIGHT))
    }

    @Test
    fun reflectingCornerAcrossFoldLandsOnTouch() {
        val cases = listOf(
            CurlCorner.BOTTOM_RIGHT to CurlPoint(620f, 1250f),
            CurlCorner.BOTTOM_RIGHT to CurlPoint(300f, 900f),
            CurlCorner.TOP_RIGHT to CurlPoint(450f, 380f),
            CurlCorner.BOTTOM_LEFT to CurlPoint(380f, 1400f),
            CurlCorner.TOP_LEFT to CurlPoint(700f, 500f),
        )
        for ((corner, touch) in cases) {
            val line = CurlGeometry.foldLine(w, h, corner, touch)
            assertNotNull("fold for $corner -> $touch", line)
            val c = CurlGeometry.cornerPoint(w, h, corner)
            assertPointNear(touch, CurlGeometry.reflect(line!!, c))
            // The touch is on the far side, the corner on the corner side.
            assertTrue(CurlGeometry.signedDistance(line, c) > 0f)
            assertTrue(CurlGeometry.signedDistance(line, touch) < 0f)
        }
    }

    @Test
    fun reflectionCoefficientsMatchReflect() {
        val line = CurlGeometry.foldLine(w, h, CurlCorner.BOTTOM_RIGHT, CurlPoint(400f, 1000f))!!
        val coef = CurlGeometry.reflectionCoefficients(line)
        for (p in listOf(CurlPoint(0f, 0f), CurlPoint(1000f, 1600f), CurlPoint(123f, 456f))) {
            val viaMatrix = CurlPoint(
                coef[0] * p.x + coef[1] * p.y + coef[2],
                coef[3] * p.x + coef[4] * p.y + coef[5],
            )
            assertPointNear(CurlGeometry.reflect(line, p), viaMatrix)
        }
    }

    @Test
    fun flapAndFrontAreasSumToPageArea() {
        val line = CurlGeometry.foldLine(w, h, CurlCorner.BOTTOM_RIGHT, CurlPoint(350f, 1100f))!!
        val flap = CurlGeometry.flapPolygon(w, h, line)
        val front = CurlGeometry.frontPolygon(w, h, line)
        val total = CurlGeometry.polygonArea(flap) + CurlGeometry.polygonArea(front)
        assertEquals(w * h, total, w * h * 0.01f)
        assertTrue(CurlGeometry.polygonArea(flap) > 0f)
        assertTrue(CurlGeometry.polygonArea(front) > 0f)
    }

    @Test
    fun straightLeftDragGivesVerticalFold() {
        // Dragging the bottom-right corner straight left: fold is the
        // vertical line x = (1000+400)/2 = 700, cutting top/bottom edges.
        val line = CurlGeometry.foldLine(w, h, CurlCorner.BOTTOM_RIGHT, CurlPoint(400f, 1600f))!!
        val seg = CurlGeometry.foldSegment(w, h, line)
        assertNotNull(seg)
        assertEquals(700f, seg!!.first.x, eps)
        assertEquals(700f, seg.second.x, eps)
        val ys = listOf(seg.first.y, seg.second.y).sorted()
        assertEquals(0f, ys[0], eps)
        assertEquals(h, ys[1], eps)
    }

    @Test
    fun foldSegmentStaysInsidePage() {
        val line = CurlGeometry.foldLine(w, h, CurlCorner.BOTTOM_LEFT, CurlPoint(800f, 700f))!!
        val seg = CurlGeometry.foldSegment(w, h, line)
        assertNotNull(seg)
        for (p in listOf(seg!!.first, seg.second)) {
            assertTrue(p.x >= -eps && p.x <= w + eps)
            assertTrue(p.y >= -eps && p.y <= h + eps)
            // On the fold line.
            assertTrue(abs(CurlGeometry.signedDistance(line, p)) < eps)
        }
    }

    @Test
    fun degenerateDragHasNoFold() {
        assertNull(
            CurlGeometry.foldLine(w, h, CurlCorner.BOTTOM_RIGHT, CurlPoint(1000f, 1600f))
        )
    }
}
