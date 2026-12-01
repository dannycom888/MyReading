package com.dannycom888.myreading.model

import java.io.IOException

/** One BUKA member: bytes live at [offset]..[offset]+[size] in the file. */
data class BukaPage(val offset: Long, val size: Int)

data class BukaBook(
    val title: String,
    /** The header's cover thumbnail ("logo" member), when present. */
    val cover: BukaPage?,
    val pages: List<BukaPage>
)

/**
 * BUKA comic container (v1.0.13), layout pinned byte-by-byte
 * against a real file (《抓狂一族（爱生事家庭）》, 57,883,950 bytes):
 *
 *  - 0: `"buka2"` magic (8-byte field), u32 LE @8 = 1,
 *    u32 LE @12 = server book id, u16s @16/@18;
 *  - 20: book title, NUL-terminated UTF-8;
 *  - 54: u32 LE = length of the whole directory block INCLUDING
 *    this field — member data starts at 54 + value;
 *  - 58…: directory records, each `[u32 LE data offset]
 *    [u32 LE data size][NUL-terminated UTF-8 name]`, running until
 *    the data start. Members in the sample: `index2.dat`
 *    (encoded blob), `c0001.jpg`…`c0208.jpg` (the pages),
 *    `chaporder.dat` (metadata JSON), `logo` (a 120×160 cover
 *    thumbnail JPEG).
 *
 * Pages are the image-named members in directory order — 208 in
 * the sample. (A raw FFD8 signature count finds 209 JPEGs because
 * the `logo` thumbnail is also a JPEG; it is the cover, not a
 * page.) Pages are validated by magic bytes; if the directory does
 * not parse or validates under 95%, the parser falls back to a
 * raw FFD8..FFD9 scan index (in the fallback the thumbnail becomes
 * a page too — acceptable degradation, never hit on the sample).
 * All reads go through [ZipByteSource.readRange]: the 58 MB file is
 * never loaded whole, and pages are served lazily by offset/size.
 *
 * v1.0.15 (open speed): directory offsets/sizes are read UNSIGNED
 * (Long) — a member past 2 GiB used to sign-extend negative and
 * reject the whole indexed parse into the full-file scan. And the
 * signature validation samples large books (first page, every
 * 16th, last page — ~15 reads instead of one per page, the 95%
 * rule applied to the sample) because each positional read is a
 * documents-provider round trip on device. Small books are still
 * validated exhaustively. The resulting page table is identical
 * either way; consumers persist it (data/ImagePageCache) so the
 * parse — sampled or scan — runs once per book version.
 */
object BukaParser {

    private const val MAGIC = "buka2"
    private const val TITLE_OFFSET = 20
    private const val DIRLEN_OFFSET = 54
    private const val FIRST_RECORD_OFFSET = 58
    private const val MAX_DIR_BYTES = 64L * 1024 * 1024

    fun parse(source: ZipByteSource): BukaBook {
        parseIndexed(source)?.let { return it }
        val pages = scanJpegs(source)
        if (pages.isEmpty()) throw IOException("无法读取这本 BUKA 漫画")
        return BukaBook(title = "", cover = null, pages = pages)
    }

    private fun parseIndexed(source: ZipByteSource): BukaBook? {
        return try {
            val head = source.readRange(0, 64)
            if (head.size < FIRST_RECORD_OFFSET) return null
            if (String(head, 0, 5, Charsets.US_ASCII) != MAGIC) return null
            val titleBytes = readUntilNul(source, TITLE_OFFSET, 512)
            val title = titleBytes?.toString(Charsets.UTF_8)?.trim().orEmpty()
            val dirLen = u32leUnsigned(head, DIRLEN_OFFSET)
            val dataStart = DIRLEN_OFFSET + dirLen
            if (dirLen < 8 || dataStart > MAX_DIR_BYTES || dataStart > source.size) return null
            val dir = source.readRange(FIRST_RECORD_OFFSET.toLong(), (dataStart - FIRST_RECORD_OFFSET).toInt())
            val records = ArrayList<Triple<String, Long, Int>>()
            var p = 0
            while (p + 8 <= dir.size) {
                // Unsigned reads: a member at offset ≥ 2 GiB must
                // not sign-extend into a negative offset (that used
                // to reject the whole parse into the scan fallback).
                val offset = u32leUnsigned(dir, p)
                val size = u32leUnsigned(dir, p + 4)
                var nameEnd = p + 8
                while (nameEnd < dir.size && dir[nameEnd] != 0.toByte()) nameEnd++
                if (nameEnd >= dir.size) return null
                val name = String(dir, p + 8, nameEnd - (p + 8), Charsets.UTF_8)
                if (name.isEmpty() || !name.all { it.code in 0x20..0x7E || it.code > 0x7F }) return null
                // A member larger than Int.MAX_VALUE cannot be
                // served as one page byte array; treat as corrupt.
                if (size > Int.MAX_VALUE || offset + size > source.size) return null
                records.add(Triple(name, offset, size.toInt()))
                p = nameEnd + 1
            }
            if (records.isEmpty()) return null
            val pages = records
                .filter { ImageBooks.isImageFile(it.first) }
                .map { BukaPage(it.second, it.third) }
            if (pages.isEmpty()) return null
            // Validate: at least 95% of the checked page members
            // must start with a real image signature. Large books
            // are checked on a stride sample (v1.0.15) — one 12-byte
            // read per page was ~200 provider round trips on device.
            val sample = validationSample(pages.size)
            var valid = 0
            for (idx in sample) {
                val sig = source.readRange(pages[idx].offset, 12)
                if (isImageStart(sig)) valid++
            }
            if (valid * 20 < sample.size * 19) return null
            val cover = records.firstOrNull { it.first == "logo" }
                ?.let { BukaPage(it.second, it.third) }
            BukaBook(title = title, cover = cover, pages = pages)
        } catch (t: Throwable) {
            null
        }
    }

