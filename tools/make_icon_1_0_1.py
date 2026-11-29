#!/usr/bin/env python3
"""My Reading v1.0.1 launcher icon packaging.

Takes the user-approved final master
    icon/myreading-icon-v19-1024.png
(1024x1024 RGBA, full-bleed rounded square, transparent corners) and
writes the same resource set the v1.0.0 pipeline (tools/make_icon.py)
produced:

- legacy mipmaps: master resized as-is (rounded corners already baked
  in); the _round variant gets the same inscribed-circle alpha mask
  v1.0.0 applied.
- adaptive icon (mipmap-anydpi-v26 XML unchanged): the master is the
  foreground layer at full canvas size — no extra padding or shrink —
  over a solid background sampled from the master's own wood edge tone,
  so any launcher mask overshoot blends with the artwork.
"""
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parent.parent
RES = ROOT / "app/src/main/res"
MASTER = ROOT / "icon/myreading-icon-v19-1024.png"

master = Image.open(MASTER).convert("RGBA")
assert master.size == (1024, 1024), master.size

# Solid adaptive background: mean colour of the master's opaque pixels
# in the outer 56px border band (all wood there).
arr = np.asarray(master).astype(np.float32)
alpha = arr[:, :, 3] > 128
band = np.zeros(alpha.shape, bool)
band[:56, :] = band[-56:, :] = True
band[:, :56] = band[:, -56:] = True
wood = arr[:, :, :3][alpha & band]
bg_color = tuple(int(round(c)) for c in wood.mean(axis=0))
print("adaptive background colour:", bg_color)

# ---------- adaptive layers ----------
DENS = {"mdpi": 108, "hdpi": 162, "xhdpi": 216, "xxhdpi": 324, "xxxhdpi": 432}
for name, px in DENS.items():
    Image.new("RGBA", (px, px), bg_color + (255,)).save(
        RES / f"drawable-{name}" / "ic_launcher_background.png"
    )
    master.resize((px, px), Image.LANCZOS).save(
        RES / f"drawable-{name}" / "ic_launcher_foreground.png"
    )

# ---------- legacy mipmaps ----------
LEG = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
for name, px in LEG.items():
    icon = master.resize((px, px), Image.LANCZOS)
    icon.save(RES / f"mipmap-{name}" / "ic_launcher.png")
    circ_mask = Image.new("L", (px, px), 0)
    ImageDraw.Draw(circ_mask).ellipse([0, 0, px - 1, px - 1], fill=255)
    rnd = icon.copy()
    rnd.putalpha(circ_mask)
    rnd.save(RES / f"mipmap-{name}" / "ic_launcher_round.png")

print("v1.0.1 icon assets written")
