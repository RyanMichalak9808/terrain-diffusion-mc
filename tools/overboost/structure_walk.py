"""Walkability check for a /td-overboost dump: from the gatehouse, which modules can a player reach?

    python structure_walk.py <name>.vox <name>.trail.json

Walks on 4-neighbours from just outside the gatehouse door (feet at the gate floor + 1), steps up
one block, drops up to three, climbs ladders. A module counts as reached when any walkable spot
inside its 8x8 cell sits within one block of its floor's walking level (stairs count at either end).
Prints the share of modules reached and lists the rest.
"""
import json
import os
import sys
from collections import deque

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from render import read_vox  # noqa: E402
from vault_walk import passable  # noqa: E402

NAMES = ["empty", "gatehouse", "wall", "corner", "tower", "hall", "courtyard", "stair", "span", "pier", "sanctum", "terrace"]
EXTRA = {"snow", "spruce_sapling", "azalea", "dead_bush", "short_dry_grass", "tall_dry_grass", "bush", "leaf_litter",
         "wildflowers", "firefly_bush", "dandelion", "poppy", "sweet_berry_bush"}


def main():
    names, _, ids, (x0, y0, z0) = read_vox(sys.argv[1])
    plan = json.load(open(sys.argv[2]))
    H, D, W = ids.shape
    pas = np.array([passable(n) or n.split(":")[-1] in EXTRA for n in names])[ids]
    ladder = np.array([n.endswith(":ladder") for n in names])[ids]

    def ok(y, z, x):
        return 0 <= y < H - 1 and 0 <= z < D and 0 <= x < W and pas[y, z, x] and pas[y + 1, z, x]

    def standing(y, z, x):
        return y > 0 and (not pas[y - 1, z, x] or ladder[y, z, x])

    gx, gy, gz, _ = plan["gate"]
    start = (gy + 1 - y0, gz - z0, gx - x0)
    if not ok(*start):
        print("gate spot is blocked")
    seen = {start}
    q = deque([start])
    while q:
        y, z, x = q.popleft()
        nxt = []
        for dz, dx in ((1, 0), (-1, 0), (0, 1), (0, -1)):
            nz, nx = z + dz, x + dx
            for dy in (1, 0, -1, -2, -3):
                ny = y + dy
                if dy == 1 and not (y + 2 < H and pas[y + 2, z, x] or ladder[y, z, x]):
                    continue
                if ok(ny, nz, nx) and standing(ny, nz, nx):
                    nxt.append((ny, nz, nx))
                    break
                if dy <= 0 and not ok(ny, nz, nx):
                    break
        if ladder[y, z, x]:
            for dy in (1, -1):
                if ok(y + dy, z, x):
                    nxt.append((y + dy, z, x))
        for n in nxt:
            if n not in seen:
                seen.add(n)
                q.append(n)
    ox, oz = plan["origin"]
    anchor = plan["anchorY"]
    by_col = {}
    for y, z, x in seen:
        by_col.setdefault((z, x), set()).add(y + y0)
    got, missed = 0, []
    for cx, cz, kind, rot, lvl in plan["modules"]:
        walk = anchor + 6 * lvl + 1
        levels = (walk, walk + 6) if NAMES[kind] == "stair" else (walk,)
        hit = False
        for z in range(oz + cz * 8, oz + cz * 8 + 8):
            for x in range(ox + cx * 8, ox + cx * 8 + 8):
                ys = by_col.get((z - z0, x - x0), ())
                if any(abs(y - w) <= 1 for y in ys for w in levels):
                    hit = True
        if hit:
            got += 1
        else:
            missed.append(f"{NAMES[kind]}@{cx},{cz} L{lvl}")
    print(f"modules reached {got}/{len(plan['modules'])}; missed: {', '.join(missed) or 'none'}")


if __name__ == "__main__":
    main()
