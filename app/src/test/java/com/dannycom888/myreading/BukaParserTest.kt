package com.dannycom888.myreading

import com.dannycom888.myreading.model.BukaParser
import com.dannycom888.myreading.model.ByteArrayZipSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/**
 * BUKA against the user's real sample (《抓狂一族（爱生事家庭）》,
 * 57,883,950 bytes — not committed to git; skipped when absent).
 *
 * Page-count note: a raw FFD8 signature count finds 209 JPEGs in
 * the file, but the directory holds 208 page members (c0001.jpg…
 * c0208.jpg) plus a separate "logo" member — a 120×160 cover
 * thumbnail JPEG. The parser returns the 208 pages and the logo
 * as the cover; the 209th JPEG is not a page.
 */
class BukaParserTest {

    private fun sampleFile(): File? {
        val prop = System.getProperty("myreading.samples.dir")
        val candidates = listOfNotNull(
            prop?.let { "$it/sample.buka" },
            "../samples/sample.buka",
            "samples/sample.buka",
            "/home/hatch/workspace/my-reading/samples/sample.buka",
        )
        return candidates.map(::File).firstOrNull { it.isFile }
    }

    @Test
    fun realBukaParsesDirectoryPagesAndCover() {
        val file = sampleFile()
        assumeTrue("buka sample not present", file != null)
        val bytes = file!!.readBytes()
        val source = ByteArrayZipSource(bytes)
        val book = BukaParser.parse(source)

        assertEquals("抓狂一族（爱生事家庭）", book.title)
        assertEquals(208, book.pages.size)

        // Page 1: offset 10201, 82,185 bytes, a 1006×1252 JPEG.
        val p1 = book.pages.first()
        assertEquals(10201L, p1.offset)
        assertEquals(82185, p1.size)
        val p1Bytes = BukaParser.pageBytes(source, p1)
        val img = ImageIO.read(p1Bytes.inputStream())
        assertNotNull(img)
        assertEquals(1006, img.width)
        assertEquals(1252, img.height)

        // Pages are contiguous and end where chaporder.dat begins.
        val last = book.pages.last()
        assertEquals(57873445L, last.offset + last.size)
        for (i in 1 until book.pages.size) {
            assertEquals(
                book.pages[i - 1].offset + book.pages[i - 1].size,
                book.pages[i].offset
            )
        }

        // The cover is the "logo" member: 7,412 bytes ending at EOF.
        val cover = book.cover
        assertNotNull(cover)
        assertEquals(7412, cover!!.size)
        assertEquals(bytes.size.toLong(), cover.offset + cover.size)
        val coverImg = ImageIO.read(BukaParser.pageBytes(source, cover).inputStream())
        assertNotNull(coverImg)
        assertEquals(120, coverImg.width)
        assertEquals(160, coverImg.height)

        // Every page starts with the JPEG signature.
        for (page in book.pages) {
            val head = source.readRange(page.offset, 3)
            assertTrue(
                head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte() && head[2] == 0xFF.toByte()
            )
        }
    }
}
