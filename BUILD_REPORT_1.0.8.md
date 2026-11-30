# My Reading / 我的阅读 — BUILD REPORT v1.0.8

Built and verified 2026-11-30. A feature release assembled at the
user's pace over one evening — seven user-requested features plus
one real-file bugfix, held uncommitted until the user said
"做1.0.8吧":

1. Full-library cover pass — template-cover books get title
   placeholders within minutes, not after ~an hour of browsing.
2. Auto-open the last-read book on launch.
3. Long-press translation popup (Google Translate, zh↔en) — the
   feature that ends the zero-permission streak, at the user's
   explicit choice (see Permissions).
4. v2 paper texture — the too-bright centre levelled with the edges.
5. Scroll reading — landscape auto-scrolls; 滚动 becomes a
   page-turn choice for portrait too.
6. Reader top info bar — book title + back-to-shelf.
7. External font — pick a .ttf/.otf, copied into the app.
8. Bugfix: *The Da Vinci Code* (namespace-prefixed OPF) failed to
   open; now parses fully.

## Deliverable

- Release: https://github.com/dannycom888/MyReading/releases/tag/v1.0.8
- APK: `MyReading-1.0.8.apk`, 12,126,381 bytes
- SHA-256: `ece851ffe60361ae5592302d91089319f2a7d282177348ea884e189de360dfe8`
  (GitHub asset digest matches local exactly)
- Package: `com.dannycom888.myreading`, versionCode 9, versionName
  1.0.8 (aapt badging)
- Signing: shared keystore, cert SHA-256
  `1336ee0aefc229c3f0e6c025060ec0267825dbfc83f8799c3981dd74ea2befcc`
  — identical to v1.0.0–v1.0.7 (apksigner verified; installs as an
  update).
- Git: version commit `98f9f18` on master (this report follows in
  its own commit, same pattern as v1.0.7).

## Permissions — the one deliberate change

- v1.0.0–v1.0.7 shipped with **zero permissions**. v1.0.8 has
  exactly **one**: `android.permission.INTERNET`
  (`aapt dump permissions` prints the package line + that single
  entry). It exists solely for the translation popup (Feature 3).
  The user was offered both designs — jump out to the Google
  Translate app (keeps zero permissions) vs. in-app popup (adds
  INTERNET) — and explicitly chose the in-app popup knowing the
  cost. No other permission was added; no analytics, no ads, and
  the network is touched only when the user taps 翻译 on a
  selection.

## Tests

- `:app:testDebugUnitTest`: **173 tests run, 0 failures, 0 errors,
  0 skipped** (167 pre-existing + 6 net new: FontChoiceTest 3,
  StoreTest +3 — font round-trip, legacy font migration, scroll
  page-turn round-trip).
- `:app:assembleRelease` + `:app:lintVitalRelease`: BUILD
  SUCCESSFUL.

## Feature 1 — Full-library cover pass

v1.0.7's template detection was correct but lazy: a book's red
publisher-template cover was only recognised once enough of its
twins had been scanned, which happened folder-by-folder as the
user browsed — on first use many UMD books sat title-less for up
to ~an hour before the grouping caught up.

- A background pass (`data/CoverLibraryPass.kt`, planner in
  `model/CoverPass.kt`) now fingerprints the whole library from
  the stored root: on first launch after install/upgrade, after
  picking a (new) root, and whenever new books lack fingerprints.
- It reuses the existing per-format cover pipeline (bounded /
  streaming — the 147 MB museum EPUB is never whole-file loaded),
  recomputes template groups library-wide, and persists the
  registry in filesDir.
- Non-blocking, idempotent and resumable: books already
  fingerprinted (keyed by uri + size/mtime) are skipped, the
  attempted set is flushed per folder chunk, and the visible
  shelf rebinds live as groups form — placeholders swap in
  without a restart. On a library whose registry is already
  complete the pass is a fast no-op verification.

## Feature 2 — Auto-open last-read book

- Launching the app reopens the book the user was last reading,
  at its saved position (the readers' existing progress model —
  (chapterIndex, charOffset), or PDF page), instead of landing
  on the bookshelf.
- The marker (`Settings.lastReadUri`, `Store.markLastRead`) is
  written by both readers only **after a successful load**, so a
  book that fails to open can never trap the next launch.
- Decision logic is pure (`model/AutoOpen.kt`): no marker →
  shelf; marked book gone from the library index (deleted/moved)
  → shelf; otherwise open it. 退出/back returns to the shelf as
  before.

