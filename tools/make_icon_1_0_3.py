#!/usr/bin/env python3
"""My Reading v1.0.3 adaptive-icon fix (launcher cropping).

v1.0.1 packaged the approved master (icon/myreading-icon-v19-1024.png)
as the adaptive foreground at FULL canvas size. Android only guarantees
the centre 72dp of the 108dp adaptive canvas (the "safe zone" circle);
masked launchers crop everything outside their shape, so the book's
cover bars, outer page edges and bottom tip were cut off (user's
Samsung screenshot).

v1.0.3 changes only the adaptive layers; the approved artwork itself
and the legacy mipmaps are untouched:

- foreground: the master scaled to 66% of the canvas, centred, on
  transparency. The book's farthest structural point sits ~0.487 of
  the half-canvas from centre, so at 66% it lands at ~0.321 < 1/3 —
  the whole book + M stays inside the safe-zone circle and therefore
  inside every compliant mask (circle, squircle, rounded square,
  teardrop).
- background: a full-canvas wood texture built from the master's own
  wood (icon/icon-base-v15.png): the pure-wood band above the book is
  stretched vertically to full height, keeping the vertical grain and
  the top gloss gradient. Any ring the mask reveals around the scaled
  artwork reads as the same wood, not a flat colour block.

Also renders a mask-simulation preview sheet to
icon/icon-mask-preview-1.0.3.png for visual verification.
"""
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parent.parent
RES = ROOT / "app/src/main/res"
MASTER = ROOT / "icon/myreading-icon-v19-1024.png"
BASE = ROOT / "icon/icon-base-v15.png"
PREVIEW = ROOT / "icon/icon-mask-preview-1.0.3.png"

SCALE = 0.66  # fraction of the 108dp canvas the artwork occupies
S = 1024

master = Image.open(MASTER).convert("RGBA")
assert master.size == (S, S), master.size
base = Image.open(BASE).convert("RGB")
assert base.size == (S, S), base.size

# ---------- background: wood texture from the master's own wood ----------
# Pure-wood band above the book: rows 170..255 (rows above ~168 carry
# blown-white glare from the original screenshot; the book's pages
# start at ~260). Sanity: no near-white page/glare pixels in the band.
band = base.crop((0, 170, S, 255))
ba = np.asarray(band).astype(np.float32) / 255.0
mx, mn = ba.max(axis=2), ba.min(axis=2)
near_white = (mx > 0.93) & ((mx - mn) < 0.2)
assert near_white.mean() < 0.001, "band contains non-wood pixels"
wood_f = np.asarray(band.resize((S, S), Image.BICUBIC)).astype(np.float32)
# Gentle vertical light falloff like the master's own wood (lighter at
# the top, deeper at the bottom) so the ring blends with the artwork.
grad = np.linspace(1.07, 0.93, S, dtype=np.float32)[:, None, None]
wood = Image.fromarray(np.clip(wood_f * grad, 0, 255).astype(np.uint8)).convert("RGBA")

