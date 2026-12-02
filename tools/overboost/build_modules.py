"""Builds the Overboost module templates (.nbt) procedurally. Original designs, vanilla blocks only.

Every module is an 8x8 footprint. Template y=0 is the floor/foundation layer and the walking level is y=1.
The module faces north (z=0 is the side its rotation points to). Blocks listed in the theme's
`foundation` set on the bottom layer are extended down to solid rock by the
terrain-diffusion-mc:foundation structure processor. Every other cell of the template box is air, so a
module cuts its own room out of a hillside.

    python tools/overboost/build_modules.py src/main/resources/data/terrain-diffusion-mc/structure/overboost
"""
import gzip
import io
import os
import random
import struct
import sys

DATA_VERSION = 4671  # Minecraft 1.21.11. Not 26.3 (5023): 26.3 only datafixes templates older than its new format, so a 5023 template loads as empty. The game upgrades these on load.

# ---------------------------------------------------------------------------------------------
# Minimal NBT writer
# ---------------------------------------------------------------------------------------------


class Int(int):
    pass


class Byte(int):
    pass


def _w_str(out, s):
    b = s.encode("utf-8")
    out.write(struct.pack(">H", len(b)))
    out.write(b)


def _tag_id(v):
    if isinstance(v, Byte):
        return 1
    if isinstance(v, bool):
        return 1
    if isinstance(v, int):
        return 3
    if isinstance(v, float):
        return 6
    if isinstance(v, str):
        return 8
    if isinstance(v, list):
        return 9
    if isinstance(v, dict):
        return 10
    raise TypeError(type(v))


def _w_payload(out, v):
    t = _tag_id(v)
    if t == 1:
        out.write(struct.pack(">b", int(v)))
    elif t == 3:
        out.write(struct.pack(">i", int(v)))
    elif t == 6:
        out.write(struct.pack(">d", v))
    elif t == 8:
        _w_str(out, v)
    elif t == 9:
        et = _tag_id(v[0]) if v else 0
        out.write(struct.pack(">bi", et, len(v)))
        for e in v:
            _w_payload(out, e)
    elif t == 10:
        for k, e in v.items():
            out.write(struct.pack(">b", _tag_id(e)))
            _w_str(out, k)
            _w_payload(out, e)
        out.write(b"\x00")


def write_nbt(path, root):
    buf = io.BytesIO()
    buf.write(b"\x0a")
    _w_str(buf, "")
    _w_payload(buf, root)
    with gzip.GzipFile(path, "wb", mtime=0) as f:
        f.write(buf.getvalue())


# ---------------------------------------------------------------------------------------------
# Themes
# ---------------------------------------------------------------------------------------------

THEMES = {
    "cliffside_fortress": dict(
        found="minecraft:cobbled_deepslate", floor="minecraft:polished_deepslate", wall="minecraft:deepslate_bricks",
        wall2="minecraft:deepslate_tiles", trim="minecraft:polished_deepslate", pillar="minecraft:spruce_log",
        plank="minecraft:spruce_planks", roof="minecraft:spruce", roof_top="minecraft:snow_block",
        rail="minecraft:deepslate_brick_wall", light="minecraft:lantern", glass="minecraft:light_blue_stained_glass_pane",
        deck="minecraft:polished_deepslate", accent="minecraft:packed_ice", crenel="minecraft:deepslate_brick_slab",
        loot="minecraft:chests/igloo_chest", decay=0.0),
    "mountain_temple": dict(
        found="minecraft:stone_bricks", floor="minecraft:smooth_stone", wall="minecraft:calcite",
        wall2="minecraft:polished_diorite", trim="minecraft:chiseled_stone_bricks", pillar="minecraft:quartz_pillar",
        plank="minecraft:stripped_cherry_wood", roof="minecraft:waxed_oxidized_cut_copper", roof_top="minecraft:waxed_oxidized_cut_copper",
        rail="minecraft:stone_brick_wall", light="minecraft:lantern", glass="minecraft:white_stained_glass_pane",
        deck="minecraft:smooth_stone", accent="minecraft:gold_block", crenel="minecraft:smooth_stone_slab",
        loot="minecraft:chests/simple_dungeon", decay=0.0),
    "valley_bridge": dict(
        found="minecraft:stone_bricks", floor="minecraft:stone_bricks", wall="minecraft:stone_bricks",
        wall2="minecraft:andesite", trim="minecraft:polished_andesite", pillar="minecraft:stone_bricks",
        plank="minecraft:dark_oak_planks", roof="minecraft:dark_oak", roof_top="minecraft:dark_oak_planks",
        rail="minecraft:stone_brick_wall", light="minecraft:lantern", glass="minecraft:glass_pane",
        deck="minecraft:polished_andesite", accent="minecraft:mossy_stone_bricks", crenel="minecraft:stone_brick_slab",
        loot="minecraft:chests/village/village_weaponsmith", decay=0.0),
    "underlands_ruin": dict(
        found="minecraft:deepslate_tiles", floor="minecraft:tuff_bricks", wall="minecraft:cracked_deepslate_bricks",
        wall2="minecraft:mossy_cobblestone", trim="minecraft:chiseled_tuff", pillar="minecraft:polished_basalt",
        plank="minecraft:mangrove_planks", roof="minecraft:mangrove", roof_top="minecraft:moss_block",
        rail="minecraft:tuff_brick_wall", light="minecraft:shroomlight", glass="minecraft:iron_bars",
        deck="minecraft:tuff_bricks", accent="minecraft:glow_lichen", crenel="minecraft:tuff_brick_slab",
        loot="minecraft:chests/ancient_city", decay=0.22),
}

