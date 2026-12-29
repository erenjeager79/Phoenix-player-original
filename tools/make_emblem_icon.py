#!/usr/bin/env python3
"""0.4.43 — the launcher icon, sized for the mask the launcher really applies.

Why this file exists: 0.4.42 shipped the emblem at 79.6 % of the 108 dp adaptive canvas, which is
**119 % of the 72 dp window a launcher actually shows**. The launcher crops to that window and scales it
up to the tile, so the outer gold ring of the medallion was cut off — on the phone it read as a zoomed-in
bird on a black square, not as the coin the user drew. The check that "passed" used the full 108 dp
circle as its mask, which no launcher does. That mistake is fixed twice: here (the geometry) and in the
preview at the bottom of this script, which now crops the 72 dp window first and only then masks.

Geometry used:
  adaptive foreground 432 px = 108 dp (4 px/dp)
  launcher window     288 px =  72 dp  -> everything outside is cropped
  safe circle         264 px =  66 dp  -> the guarantee, for launchers whose mask is a circle
  the disc is drawn at 88 % of the 288 px window = 253 px = 63 dp, so the whole ring survives every mask
"""
import sys
from pathlib import Path
import numpy as np
from PIL import Image, ImageDraw

SS = 4
SRC = Path(sys.argv[1] if len(sys.argv) > 1 else "/home/user/uploads/v3_C_round.png")
RES = Path(sys.argv[2] if len(sys.argv) > 2 else "/home/user/roomstage-player/app/src/main/res")
PREVIEW = Path("/home/user/preview/icon3")

FG = 432                 # 108 dp
WINDOW = FG * 72 // 108  # 288 px = the 72 dp the launcher shows
DISC_K = 0.88            # of the window
DISC = int(round(WINDOW * DISC_K))


def disc_art(px):
    """The emblem, cropped to its disc, at px px, alpha 0 outside the disc (1.5 px feather)."""
    src = Image.open(SRC).convert("RGB")
    a = np.asarray(src).astype(np.float32).mean(axis=2)
    ys, xs = np.where(a > 20)
    x0, x1, y0, y1 = xs.min(), xs.max(), ys.min(), ys.max()
    cx, cy = (x0 + x1) / 2.0, (y0 + y1) / 2.0
    d = max(x1 - x0, y1 - y0) * 1.02
    crop = src.crop((int(cx - d / 2), int(cy - d / 2), int(cx + d / 2), int(cy + d / 2)))
    art = crop.resize((px, px), Image.LANCZOS)
    m = Image.new("L", (px * SS, px * SS), 0)
    ImageDraw.Draw(m).ellipse([0, 0, px * SS - 1, px * SS - 1], fill=255)
    m = m.resize((px, px), Image.LANCZOS)
    out = art.convert("RGBA")
    out.putalpha(m)
    return out


def mask(n, shape, inset=0.0):
    big = Image.new("L", (n * SS, n * SS), 0)
    d = ImageDraw.Draw(big)
    N = n * SS
    box = [inset * N, inset * N, (1 - inset) * N - 1, (1 - inset) * N - 1]
    if shape == "circle":
        d.ellipse(box, fill=255)
    elif shape == "rounded":
        d.rounded_rectangle(box, radius=0.16 * N, fill=255)
    elif shape == "squircle":
        pts = []
        for i in range(720):
            t = 2 * np.pi * i / 720
            c, s = np.cos(t), np.sin(t)
            pts.append((N / 2 + (N / 2 - 1) * np.sign(c) * abs(c) ** 0.5,
                        N / 2 + (N / 2 - 1) * np.sign(s) * abs(s) ** 0.5))
        d.polygon(pts, fill=255)
    else:
        d.rectangle(box, fill=255)
    return np.asarray(big.resize((n, n), Image.LANCZOS)).astype(np.float32) / 255.0


def main():
    if not SRC.is_file():
        raise SystemExit("source not found: " + str(SRC))
    PREVIEW.mkdir(parents=True, exist_ok=True)

    # ---- adaptive foreground: the disc at 88 % of the window, transparent corners
    fg = Image.new("RGBA", (FG, FG), (0, 0, 0, 0))
    art = disc_art(DISC)
    fg.alpha_composite(art, ((FG - DISC) // 2, (FG - DISC) // 2))
    fg.save(RES / "drawable-nodpi/ic_launcher_fg.png", optimize=True)

    # ---- legacy square + round mipmaps (only pre-API-26 launchers and odd shells use them)
    dens = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
    for name, px in dens.items():
        sq = Image.new("RGBA", (px, px), (0, 0, 0, 255))
        d = int(round(px * 0.94))
        sq.alpha_composite(disc_art(d), ((px - d) // 2, (px - d) // 2))
        sq.save(RES / ("mipmap-%s/ic_launcher.png" % name), optimize=True)

        rd = Image.new("RGBA", (px, px), (0, 0, 0, 0))
        d = int(round(px * 0.90))
        rd.alpha_composite(disc_art(d), ((px - d) // 2, (px - d) // 2))
        arr = np.asarray(rd).astype(np.float32)
        arr[..., 3] *= mask(px, "circle", 0.01)
        Image.fromarray(arr.clip(0, 255).astype(np.uint8), "RGBA").save(
            RES / ("mipmap-%s/ic_launcher_round.png" % name), optimize=True)

    # ---- honest QA: composite on the black background, crop the 72 dp window, THEN mask
    bg = Image.new("RGBA", (FG, FG), (0, 0, 0, 255))
    bg.alpha_composite(fg)
    off = (FG - WINDOW) // 2
    win = bg.crop((off, off, off + WINDOW, WINDOW + off))
    T = 216
    tiles = []
    for label in ("circle", "squircle", "rounded", "full"):
        t = np.asarray(win.resize((T, T), Image.LANCZOS)).astype(np.float32)
        t[..., 3] *= mask(T, label)
        tiles.append((label, t))
    sheet = Image.new("RGBA", (T * 4 + 16 * 5, T + 96), (18, 18, 20, 255))
    for i, (label, t) in enumerate(tiles):
        sheet.alpha_composite(Image.fromarray(t.astype(np.uint8), "RGBA"), (16 + i * (T + 16), 16))
        small = Image.fromarray(t.astype(np.uint8), "RGBA").resize((48, 48), Image.LANCZOS)
        sheet.alpha_composite(small, (16 + i * (T + 16) + (T - 48) // 2, T + 28))
    sheet.convert("RGB").save(PREVIEW / "masks.png")

    grey = Image.new("RGBA", (FG, FG), (70, 70, 74, 255))
    grey.alpha_composite(fg)
    grey.crop((off, off, off + WINDOW, WINDOW + off)).resize((288, 288), Image.LANCZOS) \
        .convert("RGB").save(PREVIEW / "fg-on-grey.png")
    window_shot = win.resize((288, 288), Image.LANCZOS).convert("RGB")
    window_shot.save(PREVIEW / "window.png")

    a = np.asarray(fg).astype(np.float32)
    op = a[..., 3] > 200
    print("disc %d px of %d = %.0f%% of the 72 dp window (%.0f%% of the 108 dp canvas)"
          % (DISC, WINDOW, 100.0 * DISC / WINDOW, 100.0 * DISC / FG))
    print("opaque pixels: %d (%.1f%% of the canvas)" % (op.sum(), 100.0 * op.sum() / (FG * FG)))
    print("preview: %s/masks.png  fg-on-grey.png  window.png" % PREVIEW)


if __name__ == "__main__":
    main()
