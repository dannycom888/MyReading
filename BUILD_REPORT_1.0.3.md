# My Reading / 我的阅读 — BUILD REPORT v1.0.3

Built and verified 2026-11-29. Launcher-icon fix only — no code,
permission or UI changes.

## Deliverable

- Release: https://github.com/dannycom888/MyReading/releases/tag/v1.0.3
- APK: `MyReading-1.0.3.apk`, 12,097,645 bytes
- SHA-256: `f24756210b742b9f045f49829ad66cd2874214738165249b5e7c9c7976bd6f01`
  (GitHub asset digest matches local exactly)
- Package: `com.dannycom888.myreading`, versionCode 4, versionName 1.0.3
  (aapt badging; label 我的阅读）
- Signing: shared keystore, cert SHA-256
  `1336ee0aefc229c3f0e6c025060ec0267825dbfc83f8799c3981dd74ea2befcc`
  — identical to v1.0.0 / v1.0.1 / v1.0.2 (apksigner verified; installs
  as an update).
- **Permissions: none at all** (`aapt dump permissions` prints only the
  package line — same as all previous releases, no INTERNET).

## Tests

- `:app:testDebugUnitTest`: **44 tests run, 0 failures, 0 errors,
  0 skipped** (same suite as v1.0.2 — no code changed).
- `:app:assembleRelease` + `lintVitalRelease`: BUILD SUCCESSFUL.
- APK entry diff vs v1.0.2: only `AndroidManifest.xml` (version bump),
  signing metadata, and the 10 adaptive-icon PNGs changed;
  `classes.dex` is byte-identical — no code changed.

## The bug

User's Samsung launcher screenshot: the app icon was zoomed/cropped —
the book's left/right dark cover bars, the blue/purple outer page
edges and the bottom tip were cut off by the launcher mask. Cause
(v1.0.1 packaging): the adaptive-icon foreground was the approved
master at **full canvas size**. Android adaptive icons only guarantee
the centre 72dp of the 108dp canvas (the safe-zone circle); every
masked launcher crops whatever falls outside its shape.

## The fix (tools/make_icon_1_0_3.py)

Only the adaptive layers (`drawable-*/ic_launcher_foreground.png` and
`ic_launcher_background.png`, all 5 densities) were regenerated. The
approved artwork itself is pixel-unchanged (no redraw, no recolour),
and the legacy mipmaps (incl. the `_round` variants) are untouched —
the `mipmap-anydpi-v26` XML already routes both `ic_launcher` and
`ic_launcher_round` to these same layers, so the round icon is fixed
by the same change.

- **Foreground**: master scaled to **66%** of the canvas, centred, on
  transparency. Measured on the master, the book's farthest structural
  point (bottom frame corners) sits ~0.487 of the half-canvas from
  centre; at 66% it lands at ~0.321 < 1/3 (safe-circle radius), so the
  whole book — both cover bars, blue/purple page edges, bottom tip
  and the M — stays inside the safe zone and therefore inside every
  compliant mask.
- **Background**: no longer a flat colour. A full-canvas wood texture
  generated from the master's own wood (`icon/icon-base-v15.png`):
  the pure-wood band above the book (rows 170–255; rows above carry
  blown-white glare from the source screenshot) stretched vertically
  to full height, keeping the vertical grain, with a gentle vertical
  light falloff (×1.07 top → ×0.93 bottom) like the original wood.
  Any ring a mask reveals around the scaled artwork reads as the same
  wood matting.

## Mask-simulation verification

`tools/make_icon_1_0_3.py` also renders
`icon/icon-mask-preview-1.0.3.png`: the composited adaptive icon
(background + foreground) under five simulations — circle (72dp safe
zone), squircle, rounded square, teardrop, and a Samsung-style extra
centre-crop (83%) + squircle. Eyeball check of the sheet: in **every**
tile the complete book is inside the mask — both dark cover bars,
blue/purple outer pages, bottom tip and M all visible, surrounded by
wood. The packaged APK's 10 adaptive PNGs were additionally
pixel-matched against the generated resources (all match; AAPT
re-encodes bytes, so comparison was done on decoded pixels).
