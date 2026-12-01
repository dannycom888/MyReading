package com.dannycom888.myreading

import com.dannycom888.myreading.model.ByteArrayZipSource
import com.dannycom888.myreading.model.PsdParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * PSD composite decoding (v1.0.13) on hand-built fixtures: a 4×3
 * RGB image with distinct channel values, stored raw (compression
 * 0) and PackBits (compression 1). The same byte layout was
 * cross-checked against Pillow's PSD reader during development —
 * the fixture is a genuine PSD, not just parser-shaped bytes.
 * A file that ends before the image data must fail with 没有合成图.
 */
class PsdParserTest {

    private val w = 4
    private val h = 3

    // Plane values: R ramps 10.., G ramps 100.., B ramps 200...
    private val rPlane = ByteArray(w * h) { (10 + it).toByte() }
    private val gPlane = ByteArray(w * h) { (100 + it).toByte() }
    private val bPlane = ByteArray(w * h) { (200 + it).toByte() }

    private fun be16(out: ByteArrayOutputStream, v: Int) {
        out.write((v shr 8) and 0xFF); out.write(v and 0xFF)
    }

    private fun be32(out: ByteArrayOutputStream, v: Int) {
        out.write((v shr 24) and 0xFF); out.write((v shr 16) and 0xFF)
        out.write((v shr 8) and 0xFF); out.write(v and 0xFF)
    }

    private fun header(out: ByteArrayOutputStream) {
        out.write("8BPS".toByteArray(Charsets.US_ASCII))
        be16(out, 1) // version
        repeat(6) { out.write(0) } // reserved
        be16(out, 3) // channels
        be32(out, h)
        be32(out, w)
        be16(out, 8) // depth
        be16(out, 3) // color mode RGB
        be32(out, 0) // color mode data
        be32(out, 0) // image resources
        be32(out, 0) // layer/mask info
    }

    private fun rawPsd(): ByteArray {
        val out = ByteArrayOutputStream()
        header(out)
        be16(out, 0) // compression: raw
        out.write(rPlane); out.write(gPlane); out.write(bPlane)
        return out.toByteArray()
    }

    /** PackBits literal-run encoding of one row. */
    private fun packRow(row: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(row.size - 1) // copy next (n+1) bytes
        out.write(row)
        return out.toByteArray()
    }

    private fun rlePsd(): ByteArray {
        val out = ByteArrayOutputStream()
        header(out)
        be16(out, 1) // compression: RLE
        val rows = ArrayList<ByteArray>()
        for (plane in listOf(rPlane, gPlane, bPlane)) {
            for (y in 0 until h) {
                rows.add(packRow(plane.copyOfRange(y * w, (y + 1) * w)))
            }
        }
        for (r in rows) be16(out, r.size) // row byte counts, channel-major
        for (r in rows) out.write(r)
        return out.toByteArray()
    }

    private fun argb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    private fun assertPixels(bytes: ByteArray) {
        val img = PsdParser.parse(ByteArrayZipSource(bytes))
        assertEquals(w, img.width)
        assertEquals(h, img.height)
        for (i in 0 until w * h) {
            assertEquals(
                "pixel $i",
                argb(10 + i, 100 + i, 200 + i),
                img.pixels[i]
            )
        }
    }

    @Test
    fun rawCompositeDecodes() = assertPixels(rawPsd())

    @Test
    fun rleCompositeDecodes() = assertPixels(rlePsd())

    @Test
    fun missingCompositeFailsClearly() {
        // Header + sections, then EOF: no image data at all (the
        // "saved without a merged image" shape).
        val out = ByteArrayOutputStream()
        header(out)
        try {
            PsdParser.parse(ByteArrayZipSource(out.toByteArray()))
            fail("expected IOException")
        } catch (e: IOException) {
            assertTrue(e.message?.contains("没有合成图") == true)
        }
    }

    @Test
    fun truncatedCompositeFailsClearly() {
        val full = rawPsd()
        val cut = full.copyOf(full.size - 5) // last plane short
        try {
            PsdParser.parse(ByteArrayZipSource(cut))
            fail("expected IOException")
        } catch (e: IOException) {
            assertTrue(e.message?.contains("没有合成图") == true)
        }
    }

    @Test
    fun subsamplingCapsDimensions() {
        // 4x3 at maxDimension 2 -> stride 2 -> 2x2, taking every
        // second pixel of every second row.
        val img = PsdParser.parse(ByteArrayZipSource(rawPsd()), maxDimension = 2)
        assertEquals(2, img.width)
        assertEquals(2, img.height)
        assertEquals(argb(10, 100, 200), img.pixels[0])
        assertEquals(argb(12, 102, 202), img.pixels[1])
        assertEquals(argb(18, 108, 208), img.pixels[2])
        assertEquals(argb(20, 110, 210), img.pixels[3])
    }
}
