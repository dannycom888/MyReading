package com.dannycom888.myreading.model

import java.io.ByteArrayOutputStream
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/** Parsed text-type UMD. */
data class UmdBook(
    val title: String,
    val author: String,
    val chapters: List<Chapter>,
    val fullText: String,
    val coverBytes: ByteArray?,
) {
    override fun equals(other: Any?): Boolean =
        other is UmdBook && title == other.title && fullText == other.fullText

    override fun hashCode(): Int = 31 * title.hashCode() + fullText.hashCode()
}

/** Comic/picture-type UMD — out of scope for this reader. */
class ComicUmdException : Exception("comic UMD not supported")

/**
 * UMD （掌上书院） text-book reader. Two layouts exist in the wild and both
 * are supported:
 *
 * A) "Classic" layout (the one the original version of this parser was
 * written against): the file starts with the ASCII magic "#UMD", followed
 * by blocks of '#' + type + 4-byte LE payload length + payload:
 *   0x01 header (payload[0]: 1 = text, 2 = comic), 0x02 title, 0x03 author,
 *   0x04 cover image, 0x06 chapter table, 0x09 content (a sequence of
 *   4-byte-length-prefixed zlib chunks of UTF-16LE text).
 *
 * B) "Sectioned" layout — what real converters actually write (verified
 * against two real files from the user's library, 《鬼葬》 and
 * 《三少爷的剑》; v1.0.3 failed on these with "这本书打开失败"):
 *   - 4-byte file id (89 9B 9A DE in both samples), then a stream of items.
 *   - Small sections: '#' + type + 00 00 + 1-byte TOTAL length (header
 *     included), then the payload. 0x01 header (payload[0] = book type),
 *     0x02 title, 0x03 author, 0x04 year, 0x05 month, 0x06 day,
 *     0x07 category, 0x08 publisher, 0x09 vendor, 0x0B total inflated
 *     text size in bytes (u32 LE). Title/author are PLAIN UTF-16LE —
 *     despite reports of XOR obfuscation, neither real file uses any.
 *   - Extended sections: '#' + type + 00 01 + 1-byte offset of a '$'
 *     (0x24) sync byte, an id area, '$', the id's last 4 bytes repeated,
 *     then a u32 V where payload length = V - 9 (V counts from the '$').
 *     The id area may carry extra leading bytes (the 0x82 cover section
 *     has one), so all fields anchor on the '$', not the section start:
 *       0x83 chapter OFFSET table — u32 LE inflated-text byte offsets,
 *            one per chapter;
 *       0x84 chapter TITLE table — records of 1-byte byte-length +
 *            UTF-16LE title, one per chapter, zipped with the 0x83
 *            offsets;
 *       0x81 chunk checksum table (one u32 per content chunk) — skipped;
 *       0x82 cover image (payload starts with the image itself; its V
 *            is not a trustworthy length, so the image is delimited by
 *            its own format). Index sections may follow the cover and
 *            are ignored.
 *   - Content chunks: '$' + u32 checksum + u32 span + one zlib stream of
 *     UTF-16LE text (32 KiB inflated per chunk in practice; the last
 *     chunk is zero-padded — the 0x0B total gives the true length).
 *     Small sections (e.g. 0x0A, 0xF1) may be interspersed between
 *     chunks. In the text, U+2029 / U+2028 are paragraph marks.
 *
 * When a sectioned file declares fewer than two chapters, in-text
 * headings are used instead (ChapterSplitter), mirroring the TXT path.
 * No third-party code.
 */
object UmdParser {

    private const val MAX_TOTAL_INFLATED = 128 * 1024 * 1024

    /** Decompression-bomb guard for a single zlib chunk. */
    private const val MAX_CHUNK_INFLATED = 16 * 1024 * 1024

    private const val BLOCK_HEADER = 0x01
    private const val BLOCK_TITLE = 0x02
    private const val BLOCK_AUTHOR = 0x03
    private const val BLOCK_COVER = 0x04
    private const val BLOCK_CHAPTERS = 0x06
    private const val BLOCK_CONTENT = 0x09
    private const val BLOCK_TOTAL_TEXT_BYTES = 0x0B

