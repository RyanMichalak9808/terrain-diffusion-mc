"""Cutaway renders of Abyssal Vaults from /td-vault dump files.

    python vault_render.py <dump.vox> <textures/block dir> <out.png> [--cut DY] [--title TEXT] [--top]

Colours come from the average of each block's texture (the client jar's
assets/minecraft/textures/block), so palettes read the way they do in game. Everything more
than DY blocks above the vault floor (the dump's y0 + 8) is cut away to show the rooms.
Natural cave rock is dimmed so the vault stands out.
"""
import os
import sys

import numpy as np
from PIL import Image, ImageDraw

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from render import read_vox, iso  # noqa: E402

DIM = {"stone", "deepslate", "andesite", "diorite", "granite", "dirt", "tuff", "calcite", "smooth_basalt",
       "dripstone_block", "pointed_dripstone", "cobbled_deepslate", "bedrock", "clay", "moss_block"}
SKIP = {"air", "cave_air", "void_air", "light"}
FIXED = {"water": (50, 90, 210), "lava": (230, 110, 20), "chest": (160, 110, 40), "barrel": (130, 95, 55),
         "ladder": (150, 115, 60), "iron_chain": (70, 75, 85), "lava_cauldron": (220, 100, 30),
         "water_cauldron": (70, 90, 160), "spore_blossom": (220, 120, 180)}


def tex_colour(tex, name):
    base = name.split(":")[-1]
    if base in FIXED:
        return FIXED[base]
    cands = [base, base + "_top", base + "_side", base + "_front"]
    for suf, rep in (("_slab", ""), ("_stairs", ""), ("_wall", ""), ("_carpet", "_wool")):
        if base.endswith(suf):
            b = base[: -len(suf)] + rep
            cands += [b, b + "s", b + "_top", b.replace("brick", "bricks"), b.replace("tile", "tiles")]
    if base.startswith("potted_"):
        cands += ["flower_pot"]
    if base.startswith("waxed_"):
        cands += [base[6:], base[6:] + "_lit"]
    if base.endswith("_skull"):
        cands += ["bone_block_side"]
    for c in cands:
        p = os.path.join(tex, c + ".png")
        if os.path.exists(p):
            im = np.asarray(Image.open(p).convert("RGBA"), np.float32)[:16, :16]
            a = im[..., 3] > 10
            if a.any():
                return tuple(int(v) for v in im[..., :3][a].mean(0))
    return None


def plan_view(vol, solid, top_y, px=10):
    """Top-down floor plan: the highest block under the cut, darker the lower it sits."""
    Y, Z, X = solid.shape
    out = np.zeros((Z, X, 3), np.float32)
    for z in range(Z):
        for x in range(X):
            ys = np.nonzero(solid[:, z, x])[0]
            if len(ys) == 0:
                out[z, x] = (22, 24, 28)
                continue
            y = ys[-1]
            shade = np.clip(1.0 - 0.12 * (top_y - y), 0.3, 1.0)
            out[z, x] = vol[y, z, x] * shade
    img = Image.fromarray(out.clip(0, 255).astype(np.uint8)).resize((X * px, Z * px), Image.NEAREST)
    return img


def main():
    args = sys.argv[1:]
    cut, title, top = 6, None, False
    if "--top" in args:
        args.remove("--top")
        top = True
    if "--cut" in args:
        i = args.index("--cut")
        cut = int(args[i + 1])
        del args[i:i + 2]
    if "--title" in args:
        i = args.index("--title")
        title = args[i + 1]
        del args[i:i + 2]
    vox, tex, out = args
    names, cols, ids, origin = read_vox(vox)
    rgb = np.zeros((len(names), 3), np.uint8)
    air = np.zeros(len(names), bool)
    for i, n in enumerate(names):
        base = n.split(":")[-1]
        if base in SKIP or cols[i] < 0:
            air[i] = True
            continue
        c = tex_colour(tex, n)
        if c is None:
            v = cols[i]
            c = ((v >> 16) & 255, (v >> 8) & 255, v & 255)
        if base in DIM:
            c = tuple(int(x * 0.45) for x in c)
        rgb[i] = c
    solid = ~air[ids]
    floor = 8
    solid[floor + cut:] = False
    # Drop the lowest layers so the base reads as a slab of ground.
    solid[: floor - 4] = False
    if top:
        img = plan_view(rgb[ids], solid, floor + cut - 1)
    else:
        img = iso(rgb[ids], solid, scale=7, bg=(22, 24, 28))
    if title:
        d = ImageDraw.Draw(img)
        d.text((10, 8), title, fill=(235, 235, 235))
    img.save(out)
    print("wrote", out, img.size)


if __name__ == "__main__":
    main()
