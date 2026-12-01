# My Reading v1.0.14 — Build Report

**Version:** versionCode 15 / versionName 1.0.14
**APK:** MyReading-1.0.14.apk — 12,319,173 bytes
**SHA-256:** 82fe051aad094d6af519308a252a6a6cfbefd8b609899ca6729bb2fd67f0ce48
**Package:** com.dannycom888.myreading
**Signature:** shared keystore, cert SHA-256 1336ee0aefc229c3f0e6c025060ec0267825dbfc83f8799c3981dd74ea2befcc
**Permissions:** INTERNET only (unchanged)
**Tests:** 271 unit tests, 0 failures, 0 skipped (262 in v1.0.13; +9 new)

Theme: the five user-approved fixes on top of v1.0.13 — folder-of-images
open failure, EPUB image books, shelf tile top alignment, image page
curl, and root shelf boards that scroll with the content.

---

## 1. JPG folder-book fix (fromTreeUri)

Root cause (perf/IMAGES_OPEN_DIAGNOSIS.md): both consumers of an
IMAGES entry opened the scanner's tree-form directory URI with
`DocumentFile.fromSingleUri(...)` and called `listFiles()` on the
result — a single-document handle throws UnsupportedOperationException
there by design. The cover path swallowed it (→ placeholder covers);
the reader's FolderProvider threw in its constructor (→ 打开失败).

Fix: both call sites now go through one shared helper,
`data/TreeDocs.listImageChildren`, which opens the directory with
`fromTreeUri` (the factory that matches the stored URI form) and
returns the image children in natural filename order. A comment in
TreeDocs pins the rule so the two consumers cannot diverge again.

Cache shadowing: pre-fix, an IMAGES book's 3D shelf composite was
built over the placeholder and cached under the "bk3d1" token, and
loadShelfBook serves that cache before loadCover runs — the stale
placeholder would have shadowed the real first-image cover forever.
IMAGES books' shelf cache token is bumped ("bk3d1i2" / "bk3d1tpli2"),
orphaning the stale composites; the flat-cover path self-heals
(generateReal is always tried before the placeholder cache).

## 2. EPUB image books

`EpubParser.parseBook` (the EPUB twin of MobiParser.parseBook)
classifies while walking the spine: every spine document's
resolvable `<img src>` / SVG `<image href|xlink:href>` targets are
collected in document order (only entries that exist in the archive
count), and the book's real text total is accumulated alongside
(placeholder bodies excluded). The book is an image book when it has
≥ 10 page images AND its real text averages < 50 chars per page
image — captions, not prose. Pages are served lazily by a new
EpubProvider in the image reader through the EPUB zip random-access
machinery (`EpubParser.entryBytes` → `EntryReader.readDirect`, which
bypasses the parse cache/retention caps so a long comic cannot
exhaust them). Cover: the OPF cover when present, else the first
page image (`EpubParser.extractImageBookCover`, wired into Covers).

The 蔡志忠 reference shape — hundreds of spine documents, each one
page image + a short caption, opening as 891 caption-text chapters —
now hands off from ReaderActivity to ImageReaderActivity with
KIND_EPUB, exactly like image MOBIs. `EpubParser.parse` itself is
untouched: the walk computes the same chapters/fullText as before
(pinned byte-identical by the existing EPUB regressions, incl. the
Da Vinci device-path test: 107 chapters / 891,797 chars).

New tests (EpubImageBookTest, 9): comic fixture (12 captioned image
docs) classifies Image with pages in SPINE order (fixture order is
deliberately not filename order); SVG `<image>` comic classifies;
parse() of the same comic still yields its 12 caption chapters;
illustrated novel (long prose + images) stays Text; museum shape
(image-rich, prose-heavy) stays Text; 9-page comic stays Text
(below the floor); dangling image refs do not count; image-book
cover = first page image; entryBytes serves/misses correctly.

## 3. Shelf tile top alignment

The in-folder shelf row anchored each tile to the BOTTOM of its
slot, so a tile's image floated by its total content height — a
folder with a one-line name sat lower than one with two lines
（书包高低不一）. The strip and slots are now TOP-anchored: bag/book
tops share one line in every row, labels flow below the image, and
the strip's fixed 200dp height is the row height, fitted to the
tallest tile (the 192dp book composite). Book tiles are visually
unchanged (their 192dp image already filled the strip). The root
grid cells are likewise explicitly top-aligned (content container
gravity TOP).

## 4. Image page curl

Image books (image MOBI, BUKA, folder-images, PSD, and now image
EPUB) turn pages with the text reader's simulated curl — the same
PageCurlView / cylinder model — at fit scale. The image reader hosts
the curl view as an overlay over the page area:

- Host pages are the decoded page bitmaps composed onto the page
  area with the fit transform (black letterbox); current ±1 pages
  are kept decoded and neighbours pre-decode after every page
  change, so turns start instantly. A missed neighbour decodes
  synchronously as a fallback.
- Drag and flick turn with the curl; tap turns are animated.
- Taps route through a new opt-in `PageCurlView.Host.onTap`: the
  image reader disambiguates single vs double tap itself (300 ms
  window) because its double-tap zooms — a confirmed single tap
  turns via the new public `PageCurlView.tapTurnAnimated`, centre
  tap still toggles the bars. The text reader does not override
  onTap and keeps the classic zones untouched.
- Pinch zoom from fit scale: a second finger triggers
  PageCurlView's new opt-in multi-touch escape — the curl settles
  and the rest of the stream goes to the reader's scale/pan
  handler. When zoomed, the overlay hides and the pre-existing
  touch path (pinch / pan / double-tap / swipe) rules unchanged.
  Progress and bookmarks still use the shared pdfPage fields.

PageCurlView changes are strictly opt-in (new Host default method,
new public entry point, escape only when a handler is installed);
text-reader behaviour is byte-for-byte the old logic when they are
unused.

## 5. Root shelf boards scroll with the content

v1.0.13 painted the root boards into the grid's fixed window
background (ShelfArt.rootWallBitmap) while the grid scrolled over
it — bags detached from boards as soon as the shelf moved. Now:

- The grid background is the plain wood wall again (rootWallBitmap
  removed).
- Every grid cell carries its own board: cell = 171dp tile content
  + 10dp gap + the 21dp board strip (202dp pitch, as before). With
  zero grid spacing, the three strips of a row meet into one
  continuous plank. Boards are adapter content, so they scroll
  with their tiles by construction.
- The empty bookcase fill is real content too: board-only filler
  CELLS (whole rows of 3) pad the root shelf to the visible height
  (updateGridFillers, the grid twin of the folder view's
  updateFillerRows). Search results never grow fillers.
- Folder views already had per-row boards inside their ListView
  rows (v1.0.11) plus EmptyRow filler items — same model, no split
  to fix there.

## Still needs the user's device check

- 漫画/西天取精/1 (folder-of-images): opens, pages in 001, 002, …
  order, zoom works; shelf cover is now 001.jpg (also after the
  app update, i.e. the stale placeholder composite is gone).
- A 蔡志忠 comic EPUB: opens in the image reader, page order and
  zoom; a text EPUB (e.g. Da Vinci) still opens as text.
- Shelf rows: backpack/book tops on one line in mixed rows.
- Image books: curl feel (drag, flick, tap), double-tap zoom,
  pinch from fit scale, pan while zoomed, centre-tap bar toggle.
- Root shelf: boards stay glued to their rows while scrolling;
  short root still shows a full bookcase of empty boards.
- A real .docx / .doc / .psd from the user's files (carried over
  from the v1.0.13 checklist).
