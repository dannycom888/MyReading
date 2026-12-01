package com.dannycom888.myreading.model

import java.io.IOException

/** Parsed legacy .doc: plain text only (title comes from the filename). */
data class DocBook(val fullText: String)

/** The .doc yielded no extractable text — shown as 没有可读文字， never blank. */
class DocTextException : Exception("no extractable text in .doc")

/**
 * Legacy Word .doc reader (v1.0.13), best-effort by design: an
 * OLE2 compound-file walk (header → FAT → directory) to the
 * WordDocument stream and its table stream (0Table/1Table per the
 * FIB flag), then the piece table (CLX → PLCFPCD) — each piece is
 * either UTF-16LE (uncompressed) or single-byte text at fc/2
 * (compressed flag), decoded through the TXT codec detection.
 * When the piece table is missing or yields too little, a fallback
 * scans the WordDocument stream for long UTF-16LE text runs.
 * Everything is bounds-checked; any structural failure — or a
 * result under the readable floor — throws [DocTextException] so
 * the open lands in the failure funnel with a clear message
 * instead of a blank book. Encrypted .doc files are not attempted.
 */
object DocParser {

    fun parse(data: ByteArray): DocBook {
        val text = try {
            extractViaPieces(data)
        } catch (t: Throwable) {
            ""
        }
        val chosen = if (text.trim().length >= ImageBooks.MIN_READABLE_CHARS) {
            text
        } else {
            val scanned = try {
                extractViaScan(data)
            } catch (t: Throwable) {
                ""
            }
            if (scanned.trim().length > text.trim().length) scanned else text
        }
        val cleaned = TextCodec.normalize(chosen).trim()
        if (cleaned.length < ImageBooks.MIN_READABLE_CHARS) throw DocTextException()
        return DocBook(cleaned)
    }

    // ------------------------------------------------------------ pieces

    private fun extractViaPieces(data: ByteArray): String {
        val cfb = Cfb(data)
        val wordDoc = cfb.stream("WordDocument")
            ?: throw IOException("no WordDocument stream")
        if (wordDoc.size < 0x01AA) throw IOException("WordDocument too small")
        if (u16(wordDoc, 0) != 0xA5EC) throw IOException("not a Word binary file")
        val flags = u16(wordDoc, 0x000A)
        if (flags and 0x0100 != 0) throw IOException("encrypted .doc not supported")
        val tableName = if (flags and 0x0200 != 0) "1Table" else "0Table"
        val table = cfb.stream(tableName) ?: throw IOException("no table stream")
        val fcClx = u32(wordDoc, 0x01A2)
        val lcbClx = u32(wordDoc, 0x01A6)
        if (lcbClx <= 0 || fcClx < 0 || fcClx + lcbClx > table.size) {
            throw IOException("CLX out of range")
        }
        val pieces = parseClx(table, fcClx, lcbClx)
        if (pieces.isEmpty()) throw IOException("no pieces")
        val sb = StringBuilder()
        for ((cpChars, fcRaw, compressed) in pieces) {
            if (cpChars <= 0 || cpChars > 50_000_000) continue
            val byteLen = if (compressed) cpChars else cpChars * 2
            if (fcRaw < 0 || fcRaw + byteLen > wordDoc.size) continue
            val bytes = wordDoc.copyOfRange(fcRaw, fcRaw + byteLen)
            sb.append(
                if (compressed) TextCodec.decode(bytes)
                else String(bytes, Charsets.UTF_16LE)
            )
        }
        return sb.toString()
    }

