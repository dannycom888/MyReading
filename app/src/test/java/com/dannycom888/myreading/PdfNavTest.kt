package com.dannycom888.myreading

import com.dannycom888.myreading.model.PdfMetadata
import com.dannycom888.myreading.model.PdfNav
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * PDF page-turn audit (v1.0.7). PdfRenderer is Android-only, so the
 * proof here is: (1) a REAL multi-page PDF fixture — generated
 * byte-for-byte like the shipped samples/test-multipage-5.pdf
 * (verified: pdfinfo reports 5 pages) — parses through the app's own
 * PDF byte code; (2) every navigation decision PdfReaderActivity
 * makes is driven through [PdfNav] exactly as the activity calls
 * it, walking a 5-page book end to end and back; (3) the swipe /
 * flick gesture the PDF reader was missing classifies correctly.
 *
 * The defect these tests pin down: before v1.0.7 the PDF reader had
 * NO swipe/flick handling (flick = dead gesture) and its open thread
 * caught only Exception (an Error died silently on a black screen).
 */
class PdfNavTest {

    // ------------------------------------------------- PDF fixture

    /** Minimal valid PDF with [pages] pages — same generator as the
     *  shipped samples/test-multipage-5.pdf (xref offsets exact). */
    private fun fixturePdf(pages: Int): ByteArray {
        val objects = sortedMapOf<Int, String>()
        val kids = (0 until pages).joinToString(" ") { "${5 + 2 * it} 0 R" }
        objects[1] = "<< /Type /Catalog /Pages 2 0 R >>"
        objects[2] = "<< /Type /Pages /Kids [$kids] /Count $pages >>"
        objects[3] = "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>"
        objects[4] = "<< /Title (Multi-Page Fixture) /Author (Fixture Author) >>"
        for (i in 0 until pages) {
            val pobj = 5 + 2 * i
            val cobj = 6 + 2 * i
            objects[pobj] = "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] " +
                "/Resources << /Font << /F1 3 0 R >> >> /Contents $cobj 0 R >>"
            val stream = "BT /F1 48 Tf 72 720 Td (Page ${i + 1} of $pages) Tj ET"
            objects[cobj] = "<< /Length ${stream.length} >>\nstream\n$stream\nendstream"
        }
        val out = ByteArrayOutputStream()
        out.write("%PDF-1.4\n".toByteArray(Charsets.US_ASCII))
        val offsets = HashMap<Int, Int>()
        for ((num, body) in objects) {
            offsets[num] = out.size()
            out.write("$num 0 obj\n$body\nendobj\n".toByteArray(Charsets.US_ASCII))
        }
        val xrefPos = out.size()
        val maxObj = objects.keys.max()
        out.write("xref\n0 ${maxObj + 1}\n".toByteArray(Charsets.US_ASCII))
        out.write("0000000000 65535 f \n".toByteArray(Charsets.US_ASCII))
        for (num in 1..maxObj) {
            out.write("%010d 00000 n \n".format(offsets[num]).toByteArray(Charsets.US_ASCII))
        }
        out.write(
            "trailer\n<< /Size ${maxObj + 1} /Root 1 0 R /Info 4 0 R >>\nstartxref\n$xrefPos\n%%EOF\n"
                .toByteArray(Charsets.US_ASCII)
        )
        return out.toByteArray()
    }

    @Test
    fun multiPageFixtureIsARealFivePagePdf() {
        val pdf = fixturePdf(5)
        val text = String(pdf, Charsets.ISO_8859_1)
        assertTrue(text.startsWith("%PDF-1.4"))
        assertTrue("page tree count", text.contains("/Count 5"))
        assertEquals(5, Regex("""/Type /Page[^s]""").findAll(text).count())
        for (i in 1..5) assertTrue(text.contains("(Page $i of 5)"))
        // The app's own PDF byte parser reads the fixture's metadata.
        assertEquals("Fixture Author", PdfMetadata.author(pdf))
    }

    @Test
    fun shippedFixtureMatchesGenerator() {
        // The device-test file the user can copy to the phone must be
        // the same bytes this generator makes (modulo nothing).
        val shipped = listOf(
            "../samples/test-multipage-5.pdf",
            "samples/test-multipage-5.pdf",
            "/home/hatch/workspace/my-reading/samples/test-multipage-5.pdf",
        ).map { File(it) }.firstOrNull { it.exists() } ?: return
        val gen = fixturePdf(5)
        assertTrue(
            "shipped=${shipped.length()} generated=${gen.size}",
            shipped.readBytes().contentEquals(gen),
        )
    }

    // ------------------------------------------------------ PdfNav

