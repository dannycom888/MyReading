# My Reading / 我的阅读 — BUILD REPORT v1.0.5

Built and verified 2026-11-29. Three changes: realistic page curl for
text books, in-app TTS voice selection, and author-bearing placeholder
covers with a bigger auto-fitting title. PDF reader untouched.

## Deliverable

- Release: https://github.com/dannycom888/MyReading/releases/tag/v1.0.5
- APK: `MyReading-1.0.5.apk`, 12,121,080 bytes
- SHA-256: `83f94a1b78f5c34028c2ee88af804ef4babe99661c82591de7b55fd5f2eb4b1f`
  (GitHub asset digest matches local exactly)
- Package: `com.dannycom888.myreading`, versionCode 6, versionName 1.0.5
  (aapt badging; label 我的阅读）
- Signing: shared keystore, cert SHA-256
  `1336ee0aefc229c3f0e6c025060ec0267825dbfc83f8799c3981dd74ea2befcc`
  — identical to v1.0.0–v1.0.4 (apksigner verified; installs as an update).
- **Permissions: none at all** (`aapt dump permissions` prints only the
  package line — same as all previous releases, no INTERNET).

## Tests

- `:app:testDebugUnitTest`: **74 tests run, 0 failures, 0 errors,
  0 skipped** (50 pre-existing + 24 new).
- `:app:assembleRelease` + `lintVitalRelease`: BUILD SUCCESSFUL.
- New tests: `CurlGeometryTest` (7), `TtsVoiceFilterTest` (6),
  `PdfMetadataTest` (5), Store round-trip for the two new settings (2),
  `extractAuthor` tests in Epub/Mobi/Umd parser tests + real-file UMD
  test (4).

## Feature 1 — 仿真翻页 (realistic page curl), text books only

New `ui/PageCurlView.kt` overlay + pure math in `model/CurlGeometry.kt`.

- **Model**: rigid-sheet fold. The fold line is the perpendicular
  bisector of corner→touch, so the grabbed corner follows the finger
  exactly. The page is split by half-plane polygon clipping into the
  flat part (current page, clipped) and the flap; the flap is drawn by
  reflecting the current page across the fold (affine coefficients from
  `CurlGeometry.reflectionCoefficients`) over the theme's paper colour
  at low alpha — the print shows through the back, mirrored and faded —
  with a roll shading gradient (bright at the fold → darker at the
  edge), a soft shadow cast on the revealed page along the fold, a
  highlight just ahead of the fold, and a faint crease line.
- **Pages are never wrong mid-gesture**: at gesture start the view
  snapshots the visible page (draws the actual page TextView) and
  renders the target page offscreen with a style-identical TextView
  clone (same pagination — page start offsets come from the same
  `Paginator` state). The (chapter, page) target is captured at
  gesture start and committed only when the turn completes, so TTS
  auto-advance or a spring-back can't land on a wrong page. Progress,
  bookmarks, TOC, font/theme changes all flow through the existing
  `showPage()` path, untouched.
- **Gestures**: drag left = next, drag right = previous (corner =
  nearest corner on the turn side, top/bottom by grab height); tap
  left/right thirds = animated curl turn; tap centre = menu. Releasing
  a drag with the finger past the middle completes the turn (260 ms),
  before that it springs back (220 ms). A new touch mid-animation
  settles it instantly (commits if the fold had swept past the middle).
- **Setting**: 阅读设置 → 翻页动画： **仿真 (default, incl. upgrades)** /
  平移 (the previous behaviour, unchanged code path) / 无 (instant,
  tap zones only — swipes ignored). Persisted as `pageTurn` in
  settings.txt; unknown values fall back to 仿真. PDF reader
  (page-image mode) keeps its existing turning, out of scope as agreed.

### Sanity checks for the curl

- Geometry unit tests: reflecting the corner across the fold lands
  exactly on the touch point for 5 corner/touch cases; flap + front
  polygon areas sum to the page area; a straight-left drag yields the
  expected vertical fold segment on the top/bottom edges; the fold
  segment stays inside the page; degenerate drags yield no fold.
- Static-frame simulation: the geometry and draw order were ported
  1:1 to a Python/PIL script and one frame rendered (bottom-right
  corner dragged to (330, 690) on a 600×900 page): fold chord from
  (600, 621) to (383, 900), front polygon and reflected flap land
  exactly where the math puts them, next page revealed in the
  flap-source triangle.
- No Android emulator exists in this VM, so there is no on-device
  visual pass — the first device check is the user's (same caveat as
  previous versions' device-pending items).

## Feature 2 — In-app TTS voice selection （朗读声音）

阅读设置 → 朗读声音 → 选择声音 opens the picker (engine is initialised
on demand if read-aloud hasn't been used yet; any ongoing narration is
stopped first).

- List = **all installed Chinese (zh) voices** (engine default among
  them first, then by name) **plus the engine's default voice** when it
  isn't Chinese, so the list is never empty on a phone whose default
  isn't Chinese. Row 0 is always 跟随系统默认 (clears the choice).
  Labels are locale display names （中文（中国）…), duplicates get the raw
  voice id appended, the default is tagged （系统默认）.
