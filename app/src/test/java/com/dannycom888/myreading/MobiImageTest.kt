package com.dannycom888.myreading

import com.dannycom888.myreading.model.MobiParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Image-MOBI classification (v1.0.13): the user's real comic
 * 《36册 封神榜（蔡志忠编绘）》 — 43 MB, 249 JPEG records, 247
 * `<img recindex>` references (one tag is malformed: `<\x00img`),
 * extracted text of exactly 1 char. It used to open as a blank
 * 1-page "book"; it must now classify as an image book with the
 * pages in document order. Plus synthetic pins: the recindex base
 * resolution and the text-length gate that keeps illustrated text
 * books untouched.
 */
class MobiImageTest {

    private fun sampleFile(): File? {
        val prop = System.getProperty("myreading.samples.dir")
        val candidates = listOfNotNull(
            prop?.let { "$it/fengshen-bang.mobi" },
            "../samples/fengshen-bang.mobi",
            "samples/fengshen-bang.mobi",
            "/home/hatch/workspace/my-reading/samples/fengshen-bang.mobi",
        )
        return candidates.map(::File).firstOrNull { it.isFile }
    }

    @Test
    fun fengshenBangClassifiesAsImageBook() {
        val file = sampleFile()
        assumeTrue("fengshen-bang sample not present", file != null)
        val bytes = file!!.readBytes()

        // The old behaviour, pinned for contrast: parse() still
        // returns the (starved) text book — 1 char of text.
        val textBook = MobiParser.parse(bytes)
        assertEquals(1, textBook.fullText.length)

        val result = MobiParser.parseBook(bytes)
        assertTrue("expected Image, got $result", result is MobiParser.MobiResult.Image)
        val image = result as MobiParser.MobiResult.Image
        // Embedded metadata title (the （蔡志忠编绘） suffix exists
        // only in the user's filename, not in the book).
        assertEquals("36册 封神榜", image.title)
        // 247 references in document order; the winning base is 8
        // (first image record 9, minus 1), so the first reference
        // (60) lands on record 68.
        assertEquals(247, image.pageRecords.size)
        assertEquals(68, image.pageRecords.first())
        assertEquals(image.pageRecords.size, image.pageRecords.distinct().size)
        // Every page record really starts with a JPEG signature.
        val db = MobiParser.palmDb(bytes)
        for (rec in image.pageRecords) {
            val head = db.recordHead(rec, 3)
            assertTrue(
                head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte() && head[2] == 0xFF.toByte()
            )
        }
        assertTrue(image.coverBytes != null && image.coverBytes!!.isNotEmpty())
    }

    // ---------------------------------------------------------- synthetic

    private fun be16(out: ByteArrayOutputStream, v: Int) {
        out.write((v shr 8) and 0xFF); out.write(v and 0xFF)
    }

    private fun be32(out: ByteArrayOutputStream, v: Int) {
        out.write((v shr 24) and 0xFF); out.write((v shr 16) and 0xFF)
        out.write((v shr 8) and 0xFF); out.write(v and 0xFF)
    }

    private fun jpegRecord(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(0xFF); out.write(0xD8); out.write(0xFF); out.write(0xE0)
        repeat(64) { out.write(0x11) }
        out.write(0xFF); out.write(0xD9)
        return out.toByteArray()
    }

    /**
     * rec0 + [textRecords] uncompressed text records holding [html],
     * then [imageCount] JPEG records. recindex references in the
     * HTML are 1-based over the image records, i.e. record index =
     * recindex + textRecords — the base the resolver must find.
     */
    private fun buildImageMobi(html: String, textRecords: Int = 1, imageCount: Int = 12): ByteArray {
        val htmlBytes = html.toByteArray(Charsets.UTF_8)
        val rec0 = ByteArrayOutputStream()
        be16(rec0, 1) // compression: none
        be16(rec0, 0)
        be32(rec0, htmlBytes.size)
        be16(rec0, textRecords)
        be16(rec0, 4096)
        be16(rec0, 0) // encryption
        be16(rec0, 0)
        val mobi = ByteArrayOutputStream()
        mobi.write("MOBI".toByteArray(Charsets.US_ASCII))
        be32(mobi, 232)
        be32(mobi, 2)
        be32(mobi, 65001)
        repeat(232 - 16) { mobi.write(0) }
        rec0.write(mobi.toByteArray())

        val records = ArrayList<ByteArray>()
        records.add(rec0.toByteArray())
        // Split the HTML across the text records (first gets all
        // but the last byte when more than one, to keep it simple:
        // text records are concatenated by the parser).
        if (textRecords == 1) {
            records.add(htmlBytes)
        } else {
            val per = htmlBytes.size / textRecords
            for (i in 0 until textRecords) {
                val from = i * per
                val to = if (i == textRecords - 1) htmlBytes.size else (i + 1) * per
                records.add(htmlBytes.copyOfRange(from, to))
            }
        }
        repeat(imageCount) { records.add(jpegRecord()) }

        val out = ByteArrayOutputStream()
        val name = ByteArray(32)
        "ImgBook".toByteArray(Charsets.US_ASCII).copyInto(name)
        out.write(name)
        repeat(28) { out.write(0) }
        out.write("BOOK".toByteArray(Charsets.US_ASCII))
        out.write("MOBI".toByteArray(Charsets.US_ASCII))
        be32(out, 0); be32(out, 0)
        be16(out, records.size)
        var offset = 78 + records.size * 8 + 2
        for (rec in records) {
            be32(out, offset)
            out.write(0); out.write(0); out.write(0); out.write(1)
            offset += rec.size
        }
        out.write(0); out.write(0)
        for (rec in records) out.write(rec)
        return out.toByteArray()
    }

    @Test
    fun syntheticImageMobiResolvesBase() {
        val refs = (1..12).joinToString("") { "<p><img recindex=\"$it\"/></p>" }
        val html = "<html><body><p>图</p>$refs</body></html>"
        val result = MobiParser.parseBook(buildImageMobi(html))
        assertTrue(result is MobiParser.MobiResult.Image)
        val image = result as MobiParser.MobiResult.Image
        // textRecords = 1: recindex r -> record r + 1.
        assertEquals((2..13).toList(), image.pageRecords)
    }

    @Test
    fun illustratedTextMobiStaysText() {
        val refs = (1..12).joinToString("") { "<p><img recindex=\"$it\"/></p>" }
        val longText = "这是一个有插图的文字书，正文很长很长。".repeat(120) // 2040 chars
        val html = "<html><body><p>$longText</p>$refs</body></html>"
        val result = MobiParser.parseBook(buildImageMobi(html))
        assertTrue(result is MobiParser.MobiResult.Text)
        assertTrue((result as MobiParser.MobiResult.Text).book.fullText.length >= 2000)
    }

    @Test
    fun fewRefsStayText() {
        val refs = (1..5).joinToString("") { "<p><img recindex=\"$it\"/></p>" }
        val html = "<html><body><p>图</p>$refs</body></html>"
        val result = MobiParser.parseBook(buildImageMobi(html))
        assertTrue(result is MobiParser.MobiResult.Text)
    }
}
