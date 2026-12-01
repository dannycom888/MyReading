# My Reading v1.0.15 — Build Report

**Version:** versionCode 16 / versionName 1.0.15
**APK:** MyReading-1.0.15.apk — 12,323,628 bytes
**SHA-256:** af6891b341918bd3db849b5eb75f68259efdac5eb3b31d6fd9547bd62e32f96d
**Package:** com.dannycom888.myreading
**Signature:** shared keystore, cert SHA-256 1336ee0aefc229c3f0e6c025060ec0267825dbfc83f8799c3981dd74ea2befcc
**Permissions:** INTERNET only (unchanged)
**Tests:** 283 unit tests, 0 failures, 0 skipped (271 in v1.0.14; +12 new)

Theme: the image-book open-speed fix — implementing §5 of the
diagnosis in perf/IMAGE_OPEN_PERF.md. The user's report: image
books （菊花笑典， same "a01" family as the BUKA sample) sat on a
black screen for a very long time on EVERY open. Root cause: the
image page table was never persisted, so every open (and every
shelf cover load) re-paid the full parse/list cost — and a book
whose directory parse is rejected fell into an FFD8 scan that
reads 100% of the file, every time, with no loading indicator.

---

## 1. Page-table disk cache (data/ImagePageCache)

One line-based file per book version under filesDir/imagepages,
named by the MD5 of the key `uri|size|lastModified` (the library
index's own identity — a changed file misses and re-pays exactly
once). The header re-states kind + key fields and is verified on
read; writes are tmp-file + rename (the Store pattern); every
entry point swallows failures and degrades to the old parse/list
path. Only the table is stored, never page content:

- **BUKA**: title, cover member, every page's offset/size.
  Consulted by the image reader's BukaProvider and by Covers'
  BUKA branch — the reader or a cover load, whichever comes
  first, pays the parse; both store it.
- **EPUB image books**: title + page entry list. ReaderActivity
  checks the cache before the spine walk and hands off straight
  to the image reader on a hit; on a miss it stores the list when
  parseBook classifies Image. Covers' image-EPUB cover step goes
  through the same cache with extractImageBookCover's exact
  semantics (first page entry, else the OPF cover bytes).
- **Folder-of-images**: child image URIs in page order. The
  reader's FolderProvider and Covers' IMAGES branch share it; a
  miss lists once via TreeDocs and stores the result. (The entry's
  size/lastModified are the scanner's image-bytes total / newest
  child mtime, so adding or replacing a page changes the key.)

## 2. BUKA: sampled validation + unsigned offsets (model/Buka)

- Signature validation no longer reads every page: books with
  ≤ 20 pages are still checked exhaustively; larger books check
  the first page, every 16th page and the last page
  (`BukaParser.validationSample`, ≈ count/16 + 2 reads), with the
  95% rule applied to the sample. The resulting page table —
  order, counts, cover — is unchanged for valid books.
- Directory offsets/sizes and dirLen are read UNSIGNED (Long):
  a member at offset ≥ 2 GiB used to sign-extend negative and
  reject the whole indexed parse into the full-file scan. A
  member too large to serve as one byte array is still rejected
  as corrupt.

Measured on the real sample (58 MB, 208 pages; JVM harness
perf/BukaPerf15.java against the app's own classes):

| Cost | v1.0.14 | v1.0.15 |
|---|---|---|
| Parse source reads | 211 calls / 6,870 B | **17 calls / 4,542 B** |
| Parse @ +1 ms/read (SAF model) | 231 ms | **20 ms** |
| Parse @ +3 ms/read | 656 ms | **55 ms** |
| Repeat open (table cached) | full parse again | **one 4.5 KB file read (~1.6 ms JVM median)** |
| FFD8 scan fallback (fallback books) | 100% of file, every open | **once per book version** |

## 3. Loading overlay in the image reader

ImageReaderActivity now shows the text reader's loading pattern
(ProgressBar + 正在打开…) over the page area from the first frame
until the first page lands (or the open-failure path ends the
screen). The black-screen wait that read as a hang is gone;
whatever wait remains is labelled.

## 4. renderPage consults the decoded-page cache

renderPage() applies a page straight from decodedCache when the
pre-decode already produced it — the v1.0.14 curl duplicate
decode (pre-decode a neighbour, then decode it AGAIN on commit)
is gone for curl turns, button turns and bookmark jumps alike.
The apply path is shared (applyPageBitmap) with the same
generation guard as before.

## 5. Folder books: cached listing + stream decode

FolderProvider takes the child URI list resolved by the caller
(cache or one TreeDocs listing) and decodes each page from its
content stream: a bounds pass and a sampled decode, each over a
fresh stream — the whole page file is no longer copied into a
byte array before decoding.

## Tests (+12)

- ImagePageCacheTest (8): round trips per kind (incl. the
  scan-fallback BUKA shape and a > 2 GiB page offset), key
  mismatch = miss (size / mtime / uri / kind), empty tables are
  not hits, a corrupt table file is a miss and a fresh put
  repairs it, tables for different books coexist.
- BukaParserTest (+4): validationSample shape (exhaustive ≤ 20;
  208 pages → 14 indices); a 100-page fixture with 6 bad
  UNSAMPLED pages (94% overall — rejected by the old exhaustive
  rule) now parses indexed with title + logo cover intact; a bad
  SAMPLED page still rejects into the FFD8 scan (title/cover
  lost, 100 pages found); a sparse-source fixture with a page at
  offset 2.5 GB in a 3 GB virtual file parses indexed.
- All 271 baseline tests stay green, incl. the real-sample BUKA
  regression (208 pages, logo cover, page 1 = offset 10201 /
  82,185 B / 1006×1252) and the Da Vinci EPUB regression
  (107 chapters / 891,797 chars).

## Still needs the user's device check

- 《菊花笑典》 (and the 抓狂一族 BUKA sample book): first open
  may still parse once — SECOND open should be near-instant;
  the wait, when there is one, shows 正在打开… instead of a
  black screen. A fallback-scan book: first open slow once,
  every later open fast.
- 西天取精/1 (folder-of-images): opens from the cached listing
  on repeat opens; page order and covers unchanged.
- 蔡志忠 comic EPUB: repeat opens hand off without the spine
  walk; Da Vinci still opens as text.
- Image books: curl turn to a pre-decoded neighbour no longer
  hitches (the duplicate decode is gone); double-tap zoom,
  pinch, pan, bar toggle unchanged.
- Carried over: a real .docx / .doc / .psd from the user's files.
