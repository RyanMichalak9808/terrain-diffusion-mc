"""Draws blueprints (teacher or model) as a PNG grid for a quick look."""
import sys
import numpy as np
from PIL import Image, ImageDraw
from overboost_common import *

COLORS = {0: None, 1: (220, 60, 60), 2: (120, 120, 130), 3: (90, 90, 100), 4: (60, 60, 70), 5: (170, 110, 60),
          6: (200, 190, 150), 7: (230, 200, 40), 8: (110, 160, 220), 9: (40, 90, 180), 10: (200, 60, 200), 11: (150, 200, 130)}


def draw(h, cls, rot, lev, px=12):
    img = Image.new("RGB", (GRID * px, GRID * px))
    d = ImageDraw.Draw(img)
    tops = cell_tops(h)
    for z in range(GRID):
        for x in range(GRID):
            t = int(np.clip(128 + tops[z, x] * 12, 0, 255))
            c = COLORS[int(cls[z, x])] or (t // 2, t // 2 + 30, t // 2)
            d.rectangle([x * px, z * px, x * px + px - 1, z * px + px - 1], fill=c)
            if cls[z, x]:
                dx, dz = DIRS[int(rot[z, x])]
                cx, cz = x * px + px // 2, z * px + px // 2
                d.line([cx, cz, cx + dx * px // 2, cz + dz * px // 2], fill=(0, 0, 0), width=2)
    return img


if __name__ == "__main__":
    rng = np.random.default_rng(int(sys.argv[1]) if len(sys.argv) > 1 else 0)
    tiles = []
    for theme in range(4):
        row = []
        for k in range(6):
            h = synth_terrain(rng, theme)
            lat = rng.normal(size=(4, GRID, GRID)).astype(np.float32)
            c, r, l = teacher(h, theme, lat)
            print(THEMES[theme], "modules", int((c > 0).sum()))
            row.append(draw(h, c, r, l))
        tiles.append(row)
    W = tiles[0][0].width
    out = Image.new("RGB", (W * 6 + 50, W * 4 + 30), (255, 255, 255))
    for i, row in enumerate(tiles):
        for j, im in enumerate(row):
            out.paste(im, (j * (W + 8), i * (W + 8)))
    out.save(sys.argv[2] if len(sys.argv) > 2 else "/tmp/teacher_preview.png")
