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
        assertTrue(FontChoice.isKnown(FontChoice.DUAL))
        assertFalse(FontChoice.isKnown("serif"))
        assertFalse(FontChoice.isKnown(""))
    }

    @Test
    fun dualResolve() {
        // Dual renders as itself regardless of any external copy;
        // the API-level degradation to plain Kai is the renderer's
        // business, not the mode decision's.
        assertEquals(FontChoice.Resolved.DUAL, FontChoice.resolve(FontChoice.DUAL, false))
        assertEquals(FontChoice.Resolved.DUAL, FontChoice.resolve(FontChoice.DUAL, true))
    }

    @Test
    fun everyModeSurvivesPersistenceRoundTrip() {
        // The settings file stores the raw string and load() only
        // accepts it back when FontChoice.isKnown says yes — the
        // v1.0.8 pageTurn-whitelist bug class. Every mode the UI
        // can write must round-trip, and must resolve to itself.
        val modes = listOf(
            FontChoice.KAI, FontChoice.SYSTEM,
            FontChoice.EXTERNAL, FontChoice.DUAL,
        )
        for (mode in modes) {
            assertTrue("mode $mode must be whitelisted", FontChoice.isKnown(mode))
        }
        assertEquals(FontChoice.Resolved.KAI, FontChoice.resolve(FontChoice.KAI, true))
        assertEquals(FontChoice.Resolved.SYSTEM, FontChoice.resolve(FontChoice.SYSTEM, true))
        assertEquals(FontChoice.Resolved.EXTERNAL, FontChoice.resolve(FontChoice.EXTERNAL, true))
        assertEquals(FontChoice.Resolved.DUAL, FontChoice.resolve(FontChoice.DUAL, true))
    }

    private fun cand(
        name: String,
        weight: Int = 400,
        upright: Boolean = true,
        locales: List<String> = listOf("en"),
    ) = FontChoice.LatinCandidate(name, weight, upright, locales)

    @Test
    fun latinPickEmptyAndStock() {
        assertEquals(-1, FontChoice.pickLatinFont(emptyList()))
        // A stock Android font set: Roboto Regular must win over
        // the CJK face and over Roboto's own bold/italic siblings.
        val fonts = listOf(
            cand("NotoSansCJK-Regular.ttc", locales = listOf("zh", "ja")),
            cand("Roboto-Bold.ttf", weight = 700),
            cand("Roboto-Italic.ttf", upright = false),
            cand("Roboto-Regular.ttf"),
            cand("DroidSansMono.ttf"),
        )
        assertEquals(3, FontChoice.pickLatinFont(fonts))
    }

    @Test
    fun latinPickAvoidsCjkEvenWithEnglishLocale() {
        // A CJK face declaring English still loses: its Latin is
        // not the system Latin look the dual mode promises.
        val fonts = listOf(
            cand("NotoSansCJK-Regular.ttc"),
            cand("SomeLatin-Regular.ttf"),
        )
        assertEquals(1, FontChoice.pickLatinFont(fonts))
    }

    @Test
    fun latinPickPrefersRegularUprightEnglish() {
        // No Roboto on this (hypothetical) device: an upright
        // weight-400 English face beats a bold one and beats a
        // regular face that declares no English.
        val fonts = listOf(
            cand("VendorSans-Bold.ttf", weight = 700),
            cand("VendorSans-Regular.ttf", locales = listOf("fr")),
            cand("VendorSans-Regular.ttf"),
        )
        assertEquals(2, FontChoice.pickLatinFont(fonts))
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
