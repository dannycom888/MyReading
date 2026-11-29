package com.dannycom888.myreading.model

/** One chapter: a title plus its [start, end) char range in the book text. */
data class Chapter(val title: String, val start: Int, val end: Int)

/**
 * TXT chapter splitting. A chapter heading is a whole line starting with
 * 第X章 / 第X节 / 第X回 (X = Arabic digits or Chinese numerals) or
 * "Chapter N" (case-insensitive). Text before the first heading becomes a
 * 前言 (preface) chapter when it has real content.
 */
object ChapterSplitter {

    private val CN_HEADING = Regex(
        "^[ \\t　]*第[ \\t　]*[0-9０-９一二三四五六七八九十百千零〇两]+[ \\t　]*[章节回卷集部篇][^\\n]{0,40}$"
    )
    private val EN_HEADING = Regex(
        "^[ \\t]*chapter[ \\t]+[0-9]+[^\\n]{0,40}$", RegexOption.IGNORE_CASE
    )
    private val CN_VOLUME = Regex(
        "^[ \\t　]*第[ \\t　]*[0-9０-９一二三四五六七八九十百千零〇两]+[ \\t　]*卷[^\\n]{0,40}$"
    )

    fun isHeading(line: String): Boolean {
        val t = line.trim()
        if (t.isEmpty() || t.length > 60) return false
        return CN_HEADING.matches(t) || CN_VOLUME.matches(t) || EN_HEADING.matches(t)
    }

    fun split(fullText: String, fallbackTitle: String): List<Chapter> {
        val heads = ArrayList<Pair<String, Int>>()
        var idx = 0
        while (idx < fullText.length) {
            var nl = fullText.indexOf('\n', idx)
            if (nl < 0) nl = fullText.length
            val line = fullText.substring(idx, nl)
            if (isHeading(line)) heads.add(line.trim() to idx)
            idx = nl + 1
        }
        if (heads.isEmpty()) {
            return listOf(Chapter(fallbackTitle, 0, fullText.length))
        }
        val out = ArrayList<Chapter>()
        val firstStart = heads[0].second
        if (firstStart > 0 && fullText.substring(0, firstStart).isNotBlank()) {
            out.add(Chapter("前言", 0, firstStart))
        }
        for (i in heads.indices) {
            val end = if (i + 1 < heads.size) heads[i + 1].second else fullText.length
            out.add(Chapter(heads[i].first, heads[i].second, end))
        }
        return out
    }
}

/** Language guess for TTS: Chinese when CJK chars dominate the letters. */
object LangDetect {
    fun isChineseDominant(text: String): Boolean {
        var cjk = 0
        var latin = 0
        for (c in text) {
            when {
                c in '一'..'鿿' -> cjk++
                c in 'a'..'z' || c in 'A'..'Z' -> latin++
            }
        }
        return cjk >= latin
    }
}
