package com.dannycom888.myreading.ui

import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.dannycom888.myreading.R
import com.dannycom888.myreading.data.Bookmark
import com.dannycom888.myreading.data.Progress
import com.dannycom888.myreading.data.Store
import com.dannycom888.myreading.model.BookFormat
import com.dannycom888.myreading.model.Chapter
import com.dannycom888.myreading.model.ChapterSplitter
import com.dannycom888.myreading.model.EpubParser
import com.dannycom888.myreading.model.LangDetect
import com.dannycom888.myreading.model.LineMeasurer
import com.dannycom888.myreading.model.Paginator
import com.dannycom888.myreading.model.TextCodec
import com.dannycom888.myreading.model.TtsVoiceFilter
import com.dannycom888.myreading.model.VoiceInfo
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * TXT / EPUB text reader. Progress is a (chapterIndex, charOffset) pair —
 * pagination is recomputed from the offset whenever font settings change,
 * so the reading place survives every settings change.
 */
class ReaderActivity : BaseActivity() {

    private lateinit var store: Store
    private lateinit var pageView: TextView
    private lateinit var curlView: PageCurlView
    private lateinit var statusView: TextView
    private lateinit var menuBar: LinearLayout
    private lateinit var slider: SeekBar
    private lateinit var ttsBtn: TextView
    private lateinit var loadingView: View

    private var bookUri: String = ""
    private var bookTitle: String = ""
    private var fullText: String = ""
    private var chapters: List<Chapter> = emptyList()
    private var chapter = 0
    private var page = 0
    private val pageCache = HashMap<Int, List<Int>>()
    private var totalPages = -1
    private var loaded = false
    private var menuVisible = false

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var ttsPlaying = false
    private var onTtsReady: (() -> Unit)? = null

    private companion object {
        /** Utterance id for voice-picker previews (never a book page). */
        const val PREVIEW_ID = "voice-preview"

        /**
         * Largest EPUB opened through the non-seekable stream
         * fallback (whole-file read). Anything bigger must come
         * through the file descriptor — or fail visibly.
         */
        const val MAX_STREAM_EPUB_BYTES = 32L * 1024 * 1024
    }

    private data class ThemeColors(val bg: Int, val fg: Int)

