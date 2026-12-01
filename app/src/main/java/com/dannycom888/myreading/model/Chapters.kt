package com.dannycom888.myreading.model

/**
 * One tappable internal link inside a chapter's text (v1.0.20):
 * the chapter-local char range [start, end) of the link text, and
 * where it lands — a chapter index plus the chapter-local char
 * offset inside that chapter (0 = the chapter's start; a resolved
 * #fragment points at the element carrying the id).
 */
data class TextLink(
    val start: Int,
    val end: Int,
    val targetChapter: Int,
    val targetOffset: Int,
)

/**
 * One chapter: a title plus its [start, end) char range in the
 * book text, and any internal links the source document carried
 * (EPUB only so far; every other format leaves it empty).
 */
data class Chapter(
    val title: String,
    val start: Int,
    val end: Int,
    val links: List<TextLink> = emptyList(),
) {
    /** The link whose text range contains chapter-local [offset], if any. */
    fun linkAt(offset: Int): TextLink? =
        links.firstOrNull { offset >= it.start && offset < it.end }
}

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
