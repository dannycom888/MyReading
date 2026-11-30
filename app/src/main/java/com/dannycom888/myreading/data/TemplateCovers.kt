package com.dannycom888.myreading.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import com.dannycom888.myreading.model.BookEntry
import com.dannycom888.myreading.model.CoverHash
import com.dannycom888.myreading.model.CoverPassPlanner
import com.dannycom888.myreading.model.CoverPrint
import com.dannycom888.myreading.model.TemplateGroups
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Persistent registry of real-cover fingerprints, used to detect
 * publisher TEMPLATE covers: several different books shipping the
 * same cover picture (no title on it), which are indistinguishable
 * on the shelf. When a book's cover turns out to have a near-twin
 * on another book, both are treated as coverless and get the
 * title+author placeholder instead.
 *
 * Scope: the WHOLE library (not per folder) — the same template
 * series can span folders, and a template is a template wherever
 * it sits. The registry lives in filesDir (NOT cacheDir) so the
 * decision survives cache clears and books never flip back to the
 * template image once flagged. Keyed by the same identity the
 * cover caches use (uri | lastModified | size): replace a book
 * file and its fingerprint is re-evaluated.
 *
 * Every entry point is Throwable-guarded and best-effort: a broken
 * registry degrades to "no templates known", never to a crash.
 */
object TemplateCovers {

    private const val FILE_NAME = "cover_hashes.txt"

    private val lock = Any()
    private var loaded = false
    private val prints = LinkedHashMap<String, CoverPrint>()
    private var templates: Set<String> = emptySet()

    /** Cache identity of a book, same components as the cover cache keys. */
    fun identityOf(book: BookEntry): String = CoverPassPlanner.identityOf(book)

    fun isTemplate(context: Context, identity: String): Boolean {
        return try {
            synchronized(lock) {
                ensureLoaded(context)
                identity in templates
            }
        } catch (t: Throwable) {
            false
        }
    }

    /**
     * Template check that NEVER touches disk: false until the
     * registry has been loaded (by any background path — the cover
     * pool, or the v1.0.8 library pass warming it up). Safe to call
     * on the UI thread; once loaded it is a pure in-memory lookup.
     * Used by the shelf's memory-cache staleness guard, where a
     * not-yet-loaded registry simply means "old behaviour".
     */
    fun isTemplateIfLoaded(identity: String): Boolean {
        if (!loaded) return false
        return try {
            synchronized(lock) { identity in templates }
        } catch (t: Throwable) {
            false
        }
    }

    /** Snapshot of every fingerprinted identity (background thread). */
    fun registeredIdentities(context: Context): Set<String> {
        return try {
            synchronized(lock) {
                ensureLoaded(context)
                HashSet(prints.keys)
            }
        } catch (t: Throwable) {
            emptySet()
        }
    }

    /** Load the registry now, off the UI thread. Best-effort. */
    fun warmUp(context: Context) {
        try {
            synchronized(lock) { ensureLoaded(context) }
        } catch (t: Throwable) {
            // The first real query loads it anyway.
        }
    }

    /**
     * Record one book's real-cover fingerprint. Returns true when
     * the book belongs to a template group afterwards (its cover
     * has a near-twin) — the caller should then serve the
     * placeholder for it, this time and every later time.
     */
    fun record(context: Context, identity: String, hash: LongArray, mean: Int): Boolean {
        return try {
            synchronized(lock) {
                ensureLoaded(context)
                val cur = prints[identity]
                if (cur == null || !cur.hash.contentEquals(hash) || cur.mean != mean) {
                    prints[identity] = CoverPrint(identity, hash, mean)
                    persist(context)
                    recompute()
                }
                identity in templates
            }
        } catch (t: Throwable) {
            false
        }
    }

    private fun ensureLoaded(context: Context) {
        if (loaded) return
        loaded = true
        try {
            val f = File(context.filesDir, FILE_NAME)
            if (f.exists()) {
                f.readLines(Charsets.UTF_8).forEach { line ->
                    val p = line.split("\t")
                    if (p.size == 3) {
                        val hash = CoverHash.fromHex(p[1])
                        val mean = p[2].toIntOrNull()
                        if (hash != null && mean != null) {
                            val key = URLDecoder.decode(p[0], "UTF-8")
                            prints[key] = CoverPrint(key, hash, mean)
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            // Start empty; fingerprints rebuild as covers load.
        }
        recompute()
    }

    private fun recompute() {
        templates = TemplateGroups.templateKeys(prints.values.toList())
    }

    private fun persist(context: Context) {
        try {
            val tmp = File(context.filesDir, "$FILE_NAME.tmp")
            tmp.writeText(
                prints.values.joinToString("\n") { p ->
                    URLEncoder.encode(p.key, "UTF-8") + "\t" +
                        CoverHash.toHex(p.hash) + "\t" + p.mean
                },
                Charsets.UTF_8,
            )
            tmp.renameTo(File(context.filesDir, FILE_NAME))
        } catch (t: Throwable) {
            // Best-effort: the in-memory registry still applies.
        }
    }
}

/**
 * Android glue between a decoded cover [Bitmap] and the pure
 * [CoverHash]: scale to the 16×16 grid, read luminance, fingerprint.
 */
internal object CoverHashing {

    /** (hash, mean) of a decoded cover bitmap, or null on any failure. */
    fun fingerprintOf(bitmap: Bitmap): Pair<LongArray, Int>? {
        return try {
            val small = Bitmap.createScaledBitmap(
                bitmap, CoverHash.GRID, CoverHash.GRID, true
            )
            val pixels = IntArray(CoverHash.BITS)
            small.getPixels(pixels, 0, CoverHash.GRID, 0, 0, CoverHash.GRID, CoverHash.GRID)
            if (small !== bitmap) small.recycle()
            val lum = IntArray(CoverHash.BITS) { i ->
                val c = pixels[i]
                (299 * Color.red(c) + 587 * Color.green(c) + 114 * Color.blue(c)) / 1000
            }
            CoverHash.averageHash(lum) to CoverHash.meanOf(lum)
        } catch (t: Throwable) {
            null
        }
    }
}
