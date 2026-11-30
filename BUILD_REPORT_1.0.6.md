# My Reading / 我的阅读 — BUILD REPORT v1.0.6

Built and verified 2026-11-29. Three changes: (1) crash fix for giant
image-heavy EPUBs — entries are now read selectively, never inflated
wholesale at open; (2) page-curl settle animations slowed down with a
soft cubic ease-out; (3) the curl model itself replaced: a rigid
flat fold became a touch-anchored cylindrical roll (Moon+ style).
Other formats' behaviour is unchanged.

## Deliverable

- Release: https://github.com/dannycom888/MyReading/releases/tag/v1.0.6
- APK: `MyReading-1.0.6.apk`, 12,125,589 bytes
- SHA-256: `4673d5328dd1a1281177b07ef89077606a1ff701b014fb97c618987f7713ff17`
  (GitHub asset digest matches local exactly)
- Package: `com.dannycom888.myreading`, versionCode 7, versionName 1.0.6
  (aapt badging; label 我的阅读）
- Signing: shared keystore, cert SHA-256
  `1336ee0aefc229c3f0e6c025060ec0267825dbfc83f8799c3981dd74ea2befcc`
  — identical to v1.0.0–v1.0.5 (apksigner verified; installs as an update).
- **Permissions: none at all** (`aapt dump permissions` prints only the
  package line — same as all previous releases, no INTERNET).

## Tests

- `:app:testDebugUnitTest`: **82 tests run, 0 failures, 0 errors,
  0 skipped** (76 pre-existing + 6 net new: MuseumEpubTest 1,
  EpubLazyImageTest 1, CurlGeometryTest rewritten 7 → 13).
- `:app:assembleRelease` + `lintVitalRelease`: BUILD SUCCESSFUL.
- The two EPUB regression tests were additionally run with the test
  JVM capped at **-Xmx256m** (phone-like heap): both pass.

## Fix 1 — giant image EPUB crash （博物馆中的世界名画）

Sample (ground truth): `samples/museum-paintings.epub`,
147,588,928 bytes — 1,652 zip entries, 1,504 images totalling
148 MB uncompressed (largest single image 0.5 MB), 137 HTML spine
documents totalling 1.11 MB. The images sit BEFORE the text in the
stream (first text entry at index 1514 of 1652).

### Confirmed root cause (reproduced on the JVM, -Xmx256m)

The open path was: `ReaderActivity` reads the whole file into a
`ByteArray` (140 MB), then `EpubParser.parse` called `unzip()`,
which inflated and RETAINED every entry (another ~150 MB) — roughly
300 MB of live data for a book with ~1 MB of text. Measured death,
step by step:

- With a 256 MB heap, `unzip` retained only **754 of 1,652 entries
  (104 MB)** before the heap gave out mid-stream; the
  `OutOfMemoryError` was swallowed by unzip's `catch (Throwable)`,
  silently returning a partial map that contained container.xml and
  the OPF but **zero of the 137 text documents** (they come after
  the images), so `parse()` threw `IllegalArgumentException:
  epub has no readable text`.
- On the phone the same blow-up escapes as a hard crash instead:
  `ReaderActivity.loadBook` caught only `Exception`, and an
  `OutOfMemoryError` is an `Error` — it killed the loader thread
  and the process （闪退）, never reaching the controlled
  打开失败 path.

So it was never one giant image; it was whole-archive inflation —
image VOLUME — plus an error type the open path didn't catch.

### Fix design

- **`EpubParser.EntryReader`** (new): when the archive has a usable
  ZIP central directory (every well-formed EPUB does), entries are
  located by offset from the directory and inflated **only when
  actually read**. `parse` / `extractCover` / `extractAuthor` now
  read exactly: container.xml, the OPF, the NCX, the spine
  documents, and the single cover entry. The 1,504 page images are
  never inflated, never decoded, never retained at open — the text
  reader renders text only, so pagination needs no image bytes at
  all; the one image ever fetched (the cover) is fetched singly,
  under the existing per-entry cap. Per-entry (64 MB) and retained
  total (256 MB) caps from the v1.0.2 hardening still apply.
- **Fallback preserved**: archives without a trustworthy central
  directory (truncated downloads, ZIP64, multi-disk, corrupt EOCD)
  use the legacy streaming `unzip` unchanged — partial-map
  behaviour for corrupt files is identical to before, and
  `unzip()` itself is untouched (the hardening tests still pin it).
- **`ReaderActivity.loadBook`**: the catch-all is now
  `catch (Throwable)` (after the specific DRM / comic-UMD catches),
  so any `Error` during open — OOM included — lands on the
  controlled 打开失败 toast-and-finish path. The open path can no
  longer kill the process.

### Regression evidence

- `MuseumEpubTest` (real file, parsed exactly the phone way —
  file bytes → `EpubParser.parse`): title
  博物馆中的世界名画（小顾聊绘画等4本）, author 顾爷, **137 chapters,
  276,060 chars**, chapter ranges tile the text in order, cover
  fetched (122,522 bytes), **retained heap growth after parse:
  1 MB** (vs ~150 MB before). Passes under -Xmx256m. Skipped via
  JUnit Assume when the 147 MB sample is absent (not committed).
- `EpubLazyImageTest` (synthetic, runs anywhere): an EPUB with
  120 MB of uncompressed page images in front of two small chapters
  parses with the cover byte-identical and **0 MB retained growth**
  (the old parser retained the full 120 MB and fails this test).

## Fix 2 — curl timing retune ("太快，不逼真")

User feedback on v1.0.5 was that the turn felt rushed and rigid.
All settle animations now share one cubic ease-out
(`PathInterpolator(0.215, 0.61, 0.355, 1)` — quick lift, long
gentle landing, no linear segment):

- **Tap-to-turn: 330 ms → 560 ms**, eased.
- **Drag release past halfway (complete): 260 ms → 380–600 ms**,
  scaled by the distance the touch point still has to travel,
  ease-out.
- **Drag release before halfway / cancel (spring-back): 220/200 ms
  → 300–460 ms**, same scaling, ease-out — smooth settle back to
  the anchor instead of a snap.

## Fix 3 — soft, touch-anchored curl model ("翻得软一些" / Moon+ anchoring)

The rigid-sheet model (flat mirror flap across a straight crease)
is replaced by a cylindrical roll anchored at the grab point.

### How the anchoring works

- **Anchor by grab position** (`CurlGeometry.anchorPoint`): for a
  next-page turn the sheet peels from the right edge, previous from
  the left. A grab in the top or bottom 30% of the edge anchors at
  that **corner** (diagonal corner curl); a mid-edge grab anchors
  at the **edge point at the grab height** (mostly horizontal
  roll). Tap turns use a fixed comfortable anchor: the bottom
  corner.
- **The geometry's touch point is the anchor displaced by the
  finger's travel** from the grab point, so the peel grows exactly
  with the drag, and the **roll axis stays perpendicular to the
  live drag vector** — push straight sideways and the fold is
  near-vertical; push diagonally and the fold tilts to follow.
  Pull components pointing back out of the grabbed edge are
  discarded (the sheet can only peel into the page).
- **Curved sheet** (`CurlGeometry.solveCurl` / `project`): the
  sheet wraps a cylinder of radius `rollRadius` = min(13% of page
  width, 25% of page height), tangent at the fold line. A source
  point at arc distance s from the fold renders at offset
  R·sin(s/R) along the fold normal; past the half-wrap (s > πR) it
  lies flat again as a tail on the revealed page, offset −(s−πR).
  The anchor's arc length is solved from the finger travel by
  inverting g(s) = s − f(s) (monotonic; bisection), so **the
  grabbed point of the sheet renders exactly under the finger** —
  the corner visibly trails and bends instead of flipping as a
  board.
- **Rendering** (`PageCurlView.onDraw`): revealed page first; a
  soft shadow hugging the tangent line over the vacated region;
  the turning page as a **bitmap mesh** warped through the arc
  mapping with **per-vertex brightness** baked in (dip at the roll
  base, peak at the crest, darkening toward the far side — the
  wide soft gradient band of a real bend, no hard crease line);
  then the **page back** overlaid where the sheet has rolled past
  vertical (s > πR/2): paper colour plus the front's print
  mirrored and faded, transformed by reflection-across-the-fold
  composed with a +πR shift so the print registers with the
  wrapped tail. This matches the reference look: soft cylindrical
  roll, mirrored faded text on the back, shadow under the roll.

### Invariants (CurlGeometryTest, rewritten for the model)

Anchor modes by grab height; anchor projects exactly onto the
touch for corner/edge anchors in both the wrap and flat-tail
regimes; straight sideways drag → near-vertical fold; 45° drag →
45° fold tilt; flat-side points never move and keep shade 1.0;
projection continuous across the half-wrap (crest sits exactly R
from the fold); shading peaks at the crest, darkens past it, and
stays in [0.55, 1]; `solveAnchorDist` round-trips against the
independent g(s); flap/front polygons still partition the page;
band polygons tile the flap (the back overlay's construction);
back coefficients register the tail exactly; degenerate pulls
(finger on the anchor, pulling out of the edge) solve to no curl.

## Source

- Commit `7d9fe6a` (v1.0.6 changes) pushed to
  https://github.com/dannycom888/MyReading; this report follows in
  the usual second commit.
- Files changed: `model/Epub.kt` (selective EntryReader),
  `ui/ReaderActivity.kt` (catch Throwable on load),
  `model/CurlGeometry.kt` + `ui/PageCurlView.kt` (new curl model
  and timing), tests (`MuseumEpubTest`, `EpubLazyImageTest` new;
  `CurlGeometryTest` rewritten). The 147 MB sample stays in
  `samples/` (gitignored from the repo, like the APKs).
- Untouched behaviourally: MOBI / UMD / TXT / PDF paths, shelf,
  covers (beyond the cheaper EPUB cover/author reads), settings
  and progress formats.
