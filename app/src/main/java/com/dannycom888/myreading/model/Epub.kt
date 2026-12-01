package com.dannycom888.myreading.model

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.zip.Inflater
import java.util.zip.ZipInputStream

/** A parsed EPUB: ordered chapters with plain text, plus metadata. */
data class EpubBook(
    val title: String,
    val author: String,
    val chapters: List<Chapter>,
    val fullText: String,
    val coverBytes: ByteArray?,
) {
    override fun equals(other: Any?): Boolean =
        other is EpubBook && title == other.title && fullText == other.fullText

    override fun hashCode(): Int = 31 * title.hashCode() + fullText.hashCode()
}

/**
 * Random access to an archive's bytes — the transport the EPUB
 * parser actually needs. Implementations must never materialise the
 * whole archive: reads are bounded slices at explicit offsets.
 *
 * On the phone the reader feeds the parser a [ChannelZipSource]
 * over the SAF file descriptor, so opening a 147 MB book reads only
 * the few MB the parser asks for (directory + OPF + spine + cover).
 * The old device path instead read the entire stream into a
 * ByteArray first (a ~2x-size transient with the stream copy),
 * which is what made giant books die silently before the parser
 * ever ran.
 */
interface ZipByteSource {
    val size: Long

    /**
     * Read up to [len] bytes at [offset] into [dest] at [destOff].
     * Returns the number of bytes read, or -1 at end of data.
     */
    fun readAt(offset: Long, dest: ByteArray, destOff: Int, len: Int): Int

    /** Exactly [len] bytes at [offset] (fewer only at end of data). */
    fun readRange(offset: Long, len: Int): ByteArray {
        if (len <= 0) return ByteArray(0)
        val out = ByteArray(len)
        var got = 0
        while (got < len) {
            val n = readAt(offset + got, out, got, len - got)
            if (n <= 0) break
            got += n
        }
        return if (got == len) out else out.copyOf(got)
    }
}

/** [ZipByteSource] over an in-memory archive (tests, small files). */
class ByteArrayZipSource(private val bytes: ByteArray) : ZipByteSource {
    override val size: Long get() = bytes.size.toLong()

    override fun readAt(offset: Long, dest: ByteArray, destOff: Int, len: Int): Int {
        if (offset >= bytes.size) return -1
        val n = minOf(len.toLong(), bytes.size - offset).toInt()
        if (n <= 0) return -1
        System.arraycopy(bytes, offset.toInt(), dest, destOff, n)
        return n
    }
}

/**
 * [ZipByteSource] over a [FileChannel] using positional reads — the
 * channel's own position is never moved, and each read allocates
 * nothing beyond the caller's bounded buffer. Does not own the
 * channel; the caller closes it.
 */
class ChannelZipSource(
    private val channel: FileChannel,
    sizeOverride: Long = -1L,
) : ZipByteSource {
    override val size: Long =
        if (sizeOverride >= 0) sizeOverride
        else try {
            channel.size()
        } catch (t: Throwable) {
            0L
        }

    override fun readAt(offset: Long, dest: ByteArray, destOff: Int, len: Int): Int {
        if (offset >= size || len <= 0) return -1
        val want = minOf(len.toLong(), size - offset).toInt()
        val buf = ByteBuffer.wrap(dest, destOff, want)
        var total = 0
        while (buf.hasRemaining()) {
            val n = try {
                channel.read(buf, offset + total)
            } catch (t: Throwable) {
                -1
            }
            if (n < 0) break
            total += n
        }
        return if (total == 0) -1 else total
    }
}

/**
 * Minimal EPUB reader built only on java.util.zip + regex XML extraction,
 * so the exact same code runs in JVM unit tests and on Android.
 * container.xml -> OPF (manifest / spine / metadata) -> spine XHTML in
 * order; NCX (or nav) titles name the chapters when available.
 *
 * Element matching is namespace-agnostic: every structural regex
 * accepts an optional prefix ((?:[A-Za-z_][\w.-]*:)? before the local
 * name). Calibre-style producers prefix the whole OPF — <opf:item>,
 * <opf:itemref>, <opf:meta> — and the pre-v1.0.8 spellings that
 * required the bare local name left such books with an empty
 * manifest/spine and a spurious "no readable text" (the user's
 * Da Vinci Code; see EpubPrefixedOpfTest). dc:title / dc:creator are
 * matched literally: the dc: prefix is part of their conventional
 * spelling in both worlds.
 */
object EpubParser {

    fun parse(epubBytes: ByteArray): EpubBook = parse(ByteArrayZipSource(epubBytes))

