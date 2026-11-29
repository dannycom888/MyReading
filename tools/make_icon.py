#!/usr/bin/env python3
"""My Reading launcher icon: old-iBooks look, clean redraw.

Orange gradient rounded square + a generic white open book (two page
shapes with a centre spine curve, subtle page lines). No Apple assets.

Outputs:
- ~/workspace/my-reading/icon-preview.png (1024, legacy-style full icon)
- adaptive background/foreground PNGs in drawable-*dpi
- legacy mipmap ic_launcher / ic_launcher_round PNGs
"""
from pathlib import Path
from PIL import Image, ImageDraw, ImageFilter

ROOT = Path(__file__).resolve().parent.parent
RES = ROOT / "app/src/main/res"
S = 1024  # master size


def vgrad(size, top, bottom):
    img = Image.new("RGB", (size, size))
    px = img.load()
    for y in range(size):
        t = y / (size - 1)
        c = tuple(round(top[i] + (bottom[i] - top[i]) * t) for i in range(3))
        for x in range(size):
            px[x, y] = c
    return img


TOP = (255, 176, 66)     # warm light orange
BOTTOM = (240, 118, 10)  # deep iBooks orange


def qbez(p0, p1, p2, n=40):
    pts = []
    for i in range(n + 1):
        t = i / n
        x = (1 - t) ** 2 * p0[0] + 2 * (1 - t) * t * p1[0] + t * t * p2[0]
        y = (1 - t) ** 2 * p0[1] + 2 * (1 - t) * t * p1[1] + t * t * p2[1]
        pts.append((x, y))
    return pts


def book_layer(size, cx, cy, w, h):
    """White open book centred at (cx, cy), width w, height h, RGBA layer."""
    layer = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    x0, x1 = cx - w / 2, cx + w / 2
    yt, yb = cy - h / 2, cy + h / 2
    dip = h * 0.10  # centre spine dip
    # Left page: top edge dips toward spine, bottom edge mirrors.
    left = []
    left += qbez((x0, yt + dip * 0.4), (cx - w * 0.25, yt - dip * 0.5), (cx, yt + dip))
    left += qbez((cx, yb - dip), (cx - w * 0.25, yb + dip * 0.5), (x0, yb - dip * 0.4))
    left += [(x0, yt + dip * 0.4)]
    right = []
    right += qbez((cx, yt + dip), (cx + w * 0.25, yt - dip * 0.5), (x1, yt + dip * 0.4))
    right += [(x1, yb - dip * 0.4)]
    right += qbez((x1, yb - dip * 0.4), (cx + w * 0.25, yb + dip * 0.5), (cx, yb - dip))
    right += qbez((cx, yb - dip), (cx, yt + dip), (cx, yt + dip))[:1]
    d.polygon(left, fill=(255, 255, 255, 255))
    d.polygon(right, fill=(252, 252, 252, 255))
    # Spine shading.
    d.line(qbez((cx, yt + dip), (cx, cy), (cx, yb - dip)), fill=(216, 216, 216, 255), width=max(2, size // 256))
    # Page lines (light grey, following the page curve).
    for f in (0.30, 0.50, 0.70):
        ly = yt + h * f
        off = dip * (0.55 - abs(f - 0.5)) * 1.2
        d.line(qbez((x0 + w * 0.07, ly + off * 0.3), (cx - w * 0.24, ly - off), (cx - w * 0.06, ly + off * 0.55)),
               fill=(205, 205, 205, 255), width=max(2, size // 300))
        d.line(qbez((cx + w * 0.06, ly + off * 0.55), (cx + w * 0.24, ly - off), (x1 - w * 0.07, ly + off * 0.3)),
               fill=(205, 205, 205, 255), width=max(2, size // 300))
    return layer


def with_shadow(base, layer, dy, blur, alpha=70):
    sh = Image.new("RGBA", base.size, (0, 0, 0, 0))
    sil = layer.split()[3].point(lambda a: alpha if a else 0)
    black = Image.new("RGBA", base.size, (90, 40, 0, 255))
    sh.paste(black, (0, dy), sil)
    sh = sh.filter(ImageFilter.GaussianBlur(blur))
    out = base.convert("RGBA")
    out.alpha_composite(sh)
    out.alpha_composite(layer)
    return out


def rounded(img, radius):
    mask = Image.new("L", img.size, 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, img.size[0] - 1, img.size[1] - 1], radius, fill=255)
    out = img.convert("RGBA")
    out.putalpha(mask)
    return out


# ---------- master full icon (preview + legacy) ----------
bg = vgrad(S, TOP, BOTTOM).convert("RGBA")
book = book_layer(S, S / 2, S / 2, S * 0.56, S * 0.42)
full = with_shadow(bg, book, dy=16, blur=14)
preview = rounded(full, int(S * 0.20))
preview.save(ROOT / "icon-preview.png")

# ---------- adaptive ----------
DENS = {"mdpi": 108, "hdpi": 162, "xhdpi": 216, "xxhdpi": 324, "xxxhdpi": 432}
for name, px in DENS.items():
    bgl = vgrad(px, TOP, BOTTOM).convert("RGBA")
    bgl.save(RES / f"drawable-{name}" / "ic_launcher_background.png")
    # Foreground: book inside the safe zone (centre ~58% of the 108dp canvas).
    fg = Image.new("RGBA", (px, px), (0, 0, 0, 0))
    bl = book_layer(px, px / 2, px / 2, px * 0.56, px * 0.42)
    sh = Image.new("RGBA", (px, px), (0, 0, 0, 0))
    sil = bl.split()[3].point(lambda a: 60 if a else 0)
    sh.paste(Image.new("RGBA", (px, px), (90, 40, 0, 255)), (0, max(2, px // 64)), sil)
    fg.alpha_composite(sh.filter(ImageFilter.GaussianBlur(max(1, px // 128))))
    fg.alpha_composite(bl)
    fg.save(RES / f"drawable-{name}" / "ic_launcher_foreground.png")

# ---------- legacy mipmaps ----------
LEG = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
for name, px in LEG.items():
    icon = full.resize((px, px), Image.LANCZOS)
    rounded(icon, int(px * 0.20)).save(RES / f"mipmap-{name}" / "ic_launcher.png")
    circ_mask = Image.new("L", (px, px), 0)
    ImageDraw.Draw(circ_mask).ellipse([0, 0, px - 1, px - 1], fill=255)
    rnd = icon.convert("RGBA")
    rnd.putalpha(circ_mask)
    rnd.save(RES / f"mipmap-{name}" / "ic_launcher_round.png")

print("icon assets written")
