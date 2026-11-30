# My Reading / 我的阅读 — BUILD REPORT v1.0.4

Built and verified 2026-11-29. UMD parser fix only — no UI, permission
or other-format changes.

## Deliverable

- Release: https://github.com/dannycom888/MyReading/releases/tag/v1.0.4
- APK: `MyReading-1.0.4.apk`, 12,101,230 bytes
- SHA-256: `55af462b093285ba67ff65ac3793e90a853b2d13094b47bc57b3eb9d2da83da0`
  (GitHub asset digest matches local exactly)
- Package: `com.dannycom888.myreading`, versionCode 5, versionName 1.0.4
  (aapt badging; label 我的阅读）
- Signing: shared keystore, cert SHA-256
  `1336ee0aefc229c3f0e6c025060ec0267825dbfc83f8799c3981dd74ea2befcc`
  — identical to v1.0.0–v1.0.3 (apksigner verified; installs as an update).
- **Permissions: none at all** (`aapt dump permissions` prints only the
  package line — same as all previous releases, no INTERNET).

## Tests

- `:app:testDebugUnitTest`: **50 tests run, 0 failures, 0 errors,
  0 skipped** (44 pre-existing + 6 new real-file regression tests).
- `:app:assembleRelease` + `lintVitalRelease`: BUILD SUCCESSFUL.

## The bug

On the user's phone, every real UMD book (e.g. 《鬼葬》 in the 恐怖
folder) failed to open with "这本书打开失败". Reproduced exactly with
a JVM regression test against the v1.0.3 parser: `UmdParser.parse()`
threw `IllegalArgumentException: not a UMD file (no #UMD magic)` on
both real files, and `extractCover()` returned null.

Root cause: the parser implemented a "#UMD"-magic layout that real
converters do not write. Two real files from the user's library —
《鬼葬》 (617,521 bytes) and 《三少爷的剑》 (274,658 bytes) — were
reverse-engineered byte by byte to establish the actual format.

## Real format divergences confirmed (both files)

1. **No "#UMD" magic.** The file starts with a 4-byte file id
   (`89 9B 9A DE` in both samples), then a stream of sections/chunks.
2. **Small sections** are `'#' + type + 00 00 + 1-byte TOTAL length`
   (5-byte header included) — not a u32 payload length. Header types:
   0x01 book type, 0x02 title, 0x03 author, 0x04 year, 0x05 month,
   0x06 day, 0x0B total inflated text bytes (u32). Sample 2 also has
   0x07 category （现代文学）, 0x08 publisher （太白文艺出版社）,
   0x09 vendor ("DIY_GENERATED").
3. **Title/author are plain UTF-16LE.** The XOR obfuscation reported
   for UMD header strings does not exist in either real file:
   鬼葬 / 猪首领大作家 and 三少爷的剑 / 古龙 decode directly.
4. **0x04 is the year string** ("2011" / "2007"), not a cover image.
   The cover lives in extended section **0x82** (a GIF89a in both
   samples: 176×208 and 146-wide).
5. **No 0x09 content block and no 0x06 chapter table.** Content is a
   chain of `'$'`-framed chunks: `'$' + u32 checksum + u32 span +
   zlib stream` of UTF-16LE text (32 KiB inflated per chunk; the last
   chunk is zero-padded — the 0x0B total gives the true length:
   1,156,340 and 509,196 bytes). Small sections (0x0A, 0xF1) may be
   interspersed between chunks.
6. **Chapters are declared by a section pair:** **0x83** = u32 offset
   table (inflated-text byte offsets, one per chapter) and **0x84** =
   title records (1-byte byte-length + UTF-16LE title), zipped
   together. The two files diverge in how much they declare:
   《鬼葬》 declares a single whole-book chapter （第 1 章）;
   《三少爷的剑》 declares the full 49-chapter table
   （前言 / 第一回　一剑穿心 / … / 制作者说）.
7. **Extended sections anchor on the '$' sync byte**, whose offset
   varies: 9 for 0x81/0x83/0x84, 10 for 0x82 (its id area carries an
   extra leading byte). The 4 id bytes before '$' repeat verbatim
   after it; a u32 V follows, counting from the '$', so
   payload length = V − 9. (An early version of the fix anchored on
   the section start and missed the cover by one byte; the '$'
   anchor is the invariant.)
8. **0x81** is a per-chunk checksum table (entries identical to the
   '$' chunk headers' checksum fields) — skipped. Index sections
   (e.g. 0x87 plus a page-offset table) trail the cover — ignored.

## What the parser does now

`UmdParser` is dual-format. Files starting with "#UMD" take the
classic path (unchanged, still covered by the synthetic-fixture
tests). Everything else takes the new sectioned walk:

- Small sections are skipped/read by their total length; extended
  sections are validated by the '$' anchor + repeated id and skipped
  by V; unknown sections stop or are skipped safely, never crash.
- Content chunks are inflated with the v1.0.2 hardening intact
  (16 MiB per-chunk / 128 MiB total caps, `Throwable`-safe cover path,
  controlled `Exception` on junk — see ParserHardeningTest). A corrupt
  chunk is resynchronised via its span field when it points at a
  plausible next item.
- Inflated bytes are truncated to the 0x0B total (removing the last
  chunk's zero padding), decoded as UTF-16LE, and cleaned as before
  (U+2029/U+2028 → newline, NULs dropped, trimmed). Declared chapter
  offsets are mapped through the cleaning with an index map, so they
  stay exact.
- Chapters: the declared 0x83+0x84 pairs are used when the file
  declares ≥ 2; otherwise in-text headings via ChapterSplitter
  (mirroring the TXT path). Comic books (type 2) are still rejected
  with `ComicUmdException` in both layouts.
- Cover: from the 0x82 section, delimited by the image's own format
  (GIF block walk / PNG IEND). Cross-check: in both samples the
  trimmed GIF length equals V − 9 exactly (4,680 and 15,961 bytes).

## Regression results (real files, from UmdRealFileTest)

| File | Title | Author | Cleaned text | Chapters | Cover |
|---|---|---|---|---|---|
| 《鬼葬》 (guizang.umd) | 鬼葬 | 猪首领大作家 | **578,161 chars** | 33 (declared: 1 — 第 1 章； in-text headings used: 前言， 第一章：杨州：鼻涕虫 … 第七十二章：木发夹） | GIF89a, 4,680 B |
| 《三少爷的剑》 (sanjian.umd) | 三少爷的剑 | 古龙 | **254,594 chars** | 49 (declared table used as-is: 前言 … 制作者说） | GIF89a, 15,961 B |

Both fixtures live in `app/src/test/resources/umd/` and are exercised
on every test run, together with the declared-title seam
(`UmdParser.declaredChapterTitles`: ["第 1 章"] and the 49 titles).

## Remaining caveats

- Only these two real UMDs were available to test against; they agree
  on one grammar, and the parser degrades gracefully (placeholder /
  controlled failure) on anything it cannot walk. If another of the
  user's UMDs still fails, its file will pin down the variant.
- Trailing index sections after the cover (page-offset tables etc.)
  are intentionally not interpreted; they carry no reading content.