    fun parse(source: ZipByteSource): EpubBook = parseWalk(source).book

    /** Result of [parseBook]: a normal text book, or an image book. */
    sealed class EpubResult {
        data class Text(val book: EpubBook) : EpubResult()
        data class Image(
            val title: String,
            val author: String,
            /** Archive entry paths of the pages, in reading order. */
            val pageEntries: List<String>,
            val coverBytes: ByteArray?,
        ) : EpubResult()
    }

    /** [parseBook] on raw bytes (tests, small files). */
    fun parseBook(epubBytes: ByteArray): EpubResult = parseBook(ByteArrayZipSource(epubBytes))

    /**
     * Parse with image-book classification (v1.0.14), the EPUB twin
     * of MobiParser.parseBook: an EPUB whose spine is image-dominant
     * — at least [IMAGE_MIN_PAGES] page images referenced from spine
     * documents, with the book's real text starved to captions
     * (under [IMAGE_MAX_TEXT_PER_PAGE] chars per page image on
     * average) — is an image book: its pages are the referenced
     * images in document order, served lazily by the image reader.
     * A 蔡志忠 comic EPUB that the text path opens as hundreds of
     * caption chapters becomes a proper picture book; text EPUBs —
     * illustrated ones included — are completely untouched ([parse]
     * output for them is byte-identical, pinned by the regression
     * tests).
     */
    fun parseBook(source: ZipByteSource): EpubResult {
        val walk = parseWalk(source)
        val pages = walk.imagePages
        return if (pages.size >= IMAGE_MIN_PAGES &&
            walk.realTextChars < pages.size * IMAGE_MAX_TEXT_PER_PAGE
        ) {
            EpubResult.Image(walk.book.title, walk.book.author, pages, walk.book.coverBytes)
        } else {
            EpubResult.Text(walk.book)
        }
    }

    /** Everything [parseWalk] computes, kept whole for classification. */
    private class SpineWalk(
        val book: EpubBook,
        /** Resolvable page-image entry paths, in spine document order. */
        val imagePages: List<String>,
        /** The book's real text total (placeholder bodies excluded). */
        val realTextChars: Int,
    )

