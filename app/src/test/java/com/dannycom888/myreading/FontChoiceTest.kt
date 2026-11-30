package com.dannycom888.myreading

import com.dannycom888.myreading.model.FontChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FontChoiceTest {

    @Test
    fun resolveMatrix() {
        // Kai and system render as themselves regardless of any copy.
        assertEquals(FontChoice.Resolved.KAI, FontChoice.resolve(FontChoice.KAI, false))
        assertEquals(FontChoice.Resolved.KAI, FontChoice.resolve(FontChoice.KAI, true))
        assertEquals(FontChoice.Resolved.SYSTEM, FontChoice.resolve(FontChoice.SYSTEM, false))
        assertEquals(FontChoice.Resolved.SYSTEM, FontChoice.resolve(FontChoice.SYSTEM, true))
        // External renders only with a usable private copy; without
        // one it falls back to Kai (never a crash, never a blank).
        assertEquals(FontChoice.Resolved.EXTERNAL, FontChoice.resolve(FontChoice.EXTERNAL, true))
        assertEquals(FontChoice.Resolved.KAI, FontChoice.resolve(FontChoice.EXTERNAL, false))
        // Unknown stored values land on the long-standing default.
        assertEquals(FontChoice.Resolved.KAI, FontChoice.resolve("bogus", true))
        assertEquals(FontChoice.Resolved.KAI, FontChoice.resolve("", false))
    }

    @Test
    fun legacyMigration() {
        assertEquals(FontChoice.KAI, FontChoice.modeFromLegacy(true))
        assertEquals(FontChoice.SYSTEM, FontChoice.modeFromLegacy(false))
        assertTrue(FontChoice.isKnown(FontChoice.KAI))
        assertTrue(FontChoice.isKnown(FontChoice.SYSTEM))
        assertTrue(FontChoice.isKnown(FontChoice.EXTERNAL))
        assertFalse(FontChoice.isKnown("serif"))
        assertFalse(FontChoice.isKnown(""))
    }

    @Test
    fun fontDataMagic() {
        // TrueType: 0x00010000 and the legacy "true" tag.
        assertTrue(FontChoice.isFontData(byteArrayOf(0x00, 0x01, 0x00, 0x00)))
        assertTrue(FontChoice.isFontData("true".toByteArray(Charsets.US_ASCII)))
        // OpenType/CFF and TrueType collections.
        assertTrue(FontChoice.isFontData("OTTO".toByteArray(Charsets.US_ASCII)))
        assertTrue(FontChoice.isFontData("ttcf".toByteArray(Charsets.US_ASCII)))
        // Longer heads (the reader passes exactly 4, but be lenient).
        assertTrue(
            FontChoice.isFontData(
                byteArrayOf(0x00, 0x01, 0x00, 0x00, 0x10, 0x00) 
            )
        )
        // Not fonts: a zip (an .epub renamed), an HTML error page,
        // a PNG, and too-short data.
        assertFalse(FontChoice.isFontData("PK\u0003\u0004".toByteArray(Charsets.ISO_8859_1)))
        assertFalse(FontChoice.isFontData("<htm".toByteArray(Charsets.US_ASCII)))
        assertFalse(
            FontChoice.isFontData(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47))
        )
        assertFalse(FontChoice.isFontData(byteArrayOf(0x00, 0x01)))
        assertFalse(FontChoice.isFontData(ByteArray(0)))
    }
}