# Blocks the foundation processor extends downward, per theme (bottom layer only).
FOUNDATION_KEYS = ("found", "pillar")

HEIGHTS = {"gatehouse": 13, "wall": 11, "corner": 11, "tower": 19, "hall": 12, "courtyard": 9, "stair": 13,
           "span": 7, "pier": 7, "sanctum": 18, "terrace": 8}


class Module:
    def __init__(self, height):
        self.h = height
        self.b = {}
        self.nbt = {}

    def set(self, x, y, z, state, nbt=None):
        if 0 <= x < 8 and 0 <= z < 8 and 0 <= y < self.h:
            self.b[(x, y, z)] = state
            if nbt is not None:
                self.nbt[(x, y, z)] = nbt

    def fill(self, x0, y0, z0, x1, y1, z1, state):
        for x in range(min(x0, x1), max(x0, x1) + 1):
            for y in range(min(y0, y1), max(y0, y1) + 1):
                for z in range(min(z0, z1), max(z0, z1) + 1):
                    self.set(x, y, z, state)

    def ring(self, x0, z0, x1, z1, y0, y1, state):
        for y in range(y0, y1 + 1):
            for x in range(x0, x1 + 1):
                self.set(x, y, z0, state)
                self.set(x, y, z1, state)
            for z in range(z0, z1 + 1):
                self.set(x0, y, z, state)
                self.set(x1, y, z, state)


def stairs(base, facing, half="bottom", shape="straight"):
    return f"{base}_stairs[facing={facing},half={half},shape={shape},waterlogged=false]"


def slab(block, typ="bottom"):
    return f"{block}[type={typ},waterlogged=false]"


def lantern(p, hanging=False):
    if p["light"] == "minecraft:lantern":
        return f"minecraft:lantern[hanging={'true' if hanging else 'false'},waterlogged=false]"
    return p["light"]


def floor(m, p, full=True):
    m.fill(0, 0, 0, 7, 0, 7, p["found"])
    if full:
        # A decorative inlay on the floor layer keeps the foundation material underneath.
        for x in range(1, 7):
            for z in range(1, 7):
                if (x + z) % 2 == 0:
                    m.set(x, 0, z, p["floor"])


def crenellate(m, p, y, cells):
    for i, (x, z) in enumerate(cells):
        m.set(x, y, z, p["wall"] if i % 2 == 0 else slab(p["crenel"]))


def pitched_roof(m, p, y0, x0=0, x1=7, z0=0, z1=7):
    """Gable roof with the ridge along x, eaves on the north and south edges."""
    roof = p["roof"]
    depth = (z1 - z0 + 1) // 2
    for k in range(depth):
        y = y0 + k
        for x in range(x0, x1 + 1):
            m.set(x, y, z0 + k, stairs(roof, "south"))
            m.set(x, y, z1 - k, stairs(roof, "north"))
        for x in (x0, x1):  # gables
            for z in range(z0 + k + 1, z1 - k):
                m.set(x, y, z, p["plank"])
    ridge_y = y0 + depth
    if (z1 - z0 + 1) % 2 == 0:
        for x in range(x0, x1 + 1):
            m.set(x, ridge_y - 1, z0 + depth - 1, p["roof_top"] if p["roof_top"] != p["roof"] else slab(p["crenel"]))
            m.set(x, ridge_y - 1, z0 + depth, p["roof_top"] if p["roof_top"] != p["roof"] else slab(p["crenel"]))


