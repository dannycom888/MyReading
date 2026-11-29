# My Reading / 我的阅读 — BUILD REPORT v1.0.0

Built and independently verified 2026-11-29. All sections of the brief
implemented, plus the three in-flight spec changes (MOBI in, UMD in,
Huff/CDIC + SD-card Book/ reality check, pale-yellow aged-book default).

## Deliverable

- Release: https://github.com/dannycom888/MyReading/releases/tag/v1.0.0
- APK: `MyReading-1.0.0.apk`, 11,233,744 bytes
- SHA-256: `4b03584fde727c31a0de481046cd1078af089db8ee98a6430673819a7a92256c`
  (GitHub asset digest matches local exactly)
- Package: `com.dannycom888.myreading`, versionCode 1, versionName 1.0.0
- Labels: 我的阅读 (zh) / My Reading (en)
- Signing: shared keystore, cert SHA-256
  `1336ee0aefc229c3f0e6c025060ec0267825dbfc83f8799c3981dd74ea2befcc`
  — identical to MyNotepad / MyPictures.
- **Permissions: none at all** (`aapt dump permissions` is empty).
  No INTERNET in the manifest, no network code, and a source audit
  confirms no file-deletion API is used anywhere on book files
  (`contentResolver.delete` / delete calls: none found).
- Icon preview: `~/workspace/my-reading/icon-preview.png`

## What was built

- **Icon**: clean PIL redraw, old-iBooks look — orange vertical gradient
  rounded square + white open book (two curved page shapes, centre spine,
  subtle page lines, soft shadow). Adaptive icon with the book inside the
  safe zone + legacy densities; preview audited at full size before build.
- **Font**: ONLY the specified CJK font is bundled
  (`assets/fonts/kai.ttf`, 15,267,284 bytes, byte-identical copy of the
  user's file). Display name 楷体. Body text renders it with synthetic
  bold (`Typeface.create(kai, BOLD)`) per the user's explicit 楷体加粗
  decision; default reading font. Only other option: 系统默认 (system
  serif). SimSun / Helvetica / Times files were NOT bundled.
- **Bookshelf by folder**: first launch prompts for the books root via
  SAF (persisted URI permission) — the user's real layout (SD card
  `Book/` → category folders like `现代文学` → books) maps 1:1: root
  shows category folder tiles + loose books; tapping a folder shows its
  books in a 3-column cover grid on a drawn wooden-plank shelf;
  nested folders navigate the same way; back key walks up. Search covers
  titles across ALL folders. ⋮ menu: 重新选择书籍文件夹 / 重新扫描 /
  打开一本随机书籍 / 中英切换 / 关于. Progress % under each cover.
  Long-press: 书籍信息 + 从书架移除 (app record only — file untouched).
  Library index is cached on disk; cold start renders the cached shelf
  immediately and rescans in the background (no My-Pictures-style wait).
- **Covers**: EPUB embedded cover; MOBI EXTH/first-image-record cover;
  UMD cover block; PDF first page via PdfRenderer; otherwise a generated
  title cover. All cached in cacheDir keyed by uri+mtime+size.
- **Text reader (TXT/EPUB/MOBI/UMD)**: pagination by measured line
  breaking (Paint.breakText-compatible measurer) at current font/line
  spacing/margins; progress stored as (chapterIndex, charOffset), so
  font changes re-paginate around the same offset and never lose the
  place. Tap left/right thirds or swipe to turn, centre tap for the
  menu. Bottom bar (Moon+ style): progress slider (whole-book char
  offset), 目录, 书签, A-/A+, 亮度, 朗读, 设置, 退出. Status line:
  time, chapter title + (page-in-chapter / total pages), whole-book %.
  Settings: font （楷体加粗 / 系统默认）, font size, line spacing,
  margins, 4 themes, in-app brightness (default follow-system).
  Bookmarks: add/list/jump/long-press delete, stored in app data only.
- **Default theme — 淡黄色旧书 (user addition)**: pale-yellow aged book
  paper #F6F0DB with a very subtle generated paper grain (speckles +
  fibres, low alpha; text contrast untouched). Theme name in UI:
  淡黄旧书. Other themes: 白色 / 护眼绿 / 夜间 remain options.
- **PDF reader**: PdfRenderer only. Page bitmaps at 2× view width,
  tap sides / buttons to turn, pinch + double-tap zoom with pan,
  page-number progress and page bookmarks. No TTS, font/theme settings
  not applied (fixed layout), as briefed.
- **TTS**: system TextToSpeech, no network. Speaks the current page and
  auto-advances page by page (utterance-per-page), stop on page turn /
  pause / exit. Locale zh or en by CJK-dominance detection. Missing
  engine → plain toast 没有可用的朗读引擎.
- **中英切换**: strings.xml + values-en, persisted choice, recreated
  activity; book/folder/file names never translated.
- **关于 page**: app name, version, 微信 danny441882 (tap-to-copy), same
  QR asset as My Notepad (copied byte-identical).

## Formats (final: 5)

- **TXT**: encoding auto-detect — UTF-8 (BOM or strict), UTF-16LE/BE
  BOM, GBK fallback. Chapters: lines starting 第X章/节/回/卷 (Arabic or
  Chinese numerals) or "Chapter N"; preface handling; no headings →
  single chapter.
