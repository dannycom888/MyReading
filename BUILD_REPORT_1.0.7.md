# My Reading / 我的阅读 — BUILD REPORT v1.0.7

Built and verified 2026-11-29. Three work items: (1) the 教学 folder
failures — the museum EPUB's silent dead tap, PDF books that "open
to the cover and cannot turn pages", and image-based EPUBs; (2)
shelf books sharing a publisher template cover now get title+author
placeholders; (3) page-curl gesture fixes (light flick turns the
page; completions accelerate as the page falls).

## Deliverable

- Release: https://github.com/dannycom888/MyReading/releases/tag/v1.0.7
- APK: `MyReading-1.0.7.apk`, 12,136,631 bytes
- SHA-256: `cac42b266164e6c23306ecdedce9fc6d5405ffbe2fec4a976544012925abda35`
(GitHub asset digest matches local exactly)
- Package: `com.dannycom888.myreading`, versionCode 8, versionName
1.0.7 (aapt badging)
- Signing: shared keystore, cert SHA-256
`1336ee0aefc229c3f0e6c025060ec0267825dbfc83f8799c3981dd74ea2befcc`
— identical to v1.0.0–v1.0.6 (apksigner verified; installs as an update).
- **Permissions: none at all** (`aapt dump permissions` prints only
the package line — same as all previous releases, no INTERNET).

## Tests

- `:app:testDebugUnitTest`: **114 tests run, 0 failures, 0 errors,
0 skipped** (102 pre-existing + 12 net new: EpubImagePagesTest 4,
PdfNavTest 8).
- `:app:assembleRelease` + `lintVitalRelease`: BUILD SUCCESSFUL.
- The EPUB device-path / museum / image-pages / PDF-nav tests were
additionally run with the test JVM capped at **-Xmx256m**
(phone-like heap): all pass.

## Fix 1a — museum EPUB: the silent dead tap

User symptom: tapping 《博物馆中的世界名画》 produced ABSOLUTELY no
response — no crash, no 打开失败 toast, no spinner — while the book
sat on the shelf with a rendered cover.

### Root cause (device-path audit; the cover branch was the tell)

The shelf cover worked because `Covers` streams the file with a
128 MB cap and degrades to a placeholder. The reader did the
opposite: `ReaderActivity.loadBook()` ran
`contentResolver.openInputStream(uri)?.use { it.readBytes()}` — the
whole 147 MB stream into a `ByteArrayOutputStream`, then
`toByteArray()` copied it again (~295 MB live at once; the manifest
has no largeHeap) — BEFORE the v1.0.6 lazy parser ever ran. The JVM
regression passed because it fed the parser `File.readBytes()` (one
exact allocation) — a different path from the phone's. On the phone
the load died as an `OutOfMemoryError`; that is an `Error`, and the
loader's completion path was unguarded, so nothing ever reached the
UI: no toast, no finish, and — compounding it — the reader had **no
loading indicator at all**, just a blank beige page. A dead tap.

### Fix

- The EPUB parser now works over a `ZipByteSource` (bounded
positional reads). On device, `ReaderActivity.parseEpubDevice()`
opens the book via `contentResolver.openFileDescriptor(uri, "r")`
→ `FileInputStream(...).channel` → `ChannelZipSource`: the parser
pulls only the central directory + OPF + spine + cover. A
whole-stream fallback remains only for books ≤ 32 MB whose
provider offers no seekable descriptor; anything else is a
controlled failure. `Covers` uses the same channel source first,
so giant EPUBs also get real covers/authors on the shelf.
- A **loading overlay** （正在打开… + spinner) is visible from the
reader's first frame. **Every** load outcome funnels through
`finishLoad(error)` on the UI thread, fully guarded; the success
path's first render is guarded too, degrading to `failOut()`
（这本书打开失败 toast + finish). `MainActivity.openBook` is
wrapped in try/catch(Throwable) as well. A silent no-op tap is
now structurally impossible: tap → spinner → content or message.

### Regression evidence (`EpubDevicePathTest`, counting source)

The real 147,588,928-byte book parsed through `ChannelZipSource`
(the device path): 137 chapters, 276,060 chars, **773,636 bytes
pulled** from the source in 285 reads, **1 MB retained growth**;
passes under -Xmx256m. A synthetic EPUB with a 120 MB image entry:
69,231 bytes pulled, 0 MB growth. Source-path `extractCover` /
`extractAuthor` verified identical to the byte path.

## Fix 1b — the whole 教学 folder: "opens to the cover, cannot turn pages"

The folder is overwhelmingly PDF manuals plus the museum EPUB.
The files are fine (they all read and turn in Moon+); both failure
modes below were ours. Stated plainly:

### What our PDF reader was doing wrong

1. **It had no swipe/flick page turning at all.** Pages turned only
via tap on the left/right third of the page or the small ‹ ›
buttons in the bottom bar. This user's page-turn gesture is a
flick （只要手指拨一下） — in PDF mode a flick was a dead
gesture, so every PDF "opened to the cover and could not turn
pages". The text reader had swipe; the PDF reader never got it.
2. **Its open thread caught only `Exception`.** An `Error` while
creating the renderer (e.g. OOM on a huge manual) killed the
thread before `runOnUiThread`, leaving a silent black screen —
the same silent-death class as Fix 1a.
3. **`renderPage()` was unguarded**: a renderer/bitmap failure on
any page crashed the reader mid-book instead of messaging.

Fixes: all navigation decisions now go through the pure
`model/PdfNav` (restore clamp, turn target, percent, and the new
`swipeTurn` classifier: a predominantly-horizontal swipe ≥ 40 dp,
or a light flick ≥ 24 dp at ≥ 275 dp/s average velocity, turns the
page; vertical/diagonal gestures never do). `PdfReaderActivity`
feeds ACTION_UP through `PdfNav.swipeTurn` when not zoomed, catches
`Throwable` in the open thread (→ 打开失败 toast + finish), and
`renderPage()` is guarded — on failure it toasts and falls back to
the last page that rendered.

