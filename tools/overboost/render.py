"""Offline renders for Overboost test runs.

    python render.py vox  <dump.vox> <out.png> [--cut Y]   isometric view of a /td-overboost dump
    python render.py trail <name.trail.json> <out.png>      A* route and smoothed trail over a hillshade
    python render.py modules <out.png>                      sheet of every module template per theme
"""
import json
import struct
import sys

import numpy as np
from PIL import Image, ImageDraw, ImageFont


def iso(vol_rgb, solid, scale=3, bg=(24, 26, 30)):
    """vol_rgb: [Y, Z, X, 3] uint8, solid: [Y, Z, X] bool. View from +x +z, above."""
    Y, Z, X = solid.shape
    a = scale
    W = int((X + Z) * a * 1.0) + 4 * a
    H = int((X + Z) * a * 0.5 + Y * a) + 4 * a
    img = Image.new("RGB", (W, H), bg)
    d = ImageDraw.Draw(img)
    ox = Z * a
    oy = Y * a + 2 * a

    def P(x, y, z):
        return (ox + (x - z) * a, oy + (x + z) * a * 0.5 - y * a)

    pad = np.zeros((Y + 1, Z + 1, X + 1), bool)
    pad[:Y, :Z, :X] = solid
    top = solid & ~pad[1:, :Z, :X]
    south = solid & ~pad[:Y, 1:, :X]
    east = solid & ~pad[:Y, :Z, 1:]
    vis = top | south | east
    ys, zs, xs = np.nonzero(vis)
    order = np.lexsort((ys, xs + zs))
    for k in order:
        y, z, x = int(ys[k]), int(zs[k]), int(xs[k])
        c = vol_rgb[y, z, x].astype(np.float32)
        if top[y, z, x]:
            d.polygon([P(x, y + 1, z), P(x + 1, y + 1, z), P(x + 1, y + 1, z + 1), P(x, y + 1, z + 1)], fill=tuple(int(v) for v in c))
        if south[y, z, x]:
            d.polygon([P(x, y, z + 1), P(x + 1, y, z + 1), P(x + 1, y + 1, z + 1), P(x, y + 1, z + 1)], fill=tuple(int(v * 0.72) for v in c))
        if east[y, z, x]:
            d.polygon([P(x + 1, y, z), P(x + 1, y, z + 1), P(x + 1, y + 1, z + 1), P(x + 1, y + 1, z)], fill=tuple(int(v * 0.55) for v in c))
    return img


def read_vox(path):
    with open(path, "rb") as f:
        data = f.read()
    off = 0

    def i32():
        nonlocal off
        v = struct.unpack_from(">i", data, off)[0]
        off += 4
        return v

    assert i32() == 0x54544456
    w, h, d, x0, y0, z0, n = (i32() for _ in range(7))
    names, cols = [], []
    for _ in range(n):
        ln = struct.unpack_from(">H", data, off)[0]
        off += 2
        names.append(data[off:off + ln].decode())
        off += ln
        cols.append(i32())
    ids = np.frombuffer(data, dtype=">i2", count=w * h * d, offset=off).reshape(h, d, w)
    return names, cols, ids, (x0, y0, z0)


def render_vox(path, out, cut=None):
    names, cols, ids, origin = read_vox(path)
    cols = np.array(cols, np.int64)
    air = cols < 0
    rgb = np.zeros((len(cols), 3), np.uint8)
    rgb[:, 0] = (cols >> 16) & 255
    rgb[:, 1] = (cols >> 8) & 255
    rgb[:, 2] = cols & 255
    for i, n in enumerate(names):
        if "water" in n:
            rgb[i] = (60, 90, 200)
        if n.endswith("dirt_path"):
            rgb[i] = (200, 160, 80)
        if "leaves" in n or n.endswith("grass") or "short_grass" in n or "fern" in n or "flower" in n:
            pass
    solid = ~air[ids]
    if cut is not None:
        solid[cut - origin[1]:] = False
    img = iso(rgb[ids], solid, scale=3)
    img.save(out)
    print("wrote", out, img.size)


