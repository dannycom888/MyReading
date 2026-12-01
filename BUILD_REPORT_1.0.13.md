# My Reading v1.0.13 — Build Report

**Version:** versionCode 14 / versionName 1.0.13
**APK:** MyReading-1.0.13.apk — 12,312,091 bytes
**SHA-256:** e512bd49bd89b77f7f6c14f7654fc8bccef8fe394ff15a11fc65021fe57b5662
**Package:** com.dannycom888.myreading
**Signature:** shared keystore, cert SHA-256 1336ee0aefc229c3f0e6c025060ec0267825dbfc83f8799c3981dd74ea2befcc
**Permissions:** INTERNET only (unchanged)
**Tests:** 262 unit tests, 0 failures, 0 skipped (236 in v1.0.12; +26 new)

Theme: image books + no blank books + open-path quick wins, plus three
user scope additions (backpack tiles at every depth, empty shelf boards,
Word + PSD support).

---

## 1. Image-page reader (new `ImageReaderActivity`)

A provider-based clone of the PDF reader shell: same matrix zoom/pan
(zoom is a hard requirement — comics without zoom are pointless), same
`PdfNav` tap zones including the v1.0.12 centre-tap bar toggle, same
page label, and progress/bookmarks in the shared `pdfPage` fields (no
format changes). Pages decode off the UI thread, downsampled toward
the view width via `ImageBooks.sampleForWidth` (width-driven, with a
12 MP pixel cap). Three providers: MOBI records, BUKA members, folder
images; PSD added under §7. A failed page falls back to the last good
page with the failure toast, as in the PDF reader; a provider that
cannot open lands on the visible failure path with the parser's own
message when it has one.

## 2. Image MOBI mode

`MobiParser.parseBook` classifies: extracted text < 2,000 chars AND
≥ 10 `<img recindex>` references → image book. Page order is the
references' document order; the recindex→record base is resolved
empirically (candidates scored by image-signature hits; winner needs
≥ 95%, else pages fall back to image records in file order).

On the real 《36册 封神榜（蔡志忠编绘）》 (43 MB, text = 1 char):
**247 pages**, base 8 (first image record 9, minus 1), first ref 60 →
record 68. Two byte-level corrections to the pre-build probe notes:

- The refs are 246 well-formed tags + 1 malformed `<\x00img …>` tag —
  the byte after `<` is a **NUL (0x00)**, not a newline. The pattern
  now tolerates whitespace and NULs: `<[\s\x00]*img\b…`. Without this
  the book opened with 246 pages and one page silently missing.
- The embedded metadata title is 《36册 封神榜》; the （蔡志忠编绘）
  suffix exists only in the filename.

`parse()` behaviour is unchanged (pinned by the existing tests);
illustrated text MOBIs (≥ 2,000 chars) stay text books (synthetic pin).

## 3. BUKA format (6th format)

`.buka` joins the shelf scan; cover = the header's "logo" thumbnail
(or first page); opens in the image reader. Layout pinned byte-by-byte
against the real sample (《抓狂一族（爱生事家庭）》, 57,883,950 B):
`"buka2"` header, UTF-8 title at offset 20, u32 directory length at 54,
then `[u32 offset][u32 size][NUL-terminated name]` records. All reads
are random-access over the file descriptor; pages are served lazily
by offset/size. A raw FFD8..FFD9 scan index is the fallback if the
directory does not validate (≥ 95% signature check).

**Page count: 208, not 209.** A raw FFD8 signature count finds 209
JPEGs, but the directory holds 208 page members (c0001.jpg…c0208.jpg);
the 209th JPEG is the separate "logo" member — a 120×160 cover
thumbnail at EOF. The parser returns 208 pages and uses the logo as
the cover; the test pins this (page 1: offset 10201, 82,185 B,
1006×1252; pages contiguous, last ends at 57,873,445).

## 4. Folder-of-images books

The scanner synthesises one `IMAGES` entry for any directory whose
direct contents are ≥ 3 image files and zero supported book files
(title = folder name, uri = the directory). `ShelfGrouping.
collapsedImageBook` collapses such a child into a book in its parent's
listing (first image in natural/numeric-aware filename order as the
cover — page2 before page10); a folder's own listing shows the entry
as a loose book. Recursion and real book files are untouched.

## 5. No more blank books

After a text load (EPUB / MOBI-text / TXT / DOCX / DOC), extracted
text under 50 chars fails through the existing 打开失败 funnel with
the new string `no_readable_text` （这本书没有可读的文字内容 /
"This book has no readable text content") instead of opening as a
blank 1-page book. UMD is exempt (its parser already refuses empty
books); EPUB image-only placeholder chapters are unaffected.

## 6. Quick wins (output byte-identical)

- EPUB: all per-call regexes hoisted to precompiled constants (17
  patterns; `htmlToText` alone built 7 per spine document), with
  ConcurrentHashMap caches for the parameterised `attrVal`/`tagText`
  patterns. Da Vinci EPUB, device path (`EpubParser.parse(
  ChannelZipSource)`), same harness as the pre-change measurement:
  **median 202.8 ms → 145.7 ms (−28%)**, output identical
  (107 chapters, 891,797 chars, 39,293 B cover; also pinned by the
  existing EPUB tests). Honest note: this is a solid win but not the
  ~62% the perf report attributed to regex compilation — the rest is
  regex execution + inflation. The structural fixes (parse-result
  cache, progressive opening) remain v1.0.14.