def door_gap(m, y0, y1, x0, x1, z):
    for x in range(x0, x1 + 1):
        for y in range(y0, y1 + 1):
            m.b.pop((x, y, z), None)


# ---------------------------------------------------------------------------------------------
# Modules
# ---------------------------------------------------------------------------------------------


def m_wall(p, corner=False):
    m = Module(HEIGHTS["corner" if corner else "wall"])
    floor(m, p)
    m.fill(0, 1, 0, 7, 7, 1, p["wall"])
    m.fill(0, 1, 0, 7, 1, 0, p["trim"])
    if corner:
        m.fill(6, 1, 0, 7, 7, 7, p["wall"])
        m.fill(7, 1, 0, 7, 1, 7, p["trim"])
    # Wall walk, parapet and lights on the inner face.
    m.fill(0, 8, 0, 7, 8, 2, p["floor"])
    crenellate(m, p, 9, [(x, 0) for x in range(8)])
    if corner:
        m.fill(5, 8, 0, 7, 8, 7, p["floor"])
        crenellate(m, p, 9, [(7, z) for z in range(1, 8)])
    for x in range(0, 8, 3):
        m.set(x, 6, 1, p["wall2"])
    m.set(3, 5, 2, lantern(p, True))
    m.set(4, 4, 2, p["rail"])
    m.set(3, 1, 2, "minecraft:ladder[facing=south,waterlogged=false]")
    for y in range(2, 8):
        m.set(3, y, 2, "minecraft:ladder[facing=south,waterlogged=false]")
    return m


def m_tower(p):
    m = Module(HEIGHTS["tower"])
    floor(m, p)
    m.ring(0, 0, 7, 7, 1, 14, p["wall"])
    for y in (1, 7, 14):
        m.ring(0, 0, 7, 7, y, y, p["trim"])
    for x, z in ((0, 0), (7, 0), (0, 7), (7, 7)):
        m.fill(x, 1, z, x, 15, z, p["pillar"] if "log" not in p["pillar"] else p["pillar"] + "[axis=y]")
    door_gap(m, 1, 3, 3, 4, 0)
    door_gap(m, 1, 3, 3, 4, 7)
    door_gap(m, 1, 3, 0, 0, 3)
    door_gap(m, 1, 3, 7, 7, 4)
    for y in (4, 10):
        for x, z in ((3, 0), (4, 7), (0, 4), (7, 3)):
            m.set(x, y, z, p["glass"])
    m.fill(1, 7, 1, 6, 7, 6, p["plank"])
    m.fill(1, 14, 1, 6, 14, 6, p["floor"])
    for y in range(1, 15):
        m.set(6, y, 6, "minecraft:ladder[facing=north,waterlogged=false]")
    m.b.pop((6, 7, 6))
    m.b.pop((6, 14, 6))
    m.set(6, 7, 6, "minecraft:ladder[facing=north,waterlogged=false]")
    m.set(6, 14, 6, "minecraft:ladder[facing=north,waterlogged=false]")
    crenellate(m, p, 15, [(x, 0) for x in range(8)] + [(7, z) for z in range(1, 8)] +
               [(x, 7) for x in range(6, -1, -1)] + [(0, z) for z in range(6, 0, -1)])
    m.set(3, 6, 3, lantern(p, True))
    m.set(4, 13, 4, lantern(p, True))
    m.set(3, 15, 3, lantern(p))
    m.set(4, 16, 4, p["accent"] if p["accent"] != "minecraft:glow_lichen" else p["light"])
    return m


def m_hall(p):
    m = Module(HEIGHTS["hall"])
    floor(m, p)
    m.ring(0, 0, 7, 7, 1, 5, p["wall"])
    m.ring(0, 0, 7, 7, 1, 1, p["trim"])
    for x, z in ((0, 0), (7, 0), (0, 7), (7, 7)):
        m.fill(x, 1, z, x, 5, z, p["pillar"] if "log" not in p["pillar"] else p["pillar"] + "[axis=y]")
    door_gap(m, 1, 3, 3, 4, 0)
    for z in (2, 5):
        m.set(0, 3, z, p["glass"])
        m.set(7, 3, z, p["glass"])
    m.set(2, 3, 7, p["glass"])
    m.set(5, 3, 7, p["glass"])
    m.fill(0, 6, 0, 7, 6, 7, p["plank"])
    pitched_roof(m, p, 7)
    m.set(3, 5, 4, lantern(p, True))
    m.set(1, 1, 6, "minecraft:barrel[facing=up,open=false]", {"id": "minecraft:barrel", "LootTable": p["loot"]})
    m.set(6, 1, 6, "minecraft:crafting_table")
    m.set(6, 1, 1, slab(p["crenel"]))
    return m


