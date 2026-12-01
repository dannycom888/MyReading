# My Reading v1.0.12 — Build Report

One fix only, from the user's first on-device check of v1.0.11:
in the PDF reader the top and bottom black bars "不能收进" —
could not be put away. (The other thing he reported in the same
round, a 红楼梦连环画 PDF that would not open, turned out to be
a corrupt file — Moon+ cannot open it either — so there is no
second fix.) The change was implemented and held uncommitted in
the tree at 236 tests green; this release is that held work plus
the version bump, nothing else.

- Release: https://github.com/dannycom888/MyReading/releases/tag/v1.0.12
- APK: MyReading-1.0.12.apk, **12,284,268 bytes**
- SHA-256: `2935f07a1d0d9839c8992137295c0eadfaa8bad566dae7d18f654745d517719c`
  (GitHub asset digest verified identical after upload)
- versionCode **13** / versionName **1.0.12**, package
  com.dannycom888.myreading; signing certificate SHA-256
  `1336ee0aefc229c3f0e6c025060ec0267825dbfc83f8799c3981dd74ea2befcc`
  (shared keystore, unchanged)
- Permissions: **INTERNET only** (unchanged)
- Tests: **236 unit tests, 0 failures / 0 errors / 0 skipped**
  (233 at v1.0.11 → +3 PdfNavTest cases pinning tapZone)
- assembleRelease + lintVitalRelease green
- Git: feature commit `380f715` on master (this report follows as
  its own commit, same as previous releases)
- **Visual verdict still owed:** verified by compilation and the
  unit tests; whether the centre tap feels right on the device is
  the user's check, as usual. Nothing here was device-tested by
  the builder.

## The fix — PDF reader bars toggle on a centre tap

The PDF reader's chrome (top info bar from v1.0.8 Feature 6, the
page-label line, the bottom button row) was always-on by design;
there was no way to read a page full-height. Now it behaves like
the text reader's menu: the bars start visible, and a tap in the
centre third of the page hides or shows all three together.

- `model/PdfNav.kt`: new pure `tapZone(x, width)` — the same
  horizontal thirds the text reader uses: −1 left (previous
  page), 0 centre, +1 right (next page); a degenerate width
  reports centre, so a not-yet-laid-out view can never turn a
  page. Consulted only for a confirmed single tap, so drags,
  pinches and page-turn swipes never reach it.
- `ui/PdfReaderActivity.kt`: the single-tap path now routes
  through tapZone — left/right thirds turn the page as before,
  the centre third calls the new `toggleBars()`. Hiding sets all
  three chrome views GONE; the image view carries layout weight
  1, so it takes the full view height on the next layout pass,
  and a posted refit re-fits an unzoomed page to the new area. A
  zoomed page keeps its matrix exactly — pan/zoom state is not
  the toggle's business. Same page throughout: the bitmap is not
  re-rendered. All bar controls （返回书架， 书签， 加书签，
  退出， ‹ ›, page label) work exactly as before when visible.