    private const val EXT_CHUNK_CHECKSUMS = 0x81
    private const val EXT_COVER = 0x82
    private const val EXT_CHAPTER_OFFSETS = 0x83
    private const val EXT_CHAPTER_TITLES = 0x84

    fun parse(data: ByteArray): UmdBook =
        if (isClassic(data)) parseClassic(data) else parseSectioned(data)

    fun extractCover(data: ByteArray): ByteArray? {
        return try {
            if (isClassic(data)) {
                readBlocks(data).byType[BLOCK_COVER]?.firstOrNull()
            } else {
                scanSectioned(data, collectText = false).coverBytes
            }
        } catch (t: Throwable) {
            null
        }
    }

    /** Author only (0x03 section in both layouts) — shelf placeholder path. */
    fun extractAuthor(data: ByteArray): String? {
        return try {
            val author = if (isClassic(data)) {
                readBlocks(data).byType[BLOCK_AUTHOR]?.firstOrNull()?.let { utf16(it) }
            } else {
                scanSectioned(data, collectText = false).author
            }
            author?.trim()?.takeIf { it.isNotEmpty() }
        } catch (t: Throwable) {
            null
        }
    }

    /**
     * Titles of the chapters the file itself declares (sectioned layout:
     * the 0x84 title table; classic layout: none). Diagnostic/test seam.
     */
    fun declaredChapterTitles(data: ByteArray): List<String> {
        if (isClassic(data)) return emptyList()
        return scanSectioned(data, collectText = false).declaredTitles
    }

    private fun isClassic(data: ByteArray): Boolean =
        data.size >= 4 &&
            data[0] == 0x23.toByte() && data[1] == 0x55.toByte() &&
            data[2] == 0x4D.toByte() && data[3] == 0x44.toByte()