Proof (`PdfNavTest`, 8 tests): a real multi-page PDF fixture —
generated byte-for-byte like the shipped
`samples/test-multipage-5.pdf` (verified externally: pdfinfo
reports 5 pages, pdftotext extracts all five page texts; the test
also asserts the shipped file equals the in-test generator's
output) — parses through the app's own `PdfMetadata` (author read
back), and `PdfNav` walks the 5-page book 0→4 and back with
correct end behaviour (next at last page / prev at first = stay),
clamps out-of-range saved pages, and classifies full swipes, light
flicks, slow drags, and vertical scrolls correctly. PdfRenderer
itself is Android-only, so the on-device confirmation is the
user's: the fixture PDF is in `samples/` for exactly that check.

### What our EPUB pipeline was doing wrong for image-based books

`EpubParser.parse` skipped every spine document whose extracted
text was blank (`if (text.isBlank()) continue`). For a scanned /
image-based EPUB that meant: **every page vanished** — an
all-image book threw "epub has no readable text" （打开失败）, and
a mixed book silently lost its picture pages, paginating only the
text around them. Fix: a blank-text spine document that references
an `<img>` or SVG `<image>` now becomes a placeholder chapter in
spine order — body "这一页只有图片，文字阅读模式无法显示
图片内容。" + the English line, chapter name 图片页 N (or its NCX
title) — so the book opens, paginates in order, and explains
itself. A book with neither text nor images still fails onto the
controlled 打开失败 path. (`EpubImagePagesTest`, 4 tests:
all-image book → 3 placeholder chapters tiling the text; mixed
book keeps the image page between its text chapters in order; SVG
`<image>` counts; truly empty spine still throws.) The museum
book is unaffected: all 137 of its spine documents carry text
(verified), so its regression numbers are unchanged.

## Fix 2 — template covers show no title （怪谈协会 folder)

Five UMD books in the folder carry the same red publisher-template
cover (red + gold ornament, no title in the image): five identical
red books on the shelf, indistinguishable.

Method: every decoded real cover is fingerprinted with a 16×16
average hash over luminance (256 bits) plus its mean luminance
(`model/CoverHash`, pure). Books whose covers are near-identical
(Hamming distance ≤ 10 bits AND mean-luminance gap ≤ 12 — the mean
guard stops flat covers of different colours, which both hash
all-zero, from grouping) are treated as having NO cover and get
the title+author placeholder instead. Scope: **the whole library**
(chosen over per-folder: a template is a publisher artefact, and
the registry is keyed per book so cross-folder duplicates are the
same phenomenon). The registry persists in
**filesDir**/`cover_hashes.txt` (identity = `uri|lastModified|size`,
the same components as the cover cache keys), so it survives cache
clears and books never flip back; placeholder cache keys gain a
`ph1tpl` token for template books vs `ph1` for ordinary ones.
Flagged books short-circuit to the placeholder before the real-
cover cache is consulted; a book flips the moment its cover joins
a group. Books with unique covers are untouched. (`CoverHashTest`,
7 tests: identical/near-identical templates group, a 5-copy group
flags all five, unique covers never flag, a lone book never flags
itself, flat different-colour covers don't group, hex round-trip.)

## Fix 3 — page curl: flick to turn + accelerating completion

From the user's device testing: "只要手指拨一下，它就翻过去了"
and "快翻过去的时候动画太慢".

- **Fling support** (`model/CurlGesture`, pure): the curl view now
tracks velocity (VelocityTracker, with a displacement/time
fallback for very short flicks). On release, a flick BACK cancels
the turn even past the middle; a flick FORWARD completes it even
from a short drag; otherwise the past-halfway distance rule
applies. A flick that lifts before ever becoming a drag also
turns the page (travel ≥ 24 dp, predominantly horizontal,
velocity matching the travel direction). Thresholds are biased
sensitive per the user's emphasis: **275 dp/s** flick velocity,
**24 dp** minimum flick travel. Vertical-dominant gestures are
ignored, so scroll intent and taps never false-trigger.
- **Completion easing** (`model/CurlEasing`, pure): completions
(drag release, flick, tap) now use a lift-then-fall profile — a
cubic Bezier (0,0)(0.30,0.10)(0.70,0.62)(1,1): gentle lift at the
start (slope ≈ 0.33), then the page ACCELERATES as it falls past
the tipping point (end slope ≈ 1.27; fallEase(0.95) ≈ 0.92 — no
crawling ease-out tail). Completion duration scales with the
remaining distance and caps at **≤ 320 ms** for partial
completions; a full tap turn keeps 520 ms but with the fast-fall
distribution. Spring-back easing/durations unchanged, as are the
soft cylinder model and touch anchoring. (`CurlGestureTest`, 11
tests: distance rule, short-flick completion both ways,
flick-back cancellation, vertical ignored, tap ≠ flick, velocity
direction must match travel, easing endpoints/monotonicity/
acceleration.)

## Honest limits

- Device confirmation is still the user's: the museum book opening
in the reader, PDF flick/swipe turning on a real manual (the
5-page fixture in `samples/` is the quick check), image-EPUB
placeholder pages, the 怪谈协会 shelf placeholders, and the
flick feel. JVM tests pin every decision the activities make,
but PdfRenderer and the curl view only exist on the phone.
- Huff/CDIC MOBI remains implemented-but-unverified against a real
Huff/CDIC book (unchanged from v1.0.4–v1.0.6 notes).
