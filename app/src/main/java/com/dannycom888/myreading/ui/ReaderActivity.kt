package com.dannycom888.myreading.ui

import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.Selection
import android.text.Spannable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.UnderlineSpan
import android.util.TypedValue
import android.view.ActionMode
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.dannycom888.myreading.R
import com.dannycom888.myreading.data.Bookmark
import com.dannycom888.myreading.data.Progress
import com.dannycom888.myreading.data.Store
import com.dannycom888.myreading.data.Translator
import com.dannycom888.myreading.model.BookFormat
import com.dannycom888.myreading.model.Chapter
import com.dannycom888.myreading.model.ChapterSplitter
import com.dannycom888.myreading.model.DictLookup
import com.dannycom888.myreading.model.EpubParser
import com.dannycom888.myreading.model.FontChoice
import com.dannycom888.myreading.model.LangDetect
import com.dannycom888.myreading.model.LineMeasurer
import com.dannycom888.myreading.model.Paginator
import com.dannycom888.myreading.model.ReadingLayout
import com.dannycom888.myreading.model.ScrollMath
import com.dannycom888.myreading.model.TextCodec
import com.dannycom888.myreading.model.TextLink
import com.dannycom888.myreading.model.TranslateLogic
import com.dannycom888.myreading.model.TranslateOutcome
import com.dannycom888.myreading.model.TtsVoiceFilter
import com.dannycom888.myreading.model.VoiceInfo
import com.dannycom888.myreading.model.WordRange
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * TXT / EPUB text reader. Progress is a (chapterIndex, charOffset) pair —
 * pagination is recomputed from the offset whenever font settings change,
 * so the reading place survives every settings change.
 *
 * Two layouts share that position model (Feature 5, v1.0.8): page
 * mode (portrait 翻页动画： 仿真/平移/无） and scroll mode — the
 * whole chapter in one continuous upward scroll — which takes
 * over automatically in landscape, or in both orientations when
 * the user picks 滚动. Switching layouts (rotation, settings)
 * re-anchors at the same char offset; see ReadingLayout for the
 * decision and ScrollMath for the scroll offset arithmetic.
 */
class ReaderActivity : BaseActivity() {

    private lateinit var store: Store
    private lateinit var bookmarkExport: BookmarkExportHelper
    private lateinit var pageView: TextView
    private lateinit var scrollView: FlowScrollView
    private lateinit var scrollText: TextView
    private lateinit var curlView: PageCurlView
    private lateinit var statusView: TextView
    private lateinit var menuBar: LinearLayout
    private lateinit var topBar: LinearLayout
    private lateinit var titleView: TextView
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

    // ---- scroll reading (Feature 5, v1.0.8) ----
    /** True while the chapter flows as one continuous scroll. */
    private var scrollMode = false

    /** Orientation seen at create / last configuration change. */
    private var lastLandscape = false

    /**
     * Line table of the chapter on the scroll view, derived from
     * its Layout after each chapter load: line-start char offsets
     * and line-top content Ys. Every scroll⇄offset mapping goes
     * through ScrollMath over these two arrays.
     */
    private var scrollLineStarts = IntArray(0)
    private var scrollLineTops = IntArray(0)

    /** Throttle for progress writes from the scroll listener. */
    private var lastScrollSaveMs = 0L

    /** Chapter-local [start, end) of the TTS chunk being spoken. */
    private var ttsChunkStart = 0
    private var ttsChunkEnd = 0

    /** The open 阅读设置 dialog, so the font picker can dismiss it. */
    private var settingsDialog: AlertDialog? = null

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var ttsPlaying = false
    private var onTtsReady: (() -> Unit)? = null

    private companion object {
        /** Utterance id for voice-picker previews (never a book page). */
        const val PREVIEW_ID = "voice-preview"

        /** Utterance id for translation-popup pronunciation (never a book page). */
        const val SPEAK_ID = "translate-speak"

        /** Menu id of our 翻译 item in the selection toolbar. */
        const val MENU_TRANSLATE_ID = 1001

        /** Menu id of our 查字典 item in the selection toolbar. */
        const val MENU_DICT_ID = 1002

        /** Activity-result code for the external-font SAF picker. */
        const val REQ_PICK_FONT = 7331

        /** TTS chunk size in scroll mode (~one page of speech). */
        const val TTS_CHUNK_CHARS = 700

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

    /**
     * Colour of tappable link text (v1.0.20): a book blue that
     * stays legible on the paper themes, lifted on the night theme.
     */
    private fun linkColor(): Int =
        if (store.settings.theme == "night") 0xFF64B5F6.toInt() else 0xFF1565C0.toInt()

    /**
     * The chapter-local slice [startLocal, endLocal) of chapter
     * [chIdx] as display text, with any internal-link ranges in it
     * styled (link colour + underline) so the reader can see what
     * is tappable (v1.0.20). Plain [String] when the chapter has no
     * links — the common case pays nothing. Styling spans only:
     * taps are resolved by the touch handlers, never by the spans,
     * so selection and the curl machinery see ordinary text.
     */
    private fun styledText(chIdx: Int, startLocal: Int, endLocal: Int): CharSequence {
        val c = chapters[chIdx]
        val slice = fullText.substring(c.start + startLocal, c.start + endLocal)
        if (c.links.isEmpty()) return slice
        val sp = SpannableString(slice)
        val color = linkColor()
        for (l in c.links) {
            val s = maxOf(l.start, startLocal) - startLocal
            val e = minOf(l.end, endLocal) - startLocal
            if (e > s) {
                sp.setSpan(
                    ForegroundColorSpan(color), s, e,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                sp.setSpan(
                    UnderlineSpan(), s, e,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
        }
        return sp
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(filesDir)
        bookmarkExport = BookmarkExportHelper(this, store)
        lastLandscape = isLandscape()
        bookUri = intent.getStringExtra(MainActivity.EXTRA_BOOK_URI).orEmpty()
        val book = store.books.firstOrNull { it.uriString == bookUri }
        bookTitle = book?.title ?: getString(R.string.app_name)
        buildUi()
        applyBrightness()
        loadBook()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        pageView = TextView(this).apply {
            gravity = Gravity.TOP or Gravity.START
            // Long-press translation (v1.0.8): the framework owns
            // word selection and the draggable handles; the
            // selection toolbar gains our 翻译 item via the
            // callback. Our touch listener below only OBSERVES the
            // gesture for tap/swipe page turns — it must not
            // consume ACTION_DOWN or selection never starts.
            setTextIsSelectable(true)
            customSelectionActionModeCallback = makeSelectionCallback(this)
            setOnTouchListener { _, ev -> onPageTouch(ev) }
        }
        // Scroll reader (Feature 5): the whole chapter in one
        // selectable TextView inside a scroll view. Hidden unless
        // the layout decision (ReadingLayout) puts us in scroll
        // mode — landscape, or the 滚动 page-turn choice.
        scrollText = TextView(this).apply {
            gravity = Gravity.TOP or Gravity.START
            setTextIsSelectable(true)
            customSelectionActionModeCallback = makeSelectionCallback(this)
            // Observe-only: a plain tap toggles the menu; scrolling
            // and selection keep the gesture stream (never consume).
            setOnTouchListener { _, ev -> onScrollTextTouch(ev) }
        }
        scrollView = FlowScrollView(this).apply {
            visibility = View.GONE
            isFillViewport = true
            addView(
                scrollText,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            onScrolled = { onScrollSettled() }
            onOverscrollTop = { flowChapter(ScrollMath.Edge.TOP) }
            onOverscrollBottom = { flowChapter(ScrollMath.Edge.BOTTOM) }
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
                scrollView,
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
        content.addView(pageStack)

        statusView = TextView(this).apply {
            textSize = 12f
            setPadding(dp(12), dp(3), dp(12), dp(3))
        }
        content.addView(statusView)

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
        content.addView(menuBar)

        // Top info bar (Feature 6, v1.0.8 — Moon+ behaviour the
        // user asked for): an OVERLAY at the top of the frame,
        // shown and hidden together with the bottom menu bar by
        // toggleMenu(). Being an overlay it never resizes the
        // page stack, so the text underneath does not move or
        // repaginate when it appears. Left: back to the shelf
        // (same effect as the menu's 退出 — finish()); right of
        // it: the book's title, one line, ellipsised.
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setBackgroundColor(0xEE333333.toInt())
        }
        topBar.addView(TextView(this).apply {
            setText(R.string.back_to_shelf)
            setTextColor(Color.WHITE)
            textSize = 15f
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setOnClickListener { finish() }
        })
        titleView = TextView(this).apply {
            text = bookTitle
            setTextColor(Color.WHITE)
            textSize = 16f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
        }
        topBar.addView(titleView)

        val root = FrameLayout(this)
        root.addView(
            content,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        root.addView(
            topBar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        )
        setContentView(root)
        applyReadingStyle()
        updatePageTurnUi()
    }

    /** Curl overlay is only live in 仿真 mode; other modes use pageView. */
    private fun updatePageTurnUi() {
        if (!::curlView.isInitialized) return
        // Scroll mode owns the stack: the curl overlay stays down.
        if (scrollMode) {
            curlView.reset()
            curlView.visibility = View.GONE
            return
        }
        // A mode switch always lands back on the normal page view.
        selectMode = false
        if (store.settings.pageTurnMode == "curl") {
            curlView.visibility = View.VISIBLE
        } else {
            curlView.reset()
            curlView.visibility = View.GONE
        }
    }

    // ------------------------------------------------- layout / scroll mode

    private fun isLandscape(): Boolean =
        resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    /** The layout the current orientation + settings call for. */
    private fun wantsScroll(): Boolean =
        ReadingLayout.useScroll(isLandscape(), store.settings.pageTurnMode)

    /**
     * Switch between page mode and scroll mode, anchoring at the
     * global char offset [anchorGlobal] so the reading place is
     * identical on both sides of the switch.
     */
    private fun applyScrollMode(scroll: Boolean, anchorGlobal: Int) {
        if (!loaded || chapters.isEmpty()) {
            scrollMode = scroll
            return
        }
        scrollMode = scroll
        selectMode = false
        clearPageSelection()
        if (scroll) {
            curlView.reset()
            curlView.visibility = View.GONE
            pageView.visibility = View.GONE
            scrollView.visibility = View.VISIBLE
            val idx = chapterIndexFor(anchorGlobal)
            showScrollChapter(idx, anchorGlobal - chapters[idx].start, toBottom = false)
        } else {
            scrollView.visibility = View.GONE
            pageView.visibility = View.VISIBLE
            updatePageTurnUi()
            val idx = chapterIndexFor(anchorGlobal)
            val local = anchorGlobal - chapters[idx].start
            // The page view was GONE (zero size) or is about to be
            // resized: paginate only once it has real dimensions.
            afterLayout(pageView) {
                if (scrollMode || isFinishing) return@afterLayout
                repaginate()
                displayChapter(idx, local)
                computeTotalPages()
            }
        }
    }

    /**
     * Run [action] on the next global layout of [view] — the first
     * one after whatever text/visibility/size change prompted this
     * call, so geometry read inside is the settled geometry.
     */
    private fun afterLayout(view: View, action: () -> Unit) {
        view.viewTreeObserver.addOnGlobalLayoutListener(
            object : ViewTreeObserver.OnGlobalLayoutListener {
                override fun onGlobalLayout() {
                    if (view.width <= 0 || view.height <= 0) return
                    view.viewTreeObserver.removeOnGlobalLayoutListener(this)
                    action()
                }
            }
        )
    }

    /**
     * Rotation (the manifest's configChanges keeps this activity
     * alive): an orientation flip re-runs the layout decision.
     * Scroll⇄page switches anchor at the current char offset;
     * staying in one layout just re-derives the display at the new
     * width — the place never moves and the book never restarts.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val land = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (land == lastLandscape) return
        lastLandscape = land
        if (!loaded || chapters.isEmpty()) return
        val keep = currentOffset()
        stopTts()
        val should = wantsScroll()
        when {
            should != scrollMode -> applyScrollMode(should, keep)
            scrollMode -> showScrollChapter(chapter, keep - chapters[chapter].start, false)
            else -> {
                // Same layout, new width: repaginate at the settled size.
                val idx = chapterIndexFor(keep)
                val local = keep - chapters[idx].start
                afterLayout(pageView) {
                    if (scrollMode || isFinishing) return@afterLayout
                    repaginate()
                    displayChapter(idx, local)
                    computeTotalPages()
                }
            }
        }
    }

    /** The 翻页动画 choice changed in settings. */
    private fun onPageTurnModeChanged() {
        if (!loaded || chapters.isEmpty()) {
            updatePageTurnUi()
            return
        }
        val should = wantsScroll()
        if (should != scrollMode) {
            stopTts()
            applyScrollMode(should, currentOffset())
        } else {
            updatePageTurnUi()
        }
    }

    /** Chapter index containing global offset [t]. */
    private fun chapterIndexFor(t: Int): Int {
        var idx = chapters.indexOfLast { it.start <= t }
        if (idx < 0) idx = 0
        return idx.coerceIn(0, maxOf(0, chapters.size - 1))
    }

    /** Show chapter [chIdx] at chapter-local offset [localOffset], in the active layout. */
    private fun displayChapter(chIdx: Int, localOffset: Int) {
        if (chIdx !in chapters.indices) return
        if (scrollMode) {
            showScrollChapter(chIdx, localOffset, toBottom = false)
        } else {
            chapter = chIdx
            page = paginator().pageIndexForOffset(pageStarts(chIdx), localOffset)
            showPage()
        }
    }

    /** Re-render at the current position after a style-only change. */
    private fun redisplayAtCurrent() {
        if (!loaded || chapters.isEmpty()) return
        val keep = currentOffset()
        val idx = chapterIndexFor(keep)
        displayChapter(idx, keep - chapters[idx].start)
    }

    /** Global char offset of the current reading position, either layout. */
    private fun currentOffset(): Int {
        if (!loaded || chapters.isEmpty()) return 0
        return if (scrollMode) {
            chapters[chapter].start + firstVisibleLocalOffset()
        } else {
            globalOffset()
        }
    }

    // ------------------------------------------------------- scroll display

    /**
     * Load chapter [chIdx] into the scroll view and position it at
     * chapter-local offset [localOffset] (or at the chapter's end
     * when [toBottom] — flowing backwards into a chapter lands on
     * its last lines, the way turning back a page would).
     */
    private fun showScrollChapter(chIdx: Int, localOffset: Int, toBottom: Boolean) {
        if (!loaded || chIdx !in chapters.indices) return
        chapter = chIdx
        clearScrollSelection()
        scrollText.text = styledText(chIdx, 0, chapters[chIdx].end - chapters[chIdx].start)
        scrollLineStarts = IntArray(0)
        scrollLineTops = IntArray(0)
        scrollView.scrollTo(0, 0)
        afterLayout(scrollText) {
            // The user may have flowed on or rotated meanwhile.
            if (!scrollMode || chapter != chIdx || isFinishing) return@afterLayout
            captureScrollLines()
            if (toBottom) {
                scrollView.scrollTo(0, maxScrollY())
            } else {
                scrollToLocalOffset(localOffset)
            }
            updateStatus()
            saveProgress()
        }
    }

    /** Snapshot the scroll view's line table from its Layout. */
    private fun captureScrollLines() {
        val layout = scrollText.layout
        if (layout == null || layout.lineCount == 0) {
            scrollLineStarts = IntArray(0)
            scrollLineTops = IntArray(0)
            return
        }
        val padTop = scrollText.paddingTop
        scrollLineStarts = IntArray(layout.lineCount) { layout.getLineStart(it) }
        scrollLineTops = IntArray(layout.lineCount) { padTop + layout.getLineTop(it) }
    }

    private fun maxScrollY(): Int =
        (scrollText.height - scrollView.height).coerceAtLeast(0)

    /** Scroll so the line holding chapter-local [localOffset] is at the top. */
    private fun scrollToLocalOffset(localOffset: Int) {
        if (scrollLineStarts.isEmpty()) return
        val line = ScrollMath.lineIndexForOffset(scrollLineStarts, localOffset)
        val y = ScrollMath.offsetForLine(scrollLineTops, line)
        scrollView.scrollTo(0, y.coerceIn(0, maxScrollY()))
    }

    /** Chapter-local char offset of the first visible line. */
    private fun firstVisibleLocalOffset(): Int {
        if (scrollLineStarts.isEmpty() || scrollLineTops.isEmpty()) return 0
        val line = ScrollMath.lineIndexForTop(scrollLineTops, scrollView.scrollY)
        return ScrollMath.offsetForLine(scrollLineStarts, line)
            .coerceIn(0, chapterLength())
    }

    /** Overscroll at a chapter edge: flow into the adjacent chapter. */
    private fun flowChapter(edge: ScrollMath.Edge) {
        if (!scrollMode || !loaded || chapters.isEmpty()) return
        val next = ScrollMath.chapterAt(edge, chapter, chapters.size) ?: return
        stopTts()
        when (edge) {
            ScrollMath.Edge.BOTTOM -> showScrollChapter(next, 0, toBottom = false)
            ScrollMath.Edge.TOP -> showScrollChapter(next, 0, toBottom = true)
        }
    }

    /** Scroll listener: keep the status line and saved progress current. */
    private fun onScrollSettled() {
        if (!scrollMode || !loaded || chapters.isEmpty()) return
        updateStatus()
        val now = System.currentTimeMillis()
        if (now - lastScrollSaveMs > 2000) {
            lastScrollSaveMs = now
            saveProgress()
        }
    }

    private fun hasScrollSelection(): Boolean =
        scrollText.selectionStart >= 0 && scrollText.selectionEnd > scrollText.selectionStart

    private fun clearScrollSelection() {
        val t = scrollText.text
        if (t is Spannable) Selection.removeSelection(t)
    }

    /** Observe-only touch on the scroll text: a plain tap toggles the menu. */
    private fun onScrollTextTouch(ev: MotionEvent): Boolean {
        when (ev.action) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x; downY = ev.y; downTime = System.currentTimeMillis()
            }
            MotionEvent.ACTION_UP -> {
                val dx = ev.x - downX
                val dy = ev.y - downY
                val dt = System.currentTimeMillis() - downTime
                if (!hasScrollSelection() &&
                    kotlin.math.abs(dx) < dp(12) && kotlin.math.abs(dy) < dp(12) && dt < 400
                ) {
                    // A clean tap on a link follows it (v1.0.20);
                    // anywhere else the tap toggles the menu.
                    val link = linkAt(scrollLocalOffsetAt(ev.x, ev.y))
                    if (link != null) followLink(link) else toggleMenu()
                }
            }
        }
        return false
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
            var mobiImage: com.dannycom888.myreading.model.MobiParser.MobiResult.Image? = null
            var epubImage: EpubParser.EpubResult.Image? = null
            try {
                val uri = Uri.parse(bookUri)
                val book = store.books.firstOrNull { it.uriString == bookUri }
                when (book?.format) {
                    BookFormat.EPUB -> {
                        // v1.0.14: parseBook classifies image-dominant
                        // EPUBs (comics: starved caption text + a page
                        // image per spine document) — those hand off
                        // to the image reader below instead of opening
                        // as hundreds of caption-text chapters.
                        // v1.0.15: a book version already classified
                        // as an image book (by an earlier open or a
                        // cover load) hands off straight from the
                        // persisted entry list — the spine walk is
                        // paid once per book version, not per open.
                        val pageCache =
                            com.dannycom888.myreading.data.ImagePageCache(filesDir)
                        val cachedImage = book?.let {
                            pageCache.epubImage(it.uriString, it.size, it.lastModified)
                        }
                        if (cachedImage != null) {
                            epubImage = EpubParser.EpubResult.Image(
                                title = cachedImage.first,
                                author = "",
                                pageEntries = cachedImage.second,
                                coverBytes = null,
                            )
                        } else {
                            when (val result = parseEpubBookDevice(uri, book)) {
                                is EpubParser.EpubResult.Image -> {
                                    epubImage = result
                                    pageCache.putEpubImage(
                                        book.uriString, book.size,
                                        book.lastModified, result.title,
                                        result.pageEntries,
                                    )
                                }
                                is EpubParser.EpubResult.Text -> {
                                    fullText = result.book.fullText
                                    chapters = result.book.chapters
                                    if (result.book.title.isNotBlank()) bookTitle = result.book.title
                                }
                            }
                        }
                    }
                    BookFormat.MOBI -> {
                        // v1.0.13: parseBook classifies image comics
                        // (starved text + many <img recindex> refs)
                        // — those hand off to the image reader below
                        // instead of opening as a blank 1-char book.
                        when (val result =
                            com.dannycom888.myreading.model.MobiParser.parseBook(readWholeFile(uri))) {
                            is com.dannycom888.myreading.model.MobiParser.MobiResult.Image ->
                                mobiImage = result
                            is com.dannycom888.myreading.model.MobiParser.MobiResult.Text -> {
                                fullText = result.book.fullText
                                chapters = ChapterSplitter.split(fullText, bookTitle)
                                if (result.book.title.isNotBlank()) bookTitle = result.book.title
                            }
                        }
                    }
                    BookFormat.UMD -> {
                        val umd = com.dannycom888.myreading.model.UmdParser.parse(readWholeFile(uri))
                        fullText = umd.fullText
                        chapters = umd.chapters
                        if (umd.title.isNotBlank()) bookTitle = umd.title
                    }
                    BookFormat.DOCX -> {
                        // v1.0.13: Word OOXML — a text book riding
                        // the EPUB zip machinery (random access).
                        val docx = parseDocxDevice(uri, book)
                        fullText = docx.fullText
                        chapters = docx.chapters
                        if (docx.title.isNotBlank()) bookTitle = docx.title
                    }
                    BookFormat.DOC -> {
                        // v1.0.13: legacy OLE Word — best-effort
                        // piece-table extraction; failure throws
                        // DocTextException → 没有可读文字 below.
                        val doc = com.dannycom888.myreading.model.DocParser.parse(readWholeFile(uri))
                        fullText = doc.fullText
                        chapters = ChapterSplitter.split(fullText, bookTitle)
                    }
                    else -> {
                        fullText = TextCodec.normalize(TextCodec.decode(readWholeFile(uri)))
                        chapters = ChapterSplitter.split(fullText, bookTitle)
                    }
                }
                // No more blank books (v1.0.13): a "text" book with
                // essentially no text and no image route fails
                // loudly through the same funnel, with its own
                // message — it must not open as one blank page.
                // UMD is exempt (its parser already refuses empty
                // books); image MOBIs took the other route above.
                if (error == null && mobiImage == null && epubImage == null &&
                    book?.format != BookFormat.UMD &&
                    com.dannycom888.myreading.model.ImageBooks.isTextStarved(fullText)
                ) {
                    error = getString(R.string.no_readable_text)
                }
            } catch (e: com.dannycom888.myreading.model.MobiDrmException) {
                error = getString(R.string.drm_protected)
            } catch (e: com.dannycom888.myreading.model.ComicUmdException) {
                error = getString(R.string.comic_umd_unsupported)
            } catch (e: com.dannycom888.myreading.model.DocTextException) {
                error = getString(R.string.no_readable_text)
            } catch (t: Throwable) {
                // Not just Exception: an OutOfMemoryError on a huge or
                // hostile book must land on the same controlled
                // "load failed" path, never kill the process.
                error = getString(R.string.load_fail)
            }
            // EVERY outcome funnels through finishLoad: content, or
            // the failure toast. There is no path where the loader
            // thread ends and the screen just stays blank. The one
            // detour is an image book (image MOBI, image EPUB), which
            // hands off to the image reader (it marks last-read
            // itself on success).
            val image = mobiImage
            val epubImg = epubImage
            runOnUiThread {
                if (error == null && (image != null || epubImg != null)) {
                    try {
                        loadingView.visibility = View.GONE
                        val intent = Intent(this, ImageReaderActivity::class.java)
                            .putExtra(MainActivity.EXTRA_BOOK_URI, bookUri)
                        if (image != null) {
                            intent.putExtra(
                                ImageReaderActivity.EXTRA_KIND,
                                ImageReaderActivity.KIND_MOBI
                            )
                            intent.putExtra(
                                ImageReaderActivity.EXTRA_PAGE_RECORDS,
                                image.pageRecords.toIntArray()
                            )
                            intent.putExtra(ImageReaderActivity.EXTRA_TITLE, image.title)
                        } else if (epubImg != null) {
                            intent.putExtra(
                                ImageReaderActivity.EXTRA_KIND,
                                ImageReaderActivity.KIND_EPUB
                            )
                            intent.putExtra(
                                ImageReaderActivity.EXTRA_PAGE_ENTRIES,
                                epubImg.pageEntries.toTypedArray()
                            )
                            intent.putExtra(ImageReaderActivity.EXTRA_TITLE, epubImg.title)
                        }
                        startActivity(intent)
                    } catch (t: Throwable) {
                        Toast.makeText(this, R.string.load_fail, Toast.LENGTH_LONG).show()
                    }
                    finish()
                } else {
                    finishLoad(error)
                }
            }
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
    private fun parseEpubBookDevice(
        uri: Uri,
        book: com.dannycom888.myreading.model.BookEntry?,
    ): EpubParser.EpubResult {
        val pfd = try {
            contentResolver.openFileDescriptor(uri, "r")
        } catch (t: Throwable) {
            null
        }
        if (pfd != null) {
            pfd.use {
                val channel = java.io.FileInputStream(it.fileDescriptor).channel
                return EpubParser.parseBook(
                    com.dannycom888.myreading.model.ChannelZipSource(channel)
                )
            }
        }
        val size = book?.size ?: -1L
        if (size in 1..MAX_STREAM_EPUB_BYTES) {
            return EpubParser.parseBook(readWholeFile(uri))
        }
        throw IllegalStateException("no random access to this epub")
    }

    /** DOCX twin of [parseEpubBookDevice]: descriptor source, else a capped whole read. */
    private fun parseDocxDevice(
        uri: Uri,
        book: com.dannycom888.myreading.model.BookEntry?,
    ): com.dannycom888.myreading.model.DocxBook {
        val pfd = try {
            contentResolver.openFileDescriptor(uri, "r")
        } catch (t: Throwable) {
            null
        }
        if (pfd != null) {
            pfd.use {
                val channel = java.io.FileInputStream(it.fileDescriptor).channel
                return com.dannycom888.myreading.model.DocxParser.parse(
                    com.dannycom888.myreading.model.ChannelZipSource(channel)
                )
            }
        }
        val size = book?.size ?: -1L
        if (size in 1..MAX_STREAM_EPUB_BYTES) {
            return com.dannycom888.myreading.model.DocxParser.parse(
                com.dannycom888.myreading.model.ByteArrayZipSource(readWholeFile(uri))
            )
        }
        throw IllegalStateException("no random access to this docx")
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
            // The loader may have replaced bookTitle with the
            // book's embedded title (EPUB/MOBI/UMD): refresh the
            // top info bar so it shows the real title.
            if (::titleView.isInitialized) titleView.text = bookTitle
            // v1.0.8 auto-open marker: only a book that actually
            // loaded becomes "last read" — a failed open must not
            // trap the next launch into retrying a broken book.
            try {
                store.markLastRead(bookUri)
            } catch (t: Throwable) {
                // Best-effort; never fail a good load over it.
            }
            pageView.post {
                try {
                    val savedGlobal = (saved?.charOffset ?: 0)
                        .coerceIn(0, maxOf(0, fullText.length - 1))
                    if (wantsScroll()) {
                        // Landscape (or the 滚动 choice): the book
                        // opens straight into scroll reading at the
                        // saved offset.
                        applyScrollMode(true, savedGlobal)
                    } else {
                        repaginate()
                        val local = (savedGlobal - chapters[chapter].start)
                            .coerceIn(0, chapterLength())
                        page = paginator().pageIndexForOffset(pageStarts(chapter), local)
                        showPage()
                        computeTotalPages()
                    }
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
        p.typeface = Fonts.body(this, store.settings)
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
        // Scroll mode anchors on percent; page counts are page-mode only.
        if (scrollMode) return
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
        val idx = chapterIndexFor(t)
        displayChapter(idx, t - chapters[idx].start)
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
        pageView.typeface = Fonts.body(this, s)
        pageView.textSize = s.fontSizeSp
        pageView.setLineSpacing(0f, s.lineSpacing)
        pageView.setPadding(dp(s.marginDp), dp(12), dp(s.marginDp), dp(12))
        if (::curlView.isInitialized) curlView.backTint = colors.bg
        // The scroll page is the same paper, same type — only the
        // bottom padding grows, so a chapter's last line can rest
        // clear of the status bar.
        if (::scrollText.isInitialized) {
            if (s.theme == "beige") {
                scrollText.background = android.graphics.drawable.BitmapDrawable(
                    resources, paperBitmap()
                )
            } else {
                scrollText.setBackgroundColor(colors.bg)
            }
            scrollText.setTextColor(colors.fg)
            scrollText.typeface = Fonts.body(this, s)
            scrollText.textSize = s.fontSizeSp
            scrollText.setLineSpacing(0f, s.lineSpacing)
            scrollText.setPadding(dp(s.marginDp), dp(12), dp(s.marginDp), dp(36))
        }
    }

    private fun showPage() {
        if (!loaded || chapters.isEmpty()) return
        val starts = pageStarts(chapter)
        page = page.coerceIn(0, starts.size - 1)
        val startLocal = starts[page]
        val endLocal = if (page + 1 < starts.size) starts[page + 1] else chapterLength()
        pageView.text = styledText(
            chapter,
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
        val pct = if (fullText.isEmpty()) 0.0 else currentOffset() * 100.0 / fullText.length
        statusView.text = if (scrollMode) {
            // No page numbers while scrolling: chapter + percent anchor it.
            "%s   %s   %.2f%%".format(time, chapters[chapter].title, pct)
        } else {
            val total = if (totalPages > 0) totalPages else pageStarts(chapter).size
            "%s   %s (%d/%d)   %.2f%%".format(
                time, chapters[chapter].title, page + 1, total, pct
            )
        }
        slider.progress = (pct * 10).toInt().coerceIn(0, 1000)
    }

    private fun saveProgress() {
        if (!loaded || fullText.isEmpty()) return
        val offset = currentOffset()
        val pct = offset * 100.0 / fullText.length
        store.progress[bookUri] = Progress(
            chapterIndex = chapter,
            charOffset = offset,
            percent = pct,
        )
        store.saveProgress()
    }

    // ------------------------------------------------------------------ touch

    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L

    // ------------------------------------------------- internal links (v1.0.20)

    /**
     * Chapter-local char offset at page-view point (x, y) — the
     * same layout mapping the long-press word pick uses, rebased
     * from page-local to chapter-local through the page table.
     * The page view shows the current page in every page layout
     * (under the curl overlay too: the two layers share one frame),
     * so one mapping serves plain page mode and curl mode alike.
     * -1 when there is no layout to map through.
     */
    private fun pageLocalOffsetAt(x: Float, y: Float): Int {
        val layout = pageView.layout ?: return -1
        if (pageView.text.isNullOrEmpty()) return -1
        val lx = x - pageView.totalPaddingLeft + pageView.scrollX
        val ly = (y - pageView.totalPaddingTop + pageView.scrollY).coerceAtLeast(0f)
        val line = layout.getLineForVertical(ly.toInt())
        val inPage = layout.getOffsetForHorizontal(line, lx)
        val starts = pageStarts(chapter)
        val pageStart = starts.getOrElse(page) { 0 }
        return (pageStart + inPage).coerceIn(0, chapterLength())
    }

    /** Chapter-local char offset at scroll-text point (x, y), or -1. */
    private fun scrollLocalOffsetAt(x: Float, y: Float): Int {
        val layout = scrollText.layout ?: return -1
        if (scrollText.text.isNullOrEmpty()) return -1
        val lx = x - scrollText.totalPaddingLeft
        val ly = (y - scrollText.totalPaddingTop).coerceAtLeast(0f)
        val line = layout.getLineForVertical(ly.toInt())
        return layout.getOffsetForHorizontal(line, lx)
            .coerceIn(0, chapterLength())
    }

    /** The current chapter's link at chapter-local [local], if any. */
    private fun linkAt(local: Int): TextLink? =
        if (local < 0) null else chapters.getOrNull(chapter)?.linkAt(local)

    /** Follow a tapped link: stop speech, land on its target. */
    private fun followLink(link: TextLink) {
        stopTts()
        displayChapter(link.targetChapter, link.targetOffset)
    }

    private fun onPageTouch(ev: MotionEvent): Boolean {
        when (ev.action) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x; downY = ev.y; downTime = System.currentTimeMillis()
                // Not consumed: a selectable TextView is
                // long-clickable, so it keeps the gesture stream
                // itself, and its own handling (long-press word
                // pick, handle drags) must see every event.
                return false
            }
            MotionEvent.ACTION_UP -> {
                // A live selection (long-press pick or a handle
                // drag just ended): the gesture belongs to the
                // selection machinery — never turn a page or
                // toggle the menu under it.
                if (hasPageSelection()) return false
                if (selectMode) {
                    // Selection mode (entered from a curl
                    // long-press): any plain gesture on the text
                    // page leaves the mode and restores the curl
                    // page. Nothing turns a page here.
                    exitSelectionMode()
                    return true
                }
                val dx = ev.x - downX
                val dy = ev.y - downY
                val dt = System.currentTimeMillis() - downTime
                // "none" mode: no swipe turns (tap zones still work).
                val swipe = store.settings.pageTurnMode != "none" &&
                    kotlin.math.abs(dx) > dp(48) && kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.5
                if (swipe) {
                    if (dx < 0) turnPage(1) else turnPage(-1)
                } else if (kotlin.math.abs(dx) < dp(12) && kotlin.math.abs(dy) < dp(12) && dt < 400) {
                    // A clean tap on a link follows it (v1.0.20);
                    // anywhere else the classic zones apply.
                    val link = linkAt(pageLocalOffsetAt(ev.x, ev.y))
                    if (link != null) {
                        followLink(link)
                    } else {
                        val w = pageView.width
                        when {
                            ev.x < w / 3 -> turnPage(-1)
                            ev.x > w * 2 / 3 -> turnPage(1)
                            else -> toggleMenu()
                        }
                    }
                }
                return true
            }
        }
        return false
    }

    private fun toggleMenu() {
        menuVisible = !menuVisible
        val v = if (menuVisible) View.VISIBLE else View.GONE
        menuBar.visibility = v
        // The top info bar shares the menu's state exactly.
        if (::topBar.isInitialized) topBar.visibility = v
    }

    // ------------------------------------------------- selection / 翻译

    /**
     * True while the curl page (a bitmap — nothing selectable) is
     * swapped out for the plain text page underneath, so the user
     * can long-press and drag-select on it. Entered from a curl
     * long-press, left by any plain tap on the text page.
     */
    private var selectMode = false

    private fun hasPageSelection(): Boolean =
        pageView.selectionStart >= 0 && pageView.selectionEnd > pageView.selectionStart

    private fun clearPageSelection() {
        val t = pageView.text
        if (t is Spannable) Selection.removeSelection(t)
    }

    private fun enterSelectionMode(x: Float, y: Float) {
        if (!loaded || isFinishing || selectMode) return
        selectMode = true
        curlView.visibility = View.GONE
        // v1.0.10, per the user's device report: NO hint toast
        // ("能不能不出现提示"), and no second long-press either —
        // the word under the finger is selected right away, so the
        // handles and the selection toolbar （翻译 included) come
        // up from the one long-press that brought us here. If the
        // programmatic pick can't run (no layout yet, non-spannable
        // text), the mode still stands and a manual long-press on
        // the text page works as before — just silently.
        startSelectionAt(x, y)
    }

    /**
     * Select the word at the curl press point (x, y — the two
     * page layers share one frame, so the point is pageView-local
     * too) on the freshly revealed text page. The offset comes
     * from the page's own layout; the word boundaries from
     * [WordRange] (BreakIterator — the framework picker's own
     * segmentation). Setting the selection on the focused,
     * selectable pageView makes its Editor raise the handles and
     * the floating toolbar, exactly as a native long-press would.
     */
    private fun startSelectionAt(x: Float, y: Float) {
        try {
            val layout = pageView.layout ?: return
            val text = pageView.text as? Spannable ?: return
            if (text.isEmpty()) return
            val lx = x - pageView.totalPaddingLeft + pageView.scrollX
            val ly = (y - pageView.totalPaddingTop + pageView.scrollY).coerceAtLeast(0f)
            val line = layout.getLineForVertical(ly.toInt())
            val offset = layout.getOffsetForHorizontal(line, lx)
            val locale = if (LangDetect.isChineseDominant(fullText.take(2000))) {
                Locale.SIMPLIFIED_CHINESE
            } else {
                Locale.ENGLISH
            }
            val (start, end) = WordRange.around(text, offset, locale)
            if (end <= start) return
            pageView.requestFocus()
            Selection.setSelection(text, start, end)
        } catch (t: Throwable) {
            // Selection is a convenience layer over the mode swap;
            // any failure leaves manual selection available.
        }
    }

    private fun exitSelectionMode() {
        if (!selectMode) return
        selectMode = false
        clearPageSelection()
        if (store.settings.pageTurnMode == "curl") {
            curlView.visibility = View.VISIBLE
        }
    }

    /**
     * Adds our 翻译 and 查字典 items to the framework selection
     * toolbar of [owner] — the page view in page mode (the curl
     * selection layer selects on that same view), the scroll text
     * in scroll mode; the selection is read from whichever view
     * the user actually selected in.
     */
    private fun makeSelectionCallback(owner: TextView): ActionMode.Callback =
        object : ActionMode.Callback {
            override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                menu.add(Menu.NONE, MENU_TRANSLATE_ID, 100, R.string.translate)
                menu.add(Menu.NONE, MENU_DICT_ID, 101, R.string.dict_lookup)
                return true
            }

            override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean = false

            override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                if (item.itemId != MENU_TRANSLATE_ID && item.itemId != MENU_DICT_ID) return false
                val s = owner.selectionStart
                val e = owner.selectionEnd
                val text = if (s >= 0 && e > s && e <= owner.text.length) {
                    owner.text.subSequence(s, e).toString()
                } else {
                    ""
                }
                mode.finish()
                when (item.itemId) {
                    MENU_TRANSLATE_ID -> if (text.isNotBlank()) showTranslateDialog(text)
                    MENU_DICT_ID -> DictLookup.requestFor(text)?.let { openInDictionary(it) }
                }
                return true
            }

            override fun onDestroyActionMode(mode: ActionMode) {}
        }

    /**
     * 查字典： fire the selection at My Dictionary via the
     * standard ACTION_PROCESS_TEXT intent, explicitly addressed
     * to its package. Resolution is checked first (the manifest's
     * <queries> entry keeps the package visible on Android 11+);
     * an unresolvable target — app missing, or installed without
     * a PROCESS_TEXT handler — lands on the 未安装『我的字典』
     * toast, and a resolve/start race is caught the same way.
     * Never a crash, never silence.
     */
    private fun openInDictionary(request: DictLookup.Request) {
        val intent = Intent(request.action).apply {
            setPackage(request.packageName)
            type = request.mimeType
            putExtra(Intent.EXTRA_PROCESS_TEXT, request.text)
            putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, request.readOnly)
        }
        val resolved = packageManager.queryIntentActivities(intent, 0).isNotEmpty()
        if (DictLookup.decide(resolved) != DictLookup.Decision.LAUNCH) {
            Toast.makeText(this, R.string.dict_not_installed, Toast.LENGTH_SHORT).show()
            return
        }
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, R.string.dict_not_installed, Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * Translation popup: the original selection, a 翻译中… state,
     * then the translation — plus a 词典 section (parts of speech,
     * alternative terms, back-translations) when the selection is a
     * single word and Google returned dictionary entries. Any
     * network failure lands on 翻译失败，请检查网络. Since v1.0.9
     * each side has a 🔊 发音 button that pronounces it in its own
     * language (see [speakAloud]).
     */
    private fun showTranslateDialog(selected: String) {
        val query = selected.trim()
        if (query.isEmpty()) return
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        fun label(resId: Int): TextView = TextView(this).apply {
            setText(resId)
            textSize = 12f
            setTextColor(0xFF888888.toInt())
            setPadding(0, dp(10), 0, dp(2))
        }
        // v1.0.9: a 🔊 发音 button at the right end of each section
        // header — the original speaks at once; the translation's
        // button stays disabled until a translation actually lands.
        fun speakButton(onClick: () -> Unit): TextView = TextView(this).apply {
            text = "🔊 " + getString(R.string.speak)
            textSize = 13f
            setTextColor(0xFF1E88E5.toInt())
            setPadding(dp(10), dp(2), 0, dp(2))
            setOnClickListener { onClick() }
        }
        fun headerRow(resId: Int, button: TextView): LinearLayout =
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, dp(2))
                addView(TextView(this@ReaderActivity).apply {
                    setText(resId)
                    textSize = 12f
                    setTextColor(0xFF888888.toInt())
                    layoutParams = LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                    )
                })
                addView(button)
            }
        var translatedText: String? = null
        val resultSpeak = speakButton {
            translatedText?.let { speakAloud(it) }
        }.apply {
            isEnabled = false
            alpha = 0.35f
        }
        container.addView(
            headerRow(R.string.translate_original, speakButton { speakAloud(query) })
        )
        container.addView(TextView(this).apply {
            text = query
            textSize = 15f
        })
        container.addView(headerRow(R.string.translate_result, resultSpeak))
        val resultView = TextView(this).apply {
            setText(R.string.translating)
            textSize = 18f
        }
        container.addView(resultView)
        val dictLabel = label(R.string.translate_dict).apply {
            visibility = View.GONE
        }
        val dictView = TextView(this).apply {
            textSize = 14f
            visibility = View.GONE
        }
        container.addView(dictLabel)
        container.addView(dictView)
        val scroll = ScrollView(this).apply { addView(container) }
        AlertDialog.Builder(this)
            .setTitle(R.string.translate)
            .setView(scroll)
            .setPositiveButton(R.string.ok, null)
            .show()
        thread {
            val outcome = Translator.translate(query)
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                when (outcome) {
                    is TranslateOutcome.Success -> {
                        resultView.text = outcome.translation.text
                        translatedText = outcome.translation.text
                        resultSpeak.isEnabled = true
                        resultSpeak.alpha = 1f
                        val dict = outcome.translation.dict
                        if (dict.isNotEmpty() && TranslateLogic.isWordLike(query)) {
                            dictLabel.visibility = View.VISIBLE
                            dictView.visibility = View.VISIBLE
                            dictView.text = TranslateLogic.formatDict(dict)
                        }
                    }
                    TranslateOutcome.Failure -> {
                        resultView.setText(R.string.translate_fail)
                    }
                }
            }
        }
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

        /**
         * Clean curl tap (v1.0.20): the point is in the shared
         * page frame, so the page view's layout maps it to a char
         * offset exactly as in plain page mode. A hit on a link
         * takes the tap over — no turn, no menu; anything else
         * falls through to the classic zones.
         */
        override fun onTap(x: Float, y: Float): Boolean {
            if (!loaded || chapters.isEmpty()) return false
            val link = linkAt(pageLocalOffsetAt(x, y)) ?: return false
            followLink(link)
            return true
        }

        override fun onLongPressSelect(x: Float, y: Float) = enterSelectionMode(x, y)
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
            val pageText = styledText(chIdx, startLocal, endLocal)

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
        val keep = currentOffset()
        repaginate()
        gotoGlobalOffset(keep)
        computeTotalPages()
    }

    private fun showToc() {
        val titles = chapters.map { it.title }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.toc)
            .setItems(titles) { _, which ->
                stopTts()
                displayChapter(which, 0)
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
                val offset = currentOffset()
                val pct = if (fullText.isEmpty()) 0.0 else offset * 100.0 / fullText.length
                val snippet = fullText.substring(offset, minOf(fullText.length, offset + 60))
                    .replace("\n", " ")
                val b = Bookmark(
                    bookId = bookUri,
                    chapterIndex = chapter,
                    charOffset = offset,
                    pdfPage = 0,
                    chapterTitle = chapters.getOrNull(chapter)?.title ?: "",
                    snippet = snippet,
                    percent = pct,
                    createdAt = System.currentTimeMillis(),
                )
                store.bookmarks.add(b)
                store.saveBookmarks()
                Toast.makeText(this@ReaderActivity, R.string.bookmark_added, Toast.LENGTH_SHORT).show()
                // v1.0.10: also drop a .mrb file into the
                // MyReading folder (silent on the MediaStore path).
                bookmarkExport.afterBookmarkAdded(b, bookTitle)
            }
        }
        container.addView(add)
        // v1.0.10 bookmark files: backfill export + folder status.
        container.addView(TextView(this).apply {
            setText(R.string.bookmark_export_all)
            textSize = 15f
            setTextColor(0xFF1E88E5.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(4))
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
        // Vertical since v1.0.10: the fourth option's label
        // (中文楷体 + 英文系统) is too long for the old horizontal row.
        val fontGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val rbKai = RadioButton(this).apply { setText(R.string.font_kai); id = 1 }
        val rbSys = RadioButton(this).apply { setText(R.string.font_system); id = 2 }
        val rbExt = RadioButton(this).apply { setText(R.string.font_external); id = 3 }
        val rbDual = RadioButton(this).apply { setText(R.string.font_dual); id = 4 }
        fontGroup.addView(rbKai); fontGroup.addView(rbSys); fontGroup.addView(rbExt)
        fontGroup.addView(rbDual)
        fontGroup.check(
            when (s.fontMode) {
                FontChoice.SYSTEM -> 2
                FontChoice.EXTERNAL -> 3
                FontChoice.DUAL -> 4
                else -> 1
            }
        )
        fontGroup.setOnCheckedChangeListener { _, id ->
            when (id) {
                1 -> {
                    s.fontMode = FontChoice.KAI
                    store.saveSettings()
                    onFontSettingsChanged()
                }
                2 -> {
                    s.fontMode = FontChoice.SYSTEM
                    store.saveSettings()
                    onFontSettingsChanged()
                }
                4 -> {
                    s.fontMode = FontChoice.DUAL
                    store.saveSettings()
                    onFontSettingsChanged()
                }
                3 -> {
                    if (Fonts.externalAvailable(this)) {
                        s.fontMode = FontChoice.EXTERNAL
                        store.saveSettings()
                        onFontSettingsChanged()
                    } else {
                        // Nothing to render with yet: go pick the
                        // file; the mode is committed only when a
                        // font actually lands (installExternalFont).
                        launchFontPicker()
                    }
                }
            }
        }
        container.addView(fontGroup)
        container.addView(TextView(this).apply {
            text = if (s.externalFontName.isNotBlank()) {
                getString(R.string.font_current, s.externalFontName)
            } else {
                getString(R.string.font_none)
            }
            textSize = 13f
            setPadding(0, dp(2), 0, 0)
        })
        container.addView(TextView(this).apply {
            setText(R.string.font_pick_file)
            textSize = 15f
            setTextColor(0xFF1E88E5.toInt())
            setPadding(0, dp(6), 0, dp(8))
            setOnClickListener { launchFontPicker() }
        })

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
                        val keep = currentOffset()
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
                            val keep = currentOffset()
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
            redisplayAtCurrent()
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
            ReadingLayout.MODE_SCROLL to R.string.turn_scroll,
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
            onPageTurnModeChanged()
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

        settingsDialog = AlertDialog.Builder(this).setTitle(R.string.settings).setView(container)
            .setPositiveButton(R.string.ok, null)
            .setOnDismissListener { settingsDialog = null }
            .show()
    }

    // ------------------------------------------------------- external font

    /** Re-render after any font change, keeping the reading place. */
    private fun onFontSettingsChanged() {
        applyReadingStyle()
        val keep = currentOffset()
        repaginate()
        gotoGlobalOffset(keep)
        computeTotalPages()
    }

    /**
     * Open the SAF picker for a font file (.ttf/.otf). The settings
     * dialog is dismissed first — the picker's result is applied
     * (and toasted) on its own, so no dialog state has to survive
     * the round trip.
     */
    private fun launchFontPicker() {
        settingsDialog?.dismiss()
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(
                Intent.EXTRA_MIME_TYPES,
                arrayOf(
                    "font/ttf", "font/otf",
                    "application/x-font-ttf", "application/x-font-otf",
                    "application/octet-stream",
                )
            )
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_PICK_FONT)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (::bookmarkExport.isInitialized &&
            bookmarkExport.onActivityResult(requestCode, resultCode, data)
        ) return
        if (requestCode != REQ_PICK_FONT || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        installExternalFont(uri)
    }

    private enum class FontInstallResult { OK, INVALID, FAILED }

    /**
     * Copy the picked font into app-private storage (off the UI
     * thread — a CJK font runs ~15 MB), validate the copied bytes,
     * and only then commit the mode. The copy goes to a temp file
     * first and replaces the stored font only after validation, so
     * a bad pick can never destroy a working one.
     */
    private fun installExternalFont(uri: Uri) {
        val name = queryDisplayName(uri)
            ?: uri.lastPathSegment?.substringAfterLast('/')
            ?: "font"
        thread {
            val result = copyFontIntoPrivateStorage(uri)
            runOnUiThread {
                when (result) {
                    FontInstallResult.OK -> {
                        val s = store.settings
                        s.fontMode = FontChoice.EXTERNAL
                        s.externalFontName = name
                        store.saveSettings()
                        Fonts.invalidateExternal()
                        onFontSettingsChanged()
                        Toast.makeText(
                            this, getString(R.string.font_applied, name),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    FontInstallResult.INVALID -> {
                        // Spec fallback: toast + revert to Kai. If a
                        // usable copy from an earlier pick survives,
                        // the stored mode already renders correctly
                        // through FontChoice.resolve, so only a
                        // modeless state needs the explicit revert.
                        if (!Fonts.externalAvailable(this)) {
                            store.settings.fontMode = FontChoice.KAI
                            store.saveSettings()
                            onFontSettingsChanged()
                        }
                        Toast.makeText(this, R.string.font_invalid, Toast.LENGTH_LONG).show()
                    }
                    FontInstallResult.FAILED ->
                        Toast.makeText(this, R.string.font_copy_failed, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun copyFontIntoPrivateStorage(uri: Uri): FontInstallResult {
        val dest = Fonts.externalFile(this)
        val tmp = java.io.File(dest.parentFile, "external_font.tmp")
        return try {
            val input = contentResolver.openInputStream(uri)
                ?: return FontInstallResult.FAILED
            input.use { ins -> tmp.outputStream().use { out -> ins.copyTo(out) } }
            val head = ByteArray(4)
            var read = 0
            tmp.inputStream().use { ins ->
                while (read < 4) {
                    val n = ins.read(head, read, 4 - read)
                    if (n < 0) break
                    read += n
                }
            }
            if (read < 4 || !FontChoice.isFontData(head)) {
                tmp.delete()
                return FontInstallResult.INVALID
            }
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
            FontInstallResult.OK
        } catch (t: Throwable) {
            tmp.delete()
            FontInstallResult.FAILED
        }
    }

    private fun queryDisplayName(uri: Uri): String? = try {
        contentResolver.query(
            uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
            null, null, null
        )?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) c.getString(idx) else null
            } else {
                null
            }
        }
    } catch (t: Throwable) {
        null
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

    /**
     * (Re)assert the BOOK's TTS language and the user's saved
     * voice. Called at engine setup and again at the start of
     * every book utterance: translation pronunciation (v1.0.9)
     * switches the engine to the selection's language, and book
     * reading must never inherit that — it re-asserts its own
     * settings instead of relying on callbacks to restore them.
     */
    private fun applyBookTtsSettings() {
        val sample = fullText.take(2000)
        val locale = if (LangDetect.isChineseDominant(sample)) Locale.CHINESE else Locale.ENGLISH
        val result = tts?.setLanguage(locale)
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            tts?.setLanguage(Locale.getDefault())
        }
        applySelectedVoice()
    }

    private fun setupTts() {
        applyBookTtsSettings()
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                if (utteranceId == PREVIEW_ID || utteranceId == SPEAK_ID) return // previews/pronunciation: never advance pages
                if (!ttsPlaying || isFinishing) return
                runOnUiThread {
                    if (!ttsPlaying) return@runOnUiThread
                    if (scrollMode) {
                        advanceScrollTts()
                        return@runOnUiThread
                    }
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
                if (utteranceId == PREVIEW_ID || utteranceId == SPEAK_ID) return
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

    /**
     * Pronounce [text] from the translation popup (v1.0.9), in the
     * text's OWN language ([TranslateLogic.speechLangFor]): the
     * 原文 in the source language, the 译文 in the target one.
     *
     * Book-TTS safety is by construction, not by restore: if book
     * reading is playing it is stopped first (the voice picker's
     * previews do the same); the utterance carries [SPEAK_ID],
     * which the progress listener ignores, so it never advances a
     * page and never touches ttsPlaying; and the next book
     * utterance re-asserts the book's language/voice via
     * [applyBookTtsSettings], so the language switched here cannot
     * leak into book reading.
     *
     * No usable voice for the language ⇒ the speak_no_voice hint
     * (the same install-voice-data guidance as the voice picker),
     * never silence.
     */
    private fun speakAloud(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        if (ttsPlaying) stopTts()
        ensureTtsReady {
            val engine = tts ?: return@ensureTtsReady
            try {
                val lang = TranslateLogic.speechLangFor(t)
                val locale = if (lang == TranslateLogic.SOURCE_ZH) {
                    Locale.SIMPLIFIED_CHINESE
                } else {
                    Locale.US
                }
                val result = engine.setLanguage(locale)
                if (result == TextToSpeech.LANG_MISSING_DATA ||
                    result == TextToSpeech.LANG_NOT_SUPPORTED
                ) {
                    Toast.makeText(this, R.string.speak_no_voice, Toast.LENGTH_LONG).show()
                    return@ensureTtsReady
                }
                // A voice of the text's own language: the user's
                // saved voice when it is one (the picker only saves
                // Chinese voices), else the first matching voice the
                // engine offers; if it offers none, its own default
                // for the language (just set) applies.
                val langCode = locale.language
                val saved = store.settings.ttsVoiceName
                val all = engine.voices ?: emptySet()
                val voice = all.firstOrNull {
                    it.name == saved && it.locale?.language == langCode
                } ?: all.firstOrNull { it.locale?.language == langCode }
                if (voice != null) engine.setVoice(voice)
                val params = Bundle()
                params.putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, SPEAK_ID)
                engine.speak(t, TextToSpeech.QUEUE_FLUSH, params, SPEAK_ID)
            } catch (e: Throwable) {
                Toast.makeText(this, R.string.speak_no_voice, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun speakCurrentPage() {
        if (scrollMode) {
            // Scroll reading has no "page": speak from the first
            // visible line, in page-sized chunks (see below).
            speakScrollFrom(firstVisibleLocalOffset())
            return
        }
        val engine = tts ?: return
        applyBookTtsSettings()
        val text = pageView.text?.toString()?.trim().orEmpty()
        if (text.isBlank()) return
        ttsPlaying = true
        ttsBtn.setText(R.string.tts_stop)
        val params = Bundle()
        params.putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, "page")
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, params, "page")
    }

    /**
     * Speak the chapter chunk starting at chapter-local [start]
     * (scroll mode). Chunks end at paragraph/sentence boundaries
     * via ScrollMath.chunkEnd; blank chunks (page-break filler)
     * are skipped silently.
     */
    private fun speakScrollFrom(start: Int) {
        val engine = tts ?: return
        if (!loaded || chapters.isEmpty()) return
        applyBookTtsSettings()
        val text = chapterText()
        var s = start.coerceIn(0, text.length)
        while (true) {
            if (s >= text.length) {
                // Ran off the chapter end without speaking.
                val next = ScrollMath.chapterAt(ScrollMath.Edge.BOTTOM, chapter, chapters.size)
                if (next == null) {
                    stopTts()
                    return
                }
                showScrollChapter(next, 0, toBottom = false)
                speakScrollFrom(0)
                return
            }
            val end = ScrollMath.chunkEnd(text, s, TTS_CHUNK_CHARS)
            val chunk = text.substring(s, end).trim()
            if (chunk.isNotEmpty()) {
                ttsChunkStart = s
                ttsChunkEnd = end
                ttsPlaying = true
                ttsBtn.setText(R.string.tts_stop)
                val params = Bundle()
                params.putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, "page")
                engine.speak(chunk, TextToSpeech.QUEUE_FLUSH, params, "page")
                return
            }
            s = end
        }
    }

    /** One scroll-mode chunk finished: scroll to the next and speak it. */
    private fun advanceScrollTts() {
        when {
            ttsChunkEnd < chapterLength() -> {
                scrollToLocalOffset(ttsChunkEnd)
                speakScrollFrom(ttsChunkEnd)
            }
            chapter + 1 < chapters.size -> {
                showScrollChapter(chapter + 1, 0, toBottom = false)
                speakScrollFrom(0)
            }
            else -> stopTts()
        }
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

/**
 * ScrollView for scroll reading (Feature 5): reports scroll
 * changes and — the chapter-flow gesture — a touch drag that
 * pushes past the top/bottom edge. Each edge fires once per
 * approach: it re-arms only after the scroll position leaves the
 * edge, so resting at a chapter's end never machine-guns chapter
 * changes, and one deliberate extra push flows into the next (or
 * previous) chapter.
 */
class FlowScrollView(context: Context) : ScrollView(context) {

    var onScrolled: (() -> Unit)? = null
    var onOverscrollTop: (() -> Unit)? = null
    var onOverscrollBottom: (() -> Unit)? = null

    private var topArmed = true
    private var bottomArmed = true

    override fun overScrollBy(
        deltaX: Int, deltaY: Int, scrollX: Int, scrollY: Int,
        scrollRangeX: Int, scrollRangeY: Int,
        maxOverScrollX: Int, maxOverScrollY: Int, isTouchEvent: Boolean,
    ): Boolean {
        if (isTouchEvent) {
            if (deltaY < 0 && scrollY <= 0 && topArmed) {
                topArmed = false
                onOverscrollTop?.invoke()
            } else if (deltaY > 0 && scrollY >= scrollRangeY && bottomArmed) {
                bottomArmed = false
                onOverscrollBottom?.invoke()
            }
        }
        return super.overScrollBy(
            deltaX, deltaY, scrollX, scrollY, scrollRangeX, scrollRangeY,
            maxOverScrollX, maxOverScrollY, isTouchEvent
        )
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        val child = getChildAt(0)
        val range = if (child == null) 0 else (child.height - height).coerceAtLeast(0)
        if (t > 0) topArmed = true
        if (t < range) bottomArmed = true
        onScrolled?.invoke()
    }
}
