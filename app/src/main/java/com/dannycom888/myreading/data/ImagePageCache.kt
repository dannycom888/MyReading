package com.dannycom888.myreading.data

import com.dannycom888.myreading.model.BukaBook
import com.dannycom888.myreading.model.BukaPage
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest

/**
 * Persisted image-book page tables (v1.0.15) — the fix for image
 * books re-paying their full parse/list cost on EVERY open (and on
 * every shelf cover load): a BUKA directory parse is ~200 tiny
 * provider round trips, its FFD8-scan fallback reads 100% of the
 * file, and a folder-of-images listing is hundreds of IPC calls.
 * None of it was ever stored. (Diagnosis: perf/IMAGE_OPEN_PERF.md.)
 *
 * One line-based file per book version under filesDir/imagepages,
 * named by the MD5 of the cache key `uri|size|lastModified` — the
 * same identity the library index itself uses, so a changed file
 * (new size or mtime) misses and re-pays exactly once. The header
 * re-states the key fields and is verified on read, so a stale or
 * foreign file can never be served for the wrong book. Writes are
 * tmp-file + rename (the Store pattern). Every entry point swallows
 * failures: a cache problem degrades to the old parse/list path,
 * never to a broken book.
 *
 * What is stored per kind:
 *  - BUKA: title, cover member, and every page's offset/size;
 *  - EPUB image books: title + the page entry paths in order;
 *  - folder-of-images: the child image URIs in page order.
 * Page CONTENT is never stored — only the table that locates it.
 */
class ImagePageCache(private val dir: File) {

    private val cacheDir: File get() = File(dir, "imagepages")

    // ------------------------------------------------------------ BUKA

    fun buka(uri: String, size: Long, lastModified: Long): BukaBook? {
        val lines = read(uri, size, lastModified, KIND_BUKA) ?: return null
        return try {
            var title = ""
            var cover: BukaPage? = null
            val pages = ArrayList<BukaPage>()
            for (line in lines) {
                val p = line.split("\t", limit = 2)
                if (p.size != 2) continue
                when (p[0]) {
                    "title" -> title = dec(p[1])
                    "cover" -> cover = parseMember(p[1])
                    "page" -> parseMember(p[1])?.let { pages.add(it) }
                }
            }
            if (pages.isEmpty()) null else BukaBook(title, cover, pages)
        } catch (t: Throwable) {
            null
        }
    }

    fun putBuka(uri: String, size: Long, lastModified: Long, book: BukaBook) {
        val lines = ArrayList<String>()
        lines.add("title\t${enc(book.title)}")
        book.cover?.let { lines.add("cover\t${it.offset},${it.size}") }
        for (page in book.pages) lines.add("page\t${page.offset},${page.size}")
        write(uri, size, lastModified, KIND_BUKA, lines)
    }

    // -------------------------------------------------- EPUB image books

    /** (title, page entry paths in reading order), or null on a miss. */
    fun epubImage(uri: String, size: Long, lastModified: Long): Pair<String, List<String>>? {
        val lines = read(uri, size, lastModified, KIND_EPUB) ?: return null
        return try {
            var title = ""
            val entries = ArrayList<String>()
            for (line in lines) {
                val p = line.split("\t", limit = 2)
                if (p.size != 2) continue
                when (p[0]) {
                    "title" -> title = dec(p[1])
                    "entry" -> entries.add(dec(p[1]))
                }
            }
            if (entries.isEmpty()) null else title to entries
        } catch (t: Throwable) {
            null
        }
    }

    fun putEpubImage(
        uri: String,
        size: Long,
        lastModified: Long,
        title: String,
        entries: List<String>,
    ) {
        val lines = ArrayList<String>()
        lines.add("title\t${enc(title)}")
        for (e in entries) lines.add("entry\t${enc(e)}")
        write(uri, size, lastModified, KIND_EPUB, lines)
    }

    // ------------------------------------------------- folder-of-images