- **EPUB**: own parser (zip + container.xml → OPF spine, NCX titles,
  cover from metadata/guide), XHTML → paragraph text.
- **PDF**: page mode via PdfRenderer (above).
- **MOBI** (self-written, no third-party lib): PalmDB → record 0
  PalmDOC header → MOBI header (encoding 65001 UTF-8 else windows-1252
  with the TXT GBK-detection fallback for mislabelled Chinese files) →
  EXTH (author 100, updated title 503, full-name fallback). Text
  records: compression 1 (none) and 2 (PalmDOC LZ77) fully implemented
  and unit-tested with Chinese fixtures. HTML stripped, then the same
  第X章 splitting / pagination / bookmarks / TTS as TXT.
  - **Huff/CDIC (17480)**: implemented from the published algorithm
    (HUFF table-1 fast lookup, table-2 canonical min/max ranges, CDIC
    phrase dictionary with recursive references), fully bounds-checked,
    and the decoded length is verified against the PalmDOC text-length
    field — a mismatch fails the open with a plain error instead of
    showing garbage. **CAVEAT: no real Huff/CDIC sample file exists in
    this build environment, so Huff/CDIC is NOT verified against a real
    book.** The user's "加密" books are almost certainly compression,
    not DRM; PalmDOC-compressed and uncompressed books (the common
    cases) are covered and tested. If a real Huff/CDIC book fails on
    device, send one file and the decoder gets fixed against it.
  - **DRM**: encryption type ≠ 0 → refused with 这本书有加密保护，打不开.
    No circumvention attempted, ever.
- **UMD** (self-written): "#UMD" magic + typed blocks; text-type books:
  metadata blocks （书名/作者）, chapter-table block (titles + char
  offsets), content blocks of length-prefixed zlib chunks, UTF-16LE
  text, U+2029/U+2028 paragraph marks → newlines; chapter table used
  when present, else 第X章 regex fallback. Cover block extracted when
  present. **Comic/picture UMD → 漫画版 UMD 暂不支持 message.**
  Caveat: UMD has historical variants; the parser follows the block
  layout used by open-source UMD readers and is verified against a
  generated fixture (below), not against a corpus of real UMD files.

## Tests — 34 unit tests, 0 failures

- ChapterSplitterTest (7): Chinese-numeral/digit/Chapter-N headings,
  non-heading rejection, preface split, single-chapter fallback.
- TextCodecTest (6): UTF-8 ±BOM, UTF-16LE/BE BOM, **GBK-encoded Chinese
  sample**, line-ending normalisation.
- EpubParserTest (3): generated sample EPUB — metadata, NCX chapter
  titles, Chinese text extraction in spine order, paragraph breaks.
- PaginatorTest (4): wrap/paginate math, paragraph line starts,
  **offset restore after a font-size change lands on the page
  containing the saved char offset**, empty text.
- ShelfGroupingTest (5): root loose books + subfolders, nested folder
  navigation, counts, Chinese names, **full-width punctuation file
  names from the user's real shelf** (`1988：我想和这个世界谈谈.mobi`,
  `宝贝，宝贝.mobi`, `30而励.mobi`, `白鹿原.epub` → correct format/title).
- StoreTest (2): Chinese book/folder names + progress + bookmarks
  round-trip through the on-disk store; removed-books persistence.
- MobiParserTest (4): synthetic MOBI fixtures built in-test —
  uncompressed Chinese MOBI (EXTH title 1988：我想和这个世界谈谈 /
  author 韩寒 asserted), PalmDOC-compressed Chinese MOBI (round-trip
  through a test compressor incl. LZ77 + space scheme), LZ77 overlap
  decompression, DRM-flagged MOBI rejected with MobiDrmException.
- UmdParserTest (3): synthetic text UMD built in-test (zlib chunks,
  UTF-16LE Chinese, 2-chapter table) — title/author/chapter titles/
  text asserted, U+2029 → newline; comic-type UMD rejected; no-cover
  returns null.

Non-ASCII end-to-end: Chinese folder names, Chinese book titles with
full-width punctuation, GBK bytes, UTF-16LE UMD text and Chinese EPUB
content all pass through scan → shelf model → parse → chapter split in
tests with real Chinese data.

## Deferred / uncertain

- **Huff/CDIC real-file verification** (see MOBI caveat) — the one real
  gap. Needs one sample file from the user's shelf if any book uses it.
- **UMD real-file variants** — parser follows the documented block
  layout; '_' placeholder characters in UMD text are preserved
  verbatim in this version.
- **PDF zoom**: pinch + double-tap zoom and pan are implemented;
  pan clamping is loose (page can be dragged past edges and snaps back
  only on page turn / double-tap reset).
- **TTS page advance**: utterance-per-page; very long pages are spoken
  as one utterance (system engines may cap utterance length on some
  devices).
- **EPUB edge cases**: EPUB 3 nav documents are handled via NCX-style
  fallback to spine order + heading detection; encrypted or
  fixed-layout EPUBs are out of scope. MOBI books relying on the
  trailing-entries byte trimming may show a stray trailing character
  at some record boundaries (defensive decompression prevents crashes).
- Text pagination uses breakText-style measuring; for Latin-heavy text
  the on-screen TextView may wrap a rare line differently from the
  paginator — offsets (and therefore progress/bookmarks) are never
  affected, only a page's last line can occasionally sit one line
  higher or lower than predicted.
