package com.dannycom888.myreading.ui

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Bundle
import android.graphics.Shader
import android.text.Editable
import android.text.TextWatcher
import android.util.LruCache
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import com.dannycom888.myreading.R
import com.dannycom888.myreading.data.CoverLibraryPass
import com.dannycom888.myreading.data.Covers
import com.dannycom888.myreading.data.LibraryScanner
import com.dannycom888.myreading.data.Progress
import com.dannycom888.myreading.data.Store
import com.dannycom888.myreading.data.TemplateCovers
import com.dannycom888.myreading.model.AutoOpen
import com.dannycom888.myreading.model.BookmarkFile
import com.dannycom888.myreading.model.BookEntry
import com.dannycom888.myreading.model.BookFormat
import com.dannycom888.myreading.model.ShelfGesture
import com.dannycom888.myreading.model.ShelfGrouping
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import kotlin.random.Random

/**
 * The shelf: the picked folder's own structure, no invented categories.
 * Subfolders are shelf entries; tapping one opens its books in a 3-column
 * cover grid; loose books in a folder sit alongside. Cached index shows
 * instantly on cold start; a background rescan refreshes it.
 */
class MainActivity : BaseActivity() {

    private lateinit var store: Store
    private lateinit var grid: GridView
    private lateinit var shelfList: ListView
    private lateinit var titleView: TextView
    private lateinit var searchBar: EditText
    private var currentFolder: String = ""
    private var searchQuery: String = ""
    private var items: List<ShelfItem> = emptyList()
    private var shelfRows: List<ShelfRow> = emptyList()

    /** Content rows only (no fillers); [shelfRows] adds the fillers. */
    private var shelfBaseRows: List<ShelfRow> = emptyList()
    private var fillerCount = 0

    /** Root-grid board-only filler CELLS (v1.0.14; multiple of 3). */
    private var gridFillerCells = 0
    private val pool = Executors.newFixedThreadPool(3)