    private fun parseWalk(source: ZipByteSource): SpineWalk {
        val entries = EntryReader(source)
        val container = entries.read("META-INF/container.xml")?.let { String(it, Charsets.UTF_8) }
            ?: throw IllegalArgumentException("not an epub: no container.xml")
        val opfPath = ROOTFILE_REGEX.find(container)?.groupValues?.get(1)
            ?: throw IllegalArgumentException("not an epub: no rootfile")
        val opfDir = opfPath.substringBeforeLast('/', "")
        val opf = String(entries.read(opfPath) ?: throw IllegalArgumentException("opf missing"), Charsets.UTF_8)

        val title = tagText(opf, "dc:title").ifBlank { "EPUB" }
        val author = tagText(opf, "dc:creator")

        // manifest: id -> href
        val manifest = HashMap<String, String>()
        for (m in ITEM_REGEX.findAll(opf)) {
            val tag = m.value
            val id = attrVal(tag, "id") ?: continue
            val href = attrVal(tag, "href") ?: continue
            manifest[id] = href
        }
        // spine: ordered itemrefs
        val spineIds = ITEMREF_REGEX.findAll(opf)
            .map { it.groupValues[1] }.toList()

        // NCX chapter titles keyed by content src (without fragment).
        val ncxTitles = HashMap<String, String>()
        val ncxHref = manifest.entries.firstOrNull { it.value.endsWith(".ncx") }?.value
        if (ncxHref != null) {
            val ncxBytes = entries.read(join(opfDir, ncxHref))
            if (ncxBytes != null) {
                val ncx = String(ncxBytes, Charsets.UTF_8)
                for (m in NAVPOINT_REGEX.findAll(ncx)) {
                    val block = m.groupValues[1]
                    val label = NAV_TEXT_REGEX
                        .find(block)?.groupValues?.get(1)?.let { stripTags(it).trim() }
                    val src = NAV_CONTENT_REGEX.find(block)?.groupValues?.get(1)
                    if (!label.isNullOrBlank() && src != null) {
                        ncxTitles[src.substringBefore('#')] = label
                    }
                }
            }
        }

        // Cover: meta name="cover" content=id, or guide reference type=cover.
        var coverBytes: ByteArray? = null
        val coverId = COVER_META1_REGEX.find(opf)?.groupValues?.get(1)
            ?: COVER_META2_REGEX.find(opf)?.groupValues?.get(1)
        val coverHref = coverId?.let { manifest[it] }
            ?: COVER_REF_REGEX.find(opf)?.groupValues?.get(1)
            ?: manifest.entries.firstOrNull {
                it.value.lowercase().let { h -> h.contains("cover") && (h.endsWith(".jpg") || h.endsWith(".jpeg") || h.endsWith(".png")) }
            }?.value
        if (coverHref != null) {
            coverBytes = entries.read(join(opfDir, coverHref.substringBefore('#')))
        }

        // Chapters from spine order. A spine document whose text is
        // blank but which carries an image (a scanned page, a plate,
        // a cover page) still becomes a chapter — an explanatory
        // placeholder page — instead of vanishing. Before v1.0.7
        // such documents were skipped outright, so a fully
        // image-based EPUB threw "no readable text" and a mixed one
        // silently lost every picture page, stranding the reader.
        val sb = StringBuilder()
        val chapters = ArrayList<Chapter>()
        var chapterNo = 0
        var imageNo = 0
        // Image-classification bookkeeping (v1.0.14): the page-image
        // references of every spine document (only entries that
        // actually exist in the archive count) and the book's real
        // text total — the placeholder bodies the text path invents
        // for image-only documents are our words, not the book's,
        // and stay out of realTextChars.
        val entryNames = entries.names()
        val imagePages = ArrayList<String>()
        var realTextChars = 0
        for (id in spineIds) {
            val href = manifest[id] ?: continue
            val docPath = join(opfDir, href)
            val raw = entries.read(docPath) ?: continue
            val html = String(raw, Charsets.UTF_8)
            val text = htmlToText(html).trim()
            realTextChars += text.length
            imagePages.addAll(imageEntriesOf(html, docPath, entryNames))
            val imageOnly = text.isBlank() && IMAGE_TAG.containsMatchIn(html)
            if (text.isBlank() && !imageOnly) continue
            chapterNo++
            val body = if (imageOnly) {
                imageNo++
                IMAGE_PAGE_TEXT
            } else {
                text
            }
            val start = sb.length
            if (start > 0) sb.append("\n\n")
            val realStart = sb.length
            sb.append(body)
            val name = ncxTitles[href] ?: ncxTitles[href.substringAfterLast('/')]
                ?: if (imageOnly) "图片页 $imageNo" else defaultChapterName(html, text, chapterNo, title)
            chapters.add(Chapter(name, realStart, sb.length))
        }
        if (chapters.isEmpty()) throw IllegalArgumentException("epub has no readable text")
        return SpineWalk(
            EpubBook(title, author, chapters, sb.toString(), coverBytes),
            imagePages, realTextChars,
        )
    }

    /**
     * The page images one spine document references — <img src> and
     * SVG <image href|xlink:href> — resolved against the document's
     * own path and kept only when the target entry exists in the
     * archive (a dangling reference is not a page). Document order
     * is preserved.
     */
    private fun imageEntriesOf(
        html: String,
        docPath: String,
        entryNames: Set<String>,
    ): List<String> {
        val docDir = docPath.substringBeforeLast('/', "")
        val out = ArrayList<String>()
        for (m in IMG_REF_REGEX.findAll(html)) {
            val resolved = join(docDir, m.groupValues[1].substringBefore('#'))
            if (resolved in entryNames) out.add(resolved)
        }
        return out
    }

    /**
     * Bytes of one archive entry for image-page serving (v1.0.14):
     * inflated on demand, with no parse cache and no retention
     * accounting — a comic's hundreds of page images are read one
     * at a time as the reader turns and must not pile up against
     * the parse caps. Null when the entry is missing/unreadable.
     */
    fun entryBytes(source: ZipByteSource, name: String): ByteArray? =
        try {
            EntryReader(source).readDirect(name)
        } catch (t: Throwable) {
            null
        }

    /**
     * Cover for an image EPUB (v1.0.14): its first page image, for
     * books that classify as image books but carry no OPF cover of
     * their own. Null for text books and on any failure.
     */
    fun extractImageBookCover(source: ZipByteSource): ByteArray? {
        return try {
            when (val result = parseBook(source)) {
                is EpubResult.Image ->
                    result.pageEntries.firstOrNull()?.let { entryBytes(source, it) }
                        ?: result.coverBytes
                is EpubResult.Text -> null
            }
        } catch (t: Throwable) {
            null
        }
    }

    /** Author only (OPF dc:creator) — cheap path for the shelf placeholder. */
    fun extractAuthor(epubBytes: ByteArray): String? =
        extractAuthor(ByteArrayZipSource(epubBytes))