- UMD: pre-scan fast paths in `transformText` and `parseSectioned`
  (identity index map when nothing needs transforming). Output
  identical (pinned by both real-UMD regression tests). Honest note:
  real UMDs use U+2029 paragraph marks by design, so the fast path
  rarely triggers on real books — it costs nothing and helps
  mark-free text.
- MOBI `findCover`: signature-checks record heads instead of copying
  whole records (on a comic MOBI the old loop copied hundreds of
  MB-sized JPEGs before finding the cover). Result-identical.

## 7. Scope additions

**Backpack tiles at every depth** (user request + clarification):
subfolders inside a folder no longer render as orange list rows —
they join the same 3-across shelf rows as backpack tiles with
reflections (the same `ShelfArt.bagBitmap()` as the root grid),
folders first, then books, with name + "N 本书" labels under the
tile. Recursive: 3rd level and deeper behave the same. Exception at
every level: a folder-of-images child renders as a book with its
first-image cover. Root grid unchanged.

**Empty shelf boards** (user request): in a folder, board-only rows
are appended until the content reaches the visible height, so a
2-book folder still looks like a complete bookcase; scrolling
behaviour unchanged. On the root grid the boards are drawn into the
wall tile at the grid's exact row pitch (202dp: 190 cell + 12
spacing; board at the bottom 21dp of each pitch, REPEAT in Y,
MIRROR in X). Caveat: a view background does not scroll with grid
content — with a short shelf (the case this serves) there is no
scroll and the boards sit exactly under the rows; a long root list
scrolls its folders over screen-fixed boards.

**Word support** (user-approved addition):
- `.docx` opens as a text book riding the EPUB zip machinery
  (`EntryReader` over the random-access source, now internal with a
  `names()` accessor): `word/document.xml` paragraphs become lines
  (w:t runs, w:br, w:tab), Heading 1–3 / outline-level paragraphs
  are chapter breaks when there are ≥ 2 (else the standard length
  splitter), title/author from `docProps/core.xml`, cover = first
  `word/media/` image when present. Fixture: hand-built OOXML
  package in tests, pinning paragraphs/headings/metadata/cover.
- `.doc` (legacy OLE2): best-effort extraction — compound-file walk
  (FAT/directory, regular + mini streams), FIB → table stream →
  piece table (CLX/PLCFPCD; UTF-16LE or single-byte pieces), with a
  UTF-16LE run-scan fallback. Failure (or < 50 chars) throws
  `DocTextException` → the 没有可读文字 message, never a blank
  book. Encrypted .doc is refused. Fixture: hand-built minimal
  OLE2 file in tests pinning the piece-table path. Caveat: real
  .doc files vary (fast-saved multi-piece files, far-east code
  pages); the fallback and the clear failure bound the damage, but
  this path has only synthetic-fixture verification so far.

**PSD support** (user-approved addition): `.psd` opens as a
single-page image book — the merged composite decoded from the
image data section (compression 0 raw planar, 1 PackBits RLE),
subsampled to ≤ 2048 px on either axis, zoomable like every image
page. A PSD saved without a composite fails clearly with
这份 PSD 没有合成图 (surfaced through the image reader's failure
toast). Fixtures: hand-built 4×3 PSDs (raw + RLE) pinning exact
pixels; **the same byte layout was cross-validated with Pillow's
PSD reader during development, which caught a real bug**: the spec
has exactly THREE length-prefixed sections after the header (color
mode data, image resources, layer/mask) — an early draft skipped
four and would have misread every real PSD.

## Tests added (26)

- `BukaParserTest` — real sample: 208 pages, title, page-1
  offset/size/dimensions, contiguity, logo cover at EOF.
- `MobiImageTest` — real 封神榜 (247 pages, first record 68, all
  JPEG-signed, parse() compat) + synthetic base resolution,
  illustrated-text gate, few-refs gate.
- `ImageBooksTest` — natural sort, qualify/starve boundaries,
  decode sampling incl. the pixel cap.
- `ShelfGroupingTest` — collapsedImageBook cases + new format
  detection (buka/docx/doc/psd).
- `DocxParserTest` — hand-built package: headings→chapters tiling
  the text, core metadata, media cover, splitter fallback,
  runs/breaks/entities, missing-document failure.
- `DocParserTest` — hand-built OLE2: piece-table extraction of a
  Chinese body text; garbage → DocTextException.
- `PsdParserTest` — raw + RLE composites pixel-exact, missing /
  truncated composite → 没有合成图， subsample stride.

## Still needs the user's device check

- 封神榜 MOBI opens as a comic: page order feel, pinch zoom quality.
- BUKA comic opens; cover on the shelf is the logo thumbnail.
- A folder of JPGs shows as one book on the shelf (parent listing
  and its own listing), pages in natural order.
- Subfolder backpack tiles at depth ≥ 2, incl. labels and the
  folder-of-images exception tile.
- Empty boards under a short folder; root boards alignment under
  the folder rows on the real screen (density-dependent).
- A real .docx and a real .doc from the user's files (fixtures are
  synthetic; .doc especially is best-effort).
- A real .psd with a composite, and one saved without （没有合成图）.
- Blank-book guard on a known-empty TXT.
- Open-speed feel for EPUB generally (JVM says −28%; the parse
  cache / progressive opening is still v1.0.14).
