# My Reading v1.0.19 — Build Report

**Release:** https://github.com/dannycom888/MyReading/releases/tag/v1.0.19
**APK:** MyReading-1.0.19.apk — 12,331,611 B, SHA-256 `85a3193a9e3b9979852f164c9d9707b60e207290fcd8069c44deebfa81a4715d` (local == GitHub asset digest)
**Package/version:** com.dannycom888.myreading, versionCode 20 / versionName 1.0.19
**Signature:** shared keystore, cert SHA-256 `1336ee0aefc229c3f0e6c025060ec0267825dbfc83f8799c3981dd74ea2befcc`
**Permissions:** INTERNET only
**Tests:** 297 green, 0 failures / 0 errors / 0 skipped (295 baseline + 2 new)

## One cosmetic fix, user-approved

Follow-up to the Longest Ride diagnosis (perf/LONGEST_RIDE_DIAGNOSIS.md):
an EPUB spine document the NCX does not title fell back to a generated
第N章 name even when the document carries a perfectly good title of its
own. The user's DocBook-generated contents page (bk01-toc.html) showed
as "第5章" although the page itself is headed "Table of Contents".

## The fallback chain (EpubParser.defaultChapterName)

For a spine document with no NCX title, the name now resolves in this
order — step 1 is the pre-v1.0.19 rule, kept first so every chapter it
names keeps its name:

1. The flattened text's first line, when it is a recognised chapter
   heading (第X章 / Chapter N / …) — unchanged legacy rule.
2. The document's own in-body title, in document order: the text of
   h1–h3 heading elements and of paragraphs whose entire content is
   one <strong>/<b> run (the bold lead-in spelling of a structural
   title — DocBook XSL renders a contents page's header exactly that
   way: `<p><strong>Table of Contents</strong></p>`).
3. The document's HTML <title>, when usable.
4. 第N章.

Steps 2–3 reject blank candidates, candidates over 40 chars, and any
candidate that merely repeats the book title (whitespace- and
case-insensitively): a title page's <h1>/<title> usually repeats the
book title, and naming a chapter after the book says nothing.

For bk01-toc.html the chain walks: first line "The Longest Ride" is
not a recognised heading → h1 "The Longest Ride" repeats the book
title, rejected → bold lead-in "Table of Contents" wins.

Only chapters that previously fell back to 第N章 can change name;
NCX-titled chapters are never touched (the chain runs only on an NCX
miss), and no text, chapter boundary, or image classification changes.

## Before/after chapter-name diff (mechanical, app's own parser)

**The Longest Ride** (fixture: samples/longest-ride.epub) — exactly
one name changes; 42 chapters / 702,931 chars identical:

- [4] 第5章 → **Table of Contents**

**The Da Vinci Code** — zero changes: 107 chapters / 891,797 chars,
all 107 names byte-identical (its untitled title page repeats the
book title in both <title> and body, so the chain still lands on 第1章,
as before).

**Museum EPUB** — counts identical (137 chapters / 276,060 chars);
15 chapters that were 第N章 fallbacks now carry their own documents'
part/section titles, e.g. [0] 第1章 → Cover, [3] 第4章 → 小顾聊绘画•
文艺复兴， [51] 第52章 → 被误诊的艺术史， [59] 第60章 → 花、花环 从象征
迎接春日来临的芙洛拉到嗅觉、人生虚幻， [123] 第124章 → 镜子 与欲望&蛇、
虚幻&真实相关的符号. One fallback ([22] 第23章） has no usable title in
its document and keeps its generated name.

## Tests

New `EpubDocTitleFallbackTest` (2 tests, both executed — 0 skipped):

- Real file: Longest Ride parses to 42 chapters / 702,931 chars,
  chapters[4] == "Table of Contents", the full 42-name list equals
  the pinned baseline, and parseBook still classifies it Text.
- Synthetic no-NCX EPUB exercising each chain step: bold lead-in
  wins over a book-title <h1>/<title>; a doc-own <title> is used
  when the body has none; a document with nothing usable stays
  第N章； a plain <h2> names its document.
