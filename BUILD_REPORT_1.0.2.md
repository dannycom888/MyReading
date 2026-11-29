# My Reading / 我的阅读 — BUILD REPORT v1.0.2

Built and verified 2026-11-29. Crash fix (folder-open) + bookshelf UI
inside folders. No permission changes, no other behaviour changes.

## Deliverable

- Release: https://github.com/dannycom888/MyReading/releases/tag/v1.0.2
- APK: `MyReading-1.0.2.apk`, 12,145,501 bytes
- SHA-256: `3f2e7dcdfd4a496ea1fa5f76c340e55cd2eca7e7f870af760ab96908d2545626`
  (GitHub asset digest matches local exactly)
- Package: `com.dannycom888.myreading`, versionCode 3, versionName 1.0.2
  (aapt badging; label 我的阅读）
- Signing: shared keystore, cert SHA-256
  `1336ee0aefc229c3f0e6c025060ec0267825dbfc83f8799c3981dd74ea2befcc`
  — identical to v1.0.0 / v1.0.1 (apksigner verified).
- **Permissions: none at all** (`aapt dump permissions` prints only the
  package line — same as v1.0.0/v1.0.1, no INTERNET).

## Tests

- `:app:testDebugUnitTest`: **44 tests run, 0 failures, 0 errors,
  0 skipped** (34 pre-existing + 10 new: `CoverMathTest` 4,
  `ParserHardeningTest` 6).
- `:app:assembleRelease` + `lintVitalRelease`: BUILD SUCCESSFUL.

## The crash — likely causes

User report: tapping the first root folder ("Do-it-Yourself", 16
books) crashed the app instantly; the root shelf itself rendered
fine. The root view only binds folder cells (a tiny in-code bitmap,
no I/O). Opening a folder is the first moment real per-book work
runs — cover extraction for every visible book on a 3-thread pool.
That path had a fatal combination:

1. **OOM escaped every catch.** All catches in `Covers` and the
   parsers' shelf paths were `catch (e: Exception)`. `OutOfMemoryError`
   is an `Error`, not an `Exception` — thrown inside a pool thread it
   went uncaught and killed the process. And OOM was easy to reach:
2. **Full-resolution cover decodes.** `BitmapFactory.decodeByteArray`
   decoded embedded covers at native size (a 3000×4000 cover ≈ 48 MB
   bitmap), then `scaleCrop` allocated two more bitmaps per book —
   times up to 3 concurrent extractions.
3. **Whole-file reads + unbounded zip inflation.** Each MOBI/EPUB/UMD
   was read fully into memory; `EpubParser.unzip` inflated *every*
   entry with no size caps (zip-bomb shape).
4. **PDF render target uncapped (prime suspect for this folder).**
   The old PDF cover rendered at `300 × (pageHeight × 300/pageWidth)`
   — a tall-aspect page (DIY manuals/scans) requests an enormous
   bitmap. Multiple PDFs in "Do-it-Yourself" × 3 threads → instant
   OOM on folder open.
5. **Unbounded memory cache.** `coverMemCache` was a plain `HashMap`
   that grew forever while scrolling (~0.5 MB per cover).
6. Smaller sharp edges: `scaleCrop` could request zero/negative
   bitmap dims for odd inputs; MOBI `u16/u32` and `PalmDb.record`
   indexed without bounds checks (threw index exceptions on
   truncated files); UMD `inflate` had no output cap and let
   `DataFormatException` escape.

## Hardening added (v1.0.2)

- **`Covers` rewritten around `loadCover()`** — every entry point and
  every per-format branch catches `Throwable`, not `Exception`. One
  malformed book now degrades to the generated placeholder cover
  (title on it) instead of crashing the folder.
- **Size-capped decoding**: covers are bounds-decoded first, then
  decoded with a power-of-two `inSampleSize` (new pure, unit-tested
  `CoverMath.sampleSize`, incl. a long-edge cap for extreme-aspect
  images), then fitted inside 300×420 — the full-size bitmap is
  never materialised.
- **Aspect preserved**: `scaleCrop` (centre-crop) replaced by
  `scaleFit` — covers keep their natural aspect ratio. Disk cache
  key gained a `fit2` token so v1.0.1's cropped cache entries are
  not reused. Only real covers are disk-cached now.
- **Capped file reads**: book files are read through a bounded
  reader (128 MB cap); over-cap files simply get a placeholder.
- **PDF**: render size is `CoverMath.fitWithin(page, 300, 420)` with
  `page.width/height > 0` guards; renderer/page/PFD all closed via
  `use {}` (as before) and the whole branch is `Throwable`-guarded —
  corrupt, encrypted, or non-PDF-content `.pdf` files yield a
  placeholder, never a crash.
- **Parsers**:
  - MOBI: `u16/u32` bounds-checked (controlled
    `IllegalArgumentException`); `PalmDb.record()` is total (empty
    for out-of-range); PalmDOC decompression output capped at
    16× input (real ratio ≤ ~5.2×) with an index-safe copy loop;
    `extractCover` catches `Throwable`.
  - EPUB: `unzip` has per-entry (64 MB) and total (256 MB) caps and
    returns entries read so far on a corrupt/truncated stream
    instead of throwing; `extractCover` catches `Throwable`.
  - UMD: `inflate` caps chunk output (16 MB), treats
    `DataFormatException` as end-of-chunk; total inflated text
    capped at 128 MB; `extractCover` catches `Throwable`.
- **Scanner**: all catches widened to `Throwable`; a bad SAF entry
  is skipped, a bad subtree returns what was collected.
- **UI binding**: `refreshShelf()` is wrapped — a listing failure
  shows the `shelf_load_error` toast and an empty view instead of
  crashing. Grid/shelf `getView` binding is per-item
  `Throwable`-guarded with a title-only fallback cell; click handlers
  use `getOrNull`. Cover memory cache is now a 16 MB `LruCache`.
- **Extensions stay authoritative**: the scanner only admits
  `.txt/.epub/.pdf/.mobi/.umd` (case-insensitive) — unknown types are
  ignored, never parsed speculatively; extension/content mismatches
  fail inside the format parser and degrade to placeholders.
- **New tests** (`ParserHardeningTest`, `CoverMathTest`): parsers
  fed empty/truncated/random bytes and extension/content mismatches
  (zip-that-isn't-epub, half-cut epub, wild PalmDB record counts,
  wild UMD block lengths) return null / a controlled `Exception`,
  never an `Error`; LZ77 token streams referencing unwritten bytes
  terminate bounded; sizing math verified incl. the tall-page shape.

## Bookshelf UI (inside folders)

- New `ShelfRowAdapter` + `ListView` shown **only inside a folder**
  (root shelf and search keep the existing grid, untouched).
- Books are chunked into rows of 3. Each book stands bottom-aligned
  in a 176 dp strip (104×156 dp slot, `FIT_CENTER`, natural aspect,
  small gaps) directly on a full-width shelf board; subfolders of
  the open folder appear as simple header rows above the shelves.
- Graphics are procedural (`ui/ShelfArt.kt`, no image assets):
  - *Board* (1024×80, stretched full-width): light warm-wood top
    face with horizontal grain, bright front lip, darker front
    edge, soft drop shadow fading to transparent.
  - *Wall*: 512×512 warm wood-panel tile (vertical grain + panel
    seams), repeated behind the rows.
- Titles: a book with a real cover shows no text (Moon+ style);
  a book without one shows the generated placeholder cover, which
  carries its title. Long-press still opens the book-info dialog;
  tap opens the book.
