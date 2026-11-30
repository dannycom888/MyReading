package com.dannycom888.myreading.model

/**
 * Reading-font choice (Feature 7, v1.0.8): alongside the bundled
 * Kai and the system default, the user can pick an external font
 * file (.ttf/.otf) whose bytes are copied into app-private storage.
 * This object holds the pure decisions — which stored mode renders
 * as what, legacy migration, and font-file validation — so they
 * are JVM-tested; Fonts (ui) and the reader supply the Android
 * pieces (Typeface loading, SAF, the private copy).
 */
object FontChoice {

    /** Settings.fontMode values. */
    const val KAI = "kai"
    const val SYSTEM = "system"
    const val EXTERNAL = "external"

    /** What the body text actually renders with. */
    enum class Resolved { KAI, SYSTEM, EXTERNAL }

    /**
     * Resolve a stored mode to a renderable font. EXTERNAL only
     * counts when a usable copied font is present — a missing or
     * invalid copy falls back to KAI, never to a crash. Unknown
     * stored values also land on KAI (the long-standing default).
     */
    fun resolve(mode: String, externalAvailable: Boolean): Resolved = when (mode) {
        EXTERNAL -> if (externalAvailable) Resolved.EXTERNAL else Resolved.KAI
        SYSTEM -> Resolved.SYSTEM
        else -> Resolved.KAI
    }

    /** Pre-v1.0.8 settings stored only useKaiFont (1 = kai, 0 = system). */
    fun modeFromLegacy(useKai: Boolean): String = if (useKai) KAI else SYSTEM

    /** True when [mode] is one of the three known stored values. */
    fun isKnown(mode: String): Boolean = mode == KAI || mode == SYSTEM || mode == EXTERNAL

    /**
     * Magic-number gate for actual font bytes: TrueType
     * (0x00010000 or the "true" tag), OpenType/CFF ("OTTO") and
     * TrueType collections ("ttcf") are the containers Android's
     * Typeface loader accepts. Anything else — an HTML error page,
     * a zip, random bytes — is not a font, however it was named.
     * [head] needs at least the first 4 bytes of the file.
     */
    fun isFontData(head: ByteArray): Boolean {
        if (head.size < 4) return false
        val b0 = head[0].toInt() and 0xFF
        val b1 = head[1].toInt() and 0xFF
        val b2 = head[2].toInt() and 0xFF
        val b3 = head[3].toInt() and 0xFF
        if (b0 == 0x00 && b1 == 0x01 && b2 == 0x00 && b3 == 0x00) return true
        val tag = String(byteArrayOf(head[0], head[1], head[2], head[3]), Charsets.US_ASCII)
        return tag == "true" || tag == "OTTO" || tag == "ttcf"
    }
}
