package com.dannycom888.myreading.model

import java.io.ByteArrayOutputStream
import java.nio.charset.Charset

/** Parsed MOBI: plain text (HTML stripped) ready for the TXT pipeline. */
data class MobiBook(
    val title: String,
    val author: String,
    val fullText: String,
    val coverBytes: ByteArray?,
) {
    override fun equals(other: Any?): Boolean =
        other is MobiBook && title == other.title && fullText == other.fullText

    override fun hashCode(): Int = 31 * title.hashCode() + fullText.hashCode()
}

/** The book is DRM-encrypted; the app never attempts circumvention. */
class MobiDrmException : Exception("DRM-protected MOBI")

/**
 * Self-contained MOBI reader: PalmDB record list -> record 0 PalmDOC
 * header (compression / encryption / text length / record count) ->
 * MOBI header (encoding, full name) -> EXTH (author, updated title).
 * Text records are uncompressed or PalmDOC-LZ77 compressed. HTML is
 * stripped with the same converter as EPUB. No third-party code.
 */
object MobiParser {

    // Bounds-checked readers: a truncated/corrupt file must fail with a
    // controlled IllegalArgumentException, never an index accident.
    private fun u16(b: ByteArray, off: Int): Int {
        require(off >= 0 && off + 2 <= b.size) { "u16 out of range" }
        return ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)
    }

    private fun u32(b: ByteArray, off: Int): Long {
        require(off >= 0 && off + 4 <= b.size) { "u32 out of range" }
        return ((b[off].toLong() and 0xFF) shl 24) or ((b[off + 1].toLong() and 0xFF) shl 16) or
            ((b[off + 2].toLong() and 0xFF) shl 8) or (b[off + 3].toLong() and 0xFF)
    }

    class PalmDb(val data: ByteArray, val recordOffsets: List<Int>) {
        /** Total: out-of-range records read as empty, never throw. */
        fun record(i: Int): ByteArray {
            if (i !in recordOffsets.indices) return ByteArray(0)
            val start = recordOffsets[i]
            if (start < 0 || start >= data.size) return ByteArray(0)
            val end = if (i + 1 < recordOffsets.size) recordOffsets[i + 1] else data.size
            return data.copyOfRange(start, end.coerceIn(start, data.size))
        }

        /**
         * The first [len] bytes of record [i] (fewer at EOF), for
         * signature checks that must not copy a whole record — a
         * comic MOBI holds hundreds of MB-sized JPEG records.
         * Total: out-of-range records read as empty, never throw.
         */
        fun recordHead(i: Int, len: Int): ByteArray {
            if (i !in recordOffsets.indices) return ByteArray(0)
            val start = recordOffsets[i]
            if (start < 0 || start >= data.size) return ByteArray(0)
            val end = if (i + 1 < recordOffsets.size) recordOffsets[i + 1] else data.size
            val recEnd = end.coerceIn(start, data.size)
            return data.copyOfRange(start, minOf(recEnd, start + len))
        }
    }

    /** PalmDB record table over [data] (also used by the image reader). */
    fun palmDb(data: ByteArray): PalmDb {
        require(data.size >= 78) { "file too small for PalmDB" }
        val count = u16(data, 76)
        val offsets = ArrayList<Int>(count)
        var p = 78
        repeat(count) {
            require(p + 4 <= data.size) { "record table truncated" }
            offsets.add(u32(data, p).toInt())
            p += 8
        }
        return PalmDb(data, offsets)
    }

    /** PalmDOC LZ77 decompression (also used directly by unit tests). */
    fun decompressPalmdoc(data: ByteArray): ByteArray {
        // Output cap: a PalmDOC token stream expands at most ~5.2×, so
        // 16× headroom can never truncate a real record — but a corrupt
        // stream can no longer allocate without bound.
        val cap = maxOf(1 shl 20, data.size * 16)
        var buf = ByteArray(maxOf(64, data.size * 2))
        var size = 0
        fun push(b: Int) {
            if (size >= cap) return
            if (size >= buf.size) buf = buf.copyOf(minOf(buf.size * 2, cap))
            buf[size++] = b.toByte()
        }
        var i = 0
        while (i < data.size) {
            val c = data[i].toInt() and 0xFF
            i++
            when {
                c in 1..8 -> {
                    var k = 0
                    while (k < c && i < data.size) {
                        push(data[i].toInt() and 0xFF); i++; k++
                    }
                }
                c < 0x80 -> push(c)
                c >= 0xC0 -> {
                    push(' '.code)
                    push(c xor 0x80)
                }
                else -> {
                    if (i >= data.size) break
                    val pair = (c shl 8) or (data[i].toInt() and 0xFF)
                    i++
                    val distance = (pair shr 3) and 0x7FF
                    val length = (pair and 0x7) + 3
                    if (distance == 0 || distance > size) break
                    var from = size - distance
                    var n = 0
                    while (n < length && from < size) {
                        // Byte-by-byte so overlapping copies repeat correctly.
                        // `from < size` also keeps reads in range when the
                        // output cap stopped pushes from advancing size.
                        push(buf[from].toInt() and 0xFF)
                        from++
                        n++
                    }
                }
            }
        }
        return buf.copyOf(size)
    }

    private class Headers(
        val compression: Int,
        val encryption: Int,
        val textLength: Long,
        val textRecords: Int,
        val encoding: Int,
        val fullName: String,
        val exth: Map<Int, ByteArray>,
        val mobiHeaderEnd: Int,
    )

    private fun parseHeaders(rec0: ByteArray): Headers {
        require(rec0.size >= 16) { "record 0 too small" }
        val compression = u16(rec0, 0)
        val textLength = u32(rec0, 4)
        val textRecords = u16(rec0, 8)
        val encryption = u16(rec0, 12)
        var encoding = 1252
        var fullName = ""
        var exth = emptyMap<Int, ByteArray>()
        var mobiEnd = 16
        if (rec0.size >= 20 && String(rec0, 16, 4, Charsets.US_ASCII) == "MOBI") {
            val headerLen = u32(rec0, 20).toInt()
            mobiEnd = 16 + headerLen
            encoding = u32(rec0, 16 + 12).toInt()
            // Full name: offset/length at MOBI header +80/+84 (record-0 relative).
            if (rec0.size >= 16 + 88) {
                val fnOff = u32(rec0, 16 + 80).toInt()
                val fnLen = u32(rec0, 16 + 84).toInt()
                if (fnOff > 0 && fnLen > 0 && fnOff + fnLen <= rec0.size) {
                    fullName = decodeText(rec0.copyOfRange(fnOff, fnOff + fnLen), encoding)
                }
            }
            // EXTH follows the MOBI header.
            val exthStart = 16 + headerLen
            if (exthStart + 12 <= rec0.size &&
                String(rec0, exthStart, 4, Charsets.US_ASCII) == "EXTH"
            ) {
                val map = HashMap<Int, ByteArray>()
                val count = u32(rec0, exthStart + 8).toInt()
                var p = exthStart + 12
                repeat(count) {
                    if (p + 8 <= rec0.size) {
                        val type = u32(rec0, p).toInt()
                        val len = u32(rec0, p + 4).toInt()
                        if (len >= 8 && p + len <= rec0.size) {
                            map[type] = rec0.copyOfRange(p + 8, p + len)
                        }
                        if (len > 0) p += len
                    }
                }
                exth = map
            }
        }
        return Headers(compression, encryption, textLength, textRecords, encoding, fullName, exth, mobiEnd)
    }

    private fun decodeText(raw: ByteArray, codepage: Int): String {
        if (raw.isEmpty()) return ""
        if (codepage == 65001) return String(raw, Charsets.UTF_8)
        // Non-UTF-8 MOBIs from Chinese sources are usually GBK bytes under
        // a 1252 label: run the TXT detection (strict UTF-8, else GBK);
        // if that yields no CJK at all, honour windows-1252.
        val detected = TextCodec.decode(raw)
        return if (detected.any { it in '一'..'鿿' }) detected
        else String(raw, Charset.forName("windows-1252"))
    }

    /** Everything [parse] computes, kept whole for classification. */
    private class AllParts(
        val db: PalmDb,
        val headers: Headers,
        val title: String,
        val author: String,
        val html: String,
        val text: String,
        val cover: ByteArray?,
    )

    /** Result of [parseBook]: a normal text book, or an image book. */
    sealed class MobiResult {
        data class Text(val book: MobiBook) : MobiResult()
        data class Image(
            val title: String,
            val author: String,
            /** PalmDB record indices of the pages, in reading order. */
            val pageRecords: List<Int>,
            val coverBytes: ByteArray?,
        ) : MobiResult()
    }

    fun parse(data: ByteArray): MobiBook {
        val parts = parseAll(data)
        return MobiBook(parts.title, parts.author, parts.text, parts.cover)
    }

    /**
     * Parse with image-comic classification (v1.0.13): a MOBI whose
     * extracted text is starved (< [IMAGE_TEXT_LIMIT] chars) but
     * whose HTML carries ≥ [MIN_IMAGE_REFS] `<img recindex>`
     * references is an image book — its pages are the referenced
     * records, in document order. The recindex→record mapping is
     * resolved empirically: candidate bases are scored by how many
     * references land on records starting with an image signature;
     * the winner must reach 95%, else the pages fall back to the
     * image records in file order. Text MOBIs — illustrated ones
     * included — are completely untouched.
     */
    fun parseBook(data: ByteArray): MobiResult {
        val parts = parseAll(data)
        val book = MobiBook(parts.title, parts.author, parts.text, parts.cover)
        if (parts.text.length >= IMAGE_TEXT_LIMIT) return MobiResult.Text(book)
        val refs = IMG_RECINDEX_REGEX.findAll(parts.html)
            .mapNotNull { it.groupValues[1].toIntOrNull() }
            .toList()
        if (refs.size < MIN_IMAGE_REFS) return MobiResult.Text(book)
        val pages = resolveImagePages(parts.db, 1 + parts.headers.textRecords, refs)
        if (pages.size < MIN_IMAGE_REFS) return MobiResult.Text(book)
        return MobiResult.Image(parts.title, parts.author, pages, parts.cover)
    }

    private fun resolveImagePages(db: PalmDb, fromRecord: Int, refs: List<Int>): List<Int> {
        fun isImageRecord(i: Int): Boolean =
            i in db.recordOffsets.indices && isImageStart(db.recordHead(i, 12))
        val firstImage = (fromRecord until db.recordOffsets.size)
            .firstOrNull { isImageRecord(it) }
        val bases = LinkedHashSet<Int>()
        if (firstImage != null) {
            bases.add(firstImage - 1)
            bases.add(firstImage)
        }
        bases.add(fromRecord - 1) // == textRecords: recindex counts text records only
        bases.add(0)
        var bestBase: Int? = null
        var bestHits = -1
        var bestCovered = -1
        for (base in bases) {
            if (base < 0) continue
            var hits = 0
            val covered = HashSet<Int>()
            for (ref in refs) {
                if (isImageRecord(ref + base)) {
                    hits++
                    covered.add(ref + base)
                }
            }
            if (hits > bestHits || (hits == bestHits && covered.size > bestCovered)) {
                bestBase = base
                bestHits = hits
                bestCovered = covered.size
            }
        }
        if (bestBase != null && bestHits * 20 >= refs.size * 19) {
            val base = bestBase
            return refs.map { it + base }.filter { isImageRecord(it) }
        }
        // Fallback: the image records themselves, in file order.
        val inTail = (fromRecord until db.recordOffsets.size).filter { isImageRecord(it) }
        if (inTail.isNotEmpty()) return inTail
        return (1 until db.recordOffsets.size).filter { isImageRecord(it) }
    }

    private fun parseAll(data: ByteArray): AllParts {
        val db = palmDb(data)
        require(db.recordOffsets.isNotEmpty()) { "no records" }
        val rec0 = db.record(0)
        val h = parseHeaders(rec0)
        if (h.encryption != 0) throw MobiDrmException()
        val rawOut = ByteArrayOutputStream()
        val lastText = minOf(h.textRecords, db.recordOffsets.size - 1)
        val huff = if (h.compression == 17480) HuffCdic.load(db, 1 + h.textRecords) else null
        for (r in 1..lastText) {
            val rec = db.record(r)
            when (h.compression) {
                1 -> rawOut.write(rec)
                2 -> rawOut.write(decompressPalmdoc(rec))
                17480 -> rawOut.write(
                    huff?.let { t -> HuffCdic.run { t.decompress(rec) } }
                        ?: throw IllegalArgumentException("Huff/CDIC tables missing")
                )
                else -> throw IllegalArgumentException("unsupported MOBI compression ${h.compression}")
            }
            if (h.textLength > 0 && rawOut.size() >= h.textLength) break
        }
        // Huff/CDIC sanity: a wildly wrong length means the tables did not
        // decode this book — fail loudly instead of showing garbage text.
        if (h.compression == 17480 && h.textLength > 0) {
            val got = rawOut.size().toLong()
            if (got < h.textLength / 2 || got > h.textLength + 4096) {
                throw IllegalArgumentException("Huff/CDIC decode length mismatch")
            }
        }
        var raw = rawOut.toByteArray()
        if (h.textLength > 0 && raw.size > h.textLength) raw = raw.copyOf(h.textLength.toInt())
        val html = decodeText(raw, h.encoding)
        val text = TextCodec.normalize(EpubParser.htmlToText(html)).trim()
        val charsetName = if (h.encoding == 65001) Charsets.UTF_8 else Charset.forName("windows-1252")
        val author = h.exth[100]?.let { String(it, charsetName) }?.trim().orEmpty()
        val exthTitle = h.exth[503]?.let { String(it, charsetName) }?.trim().orEmpty()
        val title = exthTitle.ifBlank { h.fullName }
        return AllParts(db, h, title, author, html, text, findCover(db, 1 + h.textRecords))
    }

    /** Author only (EXTH 100) — shelf placeholder path. Never throws. */
    fun extractAuthor(data: ByteArray): String? {
        return try {
            val db = palmDb(data)
            if (db.recordOffsets.isEmpty()) return null
            val h = parseHeaders(db.record(0))
            val charsetName = if (h.encoding == 65001) Charsets.UTF_8
            else java.nio.charset.Charset.forName("windows-1252")
            h.exth[100]?.let { String(it, charsetName) }?.trim()?.takeIf { it.isNotEmpty() }
        } catch (t: Throwable) {
            null
        }
    }

    /** Cover bytes only — shelf path. Never throws on DRM (cover is metadata). */
    fun extractCover(data: ByteArray): ByteArray? {
        return try {
            val db = palmDb(data)
            if (db.recordOffsets.isEmpty()) return null
            val h = parseHeaders(db.record(0))
            findCover(db, 1 + h.textRecords)
        } catch (t: Throwable) {
            null
        }
    }

    /**
     * Cover heuristic: EXTH records 201 (cover) / 202 (thumbnail) hold an
     * offset in image records; without a reliable first-image index we
     * fall back to the first record after the text records that starts
     * with a JPEG/PNG/GIF signature.
     */
    private fun findCover(db: PalmDb, fromRecord: Int): ByteArray? {
        // Signature-check the record HEAD first: on a comic MOBI the
        // old code copied every trailing record whole (hundreds of
        // MB-sized JPEGs) before finding the first image. The head
        // check is result-identical — isImage only reads 4 bytes.
        for (i in fromRecord until db.recordOffsets.size) {
            if (isImage(db.recordHead(i, 12))) return db.record(i)
        }
        // Some books place images before other trailing records only;
        // as a last resort scan every record after record 0.
        for (i in 1 until db.recordOffsets.size) {
            if (isImage(db.recordHead(i, 12))) return db.record(i)
        }
        return null
    }

    /**
     * Huff/CDIC (compression 17480) decoder, implemented from the
     * published algorithm (HUFF table 1 fast lookup + table 2 min/max
     * canonical-code ranges + CDIC phrase dictionary with recursive
     * references). Fully bounds-checked: any structural inconsistency
     * throws, and the caller additionally verifies the decoded length
     * against the PalmDOC text-length field.
     *
     * NOTE: verified in this build only for structural safety — no real
     * Huff/CDIC sample file was available in the build environment, so
     * real-world Huff/CDIC fidelity is best-effort (see BUILD_REPORT).
     */
    object HuffCdic {

        private fun be32(b: ByteArray, off: Int): Long =
            ((b[off].toLong() and 0xFF) shl 24) or ((b[off + 1].toLong() and 0xFF) shl 16) or
                ((b[off + 2].toLong() and 0xFF) shl 8) or (b[off + 3].toLong() and 0xFF)

        private fun be16(b: ByteArray, off: Int): Int =
            ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)

        class Tables(
            val table1: LongArray, // 256 fast-lookup entries
            val minCode: LongArray, // 32, by code length (1..32 -> idx len-1)
            val maxCode: LongArray,
            val phrases: List<ByteArray>,
            val phraseIsRef: List<Boolean>,
        )

        fun load(db: PalmDb, fromRecord: Int): Tables {
            var huffRec: ByteArray? = null
            val cdics = ArrayList<ByteArray>()
            for (i in fromRecord until db.recordOffsets.size) {
                val rec = db.record(i)
                if (rec.size >= 4 && String(rec, 0, 4, Charsets.US_ASCII) == "HUFF") {
                    huffRec = rec
                    // CDIC records follow the HUFF record.
                    for (j in i + 1 until db.recordOffsets.size) {
                        val r2 = db.record(j)
                        if (r2.size >= 4 && String(r2, 0, 4, Charsets.US_ASCII) == "CDIC") {
                            cdics.add(r2)
                        } else break
                    }
                    break
                }
            }
            val huff = huffRec ?: throw IllegalArgumentException("no HUFF record")
            require(huff.size >= 16) { "HUFF record too small" }
            val off1 = be32(huff, 8).toInt()
            val off2 = be32(huff, 12).toInt()
            require(off1 > 0 && off1 + 1024 <= huff.size) { "HUFF table1 out of range" }
            require(off2 > 0 && off2 + 256 <= huff.size) { "HUFF table2 out of range" }
            val table1 = LongArray(256) { be32(huff, off1 + it * 4) }
            val minCode = LongArray(32)
            val maxCode = LongArray(32)
            for (len in 1..32) {
                minCode[len - 1] = be32(huff, off2 + (len - 1) * 8)
                maxCode[len - 1] = be32(huff, off2 + (len - 1) * 8 + 4)
            }
            val phrases = ArrayList<ByteArray>()
            val isRef = ArrayList<Boolean>()
            for (cdic in cdics) {
                require(cdic.size >= 16) { "CDIC record too small" }
                var p = 16
                while (p + 2 <= cdic.size) {
                    val lenField = be16(cdic, p)
                    p += 2
                    val len = lenField and 0x7FFF
                    if (len == 0 || p + len > cdic.size) break
                    phrases.add(cdic.copyOfRange(p, p + len))
                    isRef.add(lenField and 0x8000 == 0)
                    p += len
                }
            }
            require(phrases.isNotEmpty()) { "no CDIC phrases" }
            return Tables(table1, minCode, maxCode, phrases, isRef)
        }

        fun Tables.decompress(data: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            val totalBits = data.size * 8
            var bitPos = 0
            fun bit(): Int {
                if (bitPos >= totalBits) return -1
                val byte = data[bitPos / 8].toInt() and 0xFF
                val b = (byte shr (7 - bitPos % 8)) and 1
                bitPos++
                return b
            }

            fun emitPhrase(index: Int, depth: Int) {
                require(depth < 16) { "CDIC reference too deep" }
                require(index in phrases.indices) { "CDIC phrase index out of range" }
                val phrase = phrases[index]
                if (!phraseIsRef[index]) {
                    out.write(phrase)
                } else {
                    var p = 0
                    while (p + 2 <= phrase.size) {
                        val ref = be16(phrase, p)
                        p += 2
                        emitPhrase(ref, depth + 1)
                    }
                }
            }

            var guard = 0
            val maxSymbols = totalBits + 1024
            while (bitPos < totalBits && guard++ < maxSymbols) {
                // Fast path: peek the next 8 bits into table 1.
                var symbol = -1
                var usedBits = 0
                if (bitPos + 8 <= totalBits) {
                    var peek = 0
                    for (k in 0 until 8) {
                        val idx = (bitPos + k) / 8
                        val byte = data[idx].toInt() and 0xFF
                        peek = (peek shl 1) or ((byte shr (7 - (bitPos + k) % 8)) and 1)
                    }
                    val entry = table1[peek]
                    val codeLen = (entry and 0x1FL).toInt()
                    if (entry and 0x80L != 0L && codeLen in 1..8) {
                        symbol = (entry shr 8).toInt()
                        usedBits = codeLen
                    }
                }
                if (symbol >= 0) {
                    bitPos += usedBits
                    emitPhrase(symbol, 0)
                    continue
                }
                // Slow path: walk bits, using table 2 canonical ranges.
                var code = 0L
                var len = 0
                var found = false
                while (len < 32) {
                    val b = bit()
                    if (b < 0) break
                    code = (code shl 1) or b.toLong()
                    len++
                    val min = minCode[len - 1]
                    val max = maxCode[len - 1]
                    if (max > 0 && code >= min && code < max) {
                        // Symbols of this length are stored in dictionary
                        // order after all shorter codes; the base index is
                        // derived from the cumulative counts in table 2.
                        var base = 0L
                        for (l in 1 until len) {
                            val c = maxCode[l - 1] - minCode[l - 1]
                            if (maxCode[l - 1] > 0) base += c
                        }
                        val idx = base + (code - min)
                        if (idx in phrases.indices) {
                            emitPhrase(idx.toInt(), 0)
                            found = true
                        }
                        break
                    }
                }
                if (!found) break
            }
            return out.toByteArray()
        }
    }

    private fun isImage(rec: ByteArray): Boolean {
        if (rec.size < 4) return false
        val jpeg = rec[0] == 0xFF.toByte() && rec[1] == 0xD8.toByte()
        val png = rec[0] == 0x89.toByte() && rec[1] == 0x50.toByte() &&
            rec[2] == 0x4E.toByte() && rec[3] == 0x47.toByte()
        val gif = rec[0] == 0x47.toByte() && rec[1] == 0x49.toByte() && rec[2] == 0x46.toByte()
        return jpeg || png || gif
    }

    /** Image signature incl. WEBP, on a record head (≥12 bytes when available). */
    private fun isImageStart(head: ByteArray): Boolean {
        if (isImage(head)) return true
        return head.size >= 12 &&
            head[0] == 0x52.toByte() && head[1] == 0x49.toByte() &&
            head[2] == 0x46.toByte() && head[3] == 0x46.toByte() &&
            head[8] == 0x57.toByte() && head[9] == 0x45.toByte() &&
            head[10] == 0x42.toByte() && head[11] == 0x50.toByte()
    }

    /** Below this extracted-text length a MOBI may be an image comic. */
    private const val IMAGE_TEXT_LIMIT = 2000

    /** Minimum `<img recindex>` references for image classification. */
    private const val MIN_IMAGE_REFS = 10

    /**
     * `<img … recindex="N">` references, in document order. The
     * real 封神榜 HTML carries one malformed `<\x00img …>` tag (a
     * NUL byte after the `<`), so the pattern tolerates whitespace
     * and NULs after the opening bracket.
     */
    private val IMG_RECINDEX_REGEX =
        Regex("""<[\s\x00]*img\b[^>]*?recindex\s*=\s*"(\d+)"""", RegexOption.IGNORE_CASE)
}