    /**
     * Bounded cover cache (16 MB of bitmaps). The v1.0.1 HashMap grew
     * without limit while scrolling — one of the memory pressures
     * behind the folder-open crash.
     */
    private val coverMemCache = object : LruCache<String, Covers.CoverResult>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Covers.CoverResult): Int =
            value.bitmap?.byteCount?.coerceAtLeast(1) ?: 1
    }

    private sealed class ShelfItem {
        data class Folder(val path: String, val name: String, val count: Int) : ShelfItem()
        data class Book(val book: BookEntry) : ShelfItem()
    }

    /**
     * One row of the in-folder bookshelf view (v1.0.13): up to three
     * tiles — backpack folders and books mixed, folders first — on
     * one board. [EmptyRow] is a board with nothing on it, appended
     * so the bookcase fills the whole visible height (scope
     * addition: no bare wall under a short folder).
     */
    private sealed class ShelfRow {
        data class TilesRow(val items: List<ShelfItem>) : ShelfRow()
        object EmptyRow : ShelfRow()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(filesDir)
        buildUi()
        // v1.0.10: launched by tapping a .mrb bookmark file — that
        // explicit intent WINS over the auto-open below: the user
        // asked for one specific place in one specific book.
        if (isBookmarkLaunch(intent)) {
            if (store.settings.rootUri.isEmpty()) {
                showPickPrompt()
            } else {
                refreshShelf()
                rescan()
            }
            handleBookmarkFile(intent?.data)
            return
        }
        if (store.settings.rootUri.isEmpty()) {
            showPickPrompt()
        } else {
            refreshShelf()
            rescan()
            // v1.0.8: on a FRESH launch (not a recreate / rotation —
            // those carry savedInstanceState), reopen the last-read
            // book at its saved position instead of leaving the user
            // on the shelf. The reader is started over this same
            // shelf instance, so 退出/back returns here as before.
            // The decision runs against the cached index; if the
            // book has since been deleted or removed, AutoOpen
            // returns null and the shelf is the landing.
            if (savedInstanceState == null) {
                try {
                    AutoOpen.target(store.settings.lastReadUri, store.books)
                        ?.let { openBook(it) }
                } catch (t: Throwable) {
                    // Auto-open is a convenience; the shelf stands.
                }
            }
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0xFF4E342E.toInt())
            setPadding(dp(12), dp(8), dp(8), dp(8))
        }
        titleView = TextView(this).apply {
            text = getString(R.string.app_name)
            setTextColor(Color.WHITE)
            textSize = 19f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        bar.addView(titleView)
        val searchBtn = TextView(this).apply {
            text = "🔍"
            textSize = 18f
            setPadding(dp(10), dp(4), dp(10), dp(4))
            setOnClickListener { toggleSearch() }
        }
        bar.addView(searchBtn)
        val menuBtn = TextView(this).apply {
            text = "⋮"
            setTextColor(Color.WHITE)
            textSize = 22f
            setPadding(dp(10), dp(2), dp(10), dp(2))
            setOnClickListener { showOverflow(it) }
        }
        bar.addView(menuBtn)
        root.addView(bar)

        searchBar = EditText(this).apply {
            hint = getString(R.string.search_hint)
            setSingleLine(true)
            visibility = View.GONE
            setBackgroundColor(Color.WHITE)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) {
                    searchQuery = s?.toString()?.trim().orEmpty()
                    refreshShelf()
                }

                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        root.addView(searchBar)

        grid = GridView(this).apply {
            numColumns = 3
            // v1.0.14: no grid spacing — the shelf board now lives
            // INSIDE each cell (see ShelfAdapter.buildCell), so
            // boards are part of the scrolling content and can never
            // detach from their tiles the way the v1.0.13 fixed
            // background boards did (书包不会随着书架移动). Zero
            // spacing lets the per-cell board strips meet into one
            // continuous plank per row.
            horizontalSpacing = 0
            verticalSpacing = 0
            setPadding(dp(10), dp(10), dp(10), dp(10))
            // Plain wood wall only; the boards moved into the cells.
            background = BitmapDrawable(resources, ShelfArt.wallBitmap(this@MainActivity)).apply {
                setTileModeXY(Shader.TileMode.MIRROR, Shader.TileMode.MIRROR)
            }
            adapter = ShelfAdapter()
            // Keep the empty-board filler cells matched to the
            // visible height, like the in-folder shelf's fillers.
            viewTreeObserver.addOnGlobalLayoutListener { updateGridFillers() }
            setOnItemClickListener { _, _, pos, _ ->
                when (val item = items.getOrNull(pos)) {
                    is ShelfItem.Folder -> {
                        currentFolder = item.path
                        refreshShelf()
                    }
                    is ShelfItem.Book -> openBook(item.book)
                    null -> Unit
                }
            }
            setOnItemLongClickListener { _, _, pos, _ ->
                val item = items.getOrNull(pos)
                if (item is ShelfItem.Book) {
                    showBookMenu(item.book)
                    true
                } else false
            }
        }
        root.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // In-folder bookshelf (v1.0.2): rows of 3 books standing on
        // wooden boards over a warm wood wall. Shown only inside a
        // folder; root and search keep the grid above.
        shelfList = ListView(this).apply {
            divider = null
            dividerHeight = 0
            background = BitmapDrawable(resources, ShelfArt.wallBitmap(this@MainActivity)).apply {
                setTileModeXY(Shader.TileMode.MIRROR, Shader.TileMode.MIRROR)
            }
            adapter = ShelfRowAdapter()
            visibility = View.GONE
            // Keep the empty-board fillers matched to the visible
            // height (rotation, bar toggles): recompute on layout.
            viewTreeObserver.addOnGlobalLayoutListener { updateFillerRows() }
        }
        root.addView(shelfList, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    /** Folder contents get the bookshelf; root/search keep the grid. */
    private fun updateViewMode() {
        val shelf = currentFolder.isNotEmpty() && searchQuery.isEmpty()
        shelfList.visibility = if (shelf) View.VISIBLE else View.GONE
        grid.visibility = if (shelf) View.GONE else View.VISIBLE
    }

    private fun toggleSearch() {
        if (searchBar.visibility == View.VISIBLE) {
            searchBar.visibility = View.GONE
            searchBar.text = null
            searchQuery = ""
            refreshShelf()
        } else {
            searchBar.visibility = View.VISIBLE
            searchBar.requestFocus()
        }
    }

    private fun showOverflow(anchor: View) {
        val popup = PopupMenu(this, anchor)
        val m: Menu = popup.menu
        m.add(0, 1, 0, R.string.menu_repick_folder)
        m.add(0, 2, 0, R.string.menu_rescan)
        m.add(0, 3, 0, R.string.menu_random)
        m.add(0, 4, 0, R.string.menu_language)
        m.add(0, 5, 0, R.string.menu_about)
        popup.setOnMenuItemClickListener { item: MenuItem ->
            when (item.itemId) {
                1 -> pickFolder()
                2 -> rescan(manual = true)
                3 -> openRandom()
                4 -> {
                    store.settings.lang = if (store.settings.lang == "en") "zh" else "en"
                    store.saveSettings()
                    recreate()
                }
                5 -> showAbout()
            }
            true
        }
        popup.show()
    }

    private fun showPickPrompt() {
        AlertDialog.Builder(this)
            .setTitle(R.string.pick_folder_title)
            .setMessage(R.string.pick_folder_prompt)
            .setPositiveButton(R.string.pick_folder_button) { _, _ -> pickFolder() }
            .setCancelable(false)
            .show()
    }

    private fun pickFolder() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            )
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_PICK_TREE)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK_TREE && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            try {
                contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (e: Exception) {
                // Permission may already be held.
            }
            store.settings.rootUri = uri.toString()
            store.saveSettings()
            currentFolder = ""
            rescan(manual = true)
        }
    }

    private fun rescan(manual: Boolean = false) {
        val rootUri = store.settings.rootUri
        if (rootUri.isEmpty()) return
        if (manual) Toast.makeText(this, R.string.scanning, Toast.LENGTH_SHORT).show()
        val removedSnapshot = HashSet(store.removed)
        pool.execute {
            val scanned = try {
                LibraryScanner.scan(this, Uri.parse(rootUri), removedSnapshot)
            } catch (e: Exception) {
                null
            }
            if (scanned != null) {
                runOnUiThread {
                    if (scanned != store.books) {
                        store.setBooks(scanned)
                    }
                    refreshShelf()
                }
                // v1.0.8: every completed scan (cold start, upgrade,
                // root pick, manual rescan) offers the full-library
                // cover pass its fresh book list. The pass itself
                // decides what is still owed a fingerprint — on an
                // already-complete registry this is a pure set
                // comparison with zero file IO. Kicked even when the
                // scan changed nothing: an interrupted pass from a
                // previous session resumes here.
                CoverLibraryPass.maybeStart(this@MainActivity, scanned) {
                    onCoverPassProgress()
                }
            }
        }
    }

    /**
     * The cover pass finished another folder's worth of books
     * (v1.0.8): groups may have formed around books whose real cover
     * is already sitting in the memory cache on screen. Evict those
     * entries and rebind so the books flip to their title+author
     * placeholders live — no restart, no folder round-trip.
     */
    private fun onCoverPassProgress() {
        runOnUiThread {
            try {
                var evicted = false
                for (b in store.books) {
                    if (TemplateCovers.isTemplateIfLoaded(TemplateCovers.identityOf(b))) {
                        // Both renderings: the flat cover and the
                        // v1.0.11 3D composite.
                        for (k in listOf(b.uriString, b.uriString + "|3d")) {
                            if (coverMemCache.get(k)?.isReal == true) {
                                coverMemCache.remove(k)
                                evicted = true
                            }
                        }
                    }
                }
                if (evicted) refreshShelf()
            } catch (t: Throwable) {
                // A failed refresh must not kill the pass callback.
            }
        }
    }

    /**
     * Folder-open hardening (v1.0.2): building the listing must never
     * crash the app. Any failure degrades to an empty view plus an
     * error toast instead of taking the process down.
     */
    private fun refreshShelf() {
        try {
            refreshShelfOrThrow()
        } catch (t: Throwable) {
            items = emptyList()
            shelfRows = emptyList()
            shelfBaseRows = emptyList()
            fillerCount = 0
            gridFillerCells = 0
            try {
                (grid.adapter as? ShelfAdapter)?.notifyDataSetChanged()
                (shelfList.adapter as? ShelfRowAdapter)?.notifyDataSetChanged()
                updateViewMode()
            } catch (ignored: Throwable) {
                // Even the fallback UI update failed; stay alive.
            }
            if (store.settings.rootUri.isNotEmpty()) {
                Toast.makeText(this, R.string.shelf_load_error, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun refreshShelfOrThrow() {
        val books = store.books
        titleView.text = when {
            searchQuery.isNotEmpty() -> getString(R.string.menu_search) + ": " + searchQuery
            currentFolder.isEmpty() -> getString(R.string.shelf_root_name)
            else -> ShelfGrouping.displayName(currentFolder)
        }
        if (searchQuery.isNotEmpty()) {
            items = books.filter { it.title.contains(searchQuery, ignoreCase = true) }
                .map { ShelfItem.Book(it) }
            shelfBaseRows = emptyList()
            shelfRows = emptyList()
            fillerCount = 0
            gridFillerCells = 0
        } else {
            // v1.0.13: a child folder whose only content is its own
            // folder-of-images entry collapses into a BOOK (first-
            // image cover) instead of a folder tile — at any depth.
            val folders = ArrayList<ShelfItem.Folder>()
            val collapsed = ArrayList<BookEntry>()
            for (path in ShelfGrouping.childFolders(books, currentFolder)) {
                val imageBook = ShelfGrouping.collapsedImageBook(books, path)
                if (imageBook != null) {
                    collapsed.add(imageBook)
                } else {
                    folders.add(
                        ShelfItem.Folder(
                            path,
                            ShelfGrouping.displayName(path),
                            ShelfGrouping.countUnder(books, path)
                        )
                    )
                }
            }
            val loose = (ShelfGrouping.booksIn(books, currentFolder) + collapsed)
                .sortedBy { it.title.lowercase() }
            items = folders + loose.map { ShelfItem.Book(it) }
            // Bookshelf rows (v1.0.13 scope addition): subfolders
            // join the shelf as backpack tiles in the same 3-across
            // rows as the books — folders first, then books — at
            // every depth, replacing the old orange folder rows.
            shelfBaseRows = items.chunked(3).map { ShelfRow.TilesRow(it) }
            shelfRows = shelfBaseRows
            fillerCount = 0
            gridFillerCells = 0
        }
        (grid.adapter as ShelfAdapter).notifyDataSetChanged()
        (shelfList.adapter as ShelfRowAdapter).notifyDataSetChanged()
        updateViewMode()
        if (shelfList.visibility == View.VISIBLE) {
            shelfList.post { updateFillerRows() }
        }
        if (grid.visibility == View.VISIBLE) {
            grid.post { updateGridFillers() }
        }
        if (items.isEmpty() && store.settings.rootUri.isNotEmpty() && searchQuery.isEmpty()) {
            Toast.makeText(this, R.string.empty_folder, Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * Root-grid empty-board fillers (v1.0.14): the grid twin of
     * [updateFillerRows]. Board-only CELLS (in whole rows of 3) pad
     * the root shelf until the content reaches the grid's visible
     * height, so a short root still shows a complete bookcase — and
     * because the fillers are real adapter items, their boards
     * scroll with the content like every other row's. Root browsing
     * only: search results never grow fake shelves.
     */
    private fun updateGridFillers() {
        try {
            if (!::grid.isInitialized) return
            if (grid.visibility != View.VISIBLE) return
            if (searchQuery.isNotEmpty() || currentFolder.isNotEmpty()) {
                if (gridFillerCells != 0) {
                    gridFillerCells = 0
                    (grid.adapter as? ShelfAdapter)?.notifyDataSetChanged()
                }
                return
            }
            val viewport = grid.height
            if (viewport <= 0) return
            val rowPx = dp(202).coerceAtLeast(1)
            val contentRows = (items.size + 2) / 3
            val contentPx = contentRows * rowPx + grid.paddingTop + grid.paddingBottom
            val neededRows = if (contentPx >= viewport) 0
            else (viewport - contentPx + rowPx - 1) / rowPx
            val neededCells = neededRows * 3
            if (neededCells != gridFillerCells) {
                gridFillerCells = neededCells
                (grid.adapter as? ShelfAdapter)?.notifyDataSetChanged()
            }
        } catch (t: Throwable) {
            // Fillers are decoration; never let them break the shelf.
        }
    }

    /**
     * Empty-board fillers (v1.0.13 scope addition): pad the shelf
     * with board-only rows until the content reaches the list's
     * visible height, so a folder with two books still shows a
     * complete bookcase instead of bare wall. Rows are 231dp
     * (200 strip + 10 gap + 21 board). Only the count is adjusted;
     * scrolling behaviour is otherwise unchanged.
     */
    private fun updateFillerRows() {
        try {
            if (!::shelfList.isInitialized) return
            if (shelfList.visibility != View.VISIBLE) return
            val viewport = shelfList.height
            if (viewport <= 0) return
            val rowPx = dp(231).coerceAtLeast(1)
            val contentPx = shelfBaseRows.size * rowPx
            val needed = if (contentPx >= viewport) 0
            else (viewport - contentPx + rowPx - 1) / rowPx
            if (needed != fillerCount) {
                fillerCount = needed
                shelfRows = shelfBaseRows + List(needed) { ShelfRow.EmptyRow }
                (shelfList.adapter as? ShelfRowAdapter)?.notifyDataSetChanged()
            }
        } catch (t: Throwable) {
            // Fillers are decoration; never let them break the shelf.
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent != null) setIntent(intent)
        if (isBookmarkLaunch(intent)) handleBookmarkFile(intent?.data)
    }

    /** True when this launch came from tapping a .mrb bookmark file. */
    private fun isBookmarkLaunch(intent: Intent?): Boolean =
        intent?.action == Intent.ACTION_VIEW && intent.data != null

    /**
     * Open a tapped .mrb bookmark file (v1.0.10): read + parse it
     * off the UI thread (content:// from MediaStore or a documents
     * provider, or a plain file path — the stream read covers all
     * three), resolve the book against the library index, stamp
     * the file's position as the book's saved progress — the same
     * contract as tapping the bookmark inside the app, since the
     * readers restore from progress — and open the right reader.
     * A file that isn't ours, or whose book has left the library,
     * lands on the shelf with a clear message: never a crash,
     * never a silent dead end.
     */
    private fun handleBookmarkFile(uri: Uri?) {
        if (uri == null) return
        pool.execute {
            val data = try {
                contentResolver.openInputStream(uri)?.use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_BOOKMARK_BYTES) break
                        out.write(buf, 0, n)
                    }
                    BookmarkFile.decode(String(out.toByteArray(), Charsets.UTF_8))
                }
            } catch (t: Throwable) {
                null
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (data == null) {
                    Toast.makeText(this, R.string.bookmark_bad_file, Toast.LENGTH_LONG)
                        .show()
                    return@runOnUiThread
                }
                val book = BookmarkFile.resolve(data, store.books)
                if (book == null) {
                    Toast.makeText(this, R.string.bookmark_book_gone, Toast.LENGTH_LONG)
                        .show()
                    return@runOnUiThread
                }
                store.progress[book.uriString] = Progress(
                    chapterIndex = data.chapterIndex,
                    charOffset = data.charOffset,
                    pdfPage = data.pdfPage,
                    percent = data.percent,
                )
                store.saveProgress()
                openBook(book)
            }
        }
    }

    private fun openBook(book: BookEntry) {
        // Guarded: a tap must never die silently — if the reader
        // can't even start, the user gets the failure message.
        try {
            val intent = when (book.format) {
                BookFormat.PDF -> Intent(this, PdfReaderActivity::class.java)
                // v1.0.13: image books (BUKA packages, folders of
                // page images, PSD composites) open in the image
                // reader; image MOBIs still enter through the text
                // reader, which classifies and hands off.
                BookFormat.BUKA -> Intent(this, ImageReaderActivity::class.java).apply {
                    putExtra(ImageReaderActivity.EXTRA_KIND, ImageReaderActivity.KIND_BUKA)
                }
                BookFormat.IMAGES -> Intent(this, ImageReaderActivity::class.java).apply {
                    putExtra(ImageReaderActivity.EXTRA_KIND, ImageReaderActivity.KIND_FOLDER)
                }
                BookFormat.PSD -> Intent(this, ImageReaderActivity::class.java).apply {
                    putExtra(ImageReaderActivity.EXTRA_KIND, ImageReaderActivity.KIND_PSD)
                }
                else -> Intent(this, ReaderActivity::class.java)
            }
            intent.putExtra(EXTRA_BOOK_URI, book.uriString)
            startActivity(intent)
        } catch (t: Throwable) {
            Toast.makeText(this, R.string.load_fail, Toast.LENGTH_LONG).show()
        }
    }

    override fun onResume() {
        super.onResume()
        if (::grid.isInitialized) refreshShelf()
    }

    private fun openRandom() {
        if (store.books.isEmpty()) {
            Toast.makeText(this, R.string.random_none, Toast.LENGTH_SHORT).show()
            return
        }
        openBook(store.books[Random.nextInt(store.books.size)])
    }

    private fun showBookMenu(book: BookEntry) {
        val sizeMb = "%.1f MB".format(book.size / 1024.0 / 1024.0)
        val info = listOf(
            getString(R.string.info_name, book.title),
            getString(R.string.info_folder, book.folder.ifEmpty { "/" }),
            getString(R.string.info_format, book.format.name),
            getString(R.string.info_size, sizeMb),
        ).joinToString("\n")
        AlertDialog.Builder(this)
            .setTitle(R.string.book_info)
            .setMessage(info)
            .setPositiveButton(R.string.ok, null)
            .setNegativeButton(R.string.remove_from_shelf) { _, _ ->
                store.removed.add(book.uriString)
                store.setBooks(store.books.filter { it.uriString != book.uriString })
                store.progress.remove(book.uriString)
                store.saveProgress()
                refreshShelf()
                Toast.makeText(this, R.string.removed_note, Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun showAbout() {
        val version = try {
            packageManager.getPackageInfo(packageName, 0).versionName
        } catch (e: Exception) {
            "1.0.0"
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(16), dp(24), dp(8))
        }
        layout.addView(TextView(this).apply {
            text = getString(R.string.app_name)
            textSize = 20f
            gravity = Gravity.CENTER
        })
        layout.addView(TextView(this).apply {
            text = getString(R.string.about_version, version)
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, 0)
        })
        val wechat = TextView(this).apply {
            text = getString(R.string.about_wechat, WECHAT_ID)
            gravity = Gravity.CENTER
            textSize = 16f
            setPadding(0, dp(12), 0, dp(12))
            setOnClickListener {
                val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("wechat", WECHAT_ID))
                Toast.makeText(this@MainActivity, R.string.copied, Toast.LENGTH_SHORT).show()
            }
        }
        layout.addView(wechat)
        layout.addView(ImageView(this).apply {
            setImageResource(R.drawable.wechat_qr)
            layoutParams = LinearLayout.LayoutParams(dp(180), dp(180))
        })
        AlertDialog.Builder(this).setView(layout).setPositiveButton(R.string.ok, null).show()
    }

    /**
     * One shelf Back step, shared by the system Back button and the
     * right-swipe gesture (v1.0.9): clear an active search, else go
     * up one folder. Returns true when a step was taken; at the
     * root there is nowhere to go and it returns false.
     */
    private fun shelfBack(): Boolean {
        if (searchQuery.isNotEmpty()) {
            searchBar.text = null
            searchQuery = ""
            refreshShelf()
            return true
        }
        if (currentFolder.isNotEmpty()) {
            currentFolder = ShelfGrouping.parentOf(currentFolder)
            refreshShelf()
            return true
        }
        return false
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (shelfBack()) return
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    // ------------------------------------------------ right swipe = back

    private var swipeTracker: VelocityTracker? = null
    private var swipeDownRawX = 0f
    private var swipeDownRawY = 0f
    private var swipeCandidate = false

    /** True when the event's raw position lands on a visible shelf view. */
    private fun isOnShelf(ev: MotionEvent): Boolean {
        fun within(v: View): Boolean {
            if (v.visibility != View.VISIBLE) return false
            val loc = IntArray(2)
            v.getLocationOnScreen(loc)
            return ev.rawX >= loc[0] && ev.rawX < loc[0] + v.width &&
                ev.rawY >= loc[1] && ev.rawY < loc[1] + v.height
        }
        return (::grid.isInitialized && within(grid)) ||
            (::shelfList.isInitialized && within(shelfList))
    }

    /**
     * Swipe-back (v1.0.9, "书架向左拨回到文件夹" — the user's
     * clarification: the finger travels LEFT → RIGHT, like pulling
     * the previous screen back in from the left): observe the
     * touch stream without consuming it — taps, long-presses and
     * vertical scrolling pass through untouched. Only a completed
     * gesture that [ShelfGesture] recognises AND that actually
     * navigates ([shelfBack] took a step) swallows its ACTION_UP:
     * the cell under the finger gets an ACTION_CANCEL instead, so
     * it can't also fire its click against the view we just left.
     * At the root nothing is swallowed and nothing happens.
     * Gestures starting outside the shelf views (top bar, search
     * field) are never candidates. A leftward swipe does nothing.
     */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                swipeCandidate = isOnShelf(ev)
                swipeTracker?.recycle()
                swipeTracker = null
                if (swipeCandidate) {
                    swipeDownRawX = ev.rawX
                    swipeDownRawY = ev.rawY
                    swipeTracker = VelocityTracker.obtain().apply { addMovement(ev) }
                }
            }
            MotionEvent.ACTION_MOVE -> if (swipeCandidate) swipeTracker?.addMovement(ev)
            MotionEvent.ACTION_POINTER_DOWN -> swipeCandidate = false
            MotionEvent.ACTION_CANCEL -> {
                swipeCandidate = false
                swipeTracker?.recycle()
                swipeTracker = null
            }
            MotionEvent.ACTION_UP -> {
                if (swipeCandidate) {
                    swipeCandidate = false
                    val tracker = swipeTracker
                    swipeTracker = null
                    tracker?.addMovement(ev)
                    tracker?.computeCurrentVelocity(1000)
                    val vx = tracker?.xVelocity ?: 0f
                    val vy = tracker?.yVelocity ?: 0f
                    tracker?.recycle()
                    val isSwipe = ShelfGesture.isRightSwipe(
                        ev.rawX - swipeDownRawX,
                        ev.rawY - swipeDownRawY,
                        vx, vy,
                        resources.displayMetrics.density,
                    )
                    if (isSwipe && shelfBack()) {
                        val cancel = MotionEvent.obtain(ev)
                        cancel.action = MotionEvent.ACTION_CANCEL
                        super.dispatchTouchEvent(cancel)
                        cancel.recycle()
                        return true
                    }
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    /** Generated placeholder cover, or null if even that fails. */
    private fun placeholderFor(book: BookEntry): Bitmap? =
        try {
            Covers.generatedCover(book)
        } catch (t: Throwable) {
            null
        }

    /**
     * Async cover load shared by both adapters: shows [placeholder]
     * immediately, swaps in the real cover when ready. Every step is
     * Throwable-guarded — a bad book degrades to its placeholder.
     * [shelf] (v1.0.11) loads the 3D book + reflection composite
     * instead of the flat cover, under its own memory-cache key so
     * the two renderings never serve each other.
     */
    private fun loadCoverInto(
        image: ImageView,
        book: BookEntry,
        placeholder: Bitmap?,
        shelf: Boolean = false,
    ) {
        val key = if (shelf) book.uriString + "|3d" else book.uriString
        val cached = coverMemCache.get(key)
        if (cached?.bitmap != null) {
            // v1.0.8: never serve a cached REAL cover for a book now
            // known to carry a shared template cover — the group may
            // have formed (via browsing or the library pass) after
            // this bitmap was cached. The check is in-memory only;
            // before the registry loads it degrades to v1.0.7
            // behaviour, and Covers.loadCover re-checks with the
            // loaded registry on the pool thread anyway.
            val staleTemplate = cached.isReal &&
                TemplateCovers.isTemplateIfLoaded(TemplateCovers.identityOf(book))
            if (!staleTemplate) {
                image.tag = null
                image.setImageBitmap(cached.bitmap)
                return
            }
            coverMemCache.remove(key)
        }
        image.tag = key
        image.setImageBitmap(placeholder)
        pool.execute {
            val result = try {
                if (shelf) Covers.loadShelfBook(this@MainActivity, book)
                else Covers.loadCover(this@MainActivity, book)
            } catch (t: Throwable) {
                null
            }
            if (result?.bitmap != null) {
                coverMemCache.put(key, result)
                runOnUiThread {
                    if (image.tag == key) image.setImageBitmap(result.bitmap)
                }
            }
        }
    }

    private inner class ShelfAdapter : BaseAdapter() {
        // Count includes the board-only filler cells appended at
        // the root (v1.0.14): positions >= items.size are fillers.
        override fun getCount(): Int = items.size + gridFillerCells
        override fun getItem(pos: Int): Any = items.getOrNull(pos) ?: ""
        override fun getItemId(pos: Int): Long = pos.toLong()

        override fun getView(pos: Int, convertView: View?, parent: ViewGroup?): View {
            val cell = (convertView as? LinearLayout) ?: buildCell()
            val item = items.getOrNull(pos)
            if (item == null) {
                bindFiller(cell)
                return cell
            }
            try {
                bind(cell, item)
            } catch (t: Throwable) {
                // Last-resort cell: title only, no image work at all.
                try {
                    val content = cell.getChildAt(0) as LinearLayout
                    (content.getChildAt(0) as ImageView).setImageBitmap(null)
                    (content.getChildAt(1) as TextView).text =
                        (item as? ShelfItem.Book)?.book?.title
                            ?: (item as? ShelfItem.Folder)?.name ?: ""
                    (content.getChildAt(2) as TextView).text = ""
                } catch (ignored: Throwable) {
                    // Stay alive no matter what.
                }
            }
            return cell
        }

        /** A board-only filler cell: empty stand space + the board. */
        private fun bindFiller(cell: LinearLayout) {
            try {
                val content = cell.getChildAt(0) as LinearLayout
                val image = content.getChildAt(0) as ImageView
                image.tag = null
                image.setImageBitmap(null)
                (content.getChildAt(1) as TextView).text = ""
                (content.getChildAt(2) as TextView).text = ""
            } catch (ignored: Throwable) {
                // Stay alive no matter what.
            }
        }

        private fun bind(cell: LinearLayout, item: ShelfItem) {
            val content = cell.getChildAt(0) as LinearLayout
            val image = content.getChildAt(0) as ImageView
            val label = content.getChildAt(1) as TextView
            val sub = content.getChildAt(2) as TextView
            when (item) {
                is ShelfItem.Folder -> {
                    image.tag = null
                    // v1.0.11: folders are school bags with a
                    // reflection (ShelfArt.bagBitmap carries both in
                    // one bitmap); FIT_CENTER keeps the whole
                    // bag + reflection visible, labels below it.
                    image.scaleType = ImageView.ScaleType.FIT_CENTER
                    image.setImageBitmap(ShelfArt.bagBitmap())
                    label.text = item.name
                    sub.text = getString(R.string.books_count, item.count)
                }
                is ShelfItem.Book -> {
                    // Recycled folder cells are FIT_CENTER; covers
                    // fill their box as before.
                    image.scaleType = ImageView.ScaleType.CENTER_CROP
                    label.text = item.book.title
                    val p = store.progress[item.book.uriString]
                    sub.text = if (p != null && p.percent > 0.05) {
                        getString(R.string.read_percent, "%.1f".format(p.percent))
                    } else ""
                    loadCoverInto(image, item.book, placeholderFor(item.book))
                }
            }
        }

        /**
         * One root-grid cell (v1.0.14): a 202dp pitch made of the
         * tile content (171dp: cover/bag + labels, TOP-aligned so
         * tile tops share one line), a 10dp gap, and the 21dp shelf
         * board as the cell's own bottom strip. The board is part
         * of the cell — i.e. of the scrolling content — so it can
         * never detach from its tiles (the v1.0.13 fixed-background
         * boards could, and did). With zero grid spacing the three
         * strips of a row meet into one continuous plank.
         */
        private fun buildCell(): LinearLayout {
            val cell = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = AbsListView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(202)
                )
            }
            val content = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(171)
                )
                setPadding(dp(4), dp(6), dp(4), 0)
            }
            content.addView(ImageView(this@MainActivity).apply {
                layoutParams = LinearLayout.LayoutParams(dp(84), dp(118))
                scaleType = ImageView.ScaleType.CENTER_CROP
            })
            content.addView(TextView(this@MainActivity).apply {
                setTextColor(Color.WHITE)
                textSize = 13f
                maxLines = 2
                gravity = Gravity.CENTER
                setShadowLayer(3f, 0f, 1f, Color.BLACK)
            })
            content.addView(TextView(this@MainActivity).apply {
                setTextColor(0xFFFFCC80.toInt())
                textSize = 11f
                gravity = Gravity.CENTER
            })
            cell.addView(content)
            cell.addView(View(this@MainActivity).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(10)
                )
                isClickable = false
            })
            cell.addView(ImageView(this@MainActivity).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(21)
                )
                scaleType = ImageView.ScaleType.FIT_XY
                setImageBitmap(ShelfArt.boardBitmap())
                isClickable = false
            })
            return cell
        }
    }

    /**
     * In-folder bookshelf: each row is up to 3 tiles standing on a
     * wooden board (see [ShelfArt]). Since v1.0.13 the tiles mix
     * backpack folders and books (folders first) — the old separate
     * orange folder rows are gone, at every depth. Board-only
     * [ShelfRow.EmptyRow] rows fill the screen under short folders.
     * Binding is Throwable-guarded per row, same as the grid.
     */
    private inner class ShelfRowAdapter : BaseAdapter() {
        override fun getCount(): Int = shelfRows.size
        override fun getItem(pos: Int): Any = shelfRows[pos]
        override fun getItemId(pos: Int): Long = pos.toLong()
        override fun getViewTypeCount(): Int = 1
        override fun getItemViewType(pos: Int): Int = 0

        override fun getView(pos: Int, convertView: View?, parent: ViewGroup?): View {
            return try {
                when (val row = shelfRows[pos]) {
                    is ShelfRow.TilesRow -> tilesRowView(row.items, convertView)
                    ShelfRow.EmptyRow -> tilesRowView(emptyList(), convertView)
                }
            } catch (t: Throwable) {
                // A row that fails to build degrades to an empty view.
                convertView ?: View(this@MainActivity)
            }
        }

        private fun tilesRowView(rowItems: List<ShelfItem>, convertView: View?): View {
            val root = (convertView as? LinearLayout)?.takeIf { it.tag == "shelf" }
                ?: buildShelfRow()
            val strip = root.getChildAt(0) as LinearLayout
            for (i in 0 until 3) {
                val slot = strip.getChildAt(i) as LinearLayout
                val img = slot.getChildAt(0) as ImageView
                val name = slot.getChildAt(1) as TextView
                val count = slot.getChildAt(2) as TextView
                when (val item = rowItems.getOrNull(i)) {
                    null -> {
                        img.tag = null
                        img.setImageBitmap(null)
                        img.contentDescription = null
                        name.visibility = View.GONE
                        count.visibility = View.GONE
                        slot.setOnClickListener(null)
                        slot.setOnLongClickListener(null)
                    }
                    is ShelfItem.Folder -> {
                        // Backpack tile (same ShelfArt bag as the
                        // root grid), a little shorter than a book so
                        // its name + count labels fit under it inside
                        // the same 200dp strip.
                        img.tag = null
                        img.layoutParams = img.layoutParams.apply { height = dp(138) }
                        img.scaleType = ImageView.ScaleType.FIT_CENTER
                        img.setImageBitmap(ShelfArt.bagBitmap())
                        img.contentDescription = item.name
                        name.text = item.name
                        name.visibility = View.VISIBLE
                        count.text = getString(R.string.books_count, item.count)
                        count.visibility = View.VISIBLE
                        slot.setOnClickListener {
                            currentFolder = item.path
                            refreshShelf()
                        }
                        slot.setOnLongClickListener(null)
                    }
                    is ShelfItem.Book -> {
                        img.layoutParams = img.layoutParams.apply { height = dp(192) }
                        img.scaleType = ImageView.ScaleType.FIT_CENTER
                        img.contentDescription = item.book.title
                        name.visibility = View.GONE
                        count.visibility = View.GONE
                        val book = item.book
                        slot.setOnClickListener { openBook(book) }
                        slot.setOnLongClickListener {
                            showBookMenu(book)
                            true
                        }
                        try {
                            loadCoverInto(img, book, placeholderFor(book), shelf = true)
                        } catch (t: Throwable) {
                            img.setImageBitmap(null)
                        }
                    }
                }
            }
            return root
        }

        private fun buildShelfRow(): LinearLayout {
            val root = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                tag = "shelf"
                layoutParams = AbsListView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            val strip = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                // TOP-aligned tiles (v1.0.14): bag/book tops sit on
                // one line in every row. The old BOTTOM anchoring
                // floated each tile by its total content height, so
                // a folder with a one-line name sat lower than one
                // with a two-line name — the user's 书包高低不一.
                // Labels flow below the image; the strip's fixed
                // height is the row height, fitted to the tallest
                // tile (book composite, 192dp).
                gravity = Gravity.TOP
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(200)
                )
                setPadding(dp(10), dp(8), dp(10), 0)
            }
            repeat(3) {
                val slot = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.MATCH_PARENT, 1f
                    )
                }
                slot.addView(ImageView(this@MainActivity).apply {
                    // v1.0.11: the bitmap is the 3D book + its
                    // reflection in one (Covers.loadShelfBook);
                    // FIT_CENTER keeps the whole composite visible.
                    // The slot is top-anchored (v1.0.14) so tile
                    // tops align across the row. Folder tiles reuse
                    // the same view with the bag bitmap + labels below.
                    layoutParams = LinearLayout.LayoutParams(dp(126), dp(192))
                    scaleType = ImageView.ScaleType.FIT_CENTER
                })
                slot.addView(TextView(this@MainActivity).apply {
                    setTextColor(Color.WHITE)
                    textSize = 12f
                    maxLines = 2
                    gravity = Gravity.CENTER
                    setShadowLayer(3f, 0f, 1f, Color.BLACK)
                    visibility = View.GONE
                })
                slot.addView(TextView(this@MainActivity).apply {
                    setTextColor(0xFFFFCC80.toInt())
                    textSize = 11f
                    gravity = Gravity.CENTER
                    visibility = View.GONE
                })
                strip.addView(slot)
            }
            root.addView(strip)
            // The gap the approved sample keeps between the
            // reflection's bottom and the board below it
            // (≈26/402 of the book's height): the reflection must
            // never touch the board.
            root.addView(View(this@MainActivity).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(10)
                )
                isClickable = false
            })
            root.addView(ImageView(this@MainActivity).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(21)
                )
                scaleType = ImageView.ScaleType.FIT_XY
                setImageBitmap(ShelfArt.boardBitmap())
                isClickable = false
            })
            return root
        }
    }

    companion object {
        const val EXTRA_BOOK_URI = "book_uri"
        const val WECHAT_ID = "danny441882"
        private const val REQ_PICK_TREE = 1001

        /** A real .mrb is ~300 bytes; this cap only stops abuse. */
        private const val MAX_BOOKMARK_BYTES = 256 * 1024
    }
}