    /** (char count, file offset in WordDocument, compressed) per piece. */
    private fun parseClx(table: ByteArray, fcClx: Int, lcbClx: Int): List<Triple<Int, Int, Boolean>> {
        var p = fcClx
        val end = fcClx + lcbClx
        while (p < end) {
            val kind = table[p].toInt() and 0xFF
            if (kind == 0x01) {
                // Prc: u16 byte count follows.
                if (p + 3 > end) return emptyList()
                val cb = u16(table, p + 1)
                p += 3 + cb
            } else if (kind == 0x02) {
                if (p + 5 > end) return emptyList()
                val lcb = u32(table, p + 1)
                if (lcb < 4 || p + 5 + lcb > end) return emptyList()
                val n = (lcb - 4) / 12
                if (n <= 0 || (lcb - 4) % 12 != 0) return emptyList()
                val base = p + 5
                val cps = IntArray(n + 1) { u32(table, base + it * 4) }
                val out = ArrayList<Triple<Int, Int, Boolean>>(n)
                for (i in 0 until n) {
                    val pcd = base + 4 * (n + 1) + 8 * i
                    val fc = u32(table, pcd + 2)
                    val compressed = fc and 0x40000000.toInt() != 0
                    val fcVal = fc and 0x3FFFFFFF
                    out.add(
                        Triple(
                            cps[i + 1] - cps[i],
                            if (compressed) fcVal / 2 else fcVal,
                            compressed
                        )
                    )
                }
                return out
            } else {
                return emptyList()
            }
        }
        return emptyList()
    }

    // ------------------------------------------------------------ scan fallback

    /**
     * Last resort: the longest runs of plausible UTF-16LE text in
     * the WordDocument stream (simple .doc files keep their body
     * text contiguous). Runs under 20 chars are formatting noise.
     */
    private fun extractViaScan(data: ByteArray): String {
        val cfb = Cfb(data)
        val wordDoc = cfb.stream("WordDocument") ?: return ""
        val parts = ArrayList<String>()
        var i = 0
        val sb = StringBuilder()
        fun flush() {
            if (sb.length >= 20) parts.add(sb.toString())
            sb.setLength(0)
        }
        while (i + 1 < wordDoc.size) {
            val ch = (wordDoc[i].toInt() and 0xFF) or ((wordDoc[i + 1].toInt() and 0xFF) shl 8)
            val c = ch.toChar()
            if (c == '\r' || c == '\n' || c == '\t' ||
                (ch >= 0x20 && ch != 0xFFFE && ch != 0xFFFF && !Character.isISOControl(c))
            ) {
                sb.append(if (c == '\r') '\n' else c)
            } else {
                flush()
            }
            i += 2
        }
        flush()
        return parts.joinToString("\n")
    }

    // ------------------------------------------------------------ OLE2

    /**
     * Minimal read-only OLE2 compound file: header, FAT (via the
     * DIFAT, header block + chain), directory, regular streams and
     * mini streams. All offsets bounds-checked against the file.
     */
    private class Cfb(private val data: ByteArray) {
        private val sectorSize: Int
        private val miniSectorSize: Int
        private val miniCutoff: Int
        private val fat: IntArray
        private val miniFat: IntArray
        private val dirEntries: List<DirEntry>
        private val miniStream: ByteArray

        private class DirEntry(val name: String, val type: Int, val start: Int, val size: Long)