def m_courtyard(p):
    m = Module(HEIGHTS["courtyard"])
    floor(m, p)
    m.fill(3, 1, 3, 4, 1, 4, p["trim"])
    m.set(3, 2, 3, p["rail"])
    m.set(3, 3, 3, lantern(p))
    for x, z in ((1, 1), (6, 6)):
        m.set(x, 1, z, "minecraft:moss_block" if p["decay"] else "minecraft:grass_block[snowy=false]")
        m.set(x, 2, z, "minecraft:azalea" if p["decay"] else "minecraft:spruce_sapling[stage=0]")
    return m


def m_terrace(p):
    m = Module(HEIGHTS["terrace"])
    m.fill(0, 0, 0, 7, 0, 7, p["found"])
    m.fill(1, 0, 1, 6, 0, 6, p["floor"])
    for x, z in ((0, 0), (7, 0), (0, 7), (7, 7)):
        m.set(x, 1, z, p["rail"])
        m.set(x, 2, z, lantern(p))
    return m


def m_gatehouse(p):
    m = Module(HEIGHTS["gatehouse"])
    floor(m, p)
    for x0 in (0, 6):
        m.fill(x0, 1, 0, x0 + 1, 10, 7, p["wall"])
        m.fill(x0, 1, 0, x0 + 1, 1, 7, p["trim"])
    m.fill(2, 6, 0, 5, 9, 1, p["wall"])
    m.fill(2, 6, 6, 5, 9, 7, p["wall"])
    m.fill(2, 9, 0, 5, 9, 7, p["floor"])
    m.fill(0, 10, 0, 7, 10, 7, p["floor"])
    crenellate(m, p, 11, [(x, 0) for x in range(8)] + [(x, 7) for x in range(8)])
    # Arch over the gate.
    m.set(2, 5, 0, stairs(p["roof"] if not p["roof"].endswith("copper") else "minecraft:stone_brick", "east", "top"))
    m.set(5, 5, 0, stairs(p["roof"] if not p["roof"].endswith("copper") else "minecraft:stone_brick", "west", "top"))
    m.fill(2, 1, 0, 2, 4, 0, p["pillar"] if "log" not in p["pillar"] else p["pillar"] + "[axis=y]")
    m.fill(5, 1, 0, 5, 4, 0, p["pillar"] if "log" not in p["pillar"] else p["pillar"] + "[axis=y]")
    m.fill(2, 0, 0, 5, 0, 7, p["floor"])
    m.set(1, 4, 0, lantern(p))
    m.set(6, 4, 0, lantern(p))
    m.set(3, 5, 3, lantern(p, True))
    m.set(4, 12, 4, p["accent"] if p["accent"] != "minecraft:glow_lichen" else p["light"])
    return m


def m_stair(p):
    m = Module(HEIGHTS["stair"])
    m.fill(0, 0, 0, 7, 0, 7, p["found"])
    # Rises 6 blocks from the south edge (walking y=1) to the north edge (walking y=7).
    for k in range(6):
        z = 7 - k
        y = k + 1
        if y > 1:
            m.fill(1, 1, z, 6, y - 1, z, p["found"])
        m.fill(1, y, z, 6, y, z, stairs(p["roof"] if not p["roof"].endswith("copper") else "minecraft:stone_brick", "north"))
    m.fill(1, 1, 0, 6, 6, 1, p["found"])
    m.fill(1, 6, 0, 6, 6, 1, p["floor"])
    for z in range(8):
        top = min(7, 8 - z)
        m.fill(0, 1, z, 0, top, z, p["wall"])
        m.fill(7, 1, z, 7, top, z, p["wall"])
        m.set(0, top + 1, z, p["rail"])
        m.set(7, top + 1, z, p["rail"])
    m.set(0, 9, 1, lantern(p))
    m.set(7, 9, 1, lantern(p))
    return m


