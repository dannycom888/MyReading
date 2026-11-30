#!/usr/bin/env python3
"""Aged-paper texture for the default reading theme (淡黄旧书).

Procedurally generated — no external/stock image. Same recipe family as
the approved icon page texture in icon/make_icon_v19.py (final version):

- base RGB (241,230,190) — v2: centre pulled down toward the edge
  tone so the page reads as one even colour (no bright spotlight in
  the middle; user-approved 2026-11-29)
- very soft, slightly deeper warm edges toward (233,216,168)
  (smoothstep over the normalised distance to the frame edge,
  falloff divisor 0.9)
- very subtle multi-scale blurred-noise mottling
  (x0.972-1.02, x0.986-1.012, x0.992-1.008 — about +/-2%)

Output: 1080x1920 RGB PNG at
app/src/main/res/drawable-nodpi/paper_beige.png
(light, low contrast — black body text stays perfectly readable).
"""
from pathlib import Path

import numpy as np
from PIL import Image
from scipy import ndimage

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "app/src/main/res/drawable-nodpi/paper_beige.png"
W, H = 1080, 1920

rng = np.random.default_rng(7)


def blur_noise(scale, lo, hi):
    n = rng.random((scale, scale)).astype(np.float32)
    n = (
        np.asarray(
            Image.fromarray((n * 255).astype(np.uint8)).resize(
                (W, H), Image.BICUBIC
            ),
            dtype=np.float32,
        )
        / 255.0
    )
    n = ndimage.gaussian_filter(n, sigma=max(W, H) / scale / 3)
    n = (n - n.min()) / (n.max() - n.min() + 1e-6)
    return lo + (hi - lo) * n


yy, xx = np.mgrid[0:H, 0:W]
u = xx / max(1, W - 1)
v = yy / max(1, H - 1)
dedge = np.minimum(np.minimum(u, 1 - u), np.minimum(v, 1 - v)) * 2
edge = np.clip(dedge / 0.9, 0, 1)
edge = edge * edge * (3 - 2 * edge)

base_col = np.array([241, 230, 190], dtype=np.float32)
stain_col = np.array([233, 216, 168], dtype=np.float32)
tex = np.zeros((H, W, 3), dtype=np.float32)
for c in range(3):
    tex[:, :, c] = stain_col[c] + (base_col[c] - stain_col[c]) * edge

mottle = (
    blur_noise(7, 0.972, 1.02)
    * blur_noise(24, 0.986, 1.012)
    * blur_noise(90, 0.992, 1.008)
)
tex *= mottle[:, :, None]
tex = np.clip(tex, 0, 255)

lum = tex.mean(axis=2)
print(
    "luminance min/mean/max: %.1f / %.1f / %.1f (range %.1f%%)"
    % (lum.min(), lum.mean(), lum.max(), 100.0 * (lum.max() - lum.min()) / lum.mean())
)
Image.fromarray(tex.astype(np.uint8)).save(OUT)
print("wrote", OUT)