    fun extractAuthor(source: ZipByteSource): String? {
        return try {
            val entries = EntryReader(source)
            val container = entries.read("META-INF/container.xml")
                ?.let { String(it, Charsets.UTF_8) } ?: return null
            val opfPath = ROOTFILE_REGEX
                .find(container)?.groupValues?.get(1) ?: return null
            val opf = String(entries.read(opfPath) ?: return null, Charsets.UTF_8)
            tagText(opf, "dc:creator").trim().takeIf { it.isNotEmpty() }
        } catch (t: Throwable) {
            null
        }
    }

    /** Cover image bytes only — cheap path used by the shelf (no text parse). */
    fun extractCover(epubBytes: ByteArray): ByteArray? =
        extractCover(ByteArrayZipSource(epubBytes))

    fun extractCover(source: ZipByteSource): ByteArray? {
        return try {
            extractCoverOrNull(source)
        } catch (t: Throwable) {
            null
        }
    }

    private fun extractCoverOrNull(source: ZipByteSource): ByteArray? {
        val entries = EntryReader(source)
        val container = entries.read("META-INF/container.xml")?.let { String(it, Charsets.UTF_8) } ?: return null
        val opfPath = ROOTFILE_REGEX.find(container)?.groupValues?.get(1) ?: return null
        val opfDir = opfPath.substringBeforeLast('/', "")
        val opf = String(entries.read(opfPath) ?: return null, Charsets.UTF_8)
        val manifest = HashMap<String, String>()
        for (m in ITEM_REGEX.findAll(opf)) {
            val id = attrVal(m.value, "id") ?: continue
            val href = attrVal(m.value, "href") ?: continue
            manifest[id] = href
        }
        val coverId = COVER_META1_REGEX.find(opf)?.groupValues?.get(1)
            ?: COVER_META2_REGEX.find(opf)?.groupValues?.get(1)
        val coverHref = coverId?.let { manifest[it] }
            ?: COVER_REF_REGEX.find(opf)?.groupValues?.get(1)
            ?: manifest.entries.firstOrNull {
                it.value.lowercase().let { h -> h.contains("cover") && (h.endsWith(".jpg") || h.endsWith(".jpeg") || h.endsWith(".png")) }
            }?.value
        return coverHref?.let { entries.read(join(opfDir, it.substringBefore('#'))) }
    }

    /**
     * Name for a spine document the NCX does not title. The chain,
     * in order (v1.0.19 steps 2–3; step 1 is the pre-v1.0.19 rule,
     * kept first so every chapter it names keeps its name):
     *
     * 1. The flattened text's first line, when it is a recognised
     *    chapter heading (第X章 / Chapter N / …).
     * 2. The document's own in-body title: heading elements
     *    (h1–h3) and standalone bold lead-in paragraphs — the
     *    DocBook XSL spelling of a structural title, e.g. the
     *    `<p><strong>Table of Contents</strong></p>` header of a
     *    generated contents page — in document order.
     * 3. The document's HTML <title>, when it is not just the
     *    book's title repeated.
     * 4. 第N章.
     *
     * Steps 2–3 reject blank or over-long candidates and any
     * candidate that merely repeats the book title (a title page's
     * <h1>/<title> usually does exactly that, and naming the
     * chapter after the book tells the reader nothing).
     */
    private fun defaultChapterName(html: String, text: String, no: Int, bookTitle: String): String {
        val firstLine = text.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        if (firstLine.length in 1..40 && ChapterSplitter.isHeading(firstLine)) return firstLine
        for (candidate in docTitleCandidates(html)) {
            if (isUsableDocTitle(candidate, bookTitle)) return candidate
        }
        val headTitle = tagText(html, "title")
        if (isUsableDocTitle(headTitle, bookTitle)) return headTitle
        return "第${no}章"
    }

    /** A doc-title candidate: short, non-blank, not the book title. */
    private fun isUsableDocTitle(candidate: String, bookTitle: String): Boolean {
        if (candidate.length !in 1..40) return false
        return !sameTitle(candidate, bookTitle)
    }

    /** Title equality up to whitespace runs and letter case. */
    private fun sameTitle(a: String, b: String): Boolean =
        a.replace(WS_RUN_REGEX, " ").trim()
            .equals(b.replace(WS_RUN_REGEX, " ").trim(), ignoreCase = true)

