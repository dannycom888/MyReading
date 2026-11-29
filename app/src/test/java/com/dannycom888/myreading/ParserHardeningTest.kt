package com.dannycom888.myreading

import com.dannycom888.myreading.model.EpubParser
import com.dannycom888.myreading.model.MobiParser
import com.dannycom888.myreading.model.UmdParser
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random

/**
 * v1.0.2 crash hardening: corrupt / truncated / mismatched files must
 * fail as "no cover" / a controlled Exception — never as an Error or
 * an index accident escaping the parser. This is the shelf path that
 * crashed when opening a folder of mixed files.
 */
class ParserHardeningTest {

    private val garbage = Random(42).nextBytes(4096)
    private val empty = ByteArray(0)
    private val tiny = byteArrayOf(1, 2, 3)

    // ---- extractCover: always null, never throws, on junk input ----

    @Test
    fun mobiExtractCoverSurvivesJunk() {
        assertNull(MobiParser.extractCover(empty))
        assertNull(MobiParser.extractCover(tiny))
        assertNull(MobiParser.extractCover(garbage))
        // Valid-size PalmDB header claiming a huge record count, then EOF.
        val truncatedTable = ByteArray(78)
        truncatedTable[76] = 0xFF.toByte()
        truncatedTable[77] = 0xFF.toByte()
        assertNull(MobiParser.extractCover(truncatedTable))
        // Header + partial record table.
        assertNull(MobiParser.extractCover(ByteArray(90) { it.toByte() }))
    }

    @Test
    fun epubExtractCoverSurvivesJunk() {
        assertNull(EpubParser.extractCover(empty))
        assertNull(EpubParser.extractCover(tiny))
        assertNull(EpubParser.extractCover(garbage))
        // A real zip, but not an epub (extension/content mismatch).
        assertNull(EpubParser.extractCover(zipOf("hello.txt" to "hi".toByteArray())))
        // A real epub zip cut in half (truncated download).
        val epub = zipOf(
            "META-INF/container.xml" to
                """<container><rootfiles><rootfile full-path="content.opf"/></rootfiles></container>"""
                    .toByteArray(),
            "content.opf" to
                """<package><manifest><item id="c" href="cover.jpg"/></manifest></package>"""
                    .toByteArray(),
            "cover.jpg" to byteArrayOf(1, 2, 3),
        )
        assertNull(EpubParser.extractCover(epub.copyOf(epub.size / 2)))
    }

    @Test
    fun umdExtractCoverSurvivesJunk() {
        assertNull(UmdParser.extractCover(empty))
        assertNull(UmdParser.extractCover(tiny))
        assertNull(UmdParser.extractCover(garbage))
        // "#UMD" magic then a block header with a wild length, then EOF.
        val truncated = byteArrayOf(
            0x23, 0x55, 0x4D, 0x44, // #UMD
            0x23, 0x04, // block marker + cover type
            0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x7F, // length
        )
        assertNull(UmdParser.extractCover(truncated))
    }

    // ---- unzip: corrupt streams yield a (partial) map, not a throw ----

    @Test
    fun epubUnzipSurvivesJunk() {
        assertTrue(EpubParser.unzip(garbage).isEmpty())
        assertTrue(EpubParser.unzip(empty).isEmpty())
        val zip = zipOf("a.txt" to "hello".toByteArray())
        assertTrue(EpubParser.unzip(zip.copyOf(zip.size - 3)).size <= 1)
    }

    // ---- full parse: controlled Exception only, never an Error ----

    @Test
    fun parseFailsWithExceptionNotError() {
        assertControlledFailure { MobiParser.parse(garbage) }
        assertControlledFailure { MobiParser.parse(empty) }
        assertControlledFailure { EpubParser.parse(garbage) }
        assertControlledFailure { UmdParser.parse(garbage) }
        assertControlledFailure { UmdParser.parse(empty) }
    }

    // ---- LZ77: token streams referencing unwritten bytes stop cleanly ----

    @Test
    fun palmdocDecompressSurvivesJunk() {
        MobiParser.decompressPalmdoc(empty)
        MobiParser.decompressPalmdoc(garbage)
        // 0x80 0x00 → distance 0 pair; 0xFF 0xFF → max distance into void.
        MobiParser.decompressPalmdoc(byteArrayOf(0x80.toByte(), 0x00))
        MobiParser.decompressPalmdoc(byteArrayOf(0xFF.toByte(), 0xFF.toByte()))
        // Long run of copy tokens must terminate and stay bounded.
        val tokens = ByteArray(2000) { 0x8F.toByte() }
        val out = MobiParser.decompressPalmdoc(tokens)
        assertTrue(out.size <= maxOf(1 shl 20, tokens.size * 16))
    }

    private fun assertControlledFailure(block: () -> Unit) {
        try {
            block()
            fail("expected a controlled failure")
        } catch (e: Exception) {
            // Expected: parsers signal bad files with Exceptions.
        } catch (t: Throwable) {
            fail("parser leaked a ${t.javaClass.name} instead of an Exception: $t")
        }
    }

    private fun zipOf(vararg entries: Pair<String, ByteArray>): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zos ->
            for ((name, data) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(data)
                zos.closeEntry()
            }
        }
        return bos.toByteArray()
    }
}
