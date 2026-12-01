package com.dannycom888.myreading.ui

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import com.dannycom888.myreading.R
import com.dannycom888.myreading.data.Bookmark
import com.dannycom888.myreading.data.Progress
import com.dannycom888.myreading.data.Store
import com.dannycom888.myreading.model.BukaParser
import com.dannycom888.myreading.model.ChannelZipSource
import com.dannycom888.myreading.model.ImageBooks
import com.dannycom888.myreading.model.MobiParser
import com.dannycom888.myreading.model.PdfNav
import com.dannycom888.myreading.model.ZipByteSource
import java.io.FileInputStream
import kotlin.concurrent.thread
import kotlin.math.min

/**
 * Image-page reader (v1.0.13) for the books that are pictures, not
 * text: image-mode MOBI comics, BUKA packages, folders of page
 * images, PSD composites, and (v1.0.14) image-dominant EPUBs. The
 * shell is the PDF reader's — same matrix zoom/pan
 * (zoom is a hard requirement: the user rejected Moon+'s MOBI
 * comic rendering precisely because it cannot zoom), same
 * [PdfNav] tap zones including the centre-tap bar toggle, same
 * page label, and progress/bookmarks in the shared pdfPage fields.
 * Only the page source differs, behind [ImagePageProvider]:
 * pages are decoded lazily, downsampled toward the view width.
 *
 * v1.0.15 (open speed, perf/IMAGE_OPEN_PERF.md): the providers'
 * page tables come from [ImagePageCache] — a BUKA parse, an EPUB
 * image-entry list or a folder listing is paid once per book
 * version, not per open — and a loading overlay covers the page
 * area from the first frame until the first page lands (this shell
 * previously sat on a plain black screen for the whole wait,
 * which read as a hang). renderPage also consults the decoded-page
 * cache before decoding, so a curl/button turn to a pre-decoded
 * neighbour no longer decodes it a second time.
 *
 * v1.0.17 (diagnostics): the open path records what it observes
 * into an [OpenDiagnostic] — entry lookup, cache hit/miss, live
 * enumeration, provider page count, first-page bytes and decode.
 * An open failure (provider creation, or the first page failing
 * to decode before anything has rendered) appends the full
 * record to 打开失败日志.txt (data/OpenFailureLog) and shows a
 * dialog with the failing stage + exception instead of the bare
 * toast: three releases of folder-book fixes were aimed by
 * inference because this funnel used to swallow the exception,
 * and this release exists to make the app report the truth.
 * Nothing else changed.
 */
class ImageReaderActivity : BaseActivity() {

    /** Lazy page source for one image book. */
    private interface ImagePageProvider {
        val pageCount: Int

        /** Decode [page] sampled toward [targetW] px wide. Throws on failure. */
        fun loadPage(page: Int, targetW: Int): Bitmap
        fun close() {}
    }

    /** Image MOBI: pages are PalmDB records of the whole file bytes. */
    private class MobiProvider(
        data: ByteArray,
        records: List<Int>,
        private val diag: com.dannycom888.myreading.model.OpenDiagnostic? = null,
    ) : ImagePageProvider {
        private val db = MobiParser.palmDb(data)
        private val records = records.filter { it in db.recordOffsets.indices }
        override val pageCount: Int get() = records.size
        override fun loadPage(page: Int, targetW: Int): Bitmap {
            val rec = db.record(records[page])
            diag?.notePageBytes(rec.size)
            return decodeSampled(rec, targetW)
                ?: throw IllegalStateException("undecodable MOBI page")
        }
    }

    /** BUKA: pages served by offset/size over the random-access source. */
    private class BukaProvider(
        private val pfd: ParcelFileDescriptor,
        private val source: ZipByteSource,
        private val book: com.dannycom888.myreading.model.BukaBook,
        private val diag: com.dannycom888.myreading.model.OpenDiagnostic? = null,
    ) : ImagePageProvider {
        override val pageCount: Int get() = book.pages.size
        override fun loadPage(page: Int, targetW: Int): Bitmap {
            val bytes = BukaParser.pageBytes(source, book.pages[page])
            diag?.notePageBytes(bytes.size)
            return decodeSampled(bytes, targetW)
                ?: throw IllegalStateException("undecodable BUKA page")
        }

        override fun close() {
            try {
                pfd.close()
            } catch (t: Throwable) {
                // Already gone.
            }
        }
    }

    /**
     * Image EPUB (v1.0.14): pages are archive entries, inflated on
     * demand through the EPUB zip random-access machinery — a
     * comic's hundreds of page images are never materialised whole.
     */
    private class EpubProvider(
        private val pfd: ParcelFileDescriptor,
        private val source: ZipByteSource,
        private val entries: List<String>,
        private val diag: com.dannycom888.myreading.model.OpenDiagnostic? = null,
    ) : ImagePageProvider {
        override val pageCount: Int get() = entries.size
        override fun loadPage(page: Int, targetW: Int): Bitmap {
            val bytes = com.dannycom888.myreading.model.EpubParser.entryBytes(source, entries[page])
                ?: throw IllegalStateException("cannot read EPUB page")
            diag?.notePageBytes(bytes.size)
            return decodeSampled(bytes, targetW)
                ?: throw IllegalStateException("undecodable EPUB page")
        }

        override fun close() {
            try {
                pfd.close()
            } catch (t: Throwable) {
                // Already gone.
            }
        }
    }