    /**
     * The document's own title candidates in document order: the
     * text of every h1–h3 element and of every paragraph whose
     * entire content is one <strong>/<b> run (a bold lead-in used
     * as a heading), tags stripped and whitespace collapsed.
     */
    private fun docTitleCandidates(html: String): List<String> {
        val found = ArrayList<Pair<Int, String>>()
        for (m in HEADING_ELEM_REGEX.findAll(html)) {
            found.add(m.range.first to stripTags(m.groupValues[1]))
        }
        for (m in BOLD_PARA_REGEX.findAll(html)) {
            found.add(m.range.first to stripTags(m.groupValues[1]))
        }
        return found.sortedBy { it.first }
            .map { it.second.replace(WS_RUN_REGEX, " ").trim() }
            .filter { it.isNotEmpty() }
    }

    fun htmlToText(html: String): String {
        var s = html
        s = SCRIPT_REGEX.replace(s, "")
        s = STYLE_REGEX.replace(s, "")
        s = BLOCK_BREAK_REGEX.replace(s, "\n")
        s = ANY_TAG_REGEX.replace(s, "")
        s = unescape(s)
        s = s.replace(HSPACE_REGEX, " ")
        s = s.replace(NL_SPACE_REGEX, "\n")
        s = s.replace(MULTI_NL_REGEX, "\n\n")
        return s
    }

    fun stripTags(s: String): String = unescape(ANY_TAG_REGEX.replace(s, ""))

    fun unescape(s: String): String = s
        .replace("&nbsp;", " ").replace("&#160;", " ")
        .replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&apos;", "'")
        .replace(NUM_ENTITY_REGEX) { it.groupValues[1].toInt().toChar().toString() }
        .replace("&amp;", "&")

    private val tagTextCache = java.util.concurrent.ConcurrentHashMap<String, Regex>()
    private val attrValCache = java.util.concurrent.ConcurrentHashMap<String, Regex>()

    private fun tagText(xml: String, tag: String): String =
        tagTextCache.getOrPut(tag) {
            Regex("""<$tag[^>]*>(.*?)</$tag>""", RegexOption.DOT_MATCHES_ALL)
        }.find(xml)?.groupValues?.get(1)?.let { stripTags(it).trim() } ?: ""

    private fun attrVal(tag: String, name: String): String? =
        attrValCache.getOrPut(name) {
            Regex("""$name="([^"]+)"""")
        }.find(tag)?.groupValues?.get(1)

    fun join(dir: String, href: String): String {
        val clean = href.replace("%20", " ")
        if (dir.isEmpty()) return normalizePath(clean)
        return normalizePath("$dir/$clean")
    }

    private fun normalizePath(p: String): String {
        val parts = ArrayDeque<String>()
        for (seg in p.split('/')) {
            when (seg) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeLast()
                else -> parts.addLast(seg)
            }
        }
        return parts.joinToString("/")
    }

