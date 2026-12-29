#!/usr/bin/env python3
"""Builds the Phoenix Player launcher icon from the user's supplied artwork.

Source of truth: the uploaded image (crystal phoenix holding a purple play button).
The artwork is full-bleed — bright pixels touch all four edges — so it is never cropped;
instead its border is feathered to alpha 0 so a launcher mask dissolves it into the black
background rather than slicing crystals and plumes at a hard circular edge.

Outputs (all derived, all reproducible):
  res/drawable-nodpi/ic_launcher_fg.png   432^2 RGBA adaptive foreground (transparent outside art)
  res/mipmap-*/ic_launcher.png            48..192 opaque square, near full bleed
  res/mipmap-*/ic_launcher_round.png      48..192 black disc, art inside
  preview/icon2/*.png                     QA renders through real mask shapes
"""
import sys
from pathlib import Path
import numpy as np
from PIL import Image, ImageDraw

SS = 4  # supersample factor for mask edges

ARGS = [a for a in sys.argv[1:] if not a.startswith("--")]
FLAGS = {a for a in sys.argv[1:] if a.startswith("--")}
SRC = Path(ARGS[0]) if len(ARGS) > 0 else Path(
    "/home/user/uploads/gemini-3.1-flash-lite-image (nano-banana-2-lite)_a_IMAGE_EDITING_PROMPT.webp")
RES = Path(ARGS[1]) if len(ARGS) > 1 else Path(
    "/home/user/roomstage-player/app/src/main/res")
AUTOCROP = "--autocrop" in FLAGS
SCALE_FG = 0.84
for f in FLAGS:
    if f.startswith("--scale-fg="):
        SCALE_FG = float(f.split("=")[1])
PREVIEW = Path("/home/user/preview/icon2")


def smoothstep(lo, hi, x):
    t = np.clip((x - lo) / (hi - lo), 0.0, 1.0)
    return t * t * (3 - 2 * t)


