package com.dannycom888.myreading.model

import java.net.URLEncoder

/**
 * Long-press translation (v1.0.8): pure logic for the Google
 * Translate lookup — direction choice, request URL, and parsing of
 * the keyless `translate_a/single` response. The network call itself
 * lives in data/Translator; everything here is JVM-testable.
 *
 * Endpoint: the classic `translate.googleapis.com/translate_a/single
 * ?client=gtx` is hard-blocked from some networks (Google's anti-abuse
 * "Sorry" page, verified from the build VM). The same `/single`
 * format answered on `clients5.google.com` with
 * `client=dict-chrome-ex` — including the `dt=bd` dictionary payload
 * for single words — so that host/client pair is what we use.
 */

/** One dictionary entry: a part of speech and its candidate terms. */
data class DictEntry(
    val pos: String,
    val terms: List<String>,
    /** term → back-translations into the source language. */
    val back: List<Pair<String, List<String>>>,
)

data class Translation(
    val text: String,
    val detectedSource: String?,
    val dict: List<DictEntry>,
)

sealed class TranslateOutcome {
    data class Success(val translation: Translation) : TranslateOutcome()
    object Failure : TranslateOutcome()
}

object TranslateLogic {

    const val SOURCE_ZH = "zh-CN"
    const val SOURCE_EN = "en"

    /**
     * (source, target) for [text]: Chinese-dominant selections are
     * translated to English, everything else to Chinese — the user's
     * rule: 中文→英文，英文→中文.
     */
    fun directionFor(text: String): Pair<String, String> =
        if (LangDetect.isChineseDominant(text)) {
            SOURCE_ZH to SOURCE_EN
        } else {
            SOURCE_EN to SOURCE_ZH
        }

    /**
     * TTS language for pronouncing [text] aloud (v1.0.9): each side
     * of the translation popup is spoken in its OWN language — the
     * 原文 in the source language, the 译文 in the target language.
     * Decided per text with the same LangDetect rule as
     * [directionFor], so the two always agree: for a Chinese
     * selection the original speaks zh-CN and its English
     * translation speaks en, and vice versa.
     */
    fun speechLangFor(text: String): String =
        if (LangDetect.isChineseDominant(text)) SOURCE_ZH else SOURCE_EN

    /**
     * Whether [text] counts as a word (vs. a passage): dictionary
     * entries are only shown for word-like selections. A passage is
     * anything multi-line, a long CJK run, or several Latin words.
     */
    fun isWordLike(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty() || t.contains('\n')) return false
        return if (LangDetect.isChineseDominant(t)) {
            t.length <= 12
        } else {
            t.length <= 40 && t.none { it.isWhitespace() }
        }
    }

    fun buildUrl(source: String, target: String, query: String): String {
        val q = URLEncoder.encode(query, "UTF-8")
        return "https://clients5.google.com/translate_a/single" +
            "?client=dict-chrome-ex&sl=$source&tl=$target&dt=t&dt=bd&q=$q"
    }

    /** Map an HTTP result to an outcome: anything but a parseable 200 fails. */
    fun outcomeFor(httpCode: Int, body: String?): TranslateOutcome {
        if (httpCode != 200 || body == null) return TranslateOutcome.Failure
        val parsed = parseResponse(body) ?: return TranslateOutcome.Failure
        return TranslateOutcome.Success(parsed)
    }

    /**
     * Parse a `translate_a/single` body:
     * `[ [ [translated, source, …], … ], dictOrNull, detectedLang, … ]`
     * where a dict entry is
     * `[pos, [term, …], [ [term, [back, …], …], … ], baseForm, …]`.
     * Returns null on any structural surprise (incl. the anti-abuse
     * HTML page, which is not JSON at all).
     */
    fun parseResponse(body: String): Translation? {
        val root = (MiniJson.parse(body) as? List<*>) ?: return null
        val segments = root.getOrNull(0) as? List<*> ?: return null
        val text = StringBuilder()
        for (seg in segments) {
            val parts = seg as? List<*> ?: continue
            val piece = parts.getOrNull(0) as? String ?: continue
            text.append(piece)
        }
        if (text.isBlank()) return null
        val dict = ArrayList<DictEntry>()
        val rawDict = root.getOrNull(1) as? List<*>
        if (rawDict != null) {
            for (entry in rawDict) {
                val e = entry as? List<*> ?: continue
                val pos = e.getOrNull(0) as? String ?: continue
                val terms = (e.getOrNull(1) as? List<*>)?.mapNotNull { it as? String }
                    ?: emptyList()
                val back = ArrayList<Pair<String, List<String>>>()
                val details = e.getOrNull(2) as? List<*>
                if (details != null) {
                    for (d in details) {
                        val dd = d as? List<*> ?: continue
                        val term = dd.getOrNull(0) as? String ?: continue
                        val backs = (dd.getOrNull(1) as? List<*>)
                            ?.mapNotNull { it as? String } ?: emptyList()
                        back.add(term to backs)
                    }
                }
                dict.add(DictEntry(pos, terms, back))
            }
        }
        return Translation(
            text = text.toString(),
            detectedSource = root.getOrNull(2) as? String,
            dict = dict,
        )
    }

    /**
     * Plain-text dictionary block for the popup: one section per part
     * of speech — the POS label, the candidate terms, and (for the
     * first few terms) their back-translations in parentheses.
     */
    fun formatDict(entries: List<DictEntry>): String {
        val sb = StringBuilder()
        for ((i, e) in entries.withIndex()) {
            if (i > 0) sb.append('\n')
            sb.append(e.pos).append('\n')
            sb.append(e.terms.joinToString("、"))
            val detailed = e.back.filter { it.second.isNotEmpty() }.take(4)
            for ((term, backs) in detailed) {
                sb.append('\n').append(term).append(" ← ")
                    .append(backs.take(4).joinToString(", "))
            }
        }
        return sb.toString()
    }
}

