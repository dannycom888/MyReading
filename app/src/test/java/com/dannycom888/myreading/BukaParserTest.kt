package com.dannycom888.myreading

import com.dannycom888.myreading.model.BukaParser
import com.dannycom888.myreading.model.ByteArrayZipSource
import com.dannycom888.myreading.model.ZipByteSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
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

    // ------------------------------------------------ v1.0.15: sampled validation

    @Test
    fun validationSampleShape() {
        assertEquals(emptyList<Int>(), BukaParser.validationSample(0))
        assertEquals(listOf(0, 1, 2, 3, 4), BukaParser.validationSample(5))
        assertEquals((0..19).toList(), BukaParser.validationSample(20))
        // 21 pages is past the exhaustive limit: first, stride, last.
        assertEquals(listOf(0, 16, 20), BukaParser.validationSample(21))
        val s = BukaParser.validationSample(208)
        assertEquals(14, s.size) // 0,16,…,192 plus 207
        assertEquals(0, s.first())
        assertEquals(207, s.last())
        assertTrue(16 in s && 15 !in s)
    }

    @Test
    fun sampledValidationAcceptsBadUnsampledPages() {
        // 100 pages, 6 bad (94% valid overall — the old exhaustive
        // check rejected this into the scan), but none of the bad
        // ones is in the stride sample, so the sampled 95% rule
        // accepts the indexed parse: title and logo cover survive,
        // which the scan fallback would have lost.
        val bytes = buildBuka(pageCount = 100, badPages = setOf(50, 51, 52, 53, 54, 55))
        val book = BukaParser.parse(ByteArrayZipSource(bytes))
        assertEquals("采样测试", book.title)
        assertEquals(100, book.pages.size)
        assertNotNull(book.cover)
    }

    @Test
    fun sampledValidationRejectsBadSampledPage() {
        // Page 17 (index 16) IS in the sample: 7/8 = 87.5% < 95%
        // rejects the indexed parse and the FFD8 scan takes over —
        // it finds the 99 good pages plus the logo as pages, with
        // no title and no cover member.
        val bytes = buildBuka(pageCount = 100, badPages = setOf(17))
        val book = BukaParser.parse(ByteArrayZipSource(bytes))
        assertEquals("", book.title)
        assertNull(book.cover)
        assertEquals(100, book.pages.size)
    }

    // ------------------------------------------------ v1.0.15: unsigned offsets

    @Test
    fun memberPast2GiBParsesIndexed() {
        // A page member at offset 2.5 GB in a 3 GB file: the old
        // signed u32 read made the offset negative and rejected the
        // indexed parse wholesale. Served by a sparse source — only
        // the header/directory segment and the page's first bytes
        // exist.
        val pageOffset = 2_500_000_000L
        val header = ByteArrayOutputStream()
        header.write("buka2".toByteArray(Charsets.US_ASCII))
        header.write(ByteArray(15)) // up to offset 20
        header.write("Big".toByteArray(Charsets.UTF_8))
        header.write(0)
        while (header.size() < 54) header.write(0)
        // Directory: one record (offset, size, "c0001.jpg\0") = 18 B;
        // dirLen counts itself: 4 + 18 = 22.
        header.write(u32bytes(22))
        header.write(u32bytes(pageOffset.toInt()))
        header.write(u32bytes(2000))
        header.write("c0001.jpg".toByteArray(Charsets.US_ASCII))
        header.write(0)
        val headerBytes = header.toByteArray()
        assertEquals(76, headerBytes.size)
        val pageHead = ByteArray(64)
        pageHead[0] = 0xFF.toByte(); pageHead[1] = 0xD8.toByte(); pageHead[2] = 0xFF.toByte()
        val source = SparseSource(
            size = 3_000_000_000L,
            segments = mapOf(0L to headerBytes, pageOffset to pageHead),
        )
        val book = BukaParser.parse(source)
        assertEquals("Big", book.title)
        assertEquals(1, book.pages.size)
        assertEquals(pageOffset, book.pages[0].offset)
        assertEquals(2000, book.pages[0].size)
    }

    // ------------------------------------------------------------ fixtures

    private fun u32bytes(v: Int): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte(),
        ((v shr 16) and 0xFF).toByte(), ((v shr 24) and 0xFF).toByte(),
    )

    /**
     * A synthetic BUKA: [pageCount] 1500-byte pages (JPEG-marked, or
     * marker-free filler for the 1-based [badPages]) plus a 1200-byte
     * "logo" member, in the real layout (title at 20, dirLen at 54,
     * records from 58, data right after the directory block).
     */
    private fun buildBuka(pageCount: Int, badPages: Set<Int>): ByteArray {
        val pageSize = 1500
        val logoSize = 1200
        fun jpeg(size: Int): ByteArray {
            val b = ByteArray(size)
            b[0] = 0xFF.toByte(); b[1] = 0xD8.toByte(); b[2] = 0xFF.toByte(); b[3] = 0xE0.toByte()
            b[size - 2] = 0xFF.toByte(); b[size - 1] = 0xD9.toByte()
            return b
        }
        val members = ArrayList<Pair<String, ByteArray>>()
        for (i in 1..pageCount) {
            val data = if (i in badPages) ByteArray(pageSize) { 0x55 } else jpeg(pageSize)
            members.add("c%04d.jpg".format(i) to data)
        }
        members.add("logo" to jpeg(logoSize))

        var recordsBytes = 0
        for ((name, _) in members) recordsBytes += 8 + name.toByteArray(Charsets.UTF_8).size + 1
        val dirLen = 4 + recordsBytes
        val dataStart = 54 + dirLen

        val out = ByteArrayOutputStream()
        out.write("buka2".toByteArray(Charsets.US_ASCII))
        out.write(ByteArray(15))
        out.write("采样测试".toByteArray(Charsets.UTF_8))
        out.write(0)
        while (out.size() < 54) out.write(0)
        out.write(u32bytes(dirLen))
        var offset = dataStart
        for ((name, data) in members) {
            out.write(u32bytes(offset))
            out.write(u32bytes(data.size))
            out.write(name.toByteArray(Charsets.UTF_8))
            out.write(0)
            offset += data.size
        }
        for ((_, data) in members) out.write(data)
        return out.toByteArray()
    }

    /** A [ZipByteSource] of virtual [size] backed by sparse segments. */
    private class SparseSource(
        override val size: Long,
        private val segments: Map<Long, ByteArray>,
    ) : ZipByteSource {
        override fun readAt(offset: Long, dest: ByteArray, destOff: Int, len: Int): Int {
            for ((start, bytes) in segments) {
                if (offset >= start && offset < start + bytes.size) {
                    val n = minOf(len.toLong(), bytes.size - (offset - start)).toInt()
                    System.arraycopy(bytes, (offset - start).toInt(), dest, destOff, n)
                    return n
                }
            }
            return -1
        }
    }
}