def source_square():
    """The artwork as a square, optionally auto-cropped to its content.

    Some uploads sit inside large black margins (a 1024^2 file whose bird only spans x 118..864).
    Scaling that square as-is leaves the subject visibly smaller than the last icon, so the black
    margins are trimmed first and the content squared with black padding. Only pure-background
    margin is removed — nothing of the bird or the button is ever cut.
    """
    im = Image.open(SRC).convert("RGB")
    if not AUTOCROP:
        return im
    a = np.asarray(im).astype(np.float32).mean(axis=2)
    ys, xs = np.where(a > 12)
    if len(xs) == 0:
        return im
    pad = int(0.012 * im.size[0])
    x0, x1 = max(0, xs.min() - pad), min(im.size[0] - 1, xs.max() + pad)
    y0, y1 = max(0, ys.min() - pad), min(im.size[1] - 1, ys.max() + pad)
    crop = im.crop((x0, y0, x1 + 1, y1 + 1))
    side = max(crop.size)
    sq = Image.new("RGB", (side, side), (0, 0, 0))
    sq.paste(crop, ((side - crop.size[0]) // 2, (side - crop.size[1]) // 2))
    print(f"autocrop: {im.size} -> content {crop.size} -> square {sq.size}")
    return sq


def art_rgba(px, feather_lo=0.84, feather_hi=1.0):
    """Artwork resampled to px x px, square-feathered: opaque centre, alpha 0 at the border."""
    src = source_square().resize((px, px), Image.LANCZOS)
    rgb = np.asarray(src).astype(np.float32)
    n = px
    y, x = np.mgrid[0:n, 0:n]
    dx = np.abs(x - (n - 1) / 2) / (n / 2)
    dy = np.abs(y - (n - 1) / 2) / (n / 2)
    cheb = np.maximum(dx, dy)                      # square distance: 1.0 at the border
    alpha = 1.0 - smoothstep(feather_lo, feather_hi, cheb)
    out = np.dstack([rgb, alpha[..., None] * 255.0])
    return out.clip(0, 255).astype(np.uint8)


def place(canvas_px, art_px, scale, cy_k=0.50, bg=(0, 0, 0, 255)):
    """Opaque canvas with the art scaled and centred; returns RGBA numpy."""
    canvas = Image.new("RGBA", (canvas_px, canvas_px), bg)
    a = Image.fromarray(art_rgba(art_px)).resize((art_px, art_px), Image.LANCZOS)
    size = int(round(canvas_px * scale))
    a = a.resize((size, size), Image.LANCZOS)
    cx = (canvas_px - size) // 2
    cy = int(round(canvas_px * cy_k - size / 2))
    canvas.alpha_composite(a, (cx, cy))
    return np.asarray(canvas)


def disc(n, inset=0.0):
    """Antialiased circle mask, True inside."""
    big = Image.new("L", (n * SS, n * SS), 0)
    ImageDraw.Draw(big).ellipse(
        [inset * n * SS, inset * n * SS, (1 - inset) * n * SS - 1, (1 - inset) * n * SS - 1],
        fill=255)
    return np.asarray(big.resize((n, n), Image.LANCZOS)).astype(np.float32) / 255.0


def rounded_rect(n, radius_k=0.16):
    big = Image.new("L", (n * SS, n * SS), 0)
    r = radius_k * n * SS
    ImageDraw.Draw(big).rounded_rectangle([0, 0, n * SS - 1, n * SS - 1], radius=r, fill=255)
    return np.asarray(big.resize((n, n), Image.LANCZOS)).astype(np.float32) / 255.0


def squircle(n):
    big = Image.new("L", (n * SS, n * SS), 0)
    d = ImageDraw.Draw(big)
    N = n * SS
    pts = []
    for i in range(720):
        t = 2 * np.pi * i / 720
        c, s = np.cos(t), np.sin(t)
        pts.append((N / 2 + (N / 2 - 1) * np.sign(c) * abs(c) ** 0.5,
                    N / 2 + (N / 2 - 1) * np.sign(s) * abs(s) ** 0.5))
    d.polygon(pts, fill=255)
    return np.asarray(big.resize((n, n), Image.LANCZOS)).astype(np.float32) / 255.0


def save(arr, path):
    path.parent.mkdir(parents=True, exist_ok=True)
    Image.fromarray(arr, "RGBA").save(path, optimize=True)
    return path


def main():
    if not SRC.is_file():
        raise SystemExit(f"source not found: {SRC}")

    # ---- adaptive foreground: transparent, art at 84% (inside the 72dp safe circle's
    # shadow while the feather hides the corner clip), lifted 1% so the button stays off the
    # bottom mask arc.
    FG = 432
    fg = np.zeros((FG, FG, 4), np.uint8)
    art = np.asarray(Image.fromarray(art_rgba(int(FG * SCALE_FG))).resize(
        (int(FG * SCALE_FG),) * 2, Image.LANCZOS))
    s = art.shape[0]
    y0 = int(round(FG * 0.49 - s / 2))
    x0 = (FG - s) // 2
    fg[y0:y0 + s, x0:x0 + s] = art
    out_fg = RES / "drawable-nodpi/ic_launcher_fg.png"
    save(fg, out_fg)

    # ---- legacy mipmaps: opaque, near full bleed (launcher shows them as-is)
    dens = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
    for name, px in dens.items():
        sq = place(px, px, 0.96, cy_k=0.50)
        save(sq, RES / f"mipmap-{name}/ic_launcher.png")

        rnd = place(px, px, 0.74, cy_k=0.50)          # art inside the disc
        m = disc(px, inset=0.0)[..., None]
        rnd = rnd.astype(np.float32)
        rnd[..., 3:4] *= m                            # transparent corners
        save(rnd.clip(0, 255).astype(np.uint8), RES / f"mipmap-{name}/ic_launcher_round.png")

    # ---- QA renders: the same foreground through the three masks launchers actually use
    PREVIEW.mkdir(parents=True, exist_ok=True)
    base = np.zeros((108, 108, 4), np.uint8)
    base[..., 3] = 255                             # black background layer (ic_bg)
    big = np.asarray(Image.fromarray(fg).resize((108, 108), Image.LANCZOS)).astype(np.float32)
    comp = base.astype(np.float32)
    a = big[..., 3:4] / 255.0
    comp[..., :3] = comp[..., :3] * (1 - a) + big[..., :3] * a
    comp[..., 3] = 255

    masks = {"circle": disc(108), "squircle": squircle(108),
             "rounded": rounded_rect(108, 0.16), "full": np.ones((108, 108), np.float32)}
    tiles = []
    for label, m in masks.items():
        t = comp.copy()
        t[..., 3] *= m
        tiles.append((label, t))
    # contact sheet: each mask at 216 (2x for the eye) plus a true 48px launcher size
    sheet = Image.new("RGBA", (216 * len(tiles) + 16 * (len(tiles) + 1), 216 + 80), (18, 18, 20, 255))
    for i, (label, t) in enumerate(tiles):
        im = Image.fromarray(t.astype(np.uint8), "RGBA").resize((216, 216), Image.LANCZOS)
        sheet.alpha_composite(im, (16 + i * (216 + 16), 16))
        small = Image.fromarray(t.astype(np.uint8), "RGBA").resize((48, 48), Image.LANCZOS)
        sheet.alpha_composite(small, (16 + i * (216 + 16) + 84, 216 + 16))
    sheet.convert("RGB").save(PREVIEW / "masks.png")

    # adaptive foreground alone, on a mid-grey so any hard square edge would be obvious
    chk = Image.new("RGBA", (FG, FG), (70, 70, 74, 255))
    chk.alpha_composite(Image.fromarray(fg, "RGBA"))
    chk.resize((288, 288), Image.LANCZOS).convert("RGB").save(PREVIEW / "fg-on-grey.png")

    print(f"fg      {out_fg}  {out_fg.stat().st_size} B")
    for name, px in dens.items():
        p1 = RES / f"mipmap-{name}/ic_launcher.png"
        p2 = RES / f"mipmap-{name}/ic_launcher_round.png"
        print(f"{name:8s} {px:3d}px  {p1.stat().st_size:6d} B / round {p2.stat().st_size:6d} B")
    print(f"preview {PREVIEW}/masks.png, fg-on-grey.png")


if __name__ == "__main__":
    main()