        init {
            if (data.size < 512) throw IOException("file too small for OLE2")
            val sig = byteArrayOf(
                0xD0.toByte(), 0xCF.toByte(), 0x11.toByte(), 0xE0.toByte(),
                0xA1.toByte(), 0xB1.toByte(), 0x1A.toByte(), 0xE1.toByte()
            )
            for (i in sig.indices) {
                if (data[i] != sig[i]) throw IOException("not an OLE2 file")
            }
            val sectorShift = u16(data, 30)
            if (sectorShift !in 9..16) throw IOException("bad sector shift")
            sectorSize = 1 shl sectorShift
            miniSectorSize = 1 shl u16(data, 32)
            miniCutoff = u32(data, 56)
            val numFat = u32(data, 44)
            val firstDir = u32(data, 48)
            val firstMiniFat = u32(data, 60)
            val numMiniFat = u32(data, 64)
            val firstDifat = u32(data, 68)
            val numDifat = u32(data, 72)
            if (numFat <= 0 || numFat > 4096) throw IOException("bad FAT count")

            // DIFAT: 109 slots in the header, then chained sectors.
            val difat = ArrayList<Int>()
            for (i in 0 until 109) {
                val v = u32(data, 76 + i * 4)
                if (v >= 0) difat.add(v)
            }
            var difatSector = firstDifat
            var guard = 0
            while (difatSector >= 0 && guard++ < numDifat + 1 && difat.size < numFat) {
                val off = sectorOffset(difatSector)
                val per = sectorSize / 4 - 1
                for (i in 0 until per) {
                    val v = u32(data, off + i * 4)
                    if (v >= 0) difat.add(v)
                }
                difatSector = u32(data, off + per * 4)
            }
            val fatList = ArrayList<Int>()
            for (sid in difat.take(numFat)) {
                val off = sectorOffset(sid)
                for (i in 0 until sectorSize / 4) fatList.add(u32(data, off + i * 4))
            }
            fat = fatList.toIntArray()

            // Directory: a FAT chain of 128-byte entries.
            val dirBytes = readChain(firstDir, fat)
            val entries = ArrayList<DirEntry>()
            var p = 0
            while (p + 128 <= dirBytes.size) {
                val nameLen = u16(dirBytes, p + 64)
                if (nameLen in 2..64) {
                    val name = String(dirBytes, p, nameLen - 2, Charsets.UTF_16LE)
                    entries.add(
                        DirEntry(
                            name = name,
                            type = dirBytes[p + 66].toInt() and 0xFF,
                            start = u32(dirBytes, p + 116),
                            size = u32(dirBytes, p + 120).toLong() and 0xFFFFFFFFL,
                        )
                    )
                }
                p += 128
            }
            dirEntries = entries

            // MiniFAT + the root entry's mini stream.
            miniFat = if (numMiniFat > 0 && firstMiniFat >= 0) {
                val bytes = readChain(firstMiniFat, fat)
                IntArray(bytes.size / 4) { u32(bytes, it * 4) }
            } else {
                IntArray(0)
            }
            val root = entries.firstOrNull { it.type == 5 }
            miniStream = if (root != null && root.start >= 0 && root.size > 0) {
                val chain = readChain(root.start, fat)
                chain.copyOf(minOf(root.size, chain.size.toLong()).toInt())
            } else {
                ByteArray(0)
            }
        }

        fun stream(name: String): ByteArray? {
            val entry = dirEntries.firstOrNull { it.type == 2 && it.name == name }
                ?: return null
            if (entry.start < 0 || entry.size < 0 || entry.size > 256L * 1024 * 1024) return null
            val chain = if (entry.size >= miniCutoff) {
                readChain(entry.start, fat)
            } else {
                readMiniChain(entry.start)
            }
            return chain.copyOf(minOf(entry.size, chain.size.toLong()).toInt())
        }

        private fun sectorOffset(sid: Int): Int {
            val off = (sid + 1).toLong() * sectorSize
            if (off < 0 || off + sectorSize > data.size) throw IOException("sector out of range")
            return off.toInt()
        }

        private fun readChain(start: Int, table: IntArray): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            var sid = start
            var guard = 0
            while (sid >= 0 && sid < table.size && guard++ < 1_000_000) {
                val off = (sid + 1).toLong() * sectorSize
                if (off < 0 || off >= data.size) break
                val len = minOf(sectorSize.toLong(), data.size - off).toInt()
                out.write(data, off.toInt(), len)
                sid = table[sid]
                if (sid == -2 || sid == -1) break // ENDOFCHAIN / FREESECT
            }
            return out.toByteArray()
        }

        private fun readMiniChain(start: Int): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            var sid = start
            var guard = 0
            while (sid >= 0 && sid < miniFat.size && guard++ < 1_000_000) {
                val off = sid * miniSectorSize
                if (off < 0 || off >= miniStream.size) break
                val len = minOf(miniSectorSize, miniStream.size - off)
                out.write(miniStream, off, len)
                sid = miniFat[sid]
                if (sid == -2 || sid == -1) break
            }
            return out.toByteArray()
        }
    }

    private fun u16(b: ByteArray, off: Int): Int {
        if (off < 0 || off + 2 > b.size) throw IOException("u16 out of range")
        return (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)
    }

    private fun u32(b: ByteArray, off: Int): Int {
        if (off < 0 || off + 4 > b.size) throw IOException("u32 out of range")
        return (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)
    }
}
