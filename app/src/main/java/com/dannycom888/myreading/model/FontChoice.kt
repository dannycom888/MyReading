package com.dannycom888.myreading.model

/**
 * Reading-font choice (Feature 7, v1.0.8): alongside the bundled
 * Kai and the system default, the user can pick an external font
 * file (.ttf/.otf) whose bytes are copied into app-private storage,
 * or (v1.0.10) the dual mode: Kai for Chinese, system for Latin.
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

    /**
     * Dual font (v1.0.10): Chinese renders in the bundled Kai,
     * Latin letters and digits follow the system font — one
     * composite typeface, per-character automatic, no switching.
     */
    const val DUAL = "dual"

    /** What the body text actually renders with. */
    enum class Resolved { KAI, SYSTEM, EXTERNAL, DUAL }

    /**
     * Resolve a stored mode to a renderable font. EXTERNAL only
     * counts when a usable copied font is present — a missing or
     * invalid copy falls back to KAI, never to a crash. DUAL always
     * resolves to itself (the renderer degrades it to plain Kai on
     * API < 29, where no composite can be built). Unknown stored
     * values also land on KAI (the long-standing default).
     */
    fun resolve(mode: String, externalAvailable: Boolean): Resolved = when (mode) {
        EXTERNAL -> if (externalAvailable) Resolved.EXTERNAL else Resolved.KAI
        SYSTEM -> Resolved.SYSTEM
        DUAL -> Resolved.DUAL
        else -> Resolved.KAI
    }

    /** Pre-v1.0.8 settings stored only useKaiFont (1 = kai, 0 = system). */
    fun modeFromLegacy(useKai: Boolean): String = if (useKai) KAI else SYSTEM

    /** True when [mode] is one of the four known stored values. */
    fun isKnown(mode: String): Boolean =
        mode == KAI || mode == SYSTEM || mode == EXTERNAL || mode == DUAL

    /** Minimal description of one system font, for [pickLatinFont]. */
    data class LatinCandidate(
        val fileName: String,
        val weight: Int,
        val upright: Boolean,
        val locales: List<String>,
    )

    /**
     * Pick which system font should carry Latin text in the dual
     * composite: the device's regular Latin text face. Roboto
     * Regular (the stock Android Latin face) wins outright; after
     * that, an upright weight-400 font that declares English.
     * CJK faces are heavily penalised — they would defeat the
     * point (their Latin glyphs are not the system Latin look, and
     * putting one first gains nothing over Kai itself). Returns
     * an index into [candidates], or -1 for an empty list; the
     * renderer falls back to plain Kai on -1.
     */
    fun pickLatinFont(candidates: List<LatinCandidate>): Int {
        if (candidates.isEmpty()) return -1
        fun score(c: LatinCandidate): Int {
            var s = 0
            if (c.fileName.contains("CJK", ignoreCase = true)) s -= 100
            if (c.weight == 400) s += 10
            if (c.upright) s += 10
            if (c.locales.any {
                    it.equals("en", ignoreCase = true) ||
                        it.startsWith("en-", ignoreCase = true) ||
                        it.startsWith("en_", ignoreCase = true)
                }
            ) s += 20
            if (c.fileName.equals("Roboto-Regular.ttf", ignoreCase = true)) {
                s += 50
            } else if (c.fileName.contains("Roboto", ignoreCase = true)) {
                s += 5
            }
            return s
        }
        return candidates.indices.maxByOrNull { score(candidates[it]) } ?: -1
    }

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