    private fun le16(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    private fun le32(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or ((b[off + 3].toInt() and 0xFF) shl 24)

    private fun le32u(b: ByteArray, off: Int): Long =
        (b[off].toLong() and 0xFF) or ((b[off + 1].toLong() and 0xFF) shl 8) or
            ((b[off + 2].toLong() and 0xFF) shl 16) or ((b[off + 3].toLong() and 0xFF) shl 24)

    private fun utf16(payload: ByteArray): String =
        String(payload, Charsets.UTF_16LE).trim().trim('\u0000')

    // ------------------------------------------------------------------
    // Classic layout ("#UMD" magic, u32-length blocks) — unchanged.
    // ------------------------------------------------------------------

    private class Blocks(val byType: Map<Int, List<ByteArray>>)

    private fun readBlocks(data: ByteArray): Blocks {
        require(data.size >= 4) { "file too small" }
        require(
            data[0] == 0x23.toByte() && data[1] == 0x55.toByte() &&
                data[2] == 0x4D.toByte() && data[3] == 0x44.toByte()
        ) { "not a UMD file (no #UMD magic)" }
        val map = HashMap<Int, MutableList<ByteArray>>()
        var p = 4
        while (p + 6 <= data.size && data[p] == 0x23.toByte()) {
            val type = data[p + 1].toInt() and 0xFF
            val len = le32(data, p + 2)
            if (len < 0 || p + 6 + len > data.size) break
            map.getOrPut(type) { ArrayList() }.add(data.copyOfRange(p + 6, p + 6 + len))
            p += 6 + len
        }
        return Blocks(map)
    }

    private fun parseClassic(data: ByteArray): UmdBook {
        val blocks = readBlocks(data)
        val header = blocks.byType[BLOCK_HEADER]?.firstOrNull()
        if (header != null && header.isNotEmpty()) {
            val bookType = header[0].toInt() and 0xFF
            if (bookType == 2) throw ComicUmdException()
        }
        val title = blocks.byType[BLOCK_TITLE]?.firstOrNull()?.let { utf16(it) }.orEmpty()
        val author = blocks.byType[BLOCK_AUTHOR]?.firstOrNull()?.let { utf16(it) }.orEmpty()
        val cover = blocks.byType[BLOCK_COVER]?.firstOrNull()

        // Content: zlib chunks, each prefixed by its compressed length.
        // Total inflated text is capped so a hostile file cannot OOM us.
        val rawOut = ByteArrayOutputStream()
        content@ for (block in blocks.byType[BLOCK_CONTENT].orEmpty()) {
            var p = 0
            while (p + 4 <= block.size) {
                val compLen = le32(block, p)
                p += 4
                if (compLen <= 0 || p + compLen > block.size) break
                rawOut.write(inflate(block, p, compLen))
                if (rawOut.size() > MAX_TOTAL_INFLATED) break@content
                p += compLen
            }
        }
        val rawText = String(rawOut.toByteArray(), Charsets.UTF_16LE)
        val text = cleanText(rawText)

        // Chapter table -> chapters; offsets are char offsets into the
        // (length-preserving) cleaned text.
        var chapters: List<Chapter> = emptyList()
        val tableBlock = blocks.byType[BLOCK_CHAPTERS]?.firstOrNull()
        if (tableBlock != null) {
            val entries = ArrayList<Pair<Int, String>>()
            var p = 0
            while (p + 6 <= tableBlock.size) {
                val offset = le32(tableBlock, p)
                val titleLen = le16(tableBlock, p + 4)
                p += 6
                if (titleLen < 0 || p + titleLen > tableBlock.size) break
                val name = utf16(tableBlock.copyOfRange(p, p + titleLen))
                p += titleLen
                if (name.isNotBlank()) entries.add(offset to name)
            }
            val sorted = entries.sortedBy { it.first }
            val built = ArrayList<Chapter>()
            for (i in sorted.indices) {
                val start = sorted[i].first.coerceIn(0, text.length)
                val end = if (i + 1 < sorted.size) {
                    sorted[i + 1].first.coerceIn(start, text.length)
                } else text.length
                if (end > start) built.add(Chapter(sorted[i].second, start, end))
            }
            chapters = built
        }
        if (chapters.isEmpty()) {
            chapters = ChapterSplitter.split(text, title.ifBlank { "UMD" })
        }
        return UmdBook(title, author, chapters, text, cover)
    }

    /** U+2029/U+2028 paragraph marks become newlines (1:1, offsets stable). */
    fun cleanText(raw: String): String = transformText(raw).trim()

    private fun transformText(raw: String): String {
        // Fast path (v1.0.13 quick win): most book text contains no
        // paragraph marks and no NULs — return it untouched instead
        // of rebuilding it char by char. Output identical either way.
        if (raw.none { it == '\u2029' || it == '\u2028' || it == '\u0000' }) return raw
        val sb = StringBuilder(raw.length)
        for (c in raw) {
            when (c) {
                '\u2029', '\u2028' -> sb.append('\n')
                '\u0000' -> Unit
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }

    private fun inflate(data: ByteArray, offset: Int, length: Int): ByteArray {
        val inflater = Inflater()
        inflater.setInput(data, offset, length)
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        try {
            while (!inflater.finished()) {
                val n = try {
                    inflater.inflate(buf)
                } catch (e: DataFormatException) {
                    break // corrupt chunk: keep what was inflated so far
                }
                if (n == 0) break
                out.write(buf, 0, n)
                if (out.size() > MAX_CHUNK_INFLATED) break
            }
        } finally {
            inflater.end()
        }
        return out.toByteArray()
    }

    // ------------------------------------------------------------------
    // Sectioned layout (4-byte file id, small + extended sections,
    // '$'-framed content chunks) — the layout real converters write.
    // ------------------------------------------------------------------

    private class SectionedScan {
        var bookType: Int = -1
        var title: String = ""
        var author: String = ""
        var totalTextBytes: Long = -1
        val chapterOffsets = ArrayList<Int>() // inflated-text byte offsets
        val declaredTitles = ArrayList<String>()
        var coverBytes: ByteArray? = null
        val textBytes = ByteArrayOutputStream()
        var totalInflated: Long = 0
    }

    private fun scanSectioned(data: ByteArray, collectText: Boolean): SectionedScan {
        require(data.size >= 5) { "file too small" }
        require(data[4] == 0x23.toByte()) {
            "not a sectioned UMD (no section at offset 4)"
        }
        val scan = SectionedScan()
        var pos = 4 // skip the 4-byte file id
        while (pos in 0 until data.size) {
            pos = when (data[pos]) {
                0x24.toByte() -> inflateChunk(data, pos, scan, collectText)
                0x23.toByte() -> readSection(data, pos, scan)
                else -> break
            }
            if (scan.totalInflated > MAX_TOTAL_INFLATED) break
        }
        return scan
    }

    /** Reads one section at [pos]; returns the next item offset or -1 to stop. */
    private fun readSection(data: ByteArray, pos: Int, scan: SectionedScan): Int {
        if (pos + 5 > data.size) return -1
        val type = data[pos + 1].toInt() and 0xFF
        val b2 = data[pos + 2].toInt() and 0xFF
        val b3 = data[pos + 3].toInt() and 0xFF
        if (b2 == 0 && b3 == 0) {
            // Small section: 1-byte total length.
            val len = data[pos + 4].toInt() and 0xFF
            if (len < 5 || pos + len > data.size) return -1
            val payload = data.copyOfRange(pos + 5, pos + len)
            when (type) {
                BLOCK_HEADER ->
                    if (payload.isNotEmpty()) scan.bookType = payload[0].toInt() and 0xFF
                BLOCK_TITLE -> scan.title = utf16(payload)
                BLOCK_AUTHOR -> scan.author = utf16(payload)
                BLOCK_TOTAL_TEXT_BYTES ->
                    if (payload.size >= 4) scan.totalTextBytes = le32u(payload, 0)
                // Year/month/day/category/publisher/vendor: not needed.
            }
            return pos + len
        }
        if (b2 == 0 && b3 == 1) {
            // Extended section: [id bytes] '$' id(4) + V + payload, where
            // the section id is the 4 bytes right before the '$' (the id
            // area may carry extra leading bytes — the 0x82 cover section
            // has one — so anchor everything on the '$', not on the
            // section start). V counts from the '$': payload = V - 9.
            val dollarOff = data[pos + 4].toInt() and 0xFF
            val dollarPos = pos + dollarOff
            if (dollarOff < 9 || dollarPos + 9 > data.size ||
                data[dollarPos] != 0x24.toByte()
            ) return -1
            // The id must repeat verbatim right after the '$'.
            for (k in 0 until 4) {
                if (data[dollarPos - 4 + k] != data[dollarPos + 1 + k]) return -1
            }
            val vPos = dollarPos + 5
            val payloadStart = vPos + 4
            if (type == EXT_COVER) {
                val imgStart = findImageStart(data, payloadStart)
                if (imgStart >= 0) scan.coverBytes = imageBytes(data, imgStart)
                return -1 // cover is the last meaningful section
            }
            val v = le32u(data, vPos)
            val payloadLen = v - 9
            if (payloadLen < 0 || payloadStart + payloadLen > data.size) return -1
            val payloadEnd = (payloadStart + payloadLen).toInt()
            when (type) {
                EXT_CHAPTER_OFFSETS -> {
                    var p = payloadStart
                    while (p + 4 <= payloadEnd) {
                        val off = le32u(data, p)
                        scan.chapterOffsets.add(
                            off.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
                        )
                        p += 4
                    }
                }
                EXT_CHAPTER_TITLES -> {
                    var p = payloadStart
                    while (p < payloadEnd) {
                        val tl = data[p].toInt() and 0xFF
                        p++
                        if (p + tl > payloadEnd) break
                        val name = utf16(data.copyOfRange(p, p + tl))
                        if (name.isNotBlank()) scan.declaredTitles.add(name)
                        p += tl
                    }
                }
                // EXT_CHUNK_CHECKSUMS and anything else: skipped by length.
            }
            return payloadEnd
        }
        return -1
    }

    /**
     * Inflates one '$'-framed content chunk at [dollarPos]; returns the
     * next item offset or -1 to stop. A corrupt chunk is skipped via its
     * span field when it points at a plausible next item.
     */
    private fun inflateChunk(
        data: ByteArray,
        dollarPos: Int,
        scan: SectionedScan,
        collectText: Boolean,
    ): Int {
        if (dollarPos + 9 > data.size) return -1
        val span = le32u(data, dollarPos + 5)
        val inflater = Inflater()
        val chunkOut = ByteArrayOutputStream()
        var consumed = 0
        var ok = false
        try {
            inflater.setInput(data, dollarPos + 9, data.size - (dollarPos + 9))
            val buf = ByteArray(8192)
            while (!inflater.finished()) {
                val n = inflater.inflate(buf)
                if (n == 0) break
                chunkOut.write(buf, 0, n)
                if (chunkOut.size() > MAX_CHUNK_INFLATED) break
                if (scan.totalInflated + chunkOut.size() > MAX_TOTAL_INFLATED) break
            }
            consumed = inflater.totalIn
            ok = inflater.finished() && consumed > 0 &&
                chunkOut.size() <= MAX_CHUNK_INFLATED
        } catch (e: DataFormatException) {
            ok = false
        } finally {
            inflater.end()
        }
        if (ok) {
            if (collectText) scan.textBytes.write(chunkOut.toByteArray())
            scan.totalInflated += chunkOut.size()
            return dollarPos + 9 + consumed
        }
        // Resync: the span field is the distance from this '$' header to
        // the next item (header of the next chunk or a section).
        val next = dollarPos.toLong() + span
        if (span > 9 && next > dollarPos + 9 && next < data.size &&
            (data[next.toInt()] == 0x23.toByte() || data[next.toInt()] == 0x24.toByte())
        ) {
            return next.toInt()
        }
        return -1
    }

    private fun parseSectioned(data: ByteArray): UmdBook {
        val scan = scanSectioned(data, collectText = true)
        if (scan.bookType == 2) throw ComicUmdException()
        var raw = scan.textBytes.toByteArray()
        val declaredTotal = scan.totalTextBytes
        if (declaredTotal in 1..raw.size.toLong()) {
            raw = raw.copyOf(declaredTotal.toInt())
        }
        require(raw.isNotEmpty()) { "UMD contains no text" }
        val rawText = String(raw, Charsets.UTF_16LE)

        // Transform the text (paragraph marks -> newlines, drop NULs)
        // while recording where each raw char lands in the cleaned text,
        // so declared chapter byte offsets stay exact.
        // Fast path (v1.0.13): when nothing needs transforming the map
        // is the identity and the text is the raw string — skip the
        // char-by-char rebuild (it was ~half of UMD parse time).
        val needsTransform = rawText.any { it == '\u2029' || it == '\u2028' || it == '\u0000' }
        val indexMap: IntArray
        val untrimmed: String
        if (!needsTransform) {
            indexMap = IntArray(rawText.length + 1) { it }
            untrimmed = rawText
        } else {
            indexMap = IntArray(rawText.length + 1)
            val sb = StringBuilder(rawText.length)
            var ci = 0
            for (i in rawText.indices) {
                indexMap[i] = ci
                when (val c = rawText[i]) {
                    '\u2029', '\u2028' -> { sb.append('\n'); ci++ }
                    '\u0000' -> Unit
                    else -> { sb.append(c); ci++ }
                }
            }
            indexMap[rawText.length] = ci
            untrimmed = sb.toString()
        }
        val text = untrimmed.trim()
        require(text.isNotEmpty()) { "UMD contains no readable text" }
        val leadingTrim = untrimmed.length - untrimmed.trimStart().length

        val declared = buildDeclaredChapters(scan, indexMap, leadingTrim, text.length)
        val chapters = if (declared.size >= 2) {
            declared
        } else {
            val split = ChapterSplitter.split(text, scan.title.ifBlank { "UMD" })
            if (split.size >= 2) split else declared.ifEmpty { split }
        }
        return UmdBook(scan.title, scan.author, chapters, text, scan.coverBytes)
    }

    /** Zips the 0x83 offset table with the 0x84 title table. */
    private fun buildDeclaredChapters(
        scan: SectionedScan,
        indexMap: IntArray,
        leadingTrim: Int,
        textLength: Int,
    ): List<Chapter> {
        val n = minOf(scan.chapterOffsets.size, scan.declaredTitles.size)
        if (n == 0) return emptyList()
        val points = ArrayList<Pair<String, Int>>(n)
        for (i in 0 until n) {
            val rawChar = (scan.chapterOffsets[i] / 2).coerceIn(0, indexMap.size - 1)
            val start = (indexMap[rawChar] - leadingTrim).coerceIn(0, textLength)
            points.add(scan.declaredTitles[i] to start)
        }
        val sorted = points.sortedBy { it.second }
        val out = ArrayList<Chapter>()
        for (i in sorted.indices) {
            val end = if (i + 1 < sorted.size) sorted[i + 1].second else textLength
            if (end > sorted[i].second) {
                out.add(Chapter(sorted[i].first, sorted[i].second, end))
            }
        }
        return out
    }

    // ---- cover image delimiting (the 0x82 length word is unreliable) ----

    private fun findImageStart(data: ByteArray, from: Int): Int {
        val limit = minOf(from + 16, data.size - 4)
        var i = from
        while (i < limit) {
            if (isGifAt(data, i) || isPngAt(data, i) || isJpegAt(data, i)) return i
            i++
        }
        return -1
    }

    private fun isGifAt(data: ByteArray, i: Int): Boolean =
        i + 6 <= data.size && data[i] == 0x47.toByte() && data[i + 1] == 0x49.toByte() &&
            data[i + 2] == 0x46.toByte() && data[i + 3] == 0x38.toByte()

    private fun isPngAt(data: ByteArray, i: Int): Boolean =
        i + 4 <= data.size && data[i] == 0x89.toByte() && data[i + 1] == 0x50.toByte() &&
            data[i + 2] == 0x4E.toByte() && data[i + 3] == 0x47.toByte()

    private fun isJpegAt(data: ByteArray, i: Int): Boolean =
        i + 3 <= data.size && data[i] == 0xFF.toByte() && data[i + 1] == 0xD8.toByte() &&
            data[i + 2] == 0xFF.toByte()

    /** Returns the image bytes starting at [start], trimmed to the
     *  image's own end for GIF/PNG; anything unparseable runs to EOF
     *  (bitmap decoders stop at the image end anyway). */
    private fun imageBytes(data: ByteArray, start: Int): ByteArray {
        if (isGifAt(data, start)) {
            return data.copyOfRange(start, gifEnd(data, start))
        }
        if (isPngAt(data, start)) {
            val iend = indexOfBytes(data, PNG_IEND, start + 8)
            val end = if (iend >= 0) minOf(iend + PNG_IEND.size, data.size) else data.size
            return data.copyOfRange(start, end)
        }
        return data.copyOfRange(start, data.size)
    }

    private val PNG_IEND = byteArrayOf(0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(), 0x42, 0x60, 0x82.toByte())

    private fun indexOfBytes(data: ByteArray, needle: ByteArray, from: Int): Int {
        var i = from
        val last = data.size - needle.size
        while (i <= last) {
            var j = 0
            while (j < needle.size && data[i + j] == needle[j]) j++
            if (j == needle.size) return i
            i++
        }
        return -1
    }

    /** Offset just past the GIF trailer byte, or EOF if unparseable. */
    private fun gifEnd(data: ByteArray, start: Int): Int {
        var p = start + 6 // "GIF89a"
        if (p + 7 > data.size) return data.size
        val packed = data[p + 4].toInt() and 0xFF
        p += 7 // logical screen descriptor
        if (packed and 0x80 != 0) p += 3 * (1 shl ((packed and 0x07) + 1))
        while (p < data.size) {
            when (data[p].toInt() and 0xFF) {
                0x3B -> return p + 1 // trailer
                0x21 -> { // extension: introducer + label, then sub-blocks
                    p = skipGifSubBlocks(data, p + 2)
                    if (p < 0) return data.size
                }
                0x2C -> { // image descriptor (9 bytes follow the separator)
                    if (p + 10 > data.size) return data.size
                    val ip = data[p + 9].toInt() and 0xFF
                    p += 10
                    if (ip and 0x80 != 0) p += 3 * (1 shl ((ip and 0x07) + 1))
                    p += 1 // LZW minimum code size
                    p = skipGifSubBlocks(data, p)
                    if (p < 0) return data.size
                }
                else -> return data.size
            }
        }
        return data.size
    }

    /** Skips a GIF data sub-block series; returns the offset just past
     *  the zero terminator, or -1 on truncation. */
    private fun skipGifSubBlocks(data: ByteArray, start: Int): Int {
        var p = start
        while (p < data.size) {
            val n = data[p].toInt() and 0xFF
            p++
            if (n == 0) return p
            p += n
        }
        return -1
    }
}
