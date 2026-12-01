package com.dannycom888.myreading.model

import java.io.IOException

/** Parsed DOCX: same shape as an EPUB for the text reader. */
data class DocxBook(
    val title: String,
    val author: String,
    val chapters: List<Chapter>,
    val fullText: String,
    val coverBytes: ByteArray?,
) {
    override fun equals(other: Any?): Boolean =
        other is DocxBook && title == other.title && fullText == other.fullText

    override fun hashCode(): Int = 31 * title.hashCode() + fullText.hashCode()
}

/**
 * DOCX reader (v1.0.13): a .docx is a zip package, so it rides the
 * EPUB zip machinery ([EpubParser.EntryReader] over a
 * [ZipByteSource] — random access, only the wanted entries are
 * inflated). From `word/document.xml`: each `w:p` paragraph becomes
 * one text line (its `w:t` runs concatenated, `w:br` a line break
 * inside the paragraph, `w:tab` a space). Paragraphs styled
 * Heading 1–3 (or carrying an outline level 0–2) act as chapter
 * breaks when there are at least two; otherwise the standard
 * length splitter takes over. Title/author come from
 * `docProps/core.xml` (dc:title / dc:creator). Cover = the first
 * embedded media image, when the package has one.
 */
object DocxParser {

    fun parse(source: ZipByteSource): DocxBook {
        val entries = EpubParser.EntryReader(source)
        val docXml = entries.read("word/document.xml")?.let { String(it, Charsets.UTF_8) }
            ?: throw IOException("这份 Word 文档缺少正文")
        val coreXml = entries.read("docProps/core.xml")?.let { String(it, Charsets.UTF_8) }
        val title = coreXml?.let { tagText(it, "dc:title") }.orEmpty()
        val author = coreXml?.let { tagText(it, "dc:creator") }.orEmpty()

        val paragraphs = extractParagraphs(docXml)
        if (paragraphs.none { it.text.isNotBlank() }) {
            throw IOException("这份 Word 文档没有可读的文字")
        }
        // Full text: one paragraph per line, blank paragraphs kept
        // as blank lines (the paginator treats them as spacing).
        val sb = StringBuilder()
        val paraStarts = IntArray(paragraphs.size)
        for ((i, p) in paragraphs.withIndex()) {
            if (i > 0) sb.append('\n')
            paraStarts[i] = sb.length
            sb.append(p.text)
        }
        val fullText = sb.toString()

        val headingIdx = paragraphs.indices.filter { paragraphs[it].isHeading }
        val chapters = if (headingIdx.size >= 2) {
            val out = ArrayList<Chapter>()
            if (paraStarts[headingIdx.first()] > 0) {
                val front = fullText.substring(0, paraStarts[headingIdx.first()]).trim()
                if (front.isNotEmpty()) {
                    out.add(Chapter(title.ifBlank { "正文" }, 0, paraStarts[headingIdx.first()]))
                }
            }
            for ((k, hi) in headingIdx.withIndex()) {
                val start = paraStarts[hi]
                val end = if (k + 1 < headingIdx.size) paraStarts[headingIdx[k + 1]]
                else fullText.length
                if (end > start) {
                    out.add(Chapter(paragraphs[hi].text.trim().take(60), start, end))
                }
            }
            out.ifEmpty { ChapterSplitter.split(fullText, title.ifBlank { "DOCX" }) }
        } else {
            ChapterSplitter.split(fullText, title.ifBlank { "DOCX" })
        }
        return DocxBook(title, author, chapters, fullText, extractCover(entries))
    }

    /** Author only (core.xml dc:creator) — shelf placeholder path. */
    fun extractAuthor(source: ZipByteSource): String? {
        return try {
            val entries = EpubParser.EntryReader(source)
            val coreXml = entries.read("docProps/core.xml")
                ?.let { String(it, Charsets.UTF_8) } ?: return null
            tagText(coreXml, "dc:creator").trim().takeIf { it.isNotEmpty() }
        } catch (t: Throwable) {
            null
        }
    }

    /** First embedded media image (word/media/…), or null. Never throws. */
    fun extractCover(source: ZipByteSource): ByteArray? {
        return try {
            extractCover(EpubParser.EntryReader(source))
        } catch (t: Throwable) {
            null
        }
    }

    private fun extractCover(entries: EpubParser.EntryReader): ByteArray? {
        val media = entries.names()
            .filter { it.startsWith("word/media/") && ImageBooks.isImageFile(it) }
            .sortedWith(ImageBooks.NATURAL_ORDER)
        for (name in media) {
            val bytes = entries.read(name)
            if (bytes != null && bytes.isNotEmpty()) return bytes
        }
        return null
    }

    private class Para(val text: String, val isHeading: Boolean)

    private fun extractParagraphs(docXml: String): List<Para> {
        val out = ArrayList<Para>()
        for (m in PARA_REGEX.findAll(docXml)) {
            val block = m.groupValues[1]
            val style = PSTYLE_REGEX.find(block)?.groupValues?.get(1).orEmpty()
            val outline = OUTLINE_REGEX.find(block)?.groupValues?.get(1)?.toIntOrNull()
            val isHeading = HEADING_STYLE_REGEX.matches(style) || (outline != null && outline in 0..2)
            val text = StringBuilder()
            for (t in TOKEN_REGEX.findAll(block)) {
                val run = t.groupValues[1]
                when {
                    run.isNotEmpty() -> text.append(EpubParser.unescape(run))
                    t.value.startsWith("<w:br") -> text.append('\n')
                    t.value.startsWith("<w:tab") -> text.append(' ')
                }
            }
            out.add(Para(text.toString().trimEnd(), isHeading))
        }
        return out
    }

    private fun tagText(xml: String, tag: String): String {
        val m = Regex("""<$tag[^>]*>(.*?)</$tag>""", RegexOption.DOT_MATCHES_ALL).find(xml)
            ?: return ""
        return EpubParser.unescape(EpubParser.stripTags(m.groupValues[1])).trim()
    }

    private val PARA_REGEX = Regex("""<w:p\b[^>]*>(.*?)</w:p>""", RegexOption.DOT_MATCHES_ALL)
    private val PSTYLE_REGEX = Regex("""<w:pStyle\s+w:val="([^"]+)"""")
    private val OUTLINE_REGEX = Regex("""<w:outlineLvl\s+w:val="(\d+)"""")
    private val HEADING_STYLE_REGEX = Regex("""(?i)heading\s?[1-3]|标题\s?[1-3]""")

    /**
     * One token inside a paragraph: a text run, a break, or a tab.
     * groupValues[1] is the run text (empty for br/tab tokens).
     */
    private val TOKEN_REGEX = Regex(
        """<w:t(?:\s[^>]*)?>(.*?)</w:t>|<w:br[^>]*/>|<w:tab[^>]*/>""",
        RegexOption.DOT_MATCHES_ALL
    )
}
