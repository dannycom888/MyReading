package com.dannycom888.myreading.model

/**
 * Best-effort `/Author` extraction from a PDF's Info dictionary —
 * PdfRenderer exposes no metadata, so this is a defensive raw scan for
 * `/Author (literal)` or `/Author <hex>` near the trailer. Pure byte
 * work (unit-testable); returns null on anything unexpected. PDFs whose
 * Info dictionary lives in a compressed object stream simply yield
 * null — the placeholder then shows the title only.
 */
object PdfMetadata {

    private const val MAX_AUTHOR_CHARS = 120
    private const val LPAREN: Byte = 0x28 // '('
    private const val LT: Byte = 0x3C // '<'

    fun author(bytes: ByteArray): String? {
        if (bytes.isEmpty()) return null
        val needle = "/Author".toByteArray(Charsets.US_ASCII)
        // Info dictionaries sit by the trailer (file end); try the last
        // occurrences first, then earlier ones.
        val hits = ArrayList<Int>()
        var from = 0
        while (true) {
            val idx = indexOf(bytes, needle, from)
            if (idx < 0) break
            hits.add(idx)
            from = idx + needle.size
            if (hits.size > 64) break
        }
        for (hit in hits.asReversed()) {
            val parsed = parseValue(bytes, hit + needle.size)
            if (!parsed.isNullOrBlank()) return parsed
        }
        return null
    }

    /** Parse the string object right after `/Author`. */
    private fun parseValue(bytes: ByteArray, start: Int): String? {
        var i = start
        while (i < bytes.size && isWs(bytes[i])) i++
        if (i >= bytes.size) return null
        val raw: ByteArray = when (bytes[i]) {
            LPAREN -> parseLiteral(bytes, i) ?: return null
            LT -> {
                if (i + 1 < bytes.size && bytes[i + 1] == LT) return null // dict, not a string
                parseHex(bytes, i) ?: return null
            }
            else -> return null
        }
        return decode(raw)
    }

    /** Literal string `( … )` with nesting and backslash escapes. */
    private fun parseLiteral(bytes: ByteArray, start: Int): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        var depth = 0
        var i = start
        while (i < bytes.size) {
            val b = bytes[i].toInt() and 0xFF
            when {
                b == '\\'.code && i + 1 < bytes.size -> {
                    val n = bytes[i + 1].toInt() and 0xFF
                    when (n) {
                        'n'.code -> out.write('\n'.code)
                        'r'.code -> out.write('\r'.code)
                        't'.code -> out.write('\t'.code)
                        '('.code, ')'.code, '\\'.code -> out.write(n)
                        in '0'.code..'7'.code -> {
                            var v = n - '0'.code
                            var k = i + 2
                            var digits = 1
                            while (digits < 3 && k < bytes.size) {
                                val d = bytes[k].toInt() and 0xFF
                                if (d !in '0'.code..'7'.code) break
                                v = v * 8 + (d - '0'.code)
                                k++; digits++
                            }
                            out.write(v and 0xFF)
                            i = k - 1
                        }
                        else -> out.write(n)
                    }
                    i += 2
                    continue
                }
                b == '('.code -> {
                    depth++
                    if (depth > 1) out.write(b)
                    i++
                    continue
                }
                b == ')'.code -> {
                    depth--
                    if (depth == 0) return out.toByteArray()
                    out.write(b)
                    i++
                    continue
                }
                else -> out.write(b)
            }
            i++
        }
        return null // unterminated
    }

    /** Hex string `< … >` (whitespace ignored, odd nibble padded). */
    private fun parseHex(bytes: ByteArray, start: Int): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        var hi = -1
        var i = start + 1
        while (i < bytes.size) {
            val b = bytes[i].toInt() and 0xFF
            if (b == '>'.code) {
                if (hi >= 0) out.write(hi shl 4)
                return out.toByteArray()
            }
            val d = when (b) {
                in '0'.code..'9'.code -> b - '0'.code
                in 'a'.code..'f'.code -> b - 'a'.code + 10
                in 'A'.code..'F'.code -> b - 'A'.code + 10
                else -> -1
            }
            if (d >= 0) {
                if (hi < 0) hi = d else {
                    out.write((hi shl 4) or d)
                    hi = -1
                }
            }
            i++
        }
        return null
    }

    /** PDF string bytes → text: UTF-16BE (FE FF), UTF-8 BOM, else Latin-1-ish. */
    private fun decode(raw: ByteArray): String? {
        if (raw.isEmpty()) return null
        val s = when {
            raw.size >= 2 && raw[0] == 0xFE.toByte() && raw[1] == 0xFF.toByte() ->
                String(raw, 2, raw.size - 2, Charsets.UTF_16BE)
            raw.size >= 3 && raw[0] == 0xEF.toByte() && raw[1] == 0xBB.toByte() &&
                raw[2] == 0xBF.toByte() ->
                String(raw, 3, raw.size - 3, Charsets.UTF_8)
            else -> String(raw, Charsets.ISO_8859_1)
        }
        val cleaned = s.trim().trim('\u0000').trim()
        if (cleaned.isEmpty()) return null
        if (cleaned.any { it.code < 0x20 && it != '\n' && it != '\t' }) return null
        return cleaned.take(MAX_AUTHOR_CHARS)
    }

    private fun isWs(b: Byte): Boolean =
        b == 0.toByte() || b == 9.toByte() || b == 10.toByte() ||
            b == 12.toByte() || b == 13.toByte() || b == 32.toByte()

    private fun indexOf(bytes: ByteArray, needle: ByteArray, from: Int): Int {
        if (needle.isEmpty() || from < 0) return -1
        val last = bytes.size - needle.size
        var i = from
        while (i <= last) {
            if (bytes[i] == needle[0]) {
                var j = 1
                while (j < needle.size && bytes[i + j] == needle[j]) j++
                if (j == needle.size) return i
            }
            i++
        }
        return -1
    }
}