    /** PSD: the merged composite is the book's single page. */
    private class PsdProvider(
        private val pfd: ParcelFileDescriptor,
        source: ZipByteSource,
        diag: com.dannycom888.myreading.model.OpenDiagnostic? = null,
    ) : ImagePageProvider {
        private val img = com.dannycom888.myreading.model.PsdParser.parse(source, MAX_PAGE_DIMENSION)

        init {
            // The composite IS the page source (there is no byte
            // array to count): record its dimensions as the
            // page-source observation.
            diag?.note("bytes", "composite ${img.width}x${img.height} px")
        }
        override val pageCount: Int get() = 1
        override fun loadPage(page: Int, targetW: Int): Bitmap {
            val bmp = Bitmap.createBitmap(
                img.pixels, img.width, img.height, Bitmap.Config.ARGB_8888
            )
            if (img.width <= targetW) return bmp
            val scaledH = (img.height.toFloat() * targetW / img.width).toInt().coerceAtLeast(1)
            return Bitmap.createScaledBitmap(bmp, targetW, scaledH, true)
        }

        override fun close() {
            try {
                pfd.close()
            } catch (t: Throwable) {
                // Already gone.
            }
        }
    }

    /**
     * Folder of images: the directory's image files in natural
     * order, handed in as child URIs — from the persisted page
     * table when it has them (primed by the scanner itself since
     * v1.0.16; see TreeDocs for why reconstructing the listing from
     * the stored URI through DocumentFile broke in v1.0.13–15),
     * else from a fresh DocumentsContract enumeration via
     * TreeDocs.listImageChildren. Pages decode straight from the
     * content stream with sampling — no whole-page byte copy first.
     */
    private class FolderProvider(
        private val resolver: android.content.ContentResolver,
        private val childUris: List<Uri>,
        private val diag: com.dannycom888.myreading.model.OpenDiagnostic? = null,
    ) : ImagePageProvider {
        override val pageCount: Int get() = childUris.size
        override fun loadPage(page: Int, targetW: Int): Bitmap {
            // v1.0.17 diagnostics: count the bytes the page's
            // streams actually deliver (bounds pass + decode pass)
            // so the open record can say how much was read before
            // a decode failed — 0 means the stream never opened.
            var counted = 0L
            val bmp = decodeSampledStream(
                {
                    resolver.openInputStream(childUris[page])?.let { raw ->
                        CountingInputStream(raw) { n -> counted += n }
                    }
                },
                targetW,
            )
            diag?.notePageBytes(counted.toInt())
            return bmp ?: throw IllegalStateException("undecodable page image")
        }
    }

    /** Pass-through stream that reports how many bytes were read. */
    private class CountingInputStream(
        input: java.io.InputStream,
        private val onCount: (Int) -> Unit,
    ) : java.io.FilterInputStream(input) {
        override fun read(): Int {
            val r = super.read()
            if (r >= 0) onCount(1)
            return r
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = super.read(b, off, len)
            if (n > 0) onCount(n)
            return n
        }
    }

    private lateinit var store: Store
    private lateinit var bookmarkExport: BookmarkExportHelper
    private lateinit var image: ImageView
    private lateinit var curlView: PageCurlView
    private lateinit var loadingView: View
    private lateinit var statusView: TextView
    private lateinit var topBar: LinearLayout
    private lateinit var bottomBar: LinearLayout
    private var barsVisible = true

    // Page-curl support (v1.0.14): decoded page bitmaps kept for
    // the current page ±1 so the curl's snapshot/render calls are
    // instant; neighbours are pre-decoded after every page change.
    private val decodedCache = LinkedHashMap<Int, Bitmap>()
    private val uiHandler = Handler(Looper.getMainLooper())
    private var lastTapAtMs = 0L
    private var pendingTap: Runnable? = null

    private var bookUri: String = ""
    private var provider: ImagePageProvider? = null
    private var pageCount = 0
    private var page = 0

    // Open diagnostics (v1.0.17): one record per open. The
    // first-render gate decides whether a page-load failure is an
    // OPEN failure (log + dialog) or a mid-book page failure (the
    // old toast + last-good-page fallback).
    private var openDiag: com.dannycom888.myreading.model.OpenDiagnostic? = null
    private var firstRenderPending = true

