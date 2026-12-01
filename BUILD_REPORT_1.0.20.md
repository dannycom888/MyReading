# My Reading v1.0.20 — tappable internal links in EPUB text books

**Request:** on a book's own Table-of-Contents page (e.g. The Longest
Ride's contents chapter), tapping an entry jumps to that chapter.
Implemented as general internal-link navigation — footnote/endnote
links in any EPUB work the same way; nothing is TOC-specific.

## Link model

- `Chapter` gains `links: List<TextLink>` (default empty; all other
  formats unaffected). A `TextLink` is a chapter-local char range
  `[start, end)` plus the resolved target: `targetChapter` (chapter
  index) and `targetOffset` (chapter-local char offset in the target
  chapter, 0 = chapter start). `Chapter.linkAt(offset)` hit-tests.

## Capture (parser)

- New `EpubParser.htmlToTextWithLinks`: the plain `htmlToText`
  pipeline produces the text and it is returned **verbatim** — capture
  is metadata only, so extracted text is byte-identical by
  construction (pinned by tests against the plain converter and by
  the real-file length/name regressions).
- A second pass injects zero-width PUA sentinels at `<a href>`
  boundaries and at every element carrying an `id` (or an `<a name>`),
  then runs the identical pipeline. Sentinels are non-whitespace, so
  the only possible divergence is whitespace-run lengths where a
  sentinel split a run; a run-wise alignment (non-whitespace runs
  must match char-for-char, whitespace runs correspond one-to-one)
  maps every sentinel position into plain-text coordinates. Any other
  disagreement drops the capture for that document — text is never
  at risk. Link ranges are tightened to the visible text (no
  underlined edge spaces); id positions snap forward to the element's
  first content char.

## Resolution rules (at parse time, in `parseWalk`)

- Path part resolves against the linking document's directory to an
  archive path (percent-decoded), thence to the chapter that spine
  document became. A target document that produced no chapter lands
  on the next chapter in spine order.
- `#fragment` resolves through the target document's id table to a
  chapter-local offset; unknown fragment → chapter start.
  Fragment-only hrefs target the same document.
- External hrefs (any `scheme:`, protocol-relative `//…`) and hrefs
  pointing outside the spine are dropped. Image-placeholder chapters
  carry no links (their body is not the document's text).

## Reader

- **Affordance:** link ranges are styled wherever text is drawn —
  link colour (book blue `#1565C0`, lifted to `#64B5F6` on the night
  theme) + underline — in the page view, in the curl page bitmaps,
  and in scroll mode. Styling spans only; no ClickableSpan, so
  selection machinery is untouched.
- **Tap handling:** a clean single tap (same small-movement /
  short-time test as the tap zones) whose point maps inside a link
  range follows the link — `displayChapter(targetChapter,
  targetOffset)`, speech stopped — INSTEAD of turning a page or
  toggling the menu. Precedence: selection gestures and long-press
  word pick are untouched (they consume the gesture first); swipes
  still turn pages even when they start on a link. Covered in all
  three layouts: plain page mode via `pageView`'s layout mapping,
  curl mode via the existing `PageCurlView.Host.onTap` hook (same
  shared-frame layout mapping), scroll mode via the scroll text's
  layout (which also gives scroll mode offset mapping for taps —
  previously a scroll tap only toggled the menu).

## MOBI verdict

Not included. MOBI internal anchors reference byte positions in the
raw HTML stream (`filepos` / `kindle:pos:`), not document paths;
the MOBI path decompresses and converts the whole stream at once
and the reader re-derives chapters with `ChapterSplitter`, so
EPUB-style path/fragment resolution does not fall out of the shared
converter. TXT/UMD/DOC/DOCX unchanged (no links, as before).

## Regression evidence

- 302 tests, 0 failures (297 baseline + 5 new `EpubLinkTest`).
- Real fixture (The Longest Ride): 42 chapters / 702,931 chars
  unchanged; the contents chapter carries 40 links — every entry
  resolves to its own chapter: "1: Early February 2011" → the ch01
  chapter, bare "3" → the chapter titled "3", etc. (The book spells
  the first entry with a non-breaking space; the test compares
  whitespace-normalised.)
- Da Vinci: 107 chapters / 891,797 chars, names unchanged
  (existing pinned tests). Museum EPUB unchanged (existing tests).
- Synthetic EPUB: fragment link lands mid-chapter at the id's
  offset; same-document `#fragment` works; external and dangling
  hrefs are dropped; book text equals the plain conversion of the
  documents byte for byte.

## Release facts

- Package `com.dannycom888.myreading`, versionCode 21 / 1.0.20
- APK 12,338,511 B, SHA-256
  `e1bed62b8e05e78d2ce16008b507b92299ba7df895a9f74edeaee891f125af93`
- Signature: shared keystore cert `1336ee0a…` · Permissions: INTERNET only
