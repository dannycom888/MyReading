package com.dannycom888.myreading

import com.dannycom888.myreading.model.MobiDrmException
import com.dannycom888.myreading.model.MobiParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream

class MobiParserTest {

    private fun be16(out: ByteArrayOutputStream, v: Int) {
        out.write((v shr 8) and 0xFF); out.write(v and 0xFF)
    }

    private fun be32(out: ByteArrayOutputStream, v: Int) {
        out.write((v shr 24) and 0xFF); out.write((v shr 16) and 0xFF)
        out.write((v shr 8) and 0xFF); out.write(v and 0xFF)
    }

    /** Simple PalmDOC compressor for fixtures (literals + LZ77 + space scheme). */
    private fun compress(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var i = 0
        fun matchAt(pos: Int): Pair<Int, Int> {
            var bestLen = 0
            var bestDist = 0
            val maxDist = minOf(pos, 2047)
            for (d in 1..maxDist) {
                var len = 0
                while (len < 10 && pos + len < data.size && data[pos + len] == data[pos + len - d]) len++
                if (len > bestLen) {
                    bestLen = len; bestDist = d
                }
            }
            return bestDist to bestLen
        }
        while (i < data.size) {
            val (dist, len) = matchAt(i)
            if (len >= 3) {
                val v = (dist shl 3) or (len - 3)
                out.write(0x80 or (v shr 8))
                out.write(v and 0xFF)
                i += len
                continue
            }
            if (data[i] == 0x20.toByte() && i + 1 < data.size &&
                (data[i + 1].toInt() and 0xFF) in 0x40..0x7F
            ) {
                out.write((data[i + 1].toInt() and 0xFF) or 0x80)
                i += 2
                continue
            }
            // Literal run of up to 8 bytes.
            val start = i
            while (i < data.size && i - start < 8) {
                val (_, l) = matchAt(i)
                if (i > start && l >= 3) break
                if (i > start && data[i] == 0x20.toByte() && i + 1 < data.size &&
                    (data[i + 1].toInt() and 0xFF) in 0x40..0x7F
                ) break
                i++
            }
            out.write(i - start)
            out.write(data, start, i - start)
        }
        return out.toByteArray()
    }

    private fun buildMobi(
        htmlBytes: ByteArray,
        compression: Int,
        encryption: Int = 0,
        title: String = "1988：我想和这个世界谈谈",
        author: String = "韩寒",
    ): ByteArray {
        val textRecord = when (compression) {
            2 -> compress(htmlBytes)
            else -> htmlBytes
        }
        // Record 0: PalmDOC header + MOBI header (232) + EXTH.
        val rec0 = ByteArrayOutputStream()
        be16(rec0, compression)
        be16(rec0, 0)
        be32(rec0, htmlBytes.size)
        be16(rec0, 1) // one text record
        be16(rec0, 4096)
        be16(rec0, encryption)
        be16(rec0, 0) // PalmDOC header is 16 bytes; last 2 are reserved
        val mobi = ByteArrayOutputStream()
        mobi.write("MOBI".toByteArray(Charsets.US_ASCII))
        be32(mobi, 232)
        be32(mobi, 2) // mobi type: book
        be32(mobi, 65001) // encoding UTF-8
        repeat(232 - 16) { mobi.write(0) }
        rec0.write(mobi.toByteArray())
        // EXTH: author (100) + updated title (503), UTF-8.
        val exthRecords = ByteArrayOutputStream()
        fun exthRec(type: Int, value: String) {
            val data = value.toByteArray(Charsets.UTF_8)
            be32(exthRecords, type)
            be32(exthRecords, 8 + data.size)
            exthRecords.write(data)
        }
        exthRec(100, author)
        exthRec(503, title)
        val exthBody = exthRecords.toByteArray()
        val exth = ByteArrayOutputStream()
        exth.write("EXTH".toByteArray(Charsets.US_ASCII))
        be32(exth, 12 + exthBody.size)
        be32(exth, 2)
        exth.write(exthBody)
        rec0.write(exth.toByteArray())

        val records = listOf(rec0.toByteArray(), textRecord)
        // PalmDB header.
        val out = ByteArrayOutputStream()
        val name = ByteArray(32)
        "TestBook".toByteArray(Charsets.US_ASCII).copyInto(name)
        out.write(name)
        repeat(28) { out.write(0) } // attrs..uniqueIDseed up to offset 60
        out.write("BOOK".toByteArray(Charsets.US_ASCII))
        out.write("MOBI".toByteArray(Charsets.US_ASCII))
        be32(out, 0) // uniqueIDseed
        be32(out, 0) // nextRecordListID
        be16(out, records.size)
        var offset = 78 + records.size * 8 + 2
        for (rec in records) {
            be32(out, offset)
            out.write(0)
            out.write(0); out.write(0); out.write(1)
            offset += rec.size
        }
        out.write(0); out.write(0) // gap
        for (rec in records) out.write(rec)
        return out.toByteArray()
    }

    private val html =
        "<html><body><p>第一章 开始</p><p>我想和这个世界谈谈，谈谈它的过去和未来。</p>" +
            "<p>第二章 继续</p><p>宝贝，宝贝，故事还在继续下去。</p></body></html>"

    @Test
    fun extractAuthorReadsExthOnly() {
        val bytes = buildMobi(html.toByteArray(Charsets.UTF_8), compression = 1)
        assertEquals("韩寒", com.dannycom888.myreading.model.MobiParser.extractAuthor(bytes))
        assertNull(com.dannycom888.myreading.model.MobiParser.extractAuthor(byteArrayOf(9, 9, 9)))
    }

    @Test
    fun uncompressedChineseMobi() {
        val book = MobiParser.parse(buildMobi(html.toByteArray(Charsets.UTF_8), compression = 1))
        assertEquals("1988：我想和这个世界谈谈", book.title)
        assertEquals("韩寒", book.author)
        assertTrue(book.fullText.contains("我想和这个世界谈谈"))
        assertTrue(book.fullText.contains("宝贝，宝贝"))
        assertTrue(book.fullText.contains("第二章 继续"))
    }

    @Test
    fun palmdocCompressedChineseMobi() {
        val book = MobiParser.parse(buildMobi(html.toByteArray(Charsets.UTF_8), compression = 2))
        assertEquals("1988：我想和这个世界谈谈", book.title)
        assertTrue(book.fullText.contains("我想和这个世界谈谈，谈谈它的过去和未来。"))
        assertTrue(book.fullText.contains("故事还在继续下去"))
    }

    @Test
    fun decompressorHandlesLz77Overlap() {
        // 8 literals "abcdefgh", then LZ77 distance=8 length=8.
        val data = ByteArrayOutputStream()
        data.write(8)
        data.write("abcdefgh".toByteArray(Charsets.US_ASCII))
        val v = (8 shl 3) or (8 - 3)
        data.write(0x80 or (v shr 8))
        data.write(v and 0xFF)
        val out = MobiParser.decompressPalmdoc(data.toByteArray())
        assertEquals("abcdefghabcdefgh", String(out, Charsets.US_ASCII))
    }

    @Test
    fun drmMobiRejectedNotCircumvented() {
        try {
            MobiParser.parse(buildMobi(html.toByteArray(Charsets.UTF_8), compression = 1, encryption = 2))
            fail("expected MobiDrmException")
        } catch (e: MobiDrmException) {
            // expected
        }
    }
}
