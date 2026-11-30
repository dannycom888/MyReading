package com.dannycom888.myreading

import com.dannycom888.myreading.model.PdfMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PdfMetadataTest {

    private fun pdfWithInfo(infoDict: String): ByteArray {
        val body = "%PDF-1.4\n1 0 obj\n<< /Title (x) >>\nendobj\n" +
            "trailer\n<< /Info 2 0 R >>\n2 0 obj\n$infoDict\nendobj\n%%EOF"
        return body.toByteArray(Charsets.ISO_8859_1)
    }

    @Test
    fun literalStringAuthor() {
        assertEquals("John Doe", PdfMetadata.author(pdfWithInfo("<< /Author (John Doe) >>")))
    }

    @Test
    fun literalStringWithEscapesAndParens() {
        assertEquals(
            "A (B) \\ C",
            PdfMetadata.author(pdfWithInfo("<< /Author (A \\(B\\) \\\\ C) >>"))
        )
    }

    @Test
    fun hexStringUtf16BeChineseAuthor() {
        // "古龙" in UTF-16BE with BOM: FEFF 53E4 9F99
        assertEquals("古龙", PdfMetadata.author(pdfWithInfo("<< /Author <FEFF53E49F99> >>")))
    }

    @Test
    fun hexStringAsciiAuthor() {
        // "Jane" = 4A 61 6E 65
        assertEquals("Jane", PdfMetadata.author(pdfWithInfo("<< /Author <4A616E65> >>")))
    }

    @Test
    fun missingOrGarbageYieldsNull() {
        assertNull(PdfMetadata.author(pdfWithInfo("<< /Title (No Author Here) >>")))
        assertNull(PdfMetadata.author(pdfWithInfo("<< /Author () >>")))
        assertNull(PdfMetadata.author("not a pdf at all".toByteArray(Charsets.US_ASCII)))
        assertNull(PdfMetadata.author(ByteArray(0)))
    }
}