# ---------- foreground: master at 66%, centred ----------
art = round(S * SCALE)
fg = Image.new("RGBA", (S, S), (0, 0, 0, 0))
fg.alpha_composite(master.resize((art, art), Image.LANCZOS), ((S - art) // 2, (S - art) // 2))

# ---------- write per-density adaptive layers ----------
DENS = {"mdpi": 108, "hdpi": 162, "xhdpi": 216, "xxhdpi": 324, "xxxhdpi": 432}
for name, px in DENS.items():
    wood.resize((px, px), Image.LANCZOS).save(RES / f"drawable-{name}" / "ic_launcher_background.png")
    fg.resize((px, px), Image.LANCZOS).save(RES / f"drawable-{name}" / "ic_launcher_foreground.png")
print("v1.0.3 adaptive layers written (artwork scale", SCALE, ")")

# ---------- mask-simulation preview ----------
comp = wood.copy()
comp.alpha_composite(fg)

yy, xx = np.mgrid[0:S, 0:S].astype(np.float32)
cx = cy = (S - 1) / 2.0
dx, dy = xx - cx, yy - cy


def circle_mask():
    r = S * 72 / 108 / 2.0  # safe zone: 72dp diameter on the 108dp canvas
    return ((dx * dx + dy * dy) <= r * r).astype(np.uint8) * 255


def squircle_mask(span_frac=0.92, n=4.5):
    r = S * span_frac / 2.0
    v = (np.abs(dx) / r) ** n + (np.abs(dy) / r) ** n
    return (v <= 1.0).astype(np.uint8) * 255


def rounded_box_mask(span_frac, radii_frac):
    """radii_frac = (tl, tr, br, bl) corner radii as fraction of span."""
    half = S * span_frac / 2.0
    span = S * span_frac
    r = np.empty_like(dx)
    tl, tr, br, bl = [f * span for f in radii_frac]
    r[(dx < 0) & (dy < 0)] = tl
    r[(dx >= 0) & (dy < 0)] = tr
    r[(dx >= 0) & (dy >= 0)] = br
    r[(dx < 0) & (dy >= 0)] = bl
    qx = np.abs(dx) - (half - r)
    qy = np.abs(dy) - (half - r)
    d = np.hypot(np.maximum(qx, 0), np.maximum(qy, 0)) + np.minimum(np.maximum(qx, qy), 0) - r
    return (d <= 0).astype(np.uint8) * 255


def apply_mask(img, mask_arr):
    out = img.copy()
    out.putalpha(Image.fromarray(mask_arr, "L"))
    ys, xs = np.where(mask_arr > 0)
    return out.crop((xs.min(), ys.min(), xs.max() + 1, ys.max() + 1))


TILE = 330
GAP = 18
LABEL_H = 34
backdrop = (32, 32, 34, 255)

tiles = [
    ("Circle (safe zone)", circle_mask()),
    ("Squircle", squircle_mask()),
    ("Rounded square", rounded_box_mask(0.92, (0.28, 0.28, 0.28, 0.28))),
    ("Teardrop", rounded_box_mask(0.92, (0.28, 0.28, 0.04, 0.28))),
]
# Samsung-style: launcher additionally centre-crops the canvas to ~83%
# before applying its squircle — simulate by cropping comp first.
crop = int(S * 0.83)
off = (S - crop) // 2
comp_s = comp.crop((off, off, off + crop, off + crop)).resize((S, S), Image.LANCZOS)
yy2, xx2 = np.mgrid[0:S, 0:S].astype(np.float32)
dx2, dy2 = xx2 - cx, yy2 - cy
r2 = S * 0.92 / 2.0
sq = ((np.abs(dx2) / r2) ** 4.5 + (np.abs(dy2) / r2) ** 4.5) <= 1.0
tiles.append(("Samsung crop+squircle", sq.astype(np.uint8) * 255))

sheet = Image.new("RGBA", (GAP + len(tiles) * (TILE + GAP), TILE + LABEL_H + 2 * GAP), backdrop)
draw = ImageDraw.Draw(sheet)
try:
    font = ImageFont.truetype("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", 20)
except Exception:
    font = ImageFont.load_default()

for i, (label, m) in enumerate(tiles):
    src = comp_s if label.startswith("Samsung") else comp
    icon = apply_mask(src, m)
    icon.thumbnail((TILE, TILE), Image.LANCZOS)
    tile_bg = Image.new("RGBA", (TILE, TILE), backdrop)
    tile_bg.alpha_composite(icon, ((TILE - icon.width) // 2, (TILE - icon.height) // 2))
    x = GAP + i * (TILE + GAP)
    sheet.alpha_composite(tile_bg, (x, GAP))
    tw = draw.textlength(label, font=font)
    draw.text((x + (TILE - tw) / 2, GAP + TILE + 8), label, fill=(235, 235, 235, 255), font=font)

sheet.convert("RGB").save(PREVIEW)
print("preview sheet written:", PREVIEW)
