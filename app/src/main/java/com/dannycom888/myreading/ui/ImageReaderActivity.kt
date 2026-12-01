package com.dannycom888.myreading.ui

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.documentfile.provider.DocumentFile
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
 * text: image-mode MOBI comics, BUKA packages, and folders of page
 * images. The shell is the PDF reader's — same matrix zoom/pan
 * (zoom is a hard requirement: the user rejected Moon+'s MOBI
 * comic rendering precisely because it cannot zoom), same
 * [PdfNav] tap zones including the centre-tap bar toggle, same
 * page label, and progress/bookmarks in the shared pdfPage fields.
 * Only the page source differs, behind [ImagePageProvider]:
 * pages are decoded lazily, downsampled toward the view width.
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
    private class MobiProvider(data: ByteArray, records: List<Int>) : ImagePageProvider {
        private val db = MobiParser.palmDb(data)
        private val records = records.filter { it in db.recordOffsets.indices }
        override val pageCount: Int get() = records.size
        override fun loadPage(page: Int, targetW: Int): Bitmap =
            decodeSampled(db.record(records[page]), targetW)
                ?: throw IllegalStateException("undecodable MOBI page")
    }

    /** BUKA: pages served by offset/size over the random-access source. */
    private class BukaProvider(
        private val pfd: ParcelFileDescriptor,
        private val source: ZipByteSource,
    ) : ImagePageProvider {
        private val book = BukaParser.parse(source)
        override val pageCount: Int get() = book.pages.size
        override fun loadPage(page: Int, targetW: Int): Bitmap =
            decodeSampled(BukaParser.pageBytes(source, book.pages[page]), targetW)
                ?: throw IllegalStateException("undecodable BUKA page")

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
    ) : ImagePageProvider {
        private val img = com.dannycom888.myreading.model.PsdParser.parse(source, MAX_PAGE_DIMENSION)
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

    /** Folder of images: the directory's image files, natural order. */
    private class FolderProvider(context: Context, dirUri: Uri) : ImagePageProvider {
        private val resolver = context.contentResolver
        private val files: List<DocumentFile> =
            (DocumentFile.fromSingleUri(context, dirUri)?.listFiles()?.toList()
                ?: emptyList())
                .filter { it.isFile && ImageBooks.isImageFile(it.name ?: "") }
                .sortedWith(compareBy(ImageBooks.NATURAL_ORDER) { it.name ?: "" })

        override val pageCount: Int get() = files.size
        override fun loadPage(page: Int, targetW: Int): Bitmap {
            val bytes = resolver.openInputStream(files[page].uri)?.use { it.readBytes() }
                ?: throw IllegalStateException("cannot open page image")
            return decodeSampled(bytes, targetW)
                ?: throw IllegalStateException("undecodable page image")
        }
    }

    private lateinit var store: Store
    private lateinit var bookmarkExport: BookmarkExportHelper
    private lateinit var image: ImageView
    private lateinit var statusView: TextView
    private lateinit var topBar: LinearLayout
    private lateinit var bottomBar: LinearLayout
    private var barsVisible = true

    private var bookUri: String = ""
    private var provider: ImagePageProvider? = null
    private var pageCount = 0
    private var page = 0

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
        thread {
            var created: ImagePageProvider? = null
            var openError: String? = null
            try {
                created = when (kind) {
                    KIND_MOBI -> {
                        val data = contentResolver.openInputStream(Uri.parse(bookUri))
                            ?.use { it.readBytes() }
                            ?: throw IllegalStateException("cannot open mobi")
                        MobiProvider(data, mobiRecords ?: emptyList())
                    }
                    KIND_BUKA -> {
                        val pfd = contentResolver.openFileDescriptor(Uri.parse(bookUri), "r")
                            ?: throw IllegalStateException("no descriptor for buka")
                        val channel = FileInputStream(pfd.fileDescriptor).channel
                        BukaProvider(pfd, ChannelZipSource(channel))
                    }
                    KIND_FOLDER -> FolderProvider(this, Uri.parse(bookUri))
                    KIND_PSD -> {
                        val pfd = contentResolver.openFileDescriptor(Uri.parse(bookUri), "r")
                            ?: throw IllegalStateException("no descriptor for psd")
                        val channel = FileInputStream(pfd.fileDescriptor).channel
                        PsdProvider(pfd, ChannelZipSource(channel))
                    }
                    else -> throw IllegalStateException("unknown image book kind")
                }
                if (created.pageCount <= 0) throw IllegalStateException("no pages")
            } catch (t: Throwable) {
                // Throwable, not Exception — the PDF reader's rule:
                // an Error on this thread must still land on the
                // visible failure path, never a silent black screen.
                // A parser's own message wins when it has one (the
                // PSD 没有合成图 case must say exactly that).
                openError = t.message?.takeIf { it.isNotBlank() }
                try {
                    created?.close()
                } catch (ignored: Throwable) {
                    // Nothing left to guard.
                }
                created = null
            }
            val ready = created
            val failureMessage = openError
            runOnUiThread {
                if (ready == null) {
                    Toast.makeText(
                        this, failureMessage ?: getString(R.string.load_fail),
                        Toast.LENGTH_LONG
                    ).show()
                    finish()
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
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            scaleType = ImageView.ScaleType.MATRIX
            setOnTouchListener { _, ev -> onImageTouch(ev) }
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
        root.addView(image)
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
     * Decode the current page off the UI thread (a full comic page
     * costs real time), then apply it if it is still the wanted
     * page. A failed page falls back to the last good one with the
     * failure toast — the PDF reader's contract.
     */
    private fun renderPage() {
        val p = provider ?: return
        if (page !in 0 until pageCount) return
        val gen = ++renderGen
        val target = page
        val targetW = min(image.width.coerceAtLeast(1) * 2, 1800)
        thread {
            val bmp = try {
                p.loadPage(target, targetW)
            } catch (t: Throwable) {
                null
            }
            runOnUiThread {
                if (isFinishing || isDestroyed || gen != renderGen) return@runOnUiThread
                if (bmp != null) {
                    image.setImageBitmap(bmp)
                    resetMatrix(bmp.width, bmp.height)
                    lastGoodPage = target
                    updateStatus()
                    saveProgress()
                } else {
                    Toast.makeText(this, R.string.load_fail, Toast.LENGTH_LONG).show()
                    if (lastGoodPage >= 0 && lastGoodPage != page) {
                        page = lastGoodPage
                        renderPage()
                    }
                }
            }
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
        const val EXTRA_TITLE = "image_title"
        const val KIND_MOBI = "mobi"
        const val KIND_BUKA = "buka"
        const val KIND_FOLDER = "folder"
        const val KIND_PSD = "psd"

        /** PSD composites decode capped at this on either axis. */
        private const val MAX_PAGE_DIMENSION = 2048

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
    }
}