## Feature 3 — Long-press translation popup

User's words: "按住文字时出现字典，自动连接到谷歌翻译，如果是
中文就翻译成英文，如果英文就翻译成中文。也可以选择段落翻译。"

- In the text reader, long-press selects a word; the selection
  handles can be dragged out to a whole paragraph. A 翻译 action
  on the selection opens an in-app popup with the original text
  and its translation. Direction is automatic via the existing
  `LangDetect`: Chinese-dominant → English, otherwise → Chinese
  (zh-CN). Single words additionally show dictionary entries
  (part of speech, alternatives, back-translations) when the
  response carries them — the 字典 feel.
- Endpoint: there is no keyed API. The classic
  `translate.googleapis.com/translate_a/single?client=gtx` is
  hard-blocked from some networks (verified from the build VM:
  Google's anti-abuse page), so the app uses the same
  `translate_a/single` format on `clients5.google.com` with
  `client=dict-chrome-ex` and `dt=t&dt=bd` — verified live before
  building, including the dictionary payload. Real response
  bodies are kept as test fixtures
  (`app/src/test/resources/translate/`). Honest caveat, told to
  the user up front: this is Google's public channel, not a
  contracted API — if Google changes it, translation can break
  and the endpoint will need swapping.
- Failure handling: 8 s connect / 10 s read timeouts, off the UI
  thread; any failure (offline, blocked, unparseable) shows
  「翻译失败，请检查网络」 in the popup — never a crash or a hang.
- Page-turn modes: 平移/无 use the text layer's native selection.
  In 仿真 (curl) mode the visible page is a bitmap, so a
  stationary 500 ms long-press drops into a selection mode
  showing the same page as selectable text; a plain tap exits
  back to the curl view.
- **PDF is excluded, plainly**: PDF pages are rendered images
  with no text layer, so there is nothing to select. No fake
  implementation.

## Feature 4 — v2 paper texture

User: "背景中间的黄色太亮，将它跟旁边颜色协调一些" (with
screenshots — the 淡黄旧书 texture read as a bright spotlight in
the middle of the page).

- The centre colour of the procedural texture was pulled down
  toward the edge tone: centre (250,243,218) → (241,230,190),
  edge falloff divisor 0.75 → 0.9, edge colour (233,216,168) and
  the mottling recipe unchanged. Sampled result: centre
  (235,224,185) vs. corners (236,218,170) — one even warm tone,
  no spotlight; dark text contrast unaffected.
- Approved by the user from a side-by-side page mock before it
  was merged ("颜色可以了"). `tools/make_paper_texture.py` was
  updated to the v2 recipe and regenerates the shipped PNG
  byte-identically (SHA-256
  `d354999233c0dca78de12f00a4e671fb846dba4c6a5ef1c325e88d4f4fdbca67`);
  the packaged drawable inside the APK was sampled and matches
  the approved candidate point-for-point.

## Feature 5 — Scroll reading

User: "横版时可以做向上滚动，不是翻页" + "竖版也可以加一个
向上滚动".

- Mode model (`model/ScrollMode.kt`, object `ReadingLayout`):
  scroll ⇔ (orientation == landscape) OR (翻页动画 == 滚动).
  The 阅读设置 → 翻页动画 group gains a fourth choice 滚动
  alongside 仿真/平移/无： selecting it scrolls in both
  orientations; any other choice keeps that mode in portrait and
  still auto-scrolls in landscape.
- The scroll reader shows the whole chapter as one continuous
  upward scroll; crossing the bottom/top edge flows into the
  next/previous chapter, so the book reads end-to-end without
  page turns. Position stays the (chapterIndex, charOffset)
  model: rotation and mode switches re-anchor at the same char
  offset via the rendered line table (`ScrollMath`), and
  progress saving works from the scroll position. TTS in scroll
  mode speaks in ~700-char chunks starting at the visible
  position. Text selection/translation (Feature 3) works on the
  scroll text layer directly. PDF is unchanged.
- Small correctness fix folded in: the settings loader's
  pageTurn whitelist predated this feature and silently dropped
  a persisted "scroll" choice back to "curl" on the next load;
  it now accepts `ReadingLayout.MODE_SCROLL` (round-trip tested).

## Feature 6 — Reader top info bar

User (with a screenshot of our bottom menu): "上方也出现黑色
信息条，有书名，还有返回到书架" — Moon+ behaviour.

- Text reader: when the reading menu is visible (centre tap),
  a black top bar appears together with the bottom menu bar —
  「‹ 返回书架」 on the left (same effect as 退出: finish to the
  shelf) and the book title on the right (single line,
  ellipsised). It is an overlay (FrameLayout, Gravity.TOP), so
  the page underneath never reflows or repaginates when it
  shows/hides; both bars share the one toggle state, in page
  and scroll modes alike. The title is refreshed from the
  parsed book metadata on load, not the file-name guess.
- PDF reader: its controls are always-on rather than toggled,
  so it got a permanent slim top bar of the same style —
  back-to-shelf + book title — above the page image.

## Feature 7 — External font

User: "怎么更改外部字体？" — the app had only 楷体/系统默认.
Now 阅读设置 → 字体 has a third choice 「外部字体」.

- Selecting it (or the 选择字体文件 row under the group) opens
  the SAF picker for a font file (.ttf/.otf). The picked font is
  **copied into app-private storage** (`filesDir/fonts/
  external_font`, via a temp file that replaces the stored copy
  only after validation) so the choice survives the original
  file being moved or deleted; fonts here run ~15 MB. The
  copied font's display name is persisted
  (`Settings.externalFontName`) and shown in Settings.
- Rendering: everything flows through `Fonts.body(context,
  settings)` — page view, curl page bitmaps (via the paginator
  Paint and the offscreen page renderer), and the scroll view.
  The external font gets the same synthetic-bold treatment as
  the bundled Kai (`Typeface.create(base, BOLD)`).
- Mode model (`Settings.fontMode`: kai/system/external, pure
  resolution in `model/FontChoice.kt`): pre-v1.0.8 settings
  migrate from the legacy `useKaiFont` flag on first load; the
  flag is kept as a synced mirror.
- Fallbacks, all toast-and-revert, never crash: the picked file
  is validated by magic number (TrueType 0x00010000 / "true",
  OpenType "OTTO", collection "ttcf") after copying — an
  invalid pick shows 「所选文件不是有效的字体文件，已切回楷体」
  and leaves any previously installed good copy untouched; an
  unreadable pick shows a copy-failed toast. If the private
  copy later goes missing or corrupt, `FontChoice.resolve`
  falls back to Kai at render time. Changing the font
  repaginates keeping the current char offset, exactly like
  the existing font/size changes. Re-picking replaces the
  stored copy (cache invalidated).

## Bugfix — The Da Vinci Code: namespace-prefixed OPF

User: "这本ebup打开失败，静读天下可以打开" (file supplied:
*The DaVinci Code..epub*, 532,069 bytes, zip integrity fine).

- Reproduced first: our parser threw
  `IllegalArgumentException: epub has no readable text` on the
  real file — the exact exception behind the phone's 打开失败
  toast.
- Root cause: this book's OPF prefixes **every** package element
  (`<opf:item>`, `<opf:itemref>`, `<opf:meta>`, `<opf:reference>`,
  …), while `EpubParser`'s manifest/spine/cover patterns only
  matched the unprefixed spellings. The manifest parsed empty →
  all 107 spine ids resolved to nothing → 0 chapters → throw.
  Title/author still showed on the shelf because `dc:title` /
  `dc:creator` are `dc:`-prefixed in both worlds — matching the
  device symptom exactly (title on shelf, open fails).
- Fix: 15 structural regexes in `model/Epub.kt` made
  namespace-agnostic (optional `(?:[A-Za-z_][\w.-]*:)?` prefix):
  OPF rootfile/item/itemref/cover-meta (both attribute orders)/
  guide reference, and the NCX navPoint/text/content patterns
  (this book's NCX is unprefixed, but the same blindness is now
  gone there too). `dc:` literals unchanged.
- Regression (`EpubPrefixedOpfTest`, 4 tests): synthetic
  fully-prefixed fixtures cover all three cover paths + NCX
  chapter names; the real file (assumeTrue, museum-test style)
  parses to **107 chapters, 891,797 chars, cover 39,293 bytes**,
  chapter names from the NCX ("CHAPTER 1"). The book's text
  contains soft hyphens (U+00AD, e.g. "Lang­don") — original
  typesetting, not a parse error. Museum EPUB regression
  numbers unchanged.

## Device verification still owed (user)

Everything above is JVM-verified; the phone is the judge, as
always. Suggested checks: launch (auto-open + cover pass
settling), a Da Vinci Code open, flick feel in a text book,
scroll mode in landscape and via the 滚动 choice, top bar on
centre tap, an external-font pick, and one long-press
translation.