- Tapping a voice **selects it, persists it** (`ttsVoice` in
  settings.txt), applies it immediately (`TextToSpeech.setVoice`), and
  **speaks a preview sample** in the voice's own language family
  (「你好，我是我的阅读，这是朗读声音试听。」/ English equivalent).
  The choice is re-applied on every engine start, so it survives
  restarts and applies to all subsequent read-aloud.
- Preview utterances use a dedicated utterance id and are explicitly
  ignored by the page-advance listener — a preview can never turn a
  page or stop narration bookkeeping.
- **No Chinese voice installed** (or the engine exposes no voices at
  all): the dialog shows the hint — 未找到中文声音。请先到系统「设置 →
  文字转语音 → 安装语音数据」里下载中文（普通话）语音，再回来选择。 —
  above the （跟随系统默认 / default-voice) rows instead of a dead
  empty list. No crash paths: every engine call is Throwable-guarded.
- Selection logic is pure (`model/TtsVoices.kt`: `TtsVoiceFilter`) and
  unit-tested (filtering, default handling, dedupe, checked-index
  fallbacks, sample language). Existing TTS behaviour (language by
  book content, page-by-page advance) is unchanged when no voice has
  been picked.

## Feature 3 — Placeholder covers: author + bigger auto-fit title

For books with no real cover, the generated placeholder now shows
**书名 + 作者**:

- Author is pulled from each format's own metadata via new cheap
  extractors (no full text parse): MOBI EXTH 100
  (`MobiParser.extractAuthor`), EPUB OPF `dc:creator`
  (`EpubParser.extractAuthor`), UMD 0x03 section in both layouts
  (`UmdParser.extractAuthor`), PDF Info-dictionary `/Author` literal /
  hex string incl. UTF-16BE (`model/PdfMetadata`, best-effort raw
  scan — PdfRenderer exposes no metadata; compressed object streams
  yield title-only). TXT has no metadata → title only, as before.
- **Layout**: title is now BIG and bold — it auto-fits from 78 px
  down to 26 px (300×420 cover), wrapping up to 5 lines, until the
  whole title + author block fits the area **above a reserved 76 px
  bottom zone owned by the format label**; a sentence-long title
  shrinks instead of spilling, and a pathological one is ellipsised.
  The block is additionally hard-clipped above the label zone, so no
  title/author glyph can ever overlap the format label (the v1.0.4
  overflow from the user's screenshot). Author sits beneath the
  title, clearly smaller (29 px, up to 2 lines). Title paint is white
  fake-bold with a soft dark shadow, and the two washed-out palette
  entries were deepened — strong contrast on every background colour,
  readable at shelf thumbnail size.
- **Caching**: placeholders are now disk-cached (rendering + author
  lookup happen once per book) under their **own key token `ph1`**,
  separate from the real-cover `fit2` key — a placeholder can never be
  served as a real cover or vice versa, and bumping the token
  regenerates stale placeholders. The transient on-screen placeholder
  shown while loading is still the title-only render; the
  author-bearing one swaps in from the background load as before.

## Source

- Commit `368119c` (v1.0.5 changes) pushed to
  https://github.com/dannycom888/MyReading; this report follows in the
  usual second commit.
- Untouched: PDF reader, shelf UI, all parsers' reading paths,
  progress/bookmark formats (settings.txt gains two keys,
  backward-compatible).