/**
 * Minimal JSON parser (objects, arrays, strings with escapes,
 * numbers, booleans, null) — just enough for the Translate response,
 * and pure so the parser above is unit-testable without org.json.
 * Numbers come back as Double. Throws IllegalArgumentException on
 * malformed input; [parse] converts that to null.
 */
object MiniJson {

    fun parse(text: String): Any? {
        val p = Parser(text)
        return try {
            p.skipWs()
            val v = p.value()
            p.skipWs()
            if (!p.atEnd()) null else v
        } catch (e: Exception) {
            null
        }
    }

    private class Parser(private val s: String) {
        private var i = 0

        fun atEnd(): Boolean = i >= s.length

        fun skipWs() {
            while (i < s.length && s[i].isWhitespace()) i++
        }

        fun value(): Any? {
            if (i >= s.length) throw IllegalArgumentException("eof")
            return when (s[i]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> str()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> num()
            }
        }

        private fun literal(word: String, v: Any?): Any? {
            if (!s.startsWith(word, i)) throw IllegalArgumentException("literal")
            i += word.length
            return v
        }

        private fun obj(): Map<String, Any?> {
            val out = LinkedHashMap<String, Any?>()
            i++ // {
            skipWs()
            if (i < s.length && s[i] == '}') {
                i++
                return out
            }
            while (true) {
                skipWs()
                val key = str()
                skipWs()
                if (i >= s.length || s[i] != ':') throw IllegalArgumentException(":")
                i++
                skipWs()
                out[key] = value()
                skipWs()
                if (i >= s.length) throw IllegalArgumentException("eof in obj")
                when (s[i]) {
                    ',' -> i++
                    '}' -> {
                        i++
                        return out
                    }
                    else -> throw IllegalArgumentException(", or }")
                }
            }
        }

        private fun arr(): List<Any?> {
            val out = ArrayList<Any?>()
            i++ // [
            skipWs()
            if (i < s.length && s[i] == ']') {
                i++
                return out
            }
            while (true) {
                skipWs()
                out.add(value())
                skipWs()
                if (i >= s.length) throw IllegalArgumentException("eof in arr")
                when (s[i]) {
                    ',' -> i++
                    ']' -> {
                        i++
                        return out
                    }
                    else -> throw IllegalArgumentException(", or ]")
                }
            }
        }

        private fun str(): String {
            if (i >= s.length || s[i] != '"') throw IllegalArgumentException("quote")
            i++
            val sb = StringBuilder()
            while (i < s.length) {
                val c = s[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (i >= s.length) break
                        when (val e = s[i++]) {
                            'n' -> sb.append('\n')
                            't' -> sb.append('\t')
                            'r' -> sb.append('\r')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            '/' -> sb.append('/')
                            '\\' -> sb.append('\\')
                            '"' -> sb.append('"')
                            'u' -> {
                                if (i + 4 > s.length) throw IllegalArgumentException("u")
                                val hex = s.substring(i, i + 4)
                                sb.append(hex.toInt(16).toChar())
                                i += 4
                            }
                            else -> sb.append(e)
                        }
                    }
                    else -> sb.append(c)
                }
            }
            throw IllegalArgumentException("unterminated string")
        }

        private fun num(): Double {
            val start = i
            while (i < s.length && s[i] in "-+0123456789.eE") i++
            if (start == i) throw IllegalArgumentException("number")
            return s.substring(start, i).toDouble()
        }
    }
}
