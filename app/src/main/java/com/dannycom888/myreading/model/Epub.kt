package com.dannycom888.myreading.model

import java.io.ByteArrayInputStream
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
 * Minimal EPUB reader built only on java.util.zip + regex XML extraction,
 * so the exact same code runs in JVM unit tests and on Android.
 * container.xml -> OPF (manifest / spine / metadata) -> spine XHTML in
 * order; NCX (or nav) titles name the chapters when available.
 */
object EpubParser {

    fun parse(epubBytes: ByteArray): EpubBook {
        val entries = unzip(epubBytes)
        val container = entries["META-INF/container.xml"]?.let { String(it, Charsets.UTF_8) }
            ?: throw IllegalArgumentException("not an epub: no container.xml")
        val opfPath = Regex("""<rootfile[^>]*full-path="([^"]+)"""").find(container)?.groupValues?.get(1)
            ?: throw IllegalArgumentException("not an epub: no rootfile")
        val opfDir = opfPath.substringBeforeLast('/', "")
        val opf = String(entries[opfPath] ?: throw IllegalArgumentException("opf missing"), Charsets.UTF_8)

        val title = tagText(opf, "dc:title").ifBlank { "EPUB" }
        val author = tagText(opf, "dc:creator")

        // manifest: id -> href
        val manifest = HashMap<String, String>()
        for (m in Regex("""<item\s+[^>]*>""").findAll(opf)) {
            val tag = m.value
            val id = attrVal(tag, "id") ?: continue
            val href = attrVal(tag, "href") ?: continue
            manifest[id] = href
        }
        // spine: ordered itemrefs
        val spineIds = Regex("""<itemref\s+[^>]*idref="([^"]+)"""").findAll(opf)
            .map { it.groupValues[1] }.toList()

        // NCX chapter titles keyed by content src (without fragment).
        val ncxTitles = HashMap<String, String>()
        val ncxHref = manifest.entries.firstOrNull { it.value.endsWith(".ncx") }?.value
        if (ncxHref != null) {
            val ncxBytes = entries[join(opfDir, ncxHref)]
            if (ncxBytes != null) {
                val ncx = String(ncxBytes, Charsets.UTF_8)
                for (m in Regex("""<navPoint[^>]*>(.*?)</navPoint>""", RegexOption.DOT_MATCHES_ALL).findAll(ncx)) {
                    val block = m.groupValues[1]
                    val label = Regex("""<text>(.*?)</text>""", RegexOption.DOT_MATCHES_ALL)
                        .find(block)?.groupValues?.get(1)?.let { stripTags(it).trim() }
                    val src = Regex("""<content[^>]*src="([^"]+)"""").find(block)?.groupValues?.get(1)
                    if (!label.isNullOrBlank() && src != null) {
                        ncxTitles[src.substringBefore('#')] = label
                    }
                }
            }
        }

        // Cover: meta name="cover" content=id, or guide reference type=cover.
        var coverBytes: ByteArray? = null
        val coverId = Regex("""<meta[^>]*name="cover"[^>]*content="([^"]+)"""").find(opf)?.groupValues?.get(1)
            ?: Regex("""<meta[^>]*content="([^"]+)"[^>]*name="cover"""").find(opf)?.groupValues?.get(1)
        val coverHref = coverId?.let { manifest[it] }
            ?: Regex("""<reference[^>]*type="cover"[^>]*href="([^"]+)"""").find(opf)?.groupValues?.get(1)
            ?: manifest.entries.firstOrNull {
                it.value.lowercase().let { h -> h.contains("cover") && (h.endsWith(".jpg") || h.endsWith(".jpeg") || h.endsWith(".png")) }
            }?.value
        if (coverHref != null) {
            coverBytes = entries[join(opfDir, coverHref.substringBefore('#'))]
        }

        // Chapters from spine order.
        val sb = StringBuilder()
        val chapters = ArrayList<Chapter>()
        var chapterNo = 0
        for (id in spineIds) {
            val href = manifest[id] ?: continue
            val raw = entries[join(opfDir, href)] ?: continue
            val text = htmlToText(String(raw, Charsets.UTF_8)).trim()
            if (text.isBlank()) continue
            chapterNo++
            val start = sb.length
            if (start > 0) sb.append("\n\n")
            val realStart = sb.length
            sb.append(text)
            val name = ncxTitles[href] ?: ncxTitles[href.substringAfterLast('/')]
                ?: defaultChapterName(text, chapterNo)
            chapters.add(Chapter(name, realStart, sb.length))
        }
        if (chapters.isEmpty()) throw IllegalArgumentException("epub has no readable text")
        return EpubBook(title, author, chapters, sb.toString(), coverBytes)
    }

    /** Author only (OPF dc:creator) — cheap path for the shelf placeholder. */
    fun extractAuthor(epubBytes: ByteArray): String? {
        return try {
            val entries = unzip(epubBytes)
            val container = entries["META-INF/container.xml"]
                ?.let { String(it, Charsets.UTF_8) } ?: return null
            val opfPath = Regex("""<rootfile[^>]*full-path="([^"]+)"""")
                .find(container)?.groupValues?.get(1) ?: return null
            val opf = String(entries[opfPath] ?: return null, Charsets.UTF_8)
            tagText(opf, "dc:creator").trim().takeIf { it.isNotEmpty() }
        } catch (t: Throwable) {
            null
        }
    }

    /** Cover image bytes only — cheap path used by the shelf (no text parse). */
    fun extractCover(epubBytes: ByteArray): ByteArray? {
        return try {
            extractCoverOrNull(epubBytes)
        } catch (t: Throwable) {
            null
        }
    }

    private fun extractCoverOrNull(epubBytes: ByteArray): ByteArray? {
        val entries = unzip(epubBytes)
        val container = entries["META-INF/container.xml"]?.let { String(it, Charsets.UTF_8) } ?: return null
        val opfPath = Regex("""<rootfile[^>]*full-path="([^"]+)"""").find(container)?.groupValues?.get(1) ?: return null
        val opfDir = opfPath.substringBeforeLast('/', "")
        val opf = String(entries[opfPath] ?: return null, Charsets.UTF_8)
        val manifest = HashMap<String, String>()
        for (m in Regex("""<item\s+[^>]*>""").findAll(opf)) {
            val id = attrVal(m.value, "id") ?: continue
            val href = attrVal(m.value, "href") ?: continue
            manifest[id] = href
        }
        val coverId = Regex("""<meta[^>]*name="cover"[^>]*content="([^"]+)"""").find(opf)?.groupValues?.get(1)
            ?: Regex("""<meta[^>]*content="([^"]+)"[^>]*name="cover"""").find(opf)?.groupValues?.get(1)
        val coverHref = coverId?.let { manifest[it] }
            ?: Regex("""<reference[^>]*type="cover"[^>]*href="([^"]+)"""").find(opf)?.groupValues?.get(1)
            ?: manifest.entries.firstOrNull {
                it.value.lowercase().let { h -> h.contains("cover") && (h.endsWith(".jpg") || h.endsWith(".jpeg") || h.endsWith(".png")) }
            }?.value
        return coverHref?.let { entries[join(opfDir, it.substringBefore('#'))] }
    }

    private fun defaultChapterName(text: String, no: Int): String {
        val firstLine = text.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        return if (firstLine.length in 1..40 && ChapterSplitter.isHeading(firstLine)) firstLine
        else "第${no}章"
    }

    fun htmlToText(html: String): String {
        var s = html
        s = Regex("""<script.*?</script>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)).replace(s, "")
        s = Regex("""<style.*?</style>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)).replace(s, "")
        s = Regex("""<(br|/p|/div|/h[1-6]|/li|/tr)[^>]*>""", RegexOption.IGNORE_CASE).replace(s, "\n")
        s = Regex("""<[^>]+>""").replace(s, "")
        s = unescape(s)
        s = s.replace(Regex("""[ \t\x0B\f]+"""), " ")
        s = s.replace(Regex("""\n[ ]+"""), "\n")
        s = s.replace(Regex("""(\n\s*){3,}"""), "\n\n")
        return s
    }

    fun stripTags(s: String): String = unescape(Regex("""<[^>]+>""").replace(s, ""))

    fun unescape(s: String): String = s
        .replace("&nbsp;", " ").replace("&#160;", " ")
        .replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&apos;", "'")
        .replace(Regex("""&#(\d+);""")) { it.groupValues[1].toInt().toChar().toString() }
        .replace("&amp;", "&")

    private fun tagText(xml: String, tag: String): String =
        Regex("""<$tag[^>]*>(.*?)</$tag>""", RegexOption.DOT_MATCHES_ALL).find(xml)
            ?.groupValues?.get(1)?.let { stripTags(it).trim() } ?: ""

    private fun attrVal(tag: String, name: String): String? =
        Regex("""$name="([^"]+)"""").find(tag)?.groupValues?.get(1)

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

    /** Per-entry and total caps: a zip bomb must not OOM the shelf. */
    private const val MAX_ENTRY_BYTES = 64 * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 256 * 1024 * 1024

    /**
     * Unzip with size caps. A corrupt/truncated stream yields the
     * entries read so far instead of throwing — callers treat a
     * missing container/OPF as "not a readable epub".
     */
    fun unzip(bytes: ByteArray): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        var total = 0L
        try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val e = zis.nextEntry ?: break
                    if (!e.isDirectory) {
                        val sink = java.io.ByteArrayOutputStream()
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
}
