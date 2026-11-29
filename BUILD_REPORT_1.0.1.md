# My Reading / 我的阅读 — BUILD REPORT v1.0.1

Built and verified 2026-11-29. Icon + reading-background update only,
plus the added soft-paper-white tweak. No other behaviour or UI changes.

## Deliverable

- Release: https://github.com/dannycom888/MyReading/releases/tag/v1.0.1
- APK: `MyReading-1.0.1.apk`, 12,138,414 bytes
- SHA-256: `75d1165fff1d4a72b2709d9d48ea60a422d1b0ba5de4f9aa9b068d589bfc0107`
  (GitHub asset digest matches local exactly)
- Package: `com.dannycom888.myreading`, versionCode 2, versionName 1.0.1
  (aapt badging; label 我的阅读）
- Signing: shared keystore, cert SHA-256
  `1336ee0aefc229c3f0e6c025060ec0267825dbfc83f8799c3981dd74ea2befcc`
  — identical to v1.0.0 / MyNotepad / MyPictures (apksigner verified
  against both APKs).
- **Permissions: none at all** (`aapt dump permissions` prints only the
  package line — same as v1.0.0, no INTERNET).

## Tests

- `:app:testDebugUnitTest`: **34 tests run, 0 failures, 0 errors,
  0 skipped** (same suite as v1.0.0).
- `:app:assembleRelease` + `lintVitalRelease`: BUILD SUCCESSFUL.

## Change 1 — launcher icon (user-approved v19 master)

- Master: `icon/myreading-icon-v19-1024.png` (1024×1024 RGBA,
  full-bleed rounded square, transparent corners) — the wood-grain
  iBooks-style book taken from the user's own reference image, rainbow
  grid M in the middle, three page layers per side (teal / blue /
  purple), main page in the light aged-paper texture.
- Packaging script: `tools/make_icon_1_0_1.py`, same resource layout
  as the v1.0.0 pipeline (`tools/make_icon.py`):
  - Legacy `mipmap-{mdpi..xxxhdpi}/ic_launcher.png` (48–192 px):
    master resized as-is — rounded corners already baked into the
    master, no extra padding or shrink.
  - `ic_launcher_round.png`: same resize + the inscribed-circle alpha
    mask v1.0.0 applied.
  - Adaptive icon (`mipmap-anydpi-v26/ic_launcher.xml` unchanged):
    foreground = master at full canvas size (108–432 px per density),
    background = solid wood tone sampled from the master's own opaque
    border band, RGB (181,121,57), so launcher mask overshoot blends
    with the artwork.
- Verified inside the APK: AGP shortens resource paths, so entries
  were matched by size + pixels — all 20 icon PNGs in the APK are
  pixel-identical to the generated resources (round icons identical
  on every visible pixel and in alpha; aapt only zeroes RGB under
  fully transparent pixels).

## Change 2 — default theme「淡黄旧书」aged-paper texture

- Generator: `tools/make_paper_texture.py` — fully procedural, no
  external/stock image (the user's reference screenshot carries a
  watermark and was NOT used). Same recipe family as the approved
  icon page texture in `icon/make_icon_v19.py` (final version):
  base RGB (250,243,218); soft warm edges toward (233,216,168) via a
  smoothstep over normalised distance to the frame edge; multi-scale
  blurred-noise mottling ×(0.972–1.02)·(0.986–1.012)·(0.992–1.008)
  (≈ ±2%), seed 7.
- Output: 1080×1920 RGB PNG, 327,767 bytes, bundled at
  `app/src/main/res/drawable-nodpi/paper_beige.png`. Measured
  luminance: mean ≈ 218/255, interior ≈ base colour, deepest only in
  the extreme corners (≈ 197) — light and low-contrast, black text
  (#3B2F2F) stays perfectly readable.
- Application: `ReaderActivity.paperBitmap()` now decodes
  `R.drawable.paper_beige` (cached as before) instead of drawing the
  old runtime 256×256 flat #F6F0DB speckle tile; it is applied at the
  same single place as v1.0.0 — as the page background only when the
  selected theme is the default `beige`. Other themes untouched;
  status-bar colour for the theme unchanged.

## Change 3 —「白色」theme softened (added instruction)

- `ReaderActivity.themeColors()`: the `white` theme background is
  now soft paper white **#FAF6EC** instead of pure white #FFFFFF
  (pure white was too glaring). Text colour unchanged (#222222).
  Green / night themes untouched; PDF reader unaffected (it never
  applied themes).

## Source

- Commit `91d5f92` "My Reading v1.0.1" on master (25 files: version
  bump, ReaderActivity, 20 icon PNGs, paper_beige.png, 2 tool
  scripts). The `icon/` working folder remains untracked, as in
  v1.0.0.
