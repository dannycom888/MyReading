package com.dannycom888.myreading.ui

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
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
import com.dannycom888.myreading.R
import com.dannycom888.myreading.data.Bookmark
import com.dannycom888.myreading.data.Progress
import com.dannycom888.myreading.data.Store
import com.dannycom888.myreading.model.PdfNav
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.min

/**
 * PDF reader on android.graphics.pdf.PdfRenderer only. Fixed layout:
 * font/theme settings do not apply; no TTS. Progress and bookmarks are
 * page numbers. Pinch / double-tap zoom; when not zoomed, a horizontal
 * swipe or light flick turns the page (v1.0.7 — previously ONLY tap
 * zones and the bottom buttons turned pages, so a flick did nothing
 * at all), as do tap zones and the ‹ › buttons. A tap in the centre
 * third toggles the top/bottom bars (they start visible). All
 * navigation decisions go through [PdfNav] so they are unit-tested.
 */
class PdfReaderActivity : BaseActivity() {

    private lateinit var store: Store
    private lateinit var bookmarkExport: BookmarkExportHelper
    private lateinit var image: ImageView
    private lateinit var statusView: TextView
    private lateinit var topBar: LinearLayout
    private lateinit var bottomBar: LinearLayout
    private var barsVisible = true

    private var bookUri: String = ""
    private var pfd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(filesDir)
        bookmarkExport = BookmarkExportHelper(this, store)
        bookUri = intent.getStringExtra(MainActivity.EXTRA_BOOK_URI).orEmpty()
        buildUi()
        thread {
            var ok = false
            try {
                pfd = contentResolver.openFileDescriptor(Uri.parse(bookUri), "r")
                val r = pfd?.let { PdfRenderer(it) }
                renderer = r
                pageCount = r?.pageCount ?: 0
                ok = pageCount > 0
            } catch (t: Throwable) {
                // Not just Exception: an Error here (OOM on a huge
                // manual, a native renderer failure) used to kill
                // this thread before runOnUiThread, leaving a black
                // screen with no message and no way out — the same
                // silent-death class as the giant-EPUB bug.
                ok = false
            }
            runOnUiThread {
                if (!ok) {
                    Toast.makeText(this, R.string.load_fail, Toast.LENGTH_LONG).show()
                    finish()
                    return@runOnUiThread
                }
                page = PdfNav.clampPage(store.progress[bookUri]?.pdfPage ?: 0, pageCount)
                // v1.0.8 auto-open marker (successful open only,
                // same rule as the text reader).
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
        // Top info bar (Feature 6, v1.0.8): a slim row at the top —
        // back to the shelf (finish(), same as the bottom row's
        // 退出) plus the book's title, one line, ellipsised. Styled
        // like the bottom button row. It started out always-on;
        // the bars now toggle together on a centre tap (see
        // toggleBars) — visible at open, hidden for full-height
        // reading, exactly like the text reader's menu.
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
            text = store.books.firstOrNull { it.uriString == bookUri }?.title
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
     * Render the current page, guarded end to end: a renderer or
     * bitmap failure on one page (corrupt page object, OOM on a huge
     * scanned sheet) must surface as a message and fall back to the
     * last page that rendered — never crash the reader mid-book.
     */
    private fun renderPage() {
        try {
            renderPageOrThrow()
            lastGoodPage = page
        } catch (t: Throwable) {
            Toast.makeText(this, R.string.load_fail, Toast.LENGTH_LONG).show()
            if (lastGoodPage >= 0 && lastGoodPage != page) {
                page = lastGoodPage
                try {
                    renderPageOrThrow()
                    lastGoodPage = page
                } catch (t2: Throwable) {
                    // The fallback page failing too leaves the last
                    // bitmap on screen; the toast already explained.
                }
            }
        }
    }

    private fun renderPageOrThrow() {
        val r = renderer ?: return
        if (page !in 0 until pageCount) return
        r.openPage(page).use { pdfPage ->
            val viewW = image.width.coerceAtLeast(1)
            val targetW = min(viewW * 2, 1800)
            val scale = targetW.toFloat() / pdfPage.width
            val bmp = Bitmap.createBitmap(
                targetW, (pdfPage.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888
            )
            bmp.eraseColor(Color.WHITE)
            pdfPage.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            image.setImageBitmap(bmp)
            resetMatrix(bmp.width, bmp.height)
        }
        updateStatus()
        saveProgress()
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

    /**
     * Centre-tap chrome toggle: the top info bar, the page-label
     * line and the bottom button row hide and show together, the
     * PDF reader's analogue of the text reader's menu toggle (the
     * user: the black bars "不能收进" — could not be put away).
     * The image view carries layout weight 1, so GONE chrome hands
     * it the full view height on the next layout pass; the posted
     * refit then re-fits an unzoomed page to the new area. A
     * zoomed page keeps its matrix exactly — pan/zoom state is
     * not the toggle's business. Same page throughout: the bitmap
     * is not re-rendered.
     */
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
                // Zone decision is PdfNav.tapZone (unit-tested):
                // left / right thirds turn pages (unzoomed only,
                // as before); the centre third toggles the bars.
                // This callback is the "genuine quick tap" gate —
                // GestureDetector withholds it while a drag is in
                // progress and after a second tap lands (double-
                // tap zoom), and a pinch (two pointers) never
                // produces one — so zoom and pan can never toggle
                // the bars, and a page-turn swipe (ACTION_UP path)
                // never reaches here either.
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
        // Recompute the matrix around the fit transform with a zoom factor.
        val d = image.drawable ?: return
        val viewW = image.width.toFloat()
        val viewH = image.height.toFloat()
        val baseScale = fitScale * zoom
        // Keep the focus point stable approximately by scaling about it
        // from the current matrix.
        matrix.postScale(factor, factor, focusX, focusY)
        // Clamp absurd drift: if zoom is back to 1, snap to fit.
        if (zoom <= 1.001f) {
            resetMatrix(d.intrinsicWidth, d.intrinsicHeight)
            return
        }
        image.imageMatrix = matrix
        @Suppress("UNUSED_EXPRESSION") viewW
        @Suppress("UNUSED_EXPRESSION") viewH
        @Suppress("UNUSED_EXPRESSION") baseScale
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
                // Swipe / flick page turning (v1.0.7): the gesture
                // every other reader — and this app's text mode —
                // turns pages with. It did not exist here at all, so
                // flicking a PDF page was a dead gesture. Only when
                // not zoomed and not mid-pinch; a qualifying swipe
                // moves far enough that the tap-zone handler in the
                // GestureDetector (which needs a near-stationary tap)
                // never also fires for the same gesture.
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
        // v1.0.10: also drop a .mrb file into the MyReading folder.
        val title = store.books.firstOrNull { it.uriString == bookUri }?.title ?: ""
        bookmarkExport.afterBookmarkAdded(b, title)
    }

    private fun showBookmarks() {
        val mine = store.bookmarksOf(bookUri).sortedBy { it.pdfPage }
        val container = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // v1.0.10 bookmark files: backfill export + folder status —
        // shown even when THIS book has no bookmarks yet, because
        // the export covers every book in the app.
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
        try {
            renderer?.close()
        } catch (e: Exception) {
        }
        try {
            pfd?.close()
        } catch (e: Exception) {
        }
        super.onDestroy()
    }

    @Suppress("UNUSED")
    private fun maxZoomGuard(): Float = max(zoom, 1f)
}