def render_trail(path, out):
    t = json.load(open(path))
    if "grid" not in t:
        print("no trail in", path)
        return
    g = t["grid"]
    w, h, step = g["w"], g["h"], g["step"]
    y = np.array(g["y"], np.float32).reshape(h, w)
    gy, gx = np.gradient(y)
    shade = np.clip(0.75 + (-gx - gy) * 0.12, 0.35, 1.25)
    lo, hi = np.percentile(y, 2), np.percentile(y, 98)
    t01 = np.clip((y - lo) / max(1, hi - lo), 0, 1)
    base = np.stack([60 + 150 * t01, 110 + 110 * t01, 60 + 160 * t01], -1)
    img = (base * shade[..., None]).clip(0, 255).astype(np.uint8)
    # Contours every 8 blocks.
    cont = (np.floor(y / 8) != np.floor(np.roll(y, 1, 0) / 8)) | (np.floor(y / 8) != np.floor(np.roll(y, 1, 1) / 8))
    img[cont] = (img[cont] * 0.6).astype(np.uint8)
    s = 3
    im = Image.fromarray(img).resize((w * s, h * s), Image.NEAREST)
    d = ImageDraw.Draw(im)
    x0, z0 = g["x0"], g["z0"]

    def P(x, z):
        return ((x - x0) / step * s, (z - z0) / step * s)

    ox, oz = t["origin"]
    for m in t["modules"]:
        cx, cz = ox + m[0] * 8, oz + m[1] * 8
        d.rectangle([P(cx, cz), P(cx + 8, cz + 8)], fill=(150, 60, 150) if m[2] != 1 else (230, 40, 40), outline=(40, 0, 40))
    route = t.get("route", [])
    if route:
        d.line([P(x, z) for x, z in route], fill=(255, 255, 255), width=1)
    tr = t.get("trail", [])
    for i in range(1, len(tr)):
        hair = tr[i][3] & 2
        d.line([P(tr[i - 1][0], tr[i - 1][1]), P(tr[i][0], tr[i][1])], fill=(255, 210, 40) if not hair else (255, 60, 60), width=3)
    if "head" in t:
        hx, hy, hz = t["head"]
        px, pz = P(hx, hz)
        d.ellipse([px - 6, pz - 6, px + 6, pz + 6], outline=(0, 0, 0), fill=(40, 220, 255))
    if tr:
        yy = [p[2] for p in tr]
        d.text((6, 6), f"{t['theme']}  trail {len(tr)} blocks  y {yy[0]:.0f} -> {yy[-1]:.0f}", fill=(255, 255, 255))
    im.save(out)
    print("wrote", out, im.size)


def render_modules(out):
    import build_modules as bm
    sheets = []
    for theme in bm.THEMES:
        mods = bm.build(theme)
        row = []
        for name, m in mods.items():
            vol = np.zeros((m.h, 8, 8), bool)
            rgb = np.zeros((m.h, 8, 8, 3), np.uint8)
            for (x, y, z), s in m.b.items():
                if s.startswith("minecraft:air"):
                    continue
                vol[y, z, x] = True
                rgb[y, z, x] = colour_of(s)
            im = iso(rgb, vol, scale=6, bg=(245, 245, 245))
            canvas = Image.new("RGB", (110, 170), (245, 245, 245))
            canvas.paste(im, (110 // 2 - im.width // 2, 160 - im.height))
            ImageDraw.Draw(canvas).text((4, 2), name, fill=(0, 0, 0))
            row.append(canvas)
        sheets.append((theme, row))
    W = 110 * 11
    sheet = Image.new("RGB", (W, 185 * len(sheets)), (245, 245, 245))
    for i, (theme, row) in enumerate(sheets):
        ImageDraw.Draw(sheet).text((4, i * 185 + 172), theme, fill=(120, 0, 0))
        for j, im in enumerate(row):
            sheet.paste(im, (j * 110, i * 185))
    sheet.save(out)
    print("wrote", out)


PALETTE = {
    "deepslate": (80, 80, 88), "calcite": (225, 225, 220), "diorite": (200, 200, 200), "stone_brick": (125, 125, 125),
    "smooth_stone": (160, 160, 160), "andesite": (135, 135, 135), "spruce": (110, 80, 50), "cherry": (220, 170, 170),
    "copper": (80, 170, 140), "quartz": (235, 230, 225), "snow": (245, 250, 255), "ice": (150, 190, 250), "gold": (240, 200, 50),
    "lantern": (255, 200, 90), "dark_oak": (70, 50, 30), "tuff": (110, 110, 100), "mossy": (90, 120, 80), "moss": (90, 130, 60),
    "basalt": (70, 70, 75), "mangrove": (120, 50, 45), "shroomlight": (255, 160, 70), "lichen": (110, 170, 140),
    "glass": (180, 210, 230), "bars": (150, 150, 150), "cobble": (115, 115, 115), "grass": (100, 160, 70), "ladder": (150, 110, 60),
    "chest": (160, 110, 40), "barrel": (140, 100, 50), "crafting": (150, 100, 60), "bell": (230, 190, 60), "obsidian": (60, 20, 90),
    "azalea": (90, 140, 60), "sapling": (60, 110, 50),
}


def colour_of(s):
    for k, c in PALETTE.items():
        if k in s:
            return c
    return (150, 140, 130)


if __name__ == "__main__":
    mode = sys.argv[1]
    if mode == "vox":
        cut = int(sys.argv[sys.argv.index("--cut") + 1]) if "--cut" in sys.argv else None
        render_vox(sys.argv[2], sys.argv[3], cut)
    elif mode == "trail":
        render_trail(sys.argv[2], sys.argv[3])
    else:
        render_modules(sys.argv[2])
