package com.dannycom888.myreading.model

import java.io.ByteArrayOutputStream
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
 * Self-contained UMD （掌上书院） text-book reader, following the block
 * layout used by open-source UMD readers:
 *
 *   magic "#UMD", then typed blocks: '#' (0x23), 1-byte type,
 *   4-byte little-endian payload length, payload.
 *     0x01 header — payload[0]: 1 = text book, 2 = comic book
 *     0x02 title (UTF-16LE), 0x03 author (UTF-16LE)
 *     0x04 cover image (JPEG/PNG bytes)
 *     0x06 chapter table — entries of { char offset (4 LE),
 *          title byte length (2 LE), title (UTF-16LE) }
 *     0x09 content — sequence of { compressed length (4 LE),
 *          zlib chunk }; concatenated output is UTF-16LE text where
 *          U+2029 / U+2028 are paragraph marks.
 *
 * Unknown blocks are skipped by length. No third-party code.
 */
object UmdParser {

    private const val MAX_TOTAL_INFLATED = 128 * 1024 * 1024

    private const val BLOCK_HEADER = 0x01
    private const val BLOCK_TITLE = 0x02
    private const val BLOCK_AUTHOR = 0x03
    private const val BLOCK_COVER = 0x04
    private const val BLOCK_CHAPTERS = 0x06
    private const val BLOCK_CONTENT = 0x09

    private fun le16(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    private fun le32(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or ((b[off + 3].toInt() and 0xFF) shl 24)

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

    private fun utf16(payload: ByteArray): String =
        String(payload, Charsets.UTF_16LE).trim().trim('\u0000')

    fun parse(data: ByteArray): UmdBook {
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
    fun cleanText(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (c in raw) {
            when (c) {
                '\u2029', '\u2028' -> sb.append('\n')
                '\u0000' -> Unit
                else -> sb.append(c)
            }
        }
        return sb.toString().trim()
    }

    fun extractCover(data: ByteArray): ByteArray? {
        return try {
            readBlocks(data).byType[BLOCK_COVER]?.firstOrNull()
        } catch (t: Throwable) {
            null
        }
    }

    /** Decompression-bomb guard for a single zlib chunk. */
    private const val MAX_CHUNK_INFLATED = 16 * 1024 * 1024

    private fun inflate(data: ByteArray, offset: Int, length: Int): ByteArray {
        val inflater = Inflater()
        inflater.setInput(data, offset, length)
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        try {
            while (!inflater.finished()) {
                val n = try {
                    inflater.inflate(buf)
                } catch (e: java.util.zip.DataFormatException) {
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
}
