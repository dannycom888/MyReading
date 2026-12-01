package com.dannycom888.myreading

import com.dannycom888.myreading.model.DocParser
import com.dannycom888.myreading.model.DocTextException
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * Legacy .doc (v1.0.13): a hand-built minimal OLE2 compound file —
 * one FAT sector, a directory sector, a ≥4096-byte WordDocument
 * stream (FIB + one uncompressed UTF-16LE piece) and a 0Table
 * stream holding the CLX piece table. Pins the piece-table path;
 * garbage input must throw DocTextException, never return blanks.
 */
class DocParserTest {

    private fun u16le(out: ByteArrayOutputStream, v: Int) {
        out.write(v and 0xFF); out.write((v shr 8) and 0xFF)
    }

    private fun u32le(out: ByteArrayOutputStream, v: Int) {
        out.write(v and 0xFF); out.write((v shr 8) and 0xFF)
        out.write((v shr 16) and 0xFF); out.write((v shr 24) and 0xFF)
    }

    private fun put16(b: ByteArray, off: Int, v: Int) {
        b[off] = (v and 0xFF).toByte(); b[off + 1] = ((v shr 8) and 0xFF).toByte()
    }

    private fun put32(b: ByteArray, off: Int, v: Int) {
        b[off] = (v and 0xFF).toByte(); b[off + 1] = ((v shr 8) and 0xFF).toByte()
        b[off + 2] = ((v shr 16) and 0xFF).toByte(); b[off + 3] = ((v shr 24) and 0xFF).toByte()
    }

    private val bodyText =
        "这是一个老式 Word 文档的正文。它通过 OLE2 复合文件的件表（piece table）被提取出来，一切正常。"

    /**
     * Sectors (512 B): 0 = FAT, 1 = directory, 2..9 = WordDocument
     * (4096 B), 10..17 = 0Table (4096 B, CLX at its start).
     */
    private fun buildDoc(): ByteArray {
        val sector = 512
        // --- WordDocument stream (4096 bytes) ---
        val wordDoc = ByteArray(4096)
        put16(wordDoc, 0x00, 0xA5EC) // wIdent
        put16(wordDoc, 0x0A, 0) // flags: 0Table, not encrypted
        val textOffset = 0x0200
        val textBytes = bodyText.toByteArray(Charsets.UTF_16LE)
        textBytes.copyInto(wordDoc, textOffset)
        put32(wordDoc, 0x01A2, 0) // fcClx: CLX at start of 0Table
        val clxSize = 1 + 4 + (4 * 2 + 8) // kind + lcb + PLCFPCD(n=1)
        put32(wordDoc, 0x01A6, clxSize) // lcbClx

        // --- 0Table stream (4096 bytes): CLX = Pcdt with 1 piece ---
        val table = ByteArray(4096)
        var p = 0
        table[p++] = 0x02 // Pcdt
        val plcf = ByteArrayOutputStream()
        u32le(plcf, 0) // CP 0
        u32le(plcf, bodyText.length) // CP 1
        u16le(plcf, 0) // PCD flags
        u32le(plcf, textOffset) // PCD fc (uncompressed: bit 30 clear)
        u16le(plcf, 0) // PCD prm
        val plcfBytes = plcf.toByteArray()
        val lcb = ByteArrayOutputStream()
        u32le(lcb, plcfBytes.size)
        lcb.toByteArray().copyInto(table, p); p += 4
        plcfBytes.copyInto(table, p)

        // --- Directory sector: root, WordDocument, 0Table ---
        val dir = ByteArray(sector)
        fun dirEntry(at: Int, name: String, type: Int, start: Int, size: Int) {
            val nameBytes = name.toByteArray(Charsets.UTF_16LE)
            nameBytes.copyInto(dir, at)
            put16(dir, at + 64, nameBytes.size + 2) // incl. NUL
            dir[at + 66] = type.toByte()
            put32(dir, at + 116, start)
            put32(dir, at + 120, size)
        }
        dirEntry(0, "Root Entry", 5, -2, 0)
        dirEntry(128, "WordDocument", 2, 2, wordDoc.size)
        dirEntry(256, "0Table", 2, 10, table.size)

        // --- FAT sector ---
        val fat = ByteArray(sector)
        for (i in 0 until sector / 4) put32(fat, i * 4, -1) // FREESECT
        put32(fat, 0, -3) // FATSECT
        put32(fat, 4, -2) // directory: ENDOFCHAIN
        for (s in 2..9) put32(fat, s * 4, if (s == 9) -2 else s + 1)
        for (s in 10..17) put32(fat, s * 4, if (s == 17) -2 else s + 1)

        // --- Header ---
        val header = ByteArray(sector)
        byteArrayOf(
            0xD0.toByte(), 0xCF.toByte(), 0x11.toByte(), 0xE0.toByte(),
            0xA1.toByte(), 0xB1.toByte(), 0x1A.toByte(), 0xE1.toByte()
        ).copyInto(header)
        put16(header, 30, 9) // sector shift -> 512
        put16(header, 32, 6) // mini sector shift -> 64
        put32(header, 40, 0) // num directory sectors (v3: 0)
        put32(header, 44, 1) // num FAT sectors
        put32(header, 48, 1) // first directory sector
        put32(header, 56, 4096) // mini cutoff
        put32(header, 60, -2) // first MiniFAT sector: ENDOFCHAIN
        put32(header, 64, 0) // num MiniFAT sectors
        put32(header, 68, -2) // first DIFAT sector: ENDOFCHAIN
        put32(header, 72, 0) // num DIFAT sectors
        put32(header, 76, 0) // DIFAT[0] = the FAT sector

        val out = ByteArrayOutputStream()
        out.write(header)
        out.write(fat)
        out.write(dir)
        out.write(wordDoc)
        out.write(table)
        return out.toByteArray()
    }

    @Test
    fun pieceTableExtractionReadsBodyText() {
        val book = DocParser.parse(buildDoc())
        assertTrue(book.fullText.contains("这是一个老式 Word 文档的正文"))
        assertTrue(book.fullText.contains("一切正常"))
    }

    @Test
    fun garbageThrowsDocTextException() {
        try {
            DocParser.parse(byteArrayOf(1, 2, 3, 4, 5))
            fail("expected DocTextException")
        } catch (e: DocTextException) {
            // Expected: the failure funnel's clear-message path.
        }
        try {
            DocParser.parse(ByteArray(8192))
            fail("expected DocTextException")
        } catch (e: DocTextException) {
            // Expected.
        }
    }
}