    fun pageBytes(source: ZipByteSource, page: BukaPage): ByteArray =
        source.readRange(page.offset, page.size)

    /** Raw JPEG scan fallback: FFD8 … FFD9 spans, in file order. */
    private fun scanJpegs(source: ZipByteSource): List<BukaPage> {
        val pages = ArrayList<BukaPage>()
        val chunk = 1 shl 20
        var pos = 0L
        var start = -1L
        var prev: ByteArray = ByteArray(0)
        while (pos < source.size) {
            val want = minOf(chunk.toLong(), source.size - pos).toInt()
            val buf = source.readRange(pos, want)
            if (buf.isEmpty()) break
            // Search in prev-tail + buf so markers split across
            // chunks are still found.
            val hay = if (prev.isEmpty()) buf else prev + buf
            val base = pos - prev.size
            var i = 0
            while (i + 1 < hay.size) {
                val isStart = hay[i] == 0xFF.toByte() && hay[i + 1] == 0xD8.toByte()
                val isEnd = hay[i] == 0xFF.toByte() && hay[i + 1] == 0xD9.toByte()
                if (isStart && start < 0) {
                    start = base + i
                } else if (isEnd && start >= 0) {
                    val end = base + i + 2
                    if (end - start >= 1024) pages.add(BukaPage(start, (end - start).toInt()))
                    start = -1
                }
                i++
            }
            prev = if (buf.size >= 1) byteArrayOf(buf[buf.size - 1]) else ByteArray(0)
            pos += buf.size
        }
        return pages
    }

    /** JPEG / PNG / GIF / WEBP magic at the start of [b]. */
    private fun isImageStart(b: ByteArray): Boolean {
        if (b.size >= 3 &&
            b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() && b[2] == 0xFF.toByte()
        ) return true
        if (b.size >= 4 &&
            b[0] == 0x89.toByte() && b[1] == 0x50.toByte() &&
            b[2] == 0x4E.toByte() && b[3] == 0x47.toByte()
        ) return true
        if (b.size >= 4 &&
            b[0] == 0x47.toByte() && b[1] == 0x49.toByte() &&
            b[2] == 0x46.toByte() && b[3] == 0x38.toByte()
        ) return true
        if (b.size >= 12 &&
            b[0] == 0x52.toByte() && b[1] == 0x49.toByte() &&
            b[2] == 0x46.toByte() && b[3] == 0x46.toByte() &&
            b[8] == 0x57.toByte() && b[9] == 0x45.toByte() &&
            b[10] == 0x42.toByte() && b[11] == 0x50.toByte()
        ) return true
        return false
    }

    private fun readUntilNul(source: ZipByteSource, offset: Int, max: Int): ByteArray? {
        val buf = source.readRange(offset.toLong(), max)
        val end = buf.indexOf(0)
        if (end < 0) return null
        return buf.copyOf(end)
    }

    private fun u32le(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)

    /** [u32le] widened UNSIGNED: values ≥ 2^31 stay positive. */
    private fun u32leUnsigned(b: ByteArray, off: Int): Long =
        u32le(b, off).toLong() and 0xFFFFFFFFL

    /** Books with at most this many pages are validated exhaustively. */
    private const val VALIDATE_ALL_LIMIT = 20

    /** Stride of the large-book validation sample. */
    private const val VALIDATE_STRIDE = 16

    /**
     * Page indices whose signatures [parseIndexed] validates: every
     * page for small books; for large ones the first page, every
     * [VALIDATE_STRIDE]-th page and the last page (≈ count/16 + 2
     * reads). The 95% rule is applied to this sample.
     */
    internal fun validationSample(count: Int): List<Int> {
        if (count <= 0) return emptyList()
        if (count <= VALIDATE_ALL_LIMIT) return (0 until count).toList()
        val out = sortedSetOf(0, count - 1)
        var i = VALIDATE_STRIDE
        while (i < count - 1) {
            out.add(i)
            i += VALIDATE_STRIDE
        }
        return out.toList()
    }
}