    /** Child image URIs in page order, or null on a miss. */
    fun folderChildren(uri: String, size: Long, lastModified: Long): List<String>? {
        val lines = read(uri, size, lastModified, KIND_FOLDER) ?: return null
        return try {
            val out = ArrayList<String>()
            for (line in lines) {
                val p = line.split("\t", limit = 2)
                if (p.size == 2 && p[0] == "child") out.add(dec(p[1]))
            }
            out.ifEmpty { null }
        } catch (t: Throwable) {
            null
        }
    }

    fun putFolderChildren(uri: String, size: Long, lastModified: Long, children: List<String>) {
        // NEVER cache an empty child listing (v1.0.16): an empty
        // enumeration of a folder-of-images directory is an ERROR
        // (the listing path failed), not a result — a folder only
        // becomes an IMAGES entry because the scanner counted ≥3
        // images in it. Caching the empty list would fail every
        // later open of that book instantly and forever.
        if (children.isEmpty()) return
        write(
            uri, size, lastModified, KIND_FOLDER,
            children.map { "child\t${enc(it)}" },
        )
    }

    // ------------------------------------------------------------ plumbing

    private fun parseMember(s: String): BukaPage? {
        val p = s.split(",", limit = 2)
        if (p.size != 2) return null
        val offset = p[0].toLongOrNull() ?: return null
        val size = p[1].toIntOrNull() ?: return null
        if (offset < 0 || size < 0) return null
        return BukaPage(offset, size)
    }

    private fun keyOf(uri: String, size: Long, lastModified: Long): String =
        md5("$uri|$size|$lastModified")

    private fun fileFor(uri: String, size: Long, lastModified: Long): File =
        File(cacheDir, keyOf(uri, size, lastModified) + ".txt")

    /**
     * The body lines of the book's table file when it exists AND its
     * header matches the requested key and kind; null otherwise.
     */
    private fun read(uri: String, size: Long, lastModified: Long, kind: String): List<String>? {
        return try {
            val f = fileFor(uri, size, lastModified)
            if (!f.isFile) return null
            val lines = f.readLines(Charsets.UTF_8).filter { it.isNotEmpty() }
            if (lines.size < 2) return null
            val head = lines[0].split("\t")
            if (head.size != 5 || head[0] != HEADER ||
                head[1] != kind || dec(head[2]) != uri ||
                head[3].toLongOrNull() != size || head[4].toLongOrNull() != lastModified
            ) {
                return null
            }
            lines.drop(1)
        } catch (t: Throwable) {
            null
        }
    }

    private fun write(
        uri: String,
        size: Long,
        lastModified: Long,
        kind: String,
        body: List<String>,
    ) {
        try {
            cacheDir.mkdirs()
            val target = fileFor(uri, size, lastModified)
            // Unique tmp per write: the reader thread and the cover
            // pool can race the same book; last rename wins, and a
            // half-written tmp is never served (reads only ever
            // open the renamed file, whose header must verify).
            val tmp = File(cacheDir, target.name + "." + System.nanoTime() + ".tmp")
            val lines = ArrayList<String>(body.size + 1)
            lines.add("$HEADER\t$kind\t${enc(uri)}\t$size\t$lastModified")
            lines.addAll(body)
            tmp.writeText(lines.joinToString("\n"), Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                tmp.delete()
            }
        } catch (t: Throwable) {
            // Cache write failure is fine; the book still opens.
        }
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
    private fun dec(s: String): String = URLDecoder.decode(s, "UTF-8")

    private fun md5(s: String): String {
        val d = MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8))
        return d.joinToString("") { "%02x".format(it) }
    }

    private companion object {
        // v2 (v1.0.16): every v1-era FOLDER table is discarded sight
        // unseen — v1.0.14/v1.0.15 wrote them from the broken
        // DocumentFile URI round trip, so a stored listing can be
        // the wrong directory's children (or an artefact of the
        // failed enumeration) and must never be served. BUKA/EPUB
        // tables re-pay their one-time parse, which is cheap next
        // to a permanently wrong folder book.
        const val HEADER = "imagepages-v2"
        const val KIND_BUKA = "BUKA"
        const val KIND_EPUB = "EPUB"
        const val KIND_FOLDER = "FOLDER"
    }
}