def m_span(p, pier=False):
    m = Module(HEIGHTS["pier" if pier else "span"])
    m.fill(0, 0, 0, 7, 0, 7, p["deck"])
    m.fill(1, 0, 0, 6, 0, 7, p["floor"])
    for x in (0, 7):
        m.fill(x, 1, 0, x, 1, 7, p["rail"])
        m.set(x, 0, 0, p["trim"])
        m.set(x, 0, 7, p["trim"])
    if pier:
        m.fill(2, 0, 2, 5, 0, 5, p["pillar"] if "log" not in p["pillar"] else p["pillar"] + "[axis=y]")
        for x in (0, 7):
            m.set(x, 1, 3, p["wall"])
            m.set(x, 2, 3, p["wall"])
            m.set(x, 3, 3, lantern(p))
    else:
        m.set(0, 2, 0, lantern(p))
        m.set(7, 2, 7, lantern(p))
    return m


def m_sanctum(p, theme):
    m = Module(HEIGHTS["sanctum"])
    floor(m, p)
    pillar = p["pillar"] if "log" not in p["pillar"] else p["pillar"] + "[axis=y]"
    if theme == "cliffside_fortress":
        # A keep: thick hollow block with a hall below and a lookout on top.
        m.ring(0, 0, 7, 7, 1, 13, p["wall"])
        m.ring(0, 0, 7, 7, 1, 1, p["trim"])
        m.ring(0, 0, 7, 7, 13, 13, p["trim"])
        door_gap(m, 1, 3, 3, 4, 0)
        m.fill(1, 7, 1, 6, 7, 6, p["plank"])
        m.fill(1, 13, 1, 6, 13, 6, p["floor"])
        crenellate(m, p, 14, [(x, 0) for x in range(8)] + [(7, z) for z in range(1, 8)] +
                   [(x, 7) for x in range(6, -1, -1)] + [(0, z) for z in range(6, 0, -1)])
        for y in range(1, 14):
            m.set(1, y, 6, "minecraft:ladder[facing=north,waterlogged=false]")
        for y in (4, 10):
            for x in (2, 5):
                m.set(x, y, 7, p["glass"])
        m.set(3, 6, 3, lantern(p, True))
        m.set(4, 1, 5, "minecraft:chest[facing=north,type=single,waterlogged=false]", {"id": "minecraft:chest", "LootTable": p["loot"]})
        m.fill(3, 14, 3, 4, 15, 4, p["accent"])
    elif theme == "mountain_temple":
        m.fill(1, 1, 1, 6, 1, 6, p["trim"])
        m.fill(2, 2, 2, 5, 2, 5, p["wall2"])
        for x, z in ((1, 1), (6, 1), (1, 6), (6, 6)):
            m.fill(x, 2, z, x, 9, z, pillar)
        m.fill(0, 10, 0, 7, 10, 7, p["wall"])
        for k in range(3):
            y = 11 + k
            for x in range(k, 8 - k):
                m.set(x, y, k, stairs(p["roof"], "south"))
                m.set(x, y, 7 - k, stairs(p["roof"], "north"))
            for z in range(k + 1, 7 - k):
                m.set(k, y, z, stairs(p["roof"], "east"))
                m.set(7 - k, y, z, stairs(p["roof"], "west"))
        m.fill(3, 14, 3, 4, 14, 4, p["roof_top"])
        m.set(3, 15, 3, p["accent"])
        m.set(3, 3, 3, "minecraft:bell[attachment=floor,facing=north,powered=false]")
        m.set(4, 3, 4, lantern(p))
        m.set(3, 9, 4, lantern(p, True))
        m.set(4, 3, 3, "minecraft:chest[facing=north,type=single,waterlogged=false]", {"id": "minecraft:chest", "LootTable": p["loot"]})
    elif theme == "valley_bridge":
        m.ring(1, 1, 6, 6, 1, 8, p["wall"])
        door_gap(m, 1, 3, 3, 4, 1)
        door_gap(m, 1, 3, 3, 4, 6)
        pitched_roof(m, p, 9, 1, 6, 1, 6)
        m.set(3, 7, 3, lantern(p, True))
    else:  # underlands ruin altar
        m.fill(1, 1, 1, 6, 1, 6, p["trim"])
        m.fill(2, 2, 2, 5, 2, 5, p["floor"])
        m.fill(3, 3, 3, 4, 3, 4, "minecraft:crying_obsidian")
        for x, z, top in ((1, 1, 12), (6, 1, 8), (1, 6, 6), (6, 6, 13)):
            m.fill(x, 2, z, x, top, z, pillar)
            m.set(x, top + 1, z, p["light"])
        m.set(3, 4, 4, "minecraft:chest[facing=north,type=single,waterlogged=false]", {"id": "minecraft:chest", "LootTable": p["loot"]})
        for x in range(8):
            if x % 3 == 0:
                m.set(x, 1, 0, p["rail"])
    return m


