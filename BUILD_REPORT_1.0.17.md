# My Reading v1.0.17 — Build Report

**Release:** https://github.com/dannycom888/MyReading/releases/tag/v1.0.17
**APK:** MyReading-1.0.17.apk — 12,330,496 B, SHA-256 `e2c2a461e0042f179810bc38634a5aa5cfd4b753529caba67fa1e7e20adf63ab` (local == GitHub asset digest)
**Package/version:** com.dannycom888.myreading, versionCode 18 / versionName 1.0.17
**Signature:** shared keystore, cert SHA-256 `1336ee0aefc229c3f0e6c025060ec0267825dbfc83f8799c3981dd74ea2befcc`
**Permissions:** INTERNET only
**Tests:** 295 green, 0 failures (289 baseline + 6 new)

## A diagnostic release: no behaviour changes, no speculative fixes

Folder-of-images books have now failed on the user's device through
v1.0.13 (DocumentFile.fromSingleUri), v1.0.14 (fromTreeUri) and
v1.0.16 (DocumentsContract child query + scanner-primed page-table
cache) — always surfacing only the generic toast 「这本书打开失败」.
The image reader's open funnel swallowed the real exception, so the
failing stage was never observed and every fix was aimed by
inference. This release changes nothing about how books open; it
makes the app report the truth, so the next fix is driven by the
device's own evidence.

## What was added

1. **Stage instrumentation** (`ui/ImageReaderActivity.kt`,
   `model/OpenDiagnostic.kt`). One `OpenDiagnostic` record per open,
   filled in as the open path runs:
   - `entry` — library-index lookup (found + size/lastModified, or missing);
   - per kind: MOBI `records` count + whole-file `read` byte count;
     BUKA `cache` hit (with stored page count) / miss / skipped, then
     `parse` page count on a miss; EPUB `entries` count; PSD `parse`;
     FOLDER `cache` hit (stored child count) / miss / skipped, then
     live `enumerate` (child count + first child URI);
   - `provider` — constructed page count (the `no pages` failure is
     attributed here, with the cache/enumerate notes above it showing
     why the count was zero);
   - first page: `bytes` — the page source's byte count, noted inside
     each provider's `loadPage` (record bytes for MOBI, page bytes for
     BUKA, entry bytes for EPUB; for folder pages a counting stream
     wrapper totals what the bounds + decode passes actually read —
     0 means the stream never opened; for PSD the composite's pixel
     dimensions, since it has no byte-array page);
   - `decode` — the first page's bitmap dimensions on success.
   Providers only *observe* (a nullable diag hook + `notePageBytes`);
   no provider, cache or enumeration logic changed.

2. **Failure capture + log file** (`data/OpenFailureLog.kt`). On ANY
   open failure — provider creation throwing, `no pages`, or the
   first page failing to decode before anything has rendered — the
   record is completed with the failing stage, the exception class +
   message + top 8 stack frames (+ cause), and appended to
   **Documents/MyReading/打开失败日志.txt** via the same MediaStore
   route the .mrb bookmarks use (MediaStore.Files + RELATIVE_PATH,
   API 29+; an existing log is appended to with mode "wa", the first
   failure inserts it). Fallback: a same-named file in filesDir.
   The write happens on the background thread that hit the failure.
   The same funnel serves all five providers (folder, BUKA,
   EPUB-image, MOBI-image, PSD). A mid-book page failure (something
   already rendered) keeps the old toast + last-good-page fallback
   and is not logged as an open failure.

3. **Failure dialog**. Instead of the bare toast, an open failure
   shows an AlertDialog titled 打开失败详情 whose message is the
   short record — failing stage, exception class + message — plus
   the line 完整记录在：<where the log landed>. OK (or cancel) leaves
   the reader, as the old toast+finish did; if the dialog itself
   cannot show, it falls back to a toast with the same short record
   + finish, so the reader can never strand on a black screen.

## Tests

- `OpenDiagnosticTest` (6 tests): full record carries the header and
  the stage notes in observation order; failure attribution to the
  stage in flight; short record is exactly stage + class + message
  (no stack frames); a message-less exception omits the colon tail;
  only the first page-bytes observation is kept; the cause chain is
  appended when present.
- All 289 baseline tests green; no existing test modified.

## Device check owed

- Open 《菊花笑典》 (Book/漫画/菊花笑典/): instead of the bare toast,
  a dialog 打开失败详情 appears — screenshot it. The full record is
  in Documents/MyReading/打开失败日志.txt (same folder as the .mrb
  bookmark files); send that file.
- BT西游第1季 / 西天取精/1: same expectation — each failure appends
  its own record to the same log.
- Books that open fine (image MOBI 封神榜， the BUKA sample, 蔡志忠
  comic EPUBs, PSD) behave exactly as in v1.0.16; nothing is logged
  for a successful open.
