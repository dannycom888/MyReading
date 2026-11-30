package com.dannycom888.myreading.data

import android.content.Context
import com.dannycom888.myreading.model.BookEntry
import com.dannycom888.myreading.model.CoverPassPlanner
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.Executors

/**
 * The full-library cover fingerprint pass (v1.0.8).
 *
 * WHY: v1.0.7 fingerprinted a book's cover only when the user
 * browsed to its shelf cell, so template groups formed folder by
 * folder over the user's first hour(s) with the app — UMD books sat
 * on their shared red template cover, title-less, until both they
 * AND a twin had been browsed to. This pass walks the WHOLE library
 * from the stored book index (which the scanner built from the
 * picked root) in the background and fingerprints everything once,
 * so the groups settle within minutes of first launch, a root
 * change, or new books arriving.
 *
 * HOW, per book: the existing cover pipeline, [Covers.loadCover] —
 * it already extracts through the bounded/streaming per-format
 * paths (descriptor-based random access for EPUB, so the 147 MB
 * museum book costs ~0.7 MB of reads, never a whole-file load),
 * registers the fingerprint with [TemplateCovers], and as a side
 * effect warms the on-disk cover cache, so first folder opens get
 * faster too. Books are processed strictly sequentially on one
 * dedicated daemon thread: the shelf and the reader never compete
 * with it (it does not use the shelf's cover pool), and at most one
 * capped cover bitmap is alive at a time.
 *
 * SKIP / RESUME: a book is DONE when its identity is in the
 * fingerprint registry (it has a real cover on record) or in the
 * attempted set persisted by [CoverPassState] (it was processed and
 * yielded no fingerprint — coverless books can never enter the
 * registry, so this is what stops them being re-extracted on every
 * launch). Planning is a pure set comparison over identity strings:
 * for a library whose registry is already complete — the upgrade
 * case — the pass performs ZERO file IO and finishes immediately.
 * Attempted marks are flushed after every folder chunk, so killing
 * the app mid-pass loses at most one folder's worth of progress;
 * the next launch's pass resumes where it stopped. Identity is
 * uri|lastModified|size, so replacing a book file re-enters exactly
 * that book.
 *
 * LIVE REFRESH: after each folder chunk, [onProgress] fires; the
 * activity evicts newly-templated books from its cover memory cache
 * and rebinds, so visible template books swap to their title+author
 * placeholders in-session, no restart.
 *
 * Every step is Throwable-guarded: the pass is best-effort
 * decoration and must never take the app down with it.
 */
object CoverLibraryPass {

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "cover-library-pass").apply { isDaemon = true }
    }

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var latestBooks: List<BookEntry> = emptyList()

    @Volatile
    private var latestOnProgress: (() -> Unit)? = null

    /**
     * Offer the pass a book list (called after every library scan:
     * cold start, upgrade, root pick, manual rescan). Cheap when
     * there is nothing to do — the queued sweep plans, finds the
     * pending set empty, and returns. Sweeps are serialised by the
     * single-thread executor; a sweep that runs after a newer scan
     * plans against the newest list.
     */
    fun maybeStart(context: Context, books: List<BookEntry>, onProgress: () -> Unit) {
        try {
            appContext = context.applicationContext
            latestBooks = books
            latestOnProgress = onProgress
            executor.execute { sweep() }
        } catch (t: Throwable) {
            // Never let scheduling the decoration break the caller.
        }
    }

    private fun sweep() {
        try {
            val ctx = appContext ?: return
            val books = latestBooks
            if (books.isEmpty()) return
            TemplateCovers.warmUp(ctx)
            val done = HashSet<String>()
            done.addAll(TemplateCovers.registeredIdentities(ctx))
            done.addAll(CoverPassState.attempted(ctx))
            val pending = CoverPassPlanner.pending(books, done)
            if (pending.isEmpty()) return
            for (chunk in CoverPassPlanner.chunkByFolder(pending)) {
                val attemptedNow = ArrayList<String>(chunk.size)
                for (book in chunk) {
                    try {
                        // Registers the fingerprint when the book
                        // has a real cover; the result bitmap is
                        // dropped immediately (the disk cache keeps
                        // its own copy).
                        Covers.loadCover(ctx, book)
                    } catch (t: Throwable) {
                        // One bad book must not stop the pass.
                    }
                    attemptedNow.add(CoverPassPlanner.identityOf(book))
                }
                // Flush per folder: a kill mid-pass resumes from
                // the next folder, not from zero.
                CoverPassState.markAttempted(ctx, attemptedNow)
                fireProgress()
            }
        } catch (t: Throwable) {
            // Best-effort; the next scan offers another sweep.
        }
    }

    private fun fireProgress() {
        try {
            latestOnProgress?.invoke()
        } catch (t: Throwable) {
            // A broken callback must not kill the pass.
        }
    }
}

/**
 * Identities the pass has already processed, persisted in filesDir
 * (one URL-encoded identity per line) so the set survives restarts
 * and cache clears — same storage discipline as the template
 * registry. In-memory after first load; writes are tmp + rename.
 */
internal object CoverPassState {

    private const val FILE_NAME = "cover_pass_attempted.txt"

    private val lock = Any()
    private var loaded = false
    private val attempted = LinkedHashSet<String>()

    fun attempted(context: Context): Set<String> {
        return try {
            synchronized(lock) {
                ensureLoaded(context)
                HashSet(attempted)
            }
        } catch (t: Throwable) {
            emptySet()
        }
    }

    fun markAttempted(context: Context, identities: Collection<String>) {
        try {
            synchronized(lock) {
                ensureLoaded(context)
                if (attempted.addAll(identities)) persist(context)
            }
        } catch (t: Throwable) {
            // In-memory marks still apply for this session.
        }
    }

    private fun ensureLoaded(context: Context) {
        if (loaded) return
        loaded = true
        try {
            val f = File(context.filesDir, FILE_NAME)
            if (f.exists()) {
                f.readLines(Charsets.UTF_8).forEach { line ->
                    if (line.isNotEmpty()) {
                        attempted.add(URLDecoder.decode(line, "UTF-8"))
                    }
                }
            }
        } catch (t: Throwable) {
            // Start empty; the pass simply redoes some work once.
        }
    }

    private fun persist(context: Context) {
        try {
            val tmp = File(context.filesDir, "$FILE_NAME.tmp")
            tmp.writeText(
                attempted.joinToString("\n") { URLEncoder.encode(it, "UTF-8") },
                Charsets.UTF_8,
            )
            tmp.renameTo(File(context.filesDir, FILE_NAME))
        } catch (t: Throwable) {
            // Best-effort, like every registry in this app.
        }
    }
}