def build(theme):
    p = THEMES[theme]
    mods = {
        "gatehouse": m_gatehouse(p), "wall": m_wall(p), "corner": m_wall(p, True), "tower": m_tower(p),
        "hall": m_hall(p), "courtyard": m_courtyard(p), "stair": m_stair(p), "span": m_span(p),
        "pier": m_span(p, True), "sanctum": m_sanctum(p, theme), "terrace": m_terrace(p),
    }
    if p["decay"]:
        for name, m in mods.items():
            decay(m, p, random.Random(hash_name(theme + name)))
    return mods


def hash_name(s):
    h = 1469598103934665603
    for c in s.encode():
        h = ((h ^ c) * 1099511628211) & 0xFFFFFFFFFFFFFFFF
    return h


def decay(m, p, rng):
    """Ruins: walls broken off at uneven heights (no floating blocks), a few holes, moss and lichen."""
    cut = {}
    for bx in range(0, 8, 2):
        for bz in range(0, 8, 2):
            h = int(m.h * (0.35 + 0.6 * rng.random()))
            for x in (bx, bx + 1):
                for z in (bz, bz + 1):
                    cut[(x, z)] = max(2, h)
    for (x, y, z), s in list(m.b.items()):
        if y <= 1:
            continue
        if y > cut[(x, z)] or (y < cut[(x, z)] - 1 and rng.random() < p["decay"] * 0.25):
            del m.b[(x, y, z)]
            m.nbt.pop((x, y, z), None)
        elif s == p["wall"] and rng.random() < 0.25:
            m.b[(x, y, z)] = "minecraft:mossy_cobblestone"
    # Anything left hanging over air after the cuts comes down too.
    for y in range(2, m.h):
        for (x, yy, z) in [k for k in m.b if k[1] == y]:
            if (x, y - 1, z) not in m.b and "lichen" not in m.b[(x, y, z)]:
                supported = any((x + dx, y, z + dz) in m.b and (x + dx, y - 1, z + dz) in m.b for dx, dz in ((1, 0), (-1, 0), (0, 1), (0, -1)))
                if not supported:
                    del m.b[(x, y, z)]
                    m.nbt.pop((x, y, z), None)
    for (x, y, z), s in list(m.b.items()):
        if y >= 1 and s in (p["wall"], "minecraft:mossy_cobblestone") and rng.random() < 0.12:
            for dx, dz, face in ((1, 0, "west"), (-1, 0, "east"), (0, 1, "north"), (0, -1, "south")):
                q = (x + dx, y, z + dz)
                if 0 <= q[0] < 8 and 0 <= q[2] < 8 and q not in m.b:
                    m.b[q] = _lichen(face)
                    break


def _lichen(face):
    props = {k: "false" for k in ("down", "east", "north", "south", "up", "west", "waterlogged")}
    props[face] = "true"
    return "minecraft:glow_lichen[" + ",".join(f"{k}={v}" for k, v in sorted(props.items())) + "]"


def parse_state(s):
    if "[" not in s:
        return {"Name": s}
    name, rest = s.split("[", 1)
    props = dict(kv.split("=") for kv in rest.rstrip("]").split(","))
    return {"Name": name, "Properties": props}


def to_nbt(m):
    palette = []
    index = {}
    blocks = []

    def idx(state):
        if state not in index:
            index[state] = len(palette)
            palette.append(parse_state(state))
        return index[state]

    for y in range(m.h):
        for z in range(8):
            for x in range(8):
                s = m.b.get((x, y, z), "minecraft:air")
                e = {"pos": [Int(x), Int(y), Int(z)], "state": Int(idx(s))}
                if (x, y, z) in m.nbt:
                    e["nbt"] = dict(m.nbt[(x, y, z)])
                blocks.append(e)
    return {"DataVersion": Int(DATA_VERSION), "size": [Int(8), Int(m.h), Int(8)], "palette": palette,
            "blocks": blocks, "entities": []}


def main(out_dir):
    total = 0
    for theme in THEMES:
        os.makedirs(os.path.join(out_dir, theme), exist_ok=True)
        for name, m in build(theme).items():
            write_nbt(os.path.join(out_dir, theme, name + ".nbt"), to_nbt(m))
            total += 1
    print(f"wrote {total} modules to {out_dir}")


if __name__ == "__main__":
    main(sys.argv[1])