    private fun themeColors(): ThemeColors = when (store.settings.theme) {
        // Soft paper white — pure #FFFFFF glares; text colour unchanged.
        "white" -> ThemeColors(0xFFFAF6EC.toInt(), 0xFF222222.toInt())
        "green" -> ThemeColors(0xFFCCE8CF.toInt(), 0xFF223322.toInt())
        "night" -> ThemeColors(Color.BLACK, 0xFFB0B0B0.toInt())
        // Default: pale-yellow aged book paper （淡黄色旧书）, light — not tan.
        else -> ThemeColors(0xFFF6F0DB.toInt(), 0xFF3B2F2F.toInt())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(filesDir)
        bookUri = intent.getStringExtra(MainActivity.EXTRA_BOOK_URI).orEmpty()
        val book = store.books.firstOrNull { it.uriString == bookUri }
        bookTitle = book?.title ?: getString(R.string.app_name)
        buildUi()
        applyBrightness()
        loadBook()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        pageView = TextView(this).apply {
            gravity = Gravity.TOP or Gravity.START
            setOnTouchListener { _, ev -> onPageTouch(ev) }
        }
        curlView = PageCurlView(this).apply { host = curlHost }
        val pageStack = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            addView(
                pageView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            addView(
                curlView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            // Loading indicator: visible from the first frame, before
            // any file IO starts, and hidden only when the first page
            // renders or the failure message shows. A tap on a book
            // must NEVER look like a dead tap (v1.0.7: the giant-EPUB
            // open used to sit on a blank page with zero feedback).
            loadingView = LinearLayout(this@ReaderActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                addView(android.widget.ProgressBar(this@ReaderActivity))
                addView(TextView(this@ReaderActivity).apply {
                    setText(R.string.loading_book)
                    textSize = 15f
                    gravity = Gravity.CENTER
                    setPadding(0, dp(12), 0, 0)
                })
            }
            addView(
                loadingView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }
        root.addView(pageStack)

        statusView = TextView(this).apply {
            textSize = 12f
            setPadding(dp(12), dp(3), dp(12), dp(3))
        }
        root.addView(statusView)

        menuBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setBackgroundColor(0xEE333333.toInt())
        }
        slider = SeekBar(this).apply {
            max = 1000
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, v: Int, fromUser: Boolean) {}
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    if (fullText.isNotEmpty()) {
                        val target = (fullText.length * (sb?.progress ?: 0) / 1000.0).toInt()
                        gotoGlobalOffset(target)
                    }
                }
            })
        }
        menuBar.addView(slider)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(barButton(R.string.toc) { showToc() })
        row.addView(barButton(R.string.bookmarks) { showBookmarks() })
        row.addView(barButton(R.string.font_a_minus) { changeFontSize(-2f) })
        row.addView(barButton(R.string.font_a_plus) { changeFontSize(+2f) })
        row.addView(barButton(R.string.brightness) { showBrightness() })
        ttsBtn = barButton(R.string.tts) { toggleTts() }
        row.addView(ttsBtn)
        row.addView(barButton(R.string.settings) { showSettings() })
        row.addView(barButton(R.string.exit) { finish() })
        menuBar.addView(row)
        root.addView(menuBar)
        setContentView(root)
        applyReadingStyle()
        updatePageTurnUi()
    }

    /** Curl overlay is only live in 仿真 mode; other modes use pageView. */
    private fun updatePageTurnUi() {
        if (!::curlView.isInitialized) return
        if (store.settings.pageTurnMode == "curl") {
            curlView.visibility = View.VISIBLE
        } else {
            curlView.reset()
            curlView.visibility = View.GONE
        }
    }

    private fun barButton(resId: Int, action: () -> Unit): TextView =
        TextView(this).apply {
            setText(resId)
            setTextColor(Color.WHITE)
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(12), dp(10), dp(12))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { action() }
        }

    // ------------------------------------------------------------------ load

    private fun loadBook() {
        thread {
            var error: String? = null
            try {
                val uri = Uri.parse(bookUri)
                val book = store.books.firstOrNull { it.uriString == bookUri }
                when (book?.format) {
                    BookFormat.EPUB -> {
                        val epub = parseEpubDevice(uri, book)
                        fullText = epub.fullText
                        chapters = epub.chapters
                        if (epub.title.isNotBlank()) bookTitle = epub.title
                    }
                    BookFormat.MOBI -> {
                        val mobi = com.dannycom888.myreading.model.MobiParser.parse(readWholeFile(uri))
                        fullText = mobi.fullText
                        chapters = ChapterSplitter.split(fullText, bookTitle)
                        if (mobi.title.isNotBlank()) bookTitle = mobi.title
                    }
                    BookFormat.UMD -> {
                        val umd = com.dannycom888.myreading.model.UmdParser.parse(readWholeFile(uri))
                        fullText = umd.fullText
                        chapters = umd.chapters
                        if (umd.title.isNotBlank()) bookTitle = umd.title
                    }
                    else -> {
                        fullText = TextCodec.normalize(TextCodec.decode(readWholeFile(uri)))
                        chapters = ChapterSplitter.split(fullText, bookTitle)
                    }
                }
            } catch (e: com.dannycom888.myreading.model.MobiDrmException) {
                error = getString(R.string.drm_protected)
            } catch (e: com.dannycom888.myreading.model.ComicUmdException) {
                error = getString(R.string.comic_umd_unsupported)
            } catch (t: Throwable) {
                // Not just Exception: an OutOfMemoryError on a huge or
                // hostile book must land on the same controlled
                // "load failed" path, never kill the process.
                error = getString(R.string.load_fail)
            }
            // EVERY outcome funnels through finishLoad: content, or
            // the failure toast. There is no path where the loader
            // thread ends and the screen just stays blank.
            runOnUiThread { finishLoad(error) }
        }
    }

    /** Whole-file read for the formats whose parsers need one (not EPUB). */
    private fun readWholeFile(uri: Uri): ByteArray =
        contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalStateException("cannot open input stream")

    /**
     * Open an EPUB the device way: random access over the SAF file
     * descriptor, so the parser pulls only the entries it needs
     * (directory + OPF + spine + cover — a few MB even for a 147 MB
     * book) and the archive is never materialised in memory. The
     * pre-v1.0.7 path read the whole stream into a ByteArray first
     * (~2x the file size live at once), which is what made giant
     * books hang/die on a blank screen before the lazy parser ran.
     * Providers without a seekable descriptor fall back to the
     * whole read, but only for modest files; anything else is a
     * controlled failure, never a silent hang.
     */
    private fun parseEpubDevice(
        uri: Uri,
        book: com.dannycom888.myreading.model.BookEntry?,
    ): com.dannycom888.myreading.model.EpubBook {
        val pfd = try {
            contentResolver.openFileDescriptor(uri, "r")
        } catch (t: Throwable) {
            null
        }
        if (pfd != null) {
            pfd.use {
                val channel = java.io.FileInputStream(it.fileDescriptor).channel
                return EpubParser.parse(
                    com.dannycom888.myreading.model.ChannelZipSource(channel)
                )
            }
        }
        val size = book?.size ?: -1L
        if (size in 1..MAX_STREAM_EPUB_BYTES) {
            return EpubParser.parse(readWholeFile(uri))
        }
        throw IllegalStateException("no random access to this epub")
    }

    /**
     * The single funnel for every load outcome, on the UI thread.
     * Guarded end to end: even a failure INSIDE the completion work
     * (first render, pagination) degrades to the same visible
     * 打开失败 message instead of a vanishing act.
     */
    private fun finishLoad(error: String?) {
        try {
            loadingView.visibility = View.GONE
            if (error != null) {
                Toast.makeText(this, error, Toast.LENGTH_LONG).show()
                finish()
                return
            }
            val saved = store.progress[bookUri]
            chapter = (saved?.chapterIndex ?: 0).coerceIn(0, maxOf(0, chapters.size - 1))
            loaded = true
            pageView.post {
                try {
                    repaginate()
                    val local = ((saved?.charOffset ?: 0) - chapters[chapter].start)
                        .coerceIn(0, chapterLength())
                    page = paginator().pageIndexForOffset(pageStarts(chapter), local)
                    showPage()
                    computeTotalPages()
                } catch (t: Throwable) {
                    failOut()
                }
            }
        } catch (t: Throwable) {
            failOut()
        }
    }

    /** Last-resort visible failure: toast + close, each step guarded. */
    private fun failOut() {
        try {
            if (::loadingView.isInitialized) loadingView.visibility = View.GONE
        } catch (t: Throwable) {
            // Nothing left to guard.
        }
        try {
            Toast.makeText(this, R.string.load_fail, Toast.LENGTH_LONG).show()
        } catch (t: Throwable) {
            // Nothing left to guard.
        }
        try {
            finish()
        } catch (t: Throwable) {
            // Nothing left to guard.
        }
    }

    // ------------------------------------------------------------ pagination

    private fun chapterText(): String {
        val ch = chapters[chapter]
        return fullText.substring(ch.start, ch.end)
    }

    private fun chapterLength(): Int {
        val ch = chapters[chapter]
        return ch.end - ch.start
    }

    private fun paint(): Paint {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.typeface = Fonts.body(this, store.settings.useKaiFont)
        p.textSize = store.settings.fontSizeSp * resources.displayMetrics.scaledDensity
        return p
    }

    private fun paginator(): Paginator {
        val p = paint()
        val measurer = LineMeasurer { text, s, e -> p.measureText(text, s, e) }
        val width = (pageView.width - pageView.paddingLeft - pageView.paddingRight).toFloat()
            .coerceAtLeast(50f)
        val fm = p.fontMetrics
        val lineHeight = ((fm.descent - fm.ascent + fm.leading) * store.settings.lineSpacing)
            .toInt().coerceAtLeast(1)
        val availHeight = (pageView.height - pageView.paddingTop - pageView.paddingBottom)
            .coerceAtLeast(lineHeight)
        return Paginator(measurer, width, (availHeight / lineHeight).coerceAtLeast(1))
    }

    private fun pageStarts(ch: Int): List<Int> =
        pageCache.getOrPut(ch) {
            val c = chapters[ch]
            paginator().pageStarts(fullText.substring(c.start, c.end))
        }

    private fun repaginate() {
        pageCache.clear()
        totalPages = -1
    }

    private fun computeTotalPages() {
        val snapshotChapters = chapters
        val snapshotText = fullText
        thread {
            var total = 0
            val pag = paginator()
            for (c in snapshotChapters) {
                total += pag.pageStarts(snapshotText.substring(c.start, c.end)).size
            }
            runOnUiThread {
                if (loaded && chapters === snapshotChapters) {
                    totalPages = total
                    updateStatus()
                }
            }
        }
    }

    private fun globalOffset(): Int {
        if (chapters.isEmpty()) return 0
        val starts = pageStarts(chapter)
        val local = starts.getOrElse(page) { 0 }
        return chapters[chapter].start + local
    }

    private fun gotoGlobalOffset(target: Int) {
        val t = target.coerceIn(0, maxOf(0, fullText.length - 1))
        var idx = chapters.indexOfLast { it.start <= t }
        if (idx < 0) idx = 0
        chapter = idx
        val local = t - chapters[chapter].start
        page = paginator().pageIndexForOffset(pageStarts(chapter), local)
        showPage()
    }

    // ---------------------------------------------------------------- display

    /**
     * Aged-paper texture for the default pale-yellow theme: bundled PNG
     * (procedurally generated by tools/make_paper_texture.py — light
     * cream base, very subtle mottling, soft warm edges).
     */
    @Volatile
    private var paperBmp: android.graphics.Bitmap? = null

    private fun paperBitmap(): android.graphics.Bitmap {
        paperBmp?.let { return it }
        val bmp = android.graphics.BitmapFactory.decodeResource(
            resources, R.drawable.paper_beige
        )
        paperBmp = bmp
        return bmp
    }

    private fun applyReadingStyle() {
        val colors = themeColors()
        val s = store.settings
        if (s.theme == "beige") {
            pageView.background = android.graphics.drawable.BitmapDrawable(
                resources, paperBitmap()
            )
        } else {
            pageView.setBackgroundColor(colors.bg)
        }
        pageView.setTextColor(colors.fg)
        statusView.setBackgroundColor(colors.bg)
        statusView.setTextColor(colors.fg)
        pageView.typeface = Fonts.body(this, s.useKaiFont)
        pageView.textSize = s.fontSizeSp
        pageView.setLineSpacing(0f, s.lineSpacing)
        pageView.setPadding(dp(s.marginDp), dp(12), dp(s.marginDp), dp(12))
        if (::curlView.isInitialized) curlView.backTint = colors.bg
    }

    private fun showPage() {
        if (!loaded || chapters.isEmpty()) return
        val starts = pageStarts(chapter)
        page = page.coerceIn(0, starts.size - 1)
        val startLocal = starts[page]
        val endLocal = if (page + 1 < starts.size) starts[page + 1] else chapterLength()
        pageView.text = chapterText().substring(
            startLocal.coerceIn(0, chapterLength()),
            endLocal.coerceIn(startLocal, chapterLength())
        )
        pageView.scrollTo(0, 0)
        updateStatus()
        saveProgress()
    }

    private fun updateStatus() {
        if (!loaded || chapters.isEmpty()) return
        val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
        val pct = if (fullText.isEmpty()) 0.0 else globalOffset() * 100.0 / fullText.length
        val total = if (totalPages > 0) totalPages else pageStarts(chapter).size
        statusView.text = "%s   %s (%d/%d)   %.2f%%".format(
            time, chapters[chapter].title, page + 1, total, pct
        )
        slider.progress = (pct * 10).toInt().coerceIn(0, 1000)
    }

    private fun saveProgress() {
        if (!loaded || fullText.isEmpty()) return
        val pct = globalOffset() * 100.0 / fullText.length
        store.progress[bookUri] = Progress(
            chapterIndex = chapter,
            charOffset = globalOffset(),
            percent = pct,
        )
        store.saveProgress()
    }

    // ------------------------------------------------------------------ touch

    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L

    private fun onPageTouch(ev: MotionEvent): Boolean {
        when (ev.action) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x; downY = ev.y; downTime = System.currentTimeMillis()
                return true
            }
            MotionEvent.ACTION_UP -> {
                val dx = ev.x - downX
                val dy = ev.y - downY
                val dt = System.currentTimeMillis() - downTime
                // "none" mode: no swipe turns (tap zones still work).
                val swipe = store.settings.pageTurnMode != "none" &&
                    kotlin.math.abs(dx) > dp(48) && kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.5
                if (swipe) {
                    if (dx < 0) turnPage(1) else turnPage(-1)
                } else if (kotlin.math.abs(dx) < dp(12) && kotlin.math.abs(dy) < dp(12) && dt < 400) {
                    val w = pageView.width
                    when {
                        ev.x < w / 3 -> turnPage(-1)
                        ev.x > w * 2 / 3 -> turnPage(1)
                        else -> toggleMenu()
                    }
                }
                return true
            }
        }
        return false
    }

    private fun toggleMenu() {
        menuVisible = !menuVisible
        menuBar.visibility = if (menuVisible) View.VISIBLE else View.GONE
    }

    /** (chapter, page) a turn in [dir] lands on, or null at the ends. */
    private fun peekTarget(dir: Int): Pair<Int, Int>? {
        if (!loaded || chapters.isEmpty()) return null
        val starts = pageStarts(chapter)
        var p = page + dir
        var ch = chapter
        if (p >= starts.size) {
            if (ch + 1 < chapters.size) {
                ch++; p = 0
            } else return null
        } else if (p < 0) {
            if (ch - 1 >= 0) {
                ch--
                p = pageStarts(ch).size - 1
            } else return null
        }
        return ch to p
    }

    private fun turnPage(dir: Int) {
        val target = peekTarget(dir) ?: return
        stopTts()
        chapter = target.first
        page = target.second
        showPage()
    }

    // ------------------------------------------------------- curl （仿真翻页）

    private val curlHost = object : PageCurlView.Host {
        override fun canTurn(dir: Int): Boolean = peekTarget(dir) != null

        override fun peekTargetPage(dir: Int): Pair<Int, Int>? = peekTarget(dir)

        override fun snapshotCurrentPage(): Bitmap? {
            if (pageView.width <= 0 || pageView.height <= 0) return null
            return try {
                val bmp = Bitmap.createBitmap(
                    pageView.width, pageView.height, Bitmap.Config.ARGB_8888
                )
                pageView.draw(Canvas(bmp))
                bmp
            } catch (t: Throwable) {
                null
            }
        }

        override fun renderPage(chapter: Int, page: Int): Bitmap? =
            renderPageBitmap(chapter, page)

        override fun commitTurn(target: Pair<Int, Int>) {
            stopTts()
            chapter = target.first.coerceIn(0, maxOf(0, chapters.size - 1))
            page = target.second
            showPage()
        }

        override fun onCenterTap() = toggleMenu()
    }

    /**
     * Render one page exactly as [pageView] would show it: same text
     * (same pagination), same typeface/size/spacing/padding/colours and
     * the same theme background — drawn into an offscreen bitmap for the
     * curl overlay.
     */
    private fun renderPageBitmap(chIdx: Int, pgIdx: Int): Bitmap? {
        if (!loaded || chIdx !in chapters.indices) return null
        val w = pageView.width
        val h = pageView.height
        if (w <= 0 || h <= 0) return null
        return try {
            val c = chapters[chIdx]
            val text = fullText.substring(c.start, c.end)
            val starts = pageStarts(chIdx)
            if (pgIdx !in starts.indices) return null
            val startLocal = starts[pgIdx]
            val endLocal = if (pgIdx + 1 < starts.size) starts[pgIdx + 1] else text.length
            val pageText = text.substring(startLocal, endLocal)

            val tv = TextView(this)
            tv.typeface = pageView.typeface
            tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, pageView.textSize)
            tv.setLineSpacing(pageView.lineSpacingExtra, pageView.lineSpacingMultiplier)
            tv.setPadding(
                pageView.paddingLeft, pageView.paddingTop,
                pageView.paddingRight, pageView.paddingBottom
            )
            tv.setTextColor(pageView.currentTextColor)
            tv.gravity = Gravity.TOP or Gravity.START
            tv.text = pageText
            tv.measure(
                View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
            )
            tv.layout(0, 0, w, h)

            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            if (store.settings.theme == "beige") {
                canvas.drawBitmap(paperBitmap(), null, Rect(0, 0, w, h), null)
            } else {
                canvas.drawColor(themeColors().bg)
            }
            tv.draw(canvas)
            bmp
        } catch (t: Throwable) {
            null
        }
    }

    // ---------------------------------------------------------------- dialogs

    private fun changeFontSize(delta: Float) {
        store.settings.fontSizeSp = (store.settings.fontSizeSp + delta).coerceIn(12f, 36f)
        store.saveSettings()
        applyReadingStyle()
        val keep = globalOffset()
        repaginate()
        gotoGlobalOffset(keep)
        computeTotalPages()
    }

    private fun showToc() {
        val titles = chapters.map { it.title }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.toc)
            .setItems(titles) { _, which ->
                chapter = which
                page = 0
                showPage()
            }
            .show()
    }

    private fun showBookmarks() {
        val list = ListView(this)
        val mine = store.bookmarksOf(bookUri).sortedByDescending { it.createdAt }
        val labels = mine.map { b ->
            "%s  %.1f%%\n%s".format(b.chapterTitle, b.percent, b.snippet.take(40))
        }
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, labels)
        list.setOnItemClickListener { _, _, pos, _ ->
            gotoGlobalOffset(mine[pos].charOffset)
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
        val container = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val add = TextView(this).apply {
            setText(R.string.add_bookmark)
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(0, dp(14), 0, dp(14))
            setOnClickListener {
                val offset = globalOffset()
                val pct = if (fullText.isEmpty()) 0.0 else offset * 100.0 / fullText.length
                val snippet = fullText.substring(offset, minOf(fullText.length, offset + 60))
                    .replace("\n", " ")
                store.bookmarks.add(
                    Bookmark(
                        bookId = bookUri,
                        chapterIndex = chapter,
                        charOffset = offset,
                        pdfPage = 0,
                        chapterTitle = chapters.getOrNull(chapter)?.title ?: "",
                        snippet = snippet,
                        percent = pct,
                        createdAt = System.currentTimeMillis(),
                    )
                )
                store.saveBookmarks()
                Toast.makeText(this@ReaderActivity, R.string.bookmark_added, Toast.LENGTH_SHORT).show()
            }
        }
        container.addView(add)
        if (mine.isEmpty()) {
            container.addView(TextView(this).apply {
                setText(R.string.no_bookmarks)
                gravity = Gravity.CENTER
                setPadding(0, dp(10), 0, dp(16))
            })
        } else {
            container.addView(list)
        }
        AlertDialog.Builder(this).setTitle(R.string.bookmarks).setView(container)
            .setPositiveButton(R.string.ok, null).show()
    }

    private fun showBrightness() {
        val seek = SeekBar(this).apply {
            max = 100
            progress = if (store.settings.brightness < 0) 50
            else (store.settings.brightness * 100).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, v: Int, fromUser: Boolean) {
                    if (fromUser) {
                        store.settings.brightness = v / 100f
                        applyBrightness()
                    }
                }

                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    store.saveSettings()
                }
            })
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.brightness)
            .setView(seek)
            .setNeutralButton(R.string.follow_system) { _, _ ->
                store.settings.brightness = -1f
                store.saveSettings()
                applyBrightness()
            }
            .setPositiveButton(R.string.ok, null)
            .show()
    }

    private fun applyBrightness() {
        val lp = window.attributes
        lp.screenBrightness = if (store.settings.brightness < 0) {
            WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        } else store.settings.brightness
        window.attributes = lp
    }

    private fun showSettings() {
        val s = store.settings
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        container.addView(TextView(this).apply { setText(R.string.setting_font); textSize = 15f })
        val fontGroup = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val rbKai = RadioButton(this).apply { setText(R.string.font_kai); id = 1 }
        val rbSys = RadioButton(this).apply { setText(R.string.font_system); id = 2 }
        fontGroup.addView(rbKai); fontGroup.addView(rbSys)
        fontGroup.check(if (s.useKaiFont) 1 else 2)
        fontGroup.setOnCheckedChangeListener { _, id ->
            s.useKaiFont = id == 1
            store.saveSettings()
            applyReadingStyle()
            val keep = globalOffset()
            repaginate()
            gotoGlobalOffset(keep)
            computeTotalPages()
        }
        container.addView(fontGroup)

        container.addView(TextView(this).apply {
            text = getString(R.string.setting_line_spacing) + "  " + s.lineSpacing
            textSize = 15f
            setPadding(0, dp(12), 0, 0)
        })
        container.addView(SeekBar(this).apply {
            max = 10
            progress = ((s.lineSpacing - 1.0f) * 10).toInt().coerceIn(0, 10)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, v: Int, fromUser: Boolean) {
                    if (fromUser) {
                        s.lineSpacing = 1.0f + v / 10f
                        store.saveSettings()
                        applyReadingStyle()
                        val keep = globalOffset()
                        repaginate()
                        gotoGlobalOffset(keep)
                        computeTotalPages()
                    }
                }

                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        })

        container.addView(TextView(this).apply {
            setText(R.string.setting_margin)
            textSize = 15f
            setPadding(0, dp(12), 0, 0)
        })
        container.addView(SeekBar(this).apply {
            max = 40
            progress = (s.marginDp - 8).coerceIn(0, 40)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, v: Int, fromUser: Boolean) {
                    if (fromUser) {
                        s.marginDp = 8 + v
                        store.saveSettings()
                        applyReadingStyle()
                        pageView.post {
                            val keep = globalOffset()
                            repaginate()
                            gotoGlobalOffset(keep)
                            computeTotalPages()
                        }
                    }
                }

                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        })

        container.addView(TextView(this).apply {
            setText(R.string.setting_theme)
            textSize = 15f
            setPadding(0, dp(12), 0, 0)
        })
        val themeGroup = RadioGroup(this)
        val themes = listOf(
            "beige" to R.string.theme_beige,
            "white" to R.string.theme_white,
            "green" to R.string.theme_green,
            "night" to R.string.theme_night,
        )
        themes.forEachIndexed { i, (key, label) ->
            themeGroup.addView(RadioButton(this).apply {
                setText(label)
                id = 100 + i
                tag = key
            })
        }
        val currentIdx = themes.indexOfFirst { it.first == s.theme }.coerceAtLeast(0)
        themeGroup.check(100 + currentIdx)
        themeGroup.setOnCheckedChangeListener { group, id ->
            val key = group.findViewById<RadioButton>(id)?.tag as? String ?: return@setOnCheckedChangeListener
            s.theme = key
            store.saveSettings()
            applyReadingStyle()
            showPage()
        }
        container.addView(themeGroup)

        container.addView(TextView(this).apply {
            setText(R.string.setting_page_turn)
            textSize = 15f
            setPadding(0, dp(12), 0, 0)
        })
        val turnGroup = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val turnModes = listOf(
            "curl" to R.string.turn_curl,
            "slide" to R.string.turn_slide,
            "none" to R.string.turn_none,
        )
        turnModes.forEachIndexed { i, (key, label) ->
            turnGroup.addView(RadioButton(this).apply {
                setText(label)
                id = 200 + i
                tag = key
            })
        }
        val turnIdx = turnModes.indexOfFirst { it.first == s.pageTurnMode }.coerceAtLeast(0)
        turnGroup.check(200 + turnIdx)
        turnGroup.setOnCheckedChangeListener { group, id ->
            val key = group.findViewById<RadioButton>(id)?.tag as? String
                ?: return@setOnCheckedChangeListener
            s.pageTurnMode = key
            store.saveSettings()
            updatePageTurnUi()
        }
        container.addView(turnGroup)

        container.addView(TextView(this).apply {
            setText(R.string.setting_tts_voice)
            textSize = 15f
            setPadding(0, dp(12), 0, 0)
        })
        val voiceValue = TextView(this).apply {
            text = currentVoiceLabel()
            textSize = 13f
            setPadding(0, dp(2), 0, 0)
        }
        container.addView(voiceValue)
        container.addView(TextView(this).apply {
            setText(R.string.voice_pick)
            textSize = 15f
            setTextColor(0xFF1E88E5.toInt())
            setPadding(0, dp(6), 0, dp(8))
            setOnClickListener { showVoicePicker() }
        })

        AlertDialog.Builder(this).setTitle(R.string.settings).setView(container)
            .setPositiveButton(R.string.ok, null).show()
    }

    /** Settings-line label for the persisted TTS voice choice. */
    private fun currentVoiceLabel(): String =
        if (store.settings.ttsVoiceName.isBlank()) {
            getString(R.string.voice_follow_default)
        } else {
            store.settings.ttsVoiceName
        }

    // -------------------------------------------------------------------- TTS

    private fun toggleTts() {
        if (ttsPlaying) {
            stopTts()
            return
        }
        ensureTtsReady { speakCurrentPage() }
    }

    /** Run [action] once the TTS engine is up, creating it if needed. */
    private fun ensureTtsReady(action: () -> Unit) {
        if (tts != null && ttsReady) {
            action()
            return
        }
        val previous = onTtsReady
        onTtsReady = {
            previous?.invoke()
            action()
        }
        if (tts == null) {
            tts = TextToSpeech(this) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    ttsReady = true
                    setupTts()
                    val pending = onTtsReady
                    onTtsReady = null
                    pending?.invoke()
                } else {
                    onTtsReady = null
                    Toast.makeText(this, R.string.tts_no_engine, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun setupTts() {
        val sample = fullText.take(2000)
        val locale = if (LangDetect.isChineseDominant(sample)) Locale.CHINESE else Locale.ENGLISH
        val result = tts?.setLanguage(locale)
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            tts?.setLanguage(Locale.getDefault())
        }
        applySelectedVoice()
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                if (utteranceId == PREVIEW_ID) return // picker preview: never advances pages
                if (!ttsPlaying || isFinishing) return
                runOnUiThread {
                    if (!ttsPlaying) return@runOnUiThread
                    val starts = pageStarts(chapter)
                    when {
                        page + 1 < starts.size -> {
                            page++; showPage(); speakCurrentPage()
                        }
                        chapter + 1 < chapters.size -> {
                            chapter++; page = 0; showPage(); speakCurrentPage()
                        }
                        else -> stopTts()
                    }
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (utteranceId == PREVIEW_ID) return
                runOnUiThread { stopTts() }
            }
        })
    }

    // ---------------------------------------------------------- voice picker

    /** Apply the persisted voice choice (Settings.ttsVoiceName), if any. */
    private fun applySelectedVoice() {
        val name = store.settings.ttsVoiceName
        if (name.isBlank()) return
        try {
            val voice = tts?.voices?.firstOrNull { it.name == name } ?: return
            tts?.setVoice(voice)
        } catch (t: Throwable) {
            // Engine without voice support: keep the language default.
        }
    }

    private fun showVoicePicker() {
        stopTts()
        ensureTtsReady {
            val engine = tts ?: return@ensureTtsReady
            val all = try {
                engine.voices?.map { v ->
                    VoiceInfo(
                        name = v.name,
                        language = v.locale?.language ?: "",
                        country = v.locale?.country ?: "",
                        isDefault = v.name == engine.defaultVoice?.name,
                    )
                } ?: emptyList()
            } catch (t: Throwable) {
                emptyList()
            }
            val voices = TtsVoiceFilter.select(all)
            // Row 0 is always "follow the system default"; voices follow.
            val labels = ArrayList<String>()
            labels.add(getString(R.string.voice_follow_default))
            labels.addAll(voiceLabels(voices))
            val saved = store.settings.ttsVoiceName
            val checked = when {
                saved.isBlank() -> 0
                else -> {
                    val idx = voices.indexOfFirst { it.name == saved }
                    if (idx >= 0) {
                        idx + 1
                    } else {
                        val d = voices.indexOfFirst { it.isDefault }
                        if (d >= 0) d + 1 else 0
                    }
                }
            }
            val builder = AlertDialog.Builder(this).setTitle(R.string.voice_pick_title)
            if (!TtsVoiceFilter.hasChinese(all)) {
                builder.setMessage(R.string.voice_no_chinese)
            }
            builder.setSingleChoiceItems(labels.toTypedArray(), checked) { _, which ->
                if (which == 0) clearVoice() else selectVoice(voices[which - 1])
            }
            builder.setPositiveButton(R.string.ok, null)
            builder.show()
        }
    }

    /** Friendly voice labels; same-locale duplicates get the raw id appended. */
    private fun voiceLabels(voices: List<VoiceInfo>): List<String> {
        val base = voices.map { v ->
            val name = try {
                Locale(v.language, v.country).getDisplayName(Locale.CHINESE)
            } catch (t: Throwable) {
                ""
            }
            if (name.isBlank() || name == v.name) v.name else name
        }
        val counts = base.groupingBy { it }.eachCount()
        return voices.mapIndexed { i, v ->
            var label = base[i]
            if ((counts[label] ?: 0) > 1) label += " · " + v.name
            if (v.isDefault) label += "（" + getString(R.string.voice_default_tag) + "）"
            label
        }
    }

    private fun selectVoice(v: VoiceInfo) {
        store.settings.ttsVoiceName = v.name
        store.saveSettings()
        applySelectedVoice()
        speakPreview(TtsVoiceFilter.sampleText(v))
    }

    private fun clearVoice() {
        store.settings.ttsVoiceName = ""
        store.saveSettings()
        try {
            val dflt = tts?.defaultVoice
            if (dflt != null) tts?.setVoice(dflt) else setupTts()
        } catch (t: Throwable) {
            // Keep whatever the engine is using.
        }
        speakPreview(TtsVoiceFilter.SAMPLE_ZH)
    }

    private fun speakPreview(text: String) {
        val engine = tts ?: return
        val params = Bundle()
        params.putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, PREVIEW_ID)
        try {
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, params, PREVIEW_ID)
        } catch (t: Throwable) {
            // Preview is best-effort.
        }
    }

    private fun speakCurrentPage() {
        val engine = tts ?: return
        val text = pageView.text?.toString()?.trim().orEmpty()
        if (text.isBlank()) return
        ttsPlaying = true
        ttsBtn.setText(R.string.tts_stop)
        val params = Bundle()
        params.putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, "page")
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, params, "page")
    }

    private fun stopTts() {
        if (!ttsPlaying && tts == null) return
        ttsPlaying = false
        tts?.stop()
        if (::ttsBtn.isInitialized) ttsBtn.setText(R.string.tts)
    }

    override fun onPause() {
        super.onPause()
        stopTts()
        saveProgress()
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        tts = null
        super.onDestroy()
    }
}