    // Precompiled patterns (v1.0.13 quick win): these used to be
    // built per call — htmlToText alone compiled seven regexes per
    // spine document, which dominated EPUB open time. All patterns
    // are verbatim copies of the old per-call ones; outputs are
    // byte-identical (pinned by the EPUB tests + parse-equality
    // checks on the real fixtures).
    private val ROOTFILE_REGEX = Regex("""<(?:[A-Za-z_][\w.-]*:)?rootfile[^>]*full-path="([^"]+)"""")
    private val ITEM_REGEX = Regex("""<(?:[A-Za-z_][\w.-]*:)?item\s+[^>]*>""")
    private val ITEMREF_REGEX = Regex("""<(?:[A-Za-z_][\w.-]*:)?itemref\s+[^>]*idref="([^"]+)"""")
    private val NAVPOINT_REGEX = Regex("""<(?:[A-Za-z_][\w.-]*:)?navPoint[^>]*>(.*?)</(?:[A-Za-z_][\w.-]*:)?navPoint>""", RegexOption.DOT_MATCHES_ALL)
    private val NAV_TEXT_REGEX = Regex("""<(?:[A-Za-z_][\w.-]*:)?text>(.*?)</(?:[A-Za-z_][\w.-]*:)?text>""", RegexOption.DOT_MATCHES_ALL)
    private val NAV_CONTENT_REGEX = Regex("""<(?:[A-Za-z_][\w.-]*:)?content[^>]*src="([^"]+)"""")
    private val COVER_META1_REGEX = Regex("""<(?:[A-Za-z_][\w.-]*:)?meta[^>]*name="cover"[^>]*content="([^"]+)"""")
    private val COVER_META2_REGEX = Regex("""<(?:[A-Za-z_][\w.-]*:)?meta[^>]*content="([^"]+)"[^>]*name="cover"""")
    private val COVER_REF_REGEX = Regex("""<(?:[A-Za-z_][\w.-]*:)?reference[^>]*type="cover"[^>]*href="([^"]+)"""")
    private val SCRIPT_REGEX = Regex("""<script.*?</script>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val STYLE_REGEX = Regex("""<style.*?</style>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val BLOCK_BREAK_REGEX = Regex("""<(br|/p|/div|/h[1-6]|/li|/tr)[^>]*>""", RegexOption.IGNORE_CASE)
    private val ANY_TAG_REGEX = Regex("""<[^>]+>""")
    private val HSPACE_REGEX = Regex("""[ \t\x0B\f]+""")
    private val NL_SPACE_REGEX = Regex("""\n[ ]+""")
    private val MULTI_NL_REGEX = Regex("""(\n\s*){3,}""")
    private val NUM_ENTITY_REGEX = Regex("""&#(\d+);""")

    /** Matches an <img> or SVG <image> reference inside a spine document. */
    private val IMAGE_TAG = Regex("""<(img|image)\b""", RegexOption.IGNORE_CASE)

    /** An h1–h3 heading element and its content (v1.0.19, doc titles). */
    private val HEADING_ELEM_REGEX = Regex(
        """<(?:[A-Za-z_][\w.-]*:)?h[1-3]\b[^>]*>(.*?)</(?:[A-Za-z_][\w.-]*:)?h[1-3]>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    )

    /**
     * A paragraph whose entire content is one bold run — the
     * lead-in-as-heading spelling (v1.0.19, doc titles).
     */
    private val BOLD_PARA_REGEX = Regex(
        """<p\b[^>]*>\s*<(?:strong|b)\b[^>]*>(.*?)</(?:strong|b)>\s*</p>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    )

    /** Whitespace runs, for title normalisation (v1.0.19). */
    private val WS_RUN_REGEX = Regex("""\s+""")

    /**
     * A page-image reference with its target: <img … src="…"> or
     * SVG <image … href="…"> / <image … xlink:href="…">, attributes
     * in any order (v1.0.14, image-book classification).
     */
    private val IMG_REF_REGEX = Regex(
        """<(?:img\b[^>]*?\bsrc|image\b[^>]*?(?:xlink:href|href))\s*=\s*"([^"]+)"""",
        RegexOption.IGNORE_CASE
    )

    /** Minimum page images for an EPUB to count as an image book. */
    private const val IMAGE_MIN_PAGES = 10

    /**
     * Starvation ratio for image classification: an image book's
     * real text averages less than this per page image — captions
     * and file names, not prose. (The 蔡志忠 comic reference case:
     * ~15 chars of caption per page across ~891 pages; an
     * illustrated text book averages orders of magnitude more.)
     */
    private const val IMAGE_MAX_TEXT_PER_PAGE = 50

    /**
     * Body of a placeholder chapter for an image-only spine document:
     * the text reader cannot draw the picture, but the page exists,
     * in spine order, and says why it is (nearly) empty — in both UI
     * languages, since book content has no resource bundle.
     */
    private const val IMAGE_PAGE_TEXT =
        "【图片页】\n" +
            "这一页只有图片，文字阅读模式无法显示图片内容。\n\n" +
            "[Image page]\n" +
            "This page contains only an image, which the text reader cannot display."

    /** Per-entry and total caps: a zip bomb must not OOM the shelf. */
    private const val MAX_ENTRY_BYTES = 64 * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 256 * 1024 * 1024

    /** The central directory itself is bookkeeping; refuse absurd ones. */
    private const val MAX_CD_BYTES = 64L * 1024 * 1024

    /**
     * Unzip with size caps. A corrupt/truncated stream yields the
     * entries read so far instead of throwing — callers treat a
     * missing container/OPF as "not a readable epub".
     */
    fun unzip(bytes: ByteArray): Map<String, ByteArray> =
        unzip(ByteArrayInputStream(bytes))

    private fun unzip(input: InputStream): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        var total = 0L
        try {
            ZipInputStream(input).use { zis ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val e = zis.nextEntry ?: break
                    if (!e.isDirectory) {
                        val sink = ByteArrayOutputStream()
                        var entrySize = 0L
                        var oversized = false
                        while (true) {
                            val n = zis.read(buf)
                            if (n < 0) break
                            entrySize += n
                            if (entrySize > MAX_ENTRY_BYTES || total + entrySize > MAX_TOTAL_BYTES) {
                                oversized = true
                                break
                            }
                            sink.write(buf, 0, n)
                        }
                        if (!oversized) {
                            out[e.name] = sink.toByteArray()
                            total += entrySize
                        }
                    }
                    zis.closeEntry()
                }
            }
        } catch (t: Throwable) {
            // Corrupt zip: return what was read (possibly empty).
        }
        return out
    }

    /** Sequential [InputStream] over a [ZipByteSource] (fallback path). */
    private class SourceInputStream(private val source: ZipByteSource) : InputStream() {
        private var pos = 0L
        private val single = ByteArray(1)

        override fun read(): Int {
            val n = read(single, 0, 1)
            return if (n < 0) -1 else single[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            val n = source.readAt(pos, b, off, len)
            if (n > 0) pos += n
            return n
        }
    }

    // ------------------------------------------------- selective reading

    /**
     * On-demand entry access for [parse] / [extractCover] /
     * [extractAuthor], over any [ZipByteSource]. When the archive
     * has a usable ZIP central directory (every well-formed EPUB
     * does), entries are inflated ONLY when actually read — an
     * image-heavy book's 100+ MB of pictures are never inflated or
     * retained at open; the parser asks for container.xml, the OPF,
     * the NCX, the spine documents and the single cover entry,
     * nothing else. Without a usable central directory (truncated /
     * exotic archives) it falls back to the legacy whole-archive
     * [unzip] map (streamed through the source with a bounded
     * window), preserving the old partial-read behaviour for
     * corrupt files.
     */
    internal class EntryReader(private val source: ZipByteSource) {
        private val directory: Map<String, CdEntry>? = readCentralDirectory(source)
        private val legacy: Map<String, ByteArray>? =
            if (directory == null) unzip(SourceInputStream(source)) else null
        private val cache = HashMap<String, ByteArray?>()
        private var retainedBytes = 0L

        /** All entry names in the archive (v1.0.13, for DOCX media). */
        fun names(): Set<String> = legacy?.keys ?: directory?.keys ?: emptySet()

        fun read(name: String): ByteArray? {
            legacy?.let { return it[name] }
            if (cache.containsKey(name)) return cache[name]
            val info = directory?.get(name)
            var data = info?.let { inflateEntry(source, it) }
            if (data != null) {
                if (retainedBytes + data.size > MAX_TOTAL_BYTES) {
                    data = null
                } else {
                    retainedBytes += data.size
                }
            }
            cache[name] = data
            return data
        }

        /**
         * Inflate one entry WITHOUT the parse cache / retention
         * accounting (v1.0.14, image-page serving): page images of
         * an image EPUB are read one at a time as the reader turns,
         * and a long comic must not exhaust [MAX_TOTAL_BYTES] and
         * start failing its later pages.
         */
        fun readDirect(name: String): ByteArray? {
            legacy?.let { return it[name] }
            val info = directory?.get(name) ?: return null
            return inflateEntry(source, info)
        }
    }

    private class CdEntry(
        val method: Int,
        val compressedSize: Long,
        val uncompressedSize: Long,
        val localHeaderOffset: Long,
        val encrypted: Boolean,
    )

    private fun u16(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    private fun u32(b: ByteArray, off: Int): Long =
        u16(b, off).toLong() or (u16(b, off + 2).toLong() shl 16)

    /**
     * Parse the ZIP central directory into name -> entry info, or
     * null when there is none we trust (no EOCD, ZIP64 sentinels,
     * multi-disk, out-of-bounds fields) — the caller then falls back
     * to streaming. Reads only the archive tail (<= 64 KB + 22) and
     * the directory itself: pure offset bookkeeping, no entry data.
     */
    private fun readCentralDirectory(source: ZipByteSource): Map<String, CdEntry>? {
        val size = source.size
        if (size < 22) return null
        // Locate the End Of Central Directory record (signature
        // PK\x05\x06), allowing for a trailing zip comment. It lives
        // in the last 64 KB + 22 bytes at most.
        val tailLen = minOf(size, 22L + 65535L).toInt()
        val tail = source.readRange(size - tailLen, tailLen)
        if (tail.size < 22) return null
        var eocd = -1
        var i = tail.size - 22
        while (i >= 0) {
            if (tail[i] == 0x50.toByte() && tail[i + 1] == 0x4B.toByte() &&
                tail[i + 2] == 0x05.toByte() && tail[i + 3] == 0x06.toByte() &&
                i + 22 + u16(tail, i + 20) == tail.size
            ) {
                eocd = i
                break
            }
            i--
        }
        if (eocd < 0) return null
        if (u16(tail, eocd + 4) != 0 || u16(tail, eocd + 6) != 0) return null // multi-disk
        val count = u16(tail, eocd + 10)
        val cdSize = u32(tail, eocd + 12)
        val cdOffset = u32(tail, eocd + 16)
        if (count == 0xFFFF || cdSize == 0xFFFFFFFFL || cdOffset == 0xFFFFFFFFL) {
            return null // ZIP64: let the streaming path handle it
        }
        if (cdSize > MAX_CD_BYTES || cdOffset + cdSize > size) return null
        val cd = source.readRange(cdOffset, cdSize.toInt())
        if (cd.size.toLong() < cdSize) return null
        val out = LinkedHashMap<String, CdEntry>()
        var p = 0
        val end = cd.size
        while (p + 46 <= end) {
            if (u32(cd, p) != 0x02014b50L) return null
            val flags = u16(cd, p + 8)
            val comp = u32(cd, p + 20)
            val uncomp = u32(cd, p + 24)
            val nameLen = u16(cd, p + 28)
            val extraLen = u16(cd, p + 30)
            val commentLen = u16(cd, p + 32)
            val lho = u32(cd, p + 42)
            if (comp == 0xFFFFFFFFL || uncomp == 0xFFFFFFFFL || lho == 0xFFFFFFFFL) {
                return null // ZIP64 entry: streaming fallback
            }
            if (p + 46 + nameLen > end) return null
            val name = String(cd, p + 46, nameLen, Charsets.UTF_8)
            out[name] = CdEntry(
                method = u16(cd, p + 10),
                compressedSize = comp,
                uncompressedSize = uncomp,
                localHeaderOffset = lho,
                encrypted = flags and 0x1 != 0,
            )
            p += 46 + nameLen + extraLen + commentLen
        }
        return out
    }

    /**
     * Inflate (or copy, for STORED) exactly one entry, located via
     * its local header. The compressed data is pulled from the
     * source in bounded chunks and fed to the inflater — the entry's
     * compressed form is never materialised whole either. Null on
     * anything unexpected — callers treat that as "entry missing",
     * the same as the legacy map.
     */
    private fun inflateEntry(source: ZipByteSource, e: CdEntry): ByteArray? {
        if (e.encrypted) return null
        if (e.uncompressedSize < 0 || e.uncompressedSize > MAX_ENTRY_BYTES) return null
        val lho = e.localHeaderOffset
        if (lho < 0 || lho + 30 > source.size) return null
        val header = source.readRange(lho, 30)
        if (header.size < 30 || u32(header, 0) != 0x04034b50L) return null
        val start = lho + 30 + u16(header, 26) + u16(header, 28)
        val comp = e.compressedSize
        if (comp < 0 || start < 0 || start + comp > source.size) return null
        return try {
            when (e.method) {
                0 -> {
                    val out = ByteArrayOutputStream(
                        minOf(e.uncompressedSize, 1 shl 20).toInt().coerceAtLeast(32)
                    )
                    val buf = ByteArray(64 * 1024)
                    var consumed = 0L
                    while (consumed < comp) {
                        val want = minOf(buf.size.toLong(), comp - consumed).toInt()
                        val n = source.readAt(start + consumed, buf, 0, want)
                        if (n <= 0) return null
                        consumed += n
                        out.write(buf, 0, n)
                        if (out.size() > MAX_ENTRY_BYTES) return null
                    }
                    out.toByteArray()
                }
                8 -> {
                    val inflater = Inflater(true)
                    try {
                        val out = ByteArrayOutputStream(
                            minOf(e.uncompressedSize, 1 shl 20).toInt().coerceAtLeast(32)
                        )
                        val inBuf = ByteArray(64 * 1024)
                        val outBuf = ByteArray(64 * 1024)
                        var consumed = 0L
                        var stalls = 0
                        while (!inflater.finished()) {
                            if (inflater.needsInput()) {
                                if (consumed >= comp) break
                                val want = minOf(inBuf.size.toLong(), comp - consumed).toInt()
                                val n = source.readAt(start + consumed, inBuf, 0, want)
                                if (n <= 0) break
                                consumed += n
                                inflater.setInput(inBuf, 0, n)
                                continue
                            }
                            val n = inflater.inflate(outBuf)
                            if (n > 0) {
                                stalls = 0
                                out.write(outBuf, 0, n)
                                if (out.size() > MAX_ENTRY_BYTES) return null
                            } else if (inflater.needsDictionary()) {
                                break
                            } else if (++stalls > 3) {
                                break
                            }
                        }
                        out.toByteArray()
                    } finally {
                        inflater.end()
                    }
                }
                else -> null
            }
        } catch (t: Throwable) {
            null
        }
    }
}