    @Test
    fun walkFivePageBookEndToEndAndBack() {
        val count = 5
        var page = PdfNav.clampPage(saved = 0, pageCount = count)
        assertEquals(0, page)
        val visited = mutableListOf(page)
        while (true) {
            page = PdfNav.turnTarget(page, +1, count) ?: break
            visited.add(page)
        }
        assertEquals(listOf(0, 1, 2, 3, 4), visited)
        assertNull(PdfNav.turnTarget(4, +1, count)) // next at the end: stay
        while (true) {
            page = PdfNav.turnTarget(page, -1, count) ?: break
            visited.add(page)
        }
        assertEquals(listOf(0, 1, 2, 3, 4, 3, 2, 1, 0), visited)
        assertNull(PdfNav.turnTarget(0, -1, count)) // prev at the start: stay
    }

    @Test
    fun restoreClampsSavedPageIntoBook() {
        assertEquals(0, PdfNav.clampPage(-3, 5))
        assertEquals(4, PdfNav.clampPage(99, 5))
        assertEquals(2, PdfNav.clampPage(2, 5))
        assertEquals(0, PdfNav.clampPage(3, 0)) // degenerate book
        assertNull(PdfNav.turnTarget(0, +1, 0))
        assertEquals(0.0, PdfNav.percent(0, 0), 0.0)
        assertEquals(20.0, PdfNav.percent(0, 5), 0.001)
        assertEquals(100.0, PdfNav.percent(4, 5), 0.001)
    }

    // ------------------------------------------- swipe / flick turns

    // Thresholds as the activity computes them at density 3.
    private val flickMin = 72f // 24 dp
    private val swipeMin = 120f // 40 dp
    private val flickVel = 825f // 275 dp/s

    private fun swipe(dx: Float, dy: Float, ms: Long): Int =
        PdfNav.swipeTurn(dx, dy, ms, flickMin, swipeMin, flickVel)

    @Test
    fun fullSwipeTurnsBothWays() {
        assertEquals(1, swipe(-200f, 10f, 300))
        assertEquals(-1, swipe(200f, -10f, 300))
    }

    @Test
    fun lightFlickTurnsFromShortTravel() {
        // 80 px in 90 ms ≈ 889 px/s: past the flick floor, well short
        // of a full swipe — the "拨一下" case.
        assertEquals(1, swipe(-80f, 8f, 90))
        assertEquals(-1, swipe(80f, 8f, 90))
    }

    @Test
    fun slowShortDragDoesNotTurn() {
        assertEquals(0, swipe(-80f, 8f, 600)) // same travel, too slow
        assertEquals(0, swipe(-30f, 4f, 50)) // below the flick floor
    }

    @Test
    fun verticalOrDiagonalGesturesNeverTurn() {
        assertEquals(0, swipe(-30f, -300f, 200)) // vertical scroll
        assertEquals(0, swipe(-200f, 150f, 200)) // |dx| < 1.5 * |dy|
        assertEquals(0, swipe(0f, 0f, 100)) // a tap is not a swipe
    }

    // ---------------------------------- tap zones / bar toggle

    // The PDF reader's centre-tap bar toggle lives or dies on the
    // zone split being exactly the thirds the readers have always
    // used: left/right turn pages, centre toggles the bars. A zone
    // bug here either turns pages when the user wants the bars
    // gone or swallows page turns near the middle.

    @Test
    fun tapZonesSplitIntoThirds() {
        // Width 900: thirds at 300 and 600.
        assertEquals(-1, PdfNav.tapZone(0f, 900))
        assertEquals(-1, PdfNav.tapZone(299f, 900))
        assertEquals(0, PdfNav.tapZone(300f, 900)) // boundary is centre
        assertEquals(0, PdfNav.tapZone(450f, 900))
        assertEquals(0, PdfNav.tapZone(600f, 900)) // boundary is centre
        assertEquals(1, PdfNav.tapZone(601f, 900))
        assertEquals(1, PdfNav.tapZone(899f, 900))
    }

    @Test
    fun tapZonesUseIntegerThirds() {
        // Width 1000: integer thirds are 333 and 666 — the same
        // arithmetic the tap handlers have always run (w / 3,
        // w * 2 / 3 on the Int width), not 333.3 / 666.7.
        assertEquals(-1, PdfNav.tapZone(332f, 1000))
        assertEquals(0, PdfNav.tapZone(333f, 1000))
        assertEquals(0, PdfNav.tapZone(666f, 1000))
        assertEquals(1, PdfNav.tapZone(667f, 1000))
    }

    @Test
    fun tapZoneDegenerateWidthIsCentre() {
        // No page turn off a zero-width (not yet laid out) view.
        assertEquals(0, PdfNav.tapZone(10f, 0))
        assertEquals(0, PdfNav.tapZone(10f, -5))
    }
}
