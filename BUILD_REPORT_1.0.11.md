# My Reading v1.0.11 — Build Report

The shelf redesign, iterated as picture samples with the user over
one evening (seven rounds) and shipped only after his final
"好，就这样。" Feature 1 (flat backpack + ReflectionMath + version
bump) was already implemented uncommitted in the tree from the
first build round and held; this release builds on it, updates the
bag to the final 3D sample, and adds the book treatment and the
wood-texture wall.

- Release: https://github.com/dannycom888/MyReading/releases/tag/v1.0.11
- APK: MyReading-1.0.11.apk, **12,283,466 bytes**
- SHA-256: `5feadbc3ea72872a3efeeb2469052340b76f156ec2b410458b88d129e1deea65`
  (GitHub asset digest verified identical after upload)
- versionCode **12** / versionName **1.0.11**, package
  com.dannycom888.myreading; signing certificate SHA-256
  `1336ee0aefc229c3f0e6c025060ec0267825dbfc83f8799c3981dd74ea2befcc`
  (shared keystore, unchanged)
- Permissions: **INTERNET only** (unchanged)
- Tests: **233 unit tests, 0 failures / 0 errors / 0 skipped**
  (225 at the held feature-1 checkpoint → ReflectionMathTest
  rewritten/expanded 7 → 15: bag fade re-pinned to the stronger
  curve, book height/alpha and the reflection shear pinned)
- assembleRelease + lintVitalRelease green
- Git: feature commit `139f4c2` on master (this report follows as
  its own commit, same as previous releases)
- **Visual verdict still owed:** the art is verified by
  compilation, the math tests, and the approved samples — the
  user's on-device check of the real shelf is the verdict, as
  usual. Nothing here was device-tested by the builder.

## Feature 1 — Root folders: 3D school bags

Approved sample: design/backpack-sample-3.png
(generator: design/make_backpack_sample3.py). `ShelfArt.bagBitmap`
keeps the held flat bag's front face exactly (body #F2A93B, flap
#E8922C, straps #7A4A21 with #FFCD5C buckles, pocket #F7B754,
stitch + zipper lines, soft right shade clipped to the body) and
adds the 3D treatment in front of it: the whole silhouette copied
up-right (offset +7.5% of width, −4.5%) in the dark shade
(176,102,28), plus the handle outline doubled in (120,70,26) —
the front face covers the copy except a rim on the top and right,
which reads as the bag's thickness. The reflection below is the
held implementation (front-face region flipped, squashed to 42%
of its height) with the STRONGER fade the user asked for: alpha
135·(1−t)^1.4 instead of 89 (`ReflectionMath.TOP_ALPHA` 89 → 135;
midpoint 34 → 51, re-pinned in tests). Folder name + "N 本书"
labels sit below the reflection, unchanged. The in-folder folder
header rows keep the old small folder icon — they are not root
tiles (unchanged from the held round).

## Feature 2 — In-folder books: 3D books with slanted reflections

Approved sample: design/book-reflection-sample-10.png
(generator: design/make_book_sample10.py).

- **Rendering:** `ShelfArt.bookBitmap(cover)` composites any
  cover — real or drawn placeholder, both go through the same
  path — into a standing 3D book: front face = the cover clipped
  to rounded corners (radius 21/288 of the width), page block on
  the top and right in cream (238,228,198) with (214,202,168)
  page-line stripes (offset up-right: depth 16% of the width,
  rise 55% of the depth), a thin cover-wrap shadow along the
  right face's left edge, a spine-shading strip (black, alpha 42)
  on the cover's left edge with a top highlight line, and the
  WHOLE silhouette's corners rounded afterwards (radius 19/334
  of the layer width, DST_IN mask) — page-block corners included,
  the round the user had to ask for twice in samples. A soft base
  shadow sits under the book, drawn first as in the sample.
- **Reflection:** from the rendered 3D bitmap — bottom 55% slice
  flipped, squashed to 124/402 of the front height, faded
  170·(1−t)^1.2 (5-stop DST_IN gradient driven by
  `ReflectionMath.bookAlphaAt`), and SLANTED: rows shift right
  progressively (`ReflectionMath.shearShift`, the sample's
  truncating int(k·i/h)), total 34/288 of the front width, top
  row unshifted. All of the reflection math is pure and
  unit-tested.
- **Layout:** the shelf row strip grows (176 → 200dp tall, book
  box 104×156 → 126×192dp FIT_CENTER, bottom-anchored so all
  reflections in a row end on one line) — books render ~20%
  bigger than v1.0.10's flat covers, still 3 across. A 10dp gap
  spacer (≈26/402 of the displayed book height, the sample's
  proportion) sits between the strip and the board: the
  reflection hangs in the open space under the book and ENDS
  BEFORE the board — it never touches or overlaps it.
- **Caching:** `Covers.loadShelfBook` returns the composite,
  disk-cached in cacheDir/covers under the suffixed keys "bk3d1"
  / "bk3d1tpl" with the same identity (uri | lastModified | size)
  and invalidation rules as the flat covers. The token follows
  the placeholder cache's lineage trick (ph1/ph1tpl): it is
  chosen by the book's current template state, so a book that
  joins a template group can never be served its old real-cover
  composite — it rebuilds from the placeholder loadCover then
  returns. The shelf loader in MainActivity uses its own
  memory-cache key (uri + "|3d") so flat and 3D renderings never
  serve each other, and the cover-pass eviction now clears both
  keys. The root grid and search keep the flat covers.

## Feature 3 — The user's wood texture as the shelf wall

The background of BOTH shelf screens (root grid and in-folder
shelf list) is now the user's own wood texture — the webp he sent,
converted to design/wood-texture-user.png (343×343) and bundled
as `assets/wood_texture.png` (verified present in the APK,
133,053 bytes). `ShelfArt.wallBitmap(context)` decodes it once
and scales the tile to ≈ half the screen width; both backgrounds
wrap it in a BitmapDrawable with MIRROR tiling on both axes —
alternate tiles flipped, exactly the samples' tiling — so the
grain runs continuously with no hard seams. This replaces the
procedural wood wall (and the root grid's separate plank bitmap,
now deleted) on shelf screens ONLY: the reader's paper textures
are untouched. Shelf boards remain the drawn boardBitmap, sitting
over the wall as before.

## Known limits

- The mirrored tiling makes the texture's flame figure repeat
  symmetrically; the user saw exactly this in the approved
  samples and accepted it.
- Composite cache files are ~2× the flat covers' size; the
  existing cache-invalidation rules apply unchanged, and stale
  composites orphan the same way stale flat covers do.
- Bag/book art is code-drawn to the samples' proportions; pixel
  identity with the PIL samples is not claimed — the device check
  is the verdict.