    private val matrix = Matrix()
    private var fitScale = 1f
    private var zoom = 1f // relative to fit
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var downTouchX = 0f
    private var downTouchY = 0f
    private var downTouchTime = 0L
    private var lastGoodPage = -1
    private var renderGen = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(filesDir)
        bookmarkExport = BookmarkExportHelper(this, store)
        bookUri = intent.getStringExtra(MainActivity.EXTRA_BOOK_URI).orEmpty()
        buildUi()
        val kind = intent.getStringExtra(EXTRA_KIND).orEmpty()
        val mobiRecords = intent.getIntArrayExtra(EXTRA_PAGE_RECORDS)?.toList()
        val epubEntries = intent.getStringArrayExtra(EXTRA_PAGE_ENTRIES)?.toList()
        val pageCache = com.dannycom888.myreading.data.ImagePageCache(filesDir)
        // The library entry carries the cache key (size/lastModified).
        val entry = store.books.firstOrNull { it.uriString == bookUri }
        // Open diagnostics (v1.0.17): stage markers from here to
        // the first rendered page. A failure anywhere in that span
        // is written out in full (OpenFailureLog) and summarised in
        // a dialog — the exception itself, not another inference.
        val diag = com.dannycom888.myreading.model.OpenDiagnostic(
            kind = kind,
            bookUri = bookUri,
            title = intent.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() }
                ?: entry?.title ?: "",
            appVersion = try {
                packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
            } catch (t: Throwable) {
                "?"
            },
        )
        openDiag = diag
        if (entry != null) {
            diag.note("entry", "found size=${entry.size} lastModified=${entry.lastModified}")
        } else {
            diag.note("entry", "missing from library index")
        }
        thread {
            var created: ImagePageProvider? = null
            var failureLogAt: String? = null
            try {
                created = when (kind) {
                    KIND_MOBI -> {
                        diag.note("records", "count=${mobiRecords?.size ?: 0}")
                        diag.begin("read")
                        val data = contentResolver.openInputStream(Uri.parse(bookUri))
                            ?.use { it.readBytes() }
                            ?: throw IllegalStateException("cannot open mobi")
                        diag.note("read", "bytes=${data.size}")
                        MobiProvider(data, mobiRecords ?: emptyList(), diag)
                    }
                    KIND_BUKA -> {
                        diag.begin("descriptor")
                        val pfd = contentResolver.openFileDescriptor(Uri.parse(bookUri), "r")
                            ?: throw IllegalStateException("no descriptor for buka")
                        val channel = FileInputStream(pfd.fileDescriptor).channel
                        val source = ChannelZipSource(channel)
                        // Page table from the persisted cache when
                        // this exact book version was parsed before;
                        // a miss parses (sampled validation, or the
                        // one-time FFD8 scan) and stores the table.
                        diag.begin("cache")
                        val cached = entry?.let {
                            pageCache.buka(bookUri, it.size, it.lastModified)
                        }
                        val book = if (cached != null) {
                            diag.note("cache", "hit pages=${cached.pages.size}")
                            cached
                        } else {
                            diag.note(
                                "cache",
                                if (entry == null) "skipped (no library entry)" else "miss",
                            )
                            diag.begin("parse")
                            BukaParser.parse(source).also { parsed ->
                                diag.note("parse", "pages=${parsed.pages.size}")
                                if (entry != null) {
                                    pageCache.putBuka(
                                        bookUri, entry.size, entry.lastModified, parsed
                                    )
                                }
                            }
                        }
                        BukaProvider(pfd, source, book, diag)
                    }
                    KIND_EPUB -> {
                        diag.note("entries", "count=${epubEntries?.size ?: 0}")
                        diag.begin("descriptor")
                        val pfd = contentResolver.openFileDescriptor(Uri.parse(bookUri), "r")
                            ?: throw IllegalStateException("no descriptor for epub")
                        val channel = FileInputStream(pfd.fileDescriptor).channel
                        EpubProvider(pfd, ChannelZipSource(channel), epubEntries ?: emptyList(), diag)
                    }
                    KIND_FOLDER -> {
                        // Child list from the persisted table when
                        // present; a miss lists the directory once
                        // (TreeDocs) and stores the result.
                        diag.begin("cache")
                        val cachedChildren = entry?.let {
                            pageCache.folderChildren(bookUri, it.size, it.lastModified)
                        }
                        val childUris = if (cachedChildren != null) {
                            diag.note("cache", "hit children=${cachedChildren.size}")
                            cachedChildren
                        } else {
                            diag.note(
                                "cache",
                                if (entry == null) "skipped (no library entry)" else "miss",
                            )
                            diag.begin("enumerate")
                            val listed = com.dannycom888.myreading.data.TreeDocs
                                .listImageChildren(this, Uri.parse(bookUri))
                                .map { it.toString() }
                            diag.note(
                                "enumerate",
                                "children=${listed.size} first=${listed.firstOrNull() ?: "-"}",
                            )
                            if (entry != null) {
                                pageCache.putFolderChildren(
                                    bookUri, entry.size, entry.lastModified, listed
                                )
                            }
                            listed
                        }
                        FolderProvider(
                            contentResolver, childUris.map { Uri.parse(it) }, diag
                        )
                    }
                    KIND_PSD -> {
                        diag.begin("parse")
                        val pfd = contentResolver.openFileDescriptor(Uri.parse(bookUri), "r")
                            ?: throw IllegalStateException("no descriptor for psd")
                        val channel = FileInputStream(pfd.fileDescriptor).channel
                        PsdProvider(pfd, ChannelZipSource(channel), diag)
                    }
                    else -> throw IllegalStateException("unknown image book kind")
                }
                diag.begin("provider")
                if (created.pageCount <= 0) throw IllegalStateException("no pages")
                diag.note("provider", "pages=${created.pageCount}")
            } catch (t: Throwable) {
                // Throwable, not Exception — the PDF reader's rule:
                // an Error on this thread must still land on the
                // visible failure path, never a silent black screen.
                // v1.0.17: the failure is recorded with its stage
                // and written to the log file HERE (background
                // thread) before the dialog shows it on the UI
                // thread — the record carries the exception's own
                // class/message/stack (a parser's own message, e.g.
                // the PSD 没有合成图 case, is part of it).
                diag.fail(t)
                try {
                    created?.close()
                } catch (ignored: Throwable) {
                    // Nothing left to guard.
                }
                created = null
                failureLogAt = com.dannycom888.myreading.data.OpenFailureLog
                    .append(this, filesDir, diag.formatFull())
            }
            val ready = created
            val logAt = failureLogAt
            runOnUiThread {
                if (ready == null) {
                    hideLoading()
                    showOpenFailureDialog(diag, logAt)
                    return@runOnUiThread
                }
                provider = ready
                pageCount = ready.pageCount
                page = PdfNav.clampPage(store.progress[bookUri]?.pdfPage ?: 0, pageCount)
                // Auto-open marker: successful open only (as everywhere).
                try {
                    store.markLastRead(bookUri)
                } catch (t: Throwable) {
                    // Best-effort; the book is already open.
                }
                image.post { renderPage() }
            }
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }
        image = ImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            scaleType = ImageView.ScaleType.MATRIX
            setOnTouchListener { _, ev -> onImageTouch(ev) }
        }
        // Simulated page curl (v1.0.14): an overlay the size of the
        // page area, visible only at fit scale with a book open —
        // there it owns the touches (drag/flick = curl turn, taps
        // via the host). Zoomed, it hides and the plain image touch
        // path (pinch/pan/double-tap) rules exactly as before; a
        // pinch that STARTS at fit scale escapes into that path via
        // PageCurlView's multi-touch escape.
        curlView = PageCurlView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            host = imageCurlHost
            multiTouchEscape = { ev -> onPinchTouch(ev) }
            backTint = 0xFF232323.toInt()
            visibility = View.GONE
        }
        // Loading indicator (v1.0.15): visible from the first frame,
        // before any provider IO starts, hidden when the first page
        // lands (or the open failure path ends the screen). The text
        // reader has had this since v1.0.7; this shell sat on a
        // plain black screen for the whole wait, which read as a
        // hang (perf/IMAGE_OPEN_PERF.md).
        loadingView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(android.widget.ProgressBar(this@ImageReaderActivity))
            addView(TextView(this@ImageReaderActivity).apply {
                setText(R.string.loading_book)
                setTextColor(Color.WHITE)
                textSize = 15f
                gravity = Gravity.CENTER
                setPadding(0, dp(12), 0, 0)
            })
        }
        val pageFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            setBackgroundColor(Color.BLACK)
            addView(image)
            addView(curlView)
            addView(
                loadingView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0xEE333333.toInt())
        }
        topBar.addView(TextView(this).apply {
            setText(R.string.back_to_shelf)
            setTextColor(Color.WHITE)
            textSize = 15f
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setOnClickListener { finish() }
        })
        topBar.addView(TextView(this).apply {
            text = intent.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() }
                ?: store.books.firstOrNull { it.uriString == bookUri }?.title
                ?: getString(R.string.app_name)
            setTextColor(Color.WHITE)
            textSize = 16f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
        })
        root.addView(topBar)
        root.addView(pageFrame)
        statusView = TextView(this).apply {
            setTextColor(Color.WHITE)
            setBackgroundColor(0xFF333333.toInt())
            textSize = 12f
            setPadding(dp(12), dp(3), dp(12), dp(3))
        }
        root.addView(statusView)
        bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(0xEE333333.toInt())
        }
        bottomBar.addView(barButton("‹") { turnPage(-1) })
        bottomBar.addView(barButton(R.string.bookmarks) { showBookmarks() })
        bottomBar.addView(barButton(R.string.add_bookmark) { addBookmark() })
        bottomBar.addView(barButton(R.string.exit) { finish() })
        bottomBar.addView(barButton("›") { turnPage(1) })
        root.addView(bottomBar)
        setContentView(root)
    }

    private fun barButton(resId: Int, action: () -> Unit): TextView =
        TextView(this).apply {
            setText(resId)
            setTextColor(Color.WHITE)
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(12), dp(8), dp(12))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { action() }
        }

    private fun barButton(text: String, action: () -> Unit): TextView =
        TextView(this).apply {
            this.text = text
            setTextColor(Color.WHITE)
            textSize = 20f
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { action() }
        }

    /**
     * Show the current page. A page already decoded (the pre-decoded
     * neighbours the curl turns to) applies immediately — v1.0.15:
     * renderPage used to ignore [decodedCache] and pay a second
     * full decode for exactly those pages. Anything else decodes
     * off the UI thread (a full comic page costs real time) and
     * applies if it is still the wanted page. A failed page falls
     * back to the last good one with the failure toast — the PDF
     * reader's contract.
     */
    private fun renderPage() {
        val p = provider ?: return
        if (page !in 0 until pageCount) return
        val gen = ++renderGen
        val target = page
        decodedCache[target]?.let { cached ->
            applyPageBitmap(target, cached, gen)
            return
        }
        val targetW = min(image.width.coerceAtLeast(1) * 2, 1800)
        // v1.0.17: the open's first page load is part of the
        // diagnostic record — its byte count is noted inside the
        // provider, its decode outcome here. A failure before
        // anything has rendered is an OPEN failure (log + dialog);
        // a later page's failure keeps the toast + fallback below.
        val diag = openDiag
        val firstAttempt = diag != null && firstRenderPending
        if (firstAttempt) diag?.begin("decode")
        thread {
            var loadError: Throwable? = null
            val bmp = try {
                p.loadPage(target, targetW)
            } catch (t: Throwable) {
                loadError = t
                null
            }
            var failureLogAt: String? = null
            if (bmp != null) {
                if (firstAttempt) diag?.note("decode", "${bmp.width}x${bmp.height}")
            } else if (firstAttempt && diag != null) {
                diag.fail(
                    loadError
                        ?: IllegalStateException("undecodable first page")
                )
                failureLogAt = com.dannycom888.myreading.data.OpenFailureLog
                    .append(this, filesDir, diag.formatFull())
            }
            val logAt = failureLogAt
            runOnUiThread {
                if (bmp != null) {
                    applyPageBitmap(target, bmp, gen)
                } else {
                    if (isFinishing || isDestroyed || gen != renderGen) return@runOnUiThread
                    hideLoading()
                    if (firstAttempt && lastGoodPage < 0 && diag != null) {
                        firstRenderPending = false
                        showOpenFailureDialog(diag, logAt)
                        return@runOnUiThread
                    }
                    Toast.makeText(this, R.string.load_fail, Toast.LENGTH_LONG).show()
                    if (lastGoodPage >= 0 && lastGoodPage != page) {
                        page = lastGoodPage
                        renderPage()
                    }
                }
            }
        }
    }

    /** Put a decoded page on screen (UI thread, still-current gen only). */
    private fun applyPageBitmap(target: Int, bmp: Bitmap, gen: Int) {
        if (isFinishing || isDestroyed || gen != renderGen) return
        firstRenderPending = false // something rendered: the open succeeded
        hideLoading()
        image.setImageBitmap(bmp)
        resetMatrix(bmp.width, bmp.height)
        lastGoodPage = target
        updateStatus()
        saveProgress()
        cacheDecodedPage(target, bmp)
        predecodeNeighbors(target)
        updateCurlVisibility()
    }

    private fun hideLoading() {
        if (::loadingView.isInitialized) loadingView.visibility = View.GONE
    }

    /**
     * The v1.0.17 open-failure surface: a dialog with the short
     * diagnostic (failing stage + exception class + message) and
     * the path of the full record, instead of the bare
     * 「这本书打开失败」 toast — the user can screenshot it, and
     * the log file carries the rest. Dismissing (or cancelling)
     * leaves the reader, exactly as the old toast+finish did. If
     * the dialog itself cannot show, fall back to the old
     * behaviour so the reader never strands on a black screen.
     */
    private fun showOpenFailureDialog(
        diag: com.dannycom888.myreading.model.OpenDiagnostic,
        logAt: String?,
    ) {
        if (isFinishing || isDestroyed) {
            finish()
            return
        }
        val msg = StringBuilder(diag.formatShort())
        if (logAt != null) {
            msg.append("\n\n").append(getString(R.string.open_diag_log_line, logAt))
        }
        try {
            AlertDialog.Builder(this)
                .setTitle(R.string.open_diag_title)
                .setMessage(msg.toString())
                .setPositiveButton(R.string.ok) { _, _ -> finish() }
                .setOnCancelListener { finish() }
                .show()
        } catch (t: Throwable) {
            Toast.makeText(this, diag.formatShort(), Toast.LENGTH_LONG).show()
            finish()
        }
    }

    private fun resetMatrix(bmpW: Int, bmpH: Int) {
        val viewW = image.width.toFloat().coerceAtLeast(1f)
        val viewH = image.height.toFloat().coerceAtLeast(1f)
        fitScale = min(viewW / bmpW, viewH / bmpH)
        zoom = 1f
        matrix.reset()
        matrix.postScale(fitScale, fitScale)
        matrix.postTranslate((viewW - bmpW * fitScale) / 2f, (viewH - bmpH * fitScale) / 2f)
        image.imageMatrix = matrix
    }

    private fun updateStatus() {
        val pct = PdfNav.percent(page, pageCount)
        statusView.text = "%s   %.1f%%".format(getString(R.string.page_label, page + 1, pageCount), pct)
    }

    private fun saveProgress() {
        if (pageCount == 0) return
        store.progress[bookUri] = Progress(
            pdfPage = page,
            percent = PdfNav.percent(page, pageCount),
        )
        store.saveProgress()
    }

    private fun turnPage(dir: Int) {
        val target = PdfNav.turnTarget(page, dir, pageCount) ?: return
        page = target
        renderPage()
    }

    // ------------------------------------------------------------ page curl

    /**
     * The curl overlay owns touches only at fit scale with a book
     * open; zoomed (or still loading) the plain image touch path
     * rules. Called at gesture/page boundaries, never mid-stream.
     */
    private fun updateCurlVisibility() {
        if (!::curlView.isInitialized) return
        val show = provider != null && zoom <= 1.01f
        curlView.visibility = if (show) View.VISIBLE else View.GONE
    }

    private fun pageTargetW(): Int = min(image.width.coerceAtLeast(1) * 2, 1800)

    /** Keep [bmp] for curl snapshots; only the ±1 window is held. */
    private fun cacheDecodedPage(p: Int, bmp: Bitmap) {
        decodedCache[p] = bmp
        val it = decodedCache.keys.iterator()
        while (it.hasNext()) {
            if (kotlin.math.abs(it.next() - p) > 1) it.remove()
        }
    }

    /** Decode the neighbouring pages off-thread so a curl turn is instant. */
    private fun predecodeNeighbors(around: Int) {
        val p = provider ?: return
        val targetW = pageTargetW()
        for (n in intArrayOf(around - 1, around + 1)) {
            if (n !in 0 until pageCount || decodedCache.containsKey(n)) continue
            thread {
                val bmp = try {
                    p.loadPage(n, targetW)
                } catch (t: Throwable) {
                    null
                }
                if (bmp != null) {
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed && provider === p) {
                            if (kotlin.math.abs(n - page) <= 1) decodedCache[n] = bmp
                        }
                    }
                }
            }
        }
    }

    /** Synchronous decode for a curl target the pre-decode missed. */
    private fun decodePageBlocking(p: Int): Bitmap? {
        val prov = provider ?: return null
        if (p !in 0 until pageCount) return null
        val bmp = try {
            prov.loadPage(p, pageTargetW())
        } catch (t: Throwable) {
            null
        }
        if (bmp != null) cacheDecodedPage(p, bmp)
        return bmp
    }

    /**
     * A page bitmap composed onto the page area exactly as the fit
     * transform shows it (black letterbox) — the curl view warps
     * view-sized bitmaps, and the compositions it receives are
     * fresh bitmaps it may recycle.
     */
    private fun composePageBitmap(src: Bitmap): Bitmap? {
        val vw = curlView.width
        val vh = curlView.height
        if (vw <= 0 || vh <= 0 || src.width <= 0 || src.height <= 0) return null
        return try {
            val out = Bitmap.createBitmap(vw, vh, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            canvas.drawColor(Color.BLACK)
            val s = min(vw.toFloat() / src.width, vh.toFloat() / src.height)
            val dw = src.width * s
            val dh = src.height * s
            canvas.drawBitmap(
                src, null,
                RectF((vw - dw) / 2f, (vh - dh) / 2f, (vw + dw) / 2f, (vh + dh) / 2f),
                Paint(Paint.FILTER_BITMAP_FLAG)
            )
            out
        } catch (t: Throwable) {
            null
        }
    }

    private val imageCurlHost = object : PageCurlView.Host {
        override fun canTurn(dir: Int): Boolean =
            provider != null && page + dir in 0 until pageCount

        override fun peekTargetPage(dir: Int): Pair<Int, Int>? =
            if (canTurn(dir)) Pair(0, page + dir) else null

        override fun snapshotCurrentPage(): Bitmap? {
            val bmp = (image.drawable as? BitmapDrawable)?.bitmap ?: return null
            return composePageBitmap(bmp)
        }

        override fun renderPage(chapter: Int, page: Int): Bitmap? {
            val decoded = decodedCache[page] ?: decodePageBlocking(page) ?: return null
            return composePageBitmap(decoded)
        }

        override fun commitTurn(target: Pair<Int, Int>) {
            page = target.second
            renderPage()
        }

        override fun onCenterTap() = toggleBars()

        override fun onTap(x: Float, y: Float): Boolean {
            handleImageTap(x, y)
            return true
        }

        override fun onLongPressSelect(x: Float, y: Float) {
            // Image pages have no text to select; a still press is
            // simply swallowed, as the old GestureDetector path did.
        }
    }

    /**
     * Tap disambiguation for the curl overlay: a single tap turns
     * (or toggles the bars) only once a second tap is ruled out —
     * a double tap zooms instead, the behaviour the pre-curl
     * GestureDetector path had. The delay is the standard 300 ms
     * double-tap window.
     */
    private fun handleImageTap(x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        if (now - lastTapAtMs <= DOUBLE_TAP_WINDOW_MS) {
            cancelPendingTap()
            lastTapAtMs = 0L
            doubleTapZoom(x, y)
        } else {
            lastTapAtMs = now
            val action = Runnable {
                pendingTap = null
                performImageTap(x, y)
            }
            pendingTap = action
            uiHandler.postDelayed(action, DOUBLE_TAP_WINDOW_MS)
        }
    }

    private fun cancelPendingTap() {
        pendingTap?.let { uiHandler.removeCallbacks(it) }
        pendingTap = null
    }

    private fun performImageTap(x: Float, y: Float) {
        if (provider == null || curlView.visibility != View.VISIBLE) return
        if (curlView.isBusy()) return // a newer gesture owns the page
        when (PdfNav.tapZone(x, image.width)) {
            -1 -> curlView.tapTurnAnimated(-1)
            1 -> curlView.tapTurnAnimated(1)
            else -> toggleBars()
        }
    }

    /** Double-tap at fit scale: zoom to the tap point (or back). */
    private fun doubleTapZoom(x: Float, y: Float) {
        if (zoom > 1.01f) {
            image.drawable?.let { resetMatrix(it.intrinsicWidth, it.intrinsicHeight) }
        } else {
            zoom = 2.2f
            applyZoom(x, y, 2.2f)
        }
        updateCurlVisibility()
    }

    /**
     * The pinch stream handed over by the curl view's multi-touch
     * escape: scale + (once zoomed) one-finger pan, nothing else —
     * no tap zones and no swipe turns from a pinch's remains.
     */
    private fun onPinchTouch(ev: MotionEvent): Boolean {
        cancelPendingTap()
        scaleDetector.onTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                lastTouchX = ev.x; lastTouchY = ev.y
            }
            MotionEvent.ACTION_MOVE -> {
                if (zoom > 1.01f && ev.pointerCount == 1 && !scaleDetector.isInProgress) {
                    matrix.postTranslate(ev.x - lastTouchX, ev.y - lastTouchY)
                    image.imageMatrix = matrix
                }
                lastTouchX = ev.x; lastTouchY = ev.y
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> updateCurlVisibility()
        }
        return true
    }

    /** Centre-tap bar toggle — identical contract to the PDF reader. */
    private fun toggleBars() {
        barsVisible = !barsVisible
        val v = if (barsVisible) View.VISIBLE else View.GONE
        topBar.visibility = v
        statusView.visibility = v
        bottomBar.visibility = v
        image.post {
            val d = image.drawable ?: return@post
            if (zoom <= 1.01f) resetMatrix(d.intrinsicWidth, d.intrinsicHeight)
        }
    }

    // ------------------------------------------------------------ zoom / touch

    private val scaleDetector by lazy {
        ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                zoom = (zoom * detector.scaleFactor).coerceIn(1f, 4f)
                applyZoom(detector.focusX, detector.focusY, detector.scaleFactor)
                return true
            }
        })
    }

    private val gestureDetector by lazy {
        GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (zoom > 1.01f) {
                    image.drawable?.let { resetMatrix(it.intrinsicWidth, it.intrinsicHeight) }
                } else {
                    zoom = 2.2f
                    applyZoom(e.x, e.y, 2.2f)
                }
                return true
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                when (PdfNav.tapZone(e.x, image.width)) {
                    -1 -> if (zoom <= 1.01f) turnPage(-1)
                    1 -> if (zoom <= 1.01f) turnPage(1)
                    else -> toggleBars()
                }
                return true
            }
        })
    }

    private fun applyZoom(focusX: Float, focusY: Float, factor: Float) {
        val d = image.drawable ?: return
        matrix.postScale(factor, factor, focusX, focusY)
        if (zoom <= 1.001f) {
            resetMatrix(d.intrinsicWidth, d.intrinsicHeight)
            return
        }
        image.imageMatrix = matrix
    }

    private fun onImageTouch(ev: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(ev)
        gestureDetector.onTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchX = ev.x; lastTouchY = ev.y
                downTouchX = ev.x; downTouchY = ev.y
                downTouchTime = ev.eventTime
            }
            MotionEvent.ACTION_MOVE -> {
                if (zoom > 1.01f && ev.pointerCount == 1 && !scaleDetector.isInProgress) {
                    matrix.postTranslate(ev.x - lastTouchX, ev.y - lastTouchY)
                    image.imageMatrix = matrix
                }
                lastTouchX = ev.x; lastTouchY = ev.y
            }
            MotionEvent.ACTION_UP -> {
                if (zoom <= 1.01f && ev.pointerCount == 1 && !scaleDetector.isInProgress) {
                    val dir = PdfNav.swipeTurn(
                        dx = ev.x - downTouchX,
                        dy = ev.y - downTouchY,
                        durationMs = (ev.eventTime - downTouchTime).coerceAtLeast(0L),
                        flickMinPx = dp(24).toFloat(),
                        swipeMinPx = dp(40).toFloat(),
                        flickVelocityPx = dp(275).toFloat(),
                    )
                    if (dir != 0) turnPage(dir)
                }
                // A pinch or double-tap may have landed back at fit
                // scale: the curl overlay returns (or stays hidden).
                updateCurlVisibility()
            }
        }
        return true
    }

    // --------------------------------------------------------------- bookmarks

    private fun addBookmark() {
        val label = getString(R.string.page_label, page + 1, pageCount)
        val b = Bookmark(
            bookId = bookUri,
            chapterIndex = 0,
            charOffset = 0,
            pdfPage = page,
            chapterTitle = label,
            snippet = "",
            percent = PdfNav.percent(page, pageCount),
            createdAt = System.currentTimeMillis(),
        )
        store.bookmarks.add(b)
        store.saveBookmarks()
        Toast.makeText(this, R.string.bookmark_added, Toast.LENGTH_SHORT).show()
        val title = intent.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() }
            ?: store.books.firstOrNull { it.uriString == bookUri }?.title ?: ""
        bookmarkExport.afterBookmarkAdded(b, title)
    }

    private fun showBookmarks() {
        val mine = store.bookmarksOf(bookUri).sortedBy { it.pdfPage }
        val container = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        container.addView(TextView(this).apply {
            setText(R.string.bookmark_export_all)
            textSize = 15f
            setTextColor(0xFF1E88E5.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(4))
            setOnClickListener { bookmarkExport.exportAll() }
        })
        container.addView(TextView(this).apply {
            setText(bookmarkExport.folderStatusRes())
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(0, dp(2), 0, dp(10))
            if (bookmarkExport.folderStatusTappable()) {
                setOnClickListener { bookmarkExport.pickFolder() }
            }
        })
        if (mine.isEmpty()) {
            container.addView(TextView(this).apply {
                setText(R.string.no_bookmarks)
                gravity = Gravity.CENTER
                setPadding(0, dp(6), 0, dp(16))
            })
            AlertDialog.Builder(this).setTitle(R.string.bookmarks).setView(container)
                .setPositiveButton(R.string.ok, null).show()
            return
        }
        val list = ListView(this)
        list.adapter = ArrayAdapter(
            this, android.R.layout.simple_list_item_1,
            mine.map { "%s  %.1f%%".format(it.chapterTitle, it.percent) }
        )
        list.setOnItemClickListener { _, _, pos, _ ->
            page = PdfNav.clampPage(mine[pos].pdfPage, pageCount)
            renderPage()
        }
        list.setOnItemLongClickListener { _, _, pos, _ ->
            AlertDialog.Builder(this)
                .setMessage(R.string.delete_bookmark_q)
                .setPositiveButton(R.string.ok) { _, _ ->
                    store.bookmarks.remove(mine[pos])
                    store.saveBookmarks()
                    Toast.makeText(this, R.string.bookmark_deleted, Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
            true
        }
        container.addView(list)
        AlertDialog.Builder(this).setTitle(R.string.bookmarks).setView(container)
            .setPositiveButton(R.string.ok, null).show()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (::bookmarkExport.isInitialized) {
            bookmarkExport.onActivityResult(requestCode, resultCode, data)
        }
    }

    override fun onPause() {
        super.onPause()
        saveProgress()
    }

    override fun onDestroy() {
        renderGen++ // in-flight decodes must not touch a dead view
        cancelPendingTap()
        try {
            provider?.close()
        } catch (t: Throwable) {
            // Already gone.
        }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_KIND = "image_kind"
        const val EXTRA_PAGE_RECORDS = "image_page_records"
        const val EXTRA_PAGE_ENTRIES = "image_page_entries"
        const val EXTRA_TITLE = "image_title"
        const val KIND_MOBI = "mobi"
        const val KIND_BUKA = "buka"
        const val KIND_FOLDER = "folder"
        const val KIND_PSD = "psd"
        const val KIND_EPUB = "epub"

        /** PSD composites decode capped at this on either axis. */
        private const val MAX_PAGE_DIMENSION = 2048

        /** Single/double tap disambiguation window for curl taps. */
        private const val DOUBLE_TAP_WINDOW_MS = 300L

        /** Bounds pass, then a sampled decode toward [targetW] px wide. */
        private fun decodeSampled(bytes: ByteArray, targetW: Int): Bitmap? {
            if (bytes.isEmpty()) return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val opts = BitmapFactory.Options().apply {
                inSampleSize = ImageBooks.sampleForWidth(bounds.outWidth, bounds.outHeight, targetW)
            }
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        }

        /**
         * [decodeSampled] over a fresh stream per pass (v1.0.15,
         * folder pages): the bounds pass and the sampled decode each
         * open the page's stream — the page bytes are never copied
         * whole into memory first.
         */
        private fun decodeSampledStream(
            open: () -> java.io.InputStream?,
            targetW: Int,
        ): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            try {
                open()?.use { BitmapFactory.decodeStream(it, null, bounds) }
            } catch (t: Throwable) {
                return null
            }
            // With inJustDecodeBounds=true, decodeStream returns null BY
            // DESIGN even on success — only the Options out* fields are
            // set. Judge the bounds pass by the dims alone (as
            // [decodeSampled] and Covers do). Checking the return value
            // here made every folder page "undecodable" (v1.0.18 fix;
            // the v1.0.17 device log showed the failure at exactly the
            // bounds pass's 1024 bytes).
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val opts = BitmapFactory.Options().apply {
                inSampleSize = ImageBooks.sampleForWidth(bounds.outWidth, bounds.outHeight, targetW)
            }
            return try {
                open()?.use { BitmapFactory.decodeStream(it, null, opts) }
            } catch (t: Throwable) {
                null
            }
        }
    }
}
