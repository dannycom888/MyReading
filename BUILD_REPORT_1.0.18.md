# My Reading v1.0.18 — Build Report

**Release:** https://github.com/dannycom888/MyReading/releases/tag/v1.0.18
**APK:** MyReading-1.0.18.apk — 12,330,439 B, SHA-256 `b5ee30f1b6341f49bd4a8299c0b014e00241fbbd51205506bf4600e2e71af337` (local == GitHub asset digest)
**Package/version:** com.dannycom888.myreading, versionCode 19 / versionName 1.0.18
**Signature:** shared keystore, cert SHA-256 `1336ee0aefc229c3f0e6c025060ec0267825dbfc83f8799c3981dd74ea2befcc`
**Permissions:** INTERNET only
**Tests:** 295 green, 0 failures (same 295 baseline as v1.0.17; no new tests — see "Why no JVM test" below)

## One fix, proven by the v1.0.17 device log

v1.0.17's diagnostics did their job. The log the user sent back from
his phone (for 西天取精/1 and 《菊花笑典》) shows the folder-book open
walking every stage successfully — entry found, page-table cache hit
with 158 / 513 children, provider page count correct — and then
failing at stage `decode` after reading exactly **1024 bytes**: the
bounds pass only. The second (sampled decode) pass never ran.

Root cause, in `ui/ImageReaderActivity.kt`, `decodeSampledStream`
(used ONLY by `FolderProvider`): the bounds pass ran
`BitmapFactory.decodeStream` with `inJustDecodeBounds=true` and the
code then treated the result as a probe —

```kotlin
val probed = try {
    open()?.use { BitmapFactory.decodeStream(it, null, bounds) }
} catch (t: Throwable) {
    null
}
if (probed == null || bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
```

With `inJustDecodeBounds=true`, `decodeStream` returns null **by
design** on success; only the `Options` out* fields are set. So
`probed` was null on every call and the function had never returned a
bitmap: every folder page was "undecodable"
(`IllegalStateException: undecodable page image`). This also
retroactively explains the v1.0.13–1.0.16 saga: even where an earlier
version's enumeration worked, this decode bug (introduced with the
stream decode in v1.0.15) sat behind it, and before v1.0.15 the
enumeration failures masked the decode path entirely.

## The fix

`decodeSampledStream` now judges the bounds pass solely by
`bounds.outWidth / outHeight > 0` — the `probed == null` condition is
gone. The try/catch still returns null on an exception (and a stream
that fails to open leaves the dims at -1, so it still fails cleanly),
and the second-pass sampled decode is unchanged. A comment at the fix
site records the API contract and the 1024-byte log evidence so this
cannot be "simplified" back.

## Audit for the same pattern

Every `inJustDecodeBounds` use in the codebase was re-checked:

- `ImageReaderActivity.decodeSampled` (byte-array sibling) — checks
  only the dims. Correct; this is why MOBI/BUKA/EPUB/PSD image books
  were never affected.
- `Covers.decodeCompositeCapped`, `Covers.decodeFileCapped`,
  `Covers.decodeBytesCapped` — all check only the dims. Correct.
- `decodeSampledStream` was the **only** place that treated a
  justDecodeBounds decode's return value as success/failure.

## Why no JVM test

`BitmapFactory` is an Android framework class; its
`inJustDecodeBounds` return-value contract cannot be exercised by the
JVM unit tests (the framework stubs do not decode). The proof chain
for this fix is instead:

1. the Android API contract (bounds-only decode returns null, dims
   in `Options`),
2. the v1.0.17 device log from the user's phone (failure at `decode`
   after exactly 1024 bytes = the bounds pass, second pass never
   reached),
3. code reading (the sibling functions that check dims only are the
   ones that work on device).

The v1.0.17 diagnostics (open-failure log + dialog) stay in place, so
if anything else in the open path fails on device it will again
report its stage and exception instead of the bare toast.

## Device check owed

《菊花笑典》 / BT西游 / 西天取精/1: folder books should now open and
show page 1 (a01.jpg), with the cover on the shelf becoming the first
page image. If any still fails, the 打开失败详情 dialog + log will
name the new stage.
