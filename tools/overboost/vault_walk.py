"""Walkability check for a /td-vault dump: can a player get from the gate to every chest?

    python vault_walk.py <dump.vox> <gateX> <gateY> <gateZ>

gateY is the feet level just outside the gate (vault floor + 1), as printed in the
"Abyssal Vault #n built ..." log line. Walks on 4-neighbours, steps up one block, drops up to
three, climbs ladders and swims through water. Prints how many chests and how much of the
vault floor are reachable.
"""
import os
import sys
from collections import deque

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from render import read_vox  # noqa: E402

PASS_EXACT = {"air", "cave_air", "water", "ladder", "cobweb", "light", "glow_lichen", "moss_carpet", "lily_pad",
              "red_mushroom", "brown_mushroom", "short_grass", "fern", "sculk_vein", "spore_blossom",
              "iron_chain", "pale_moss_carpet", "cave_vines", "cave_vines_plant", "hanging_roots", "tall_grass",
              "glow_berries", "small_dripleaf", "pale_hanging_moss", "vine"}


def passable(name):
    b = name.split(":")[-1]
    return b in PASS_EXACT or b.endswith("_carpet")


def main():
    vox = sys.argv[1]
    gx, gy, gz = (int(v) for v in sys.argv[2:5])
    names, cols, ids, (x0, y0, z0) = read_vox(vox)
    H, D, W = ids.shape
    pas = np.array([passable(n) for n in names])[ids]
    water = np.array([n.endswith(":water") for n in names])[ids]
    ladder = np.array([n.endswith(":ladder") for n in names])[ids]
    chest = np.array([n.endswith(":chest") for n in names])[ids]

    def ok(y, z, x):
        return 0 <= y < H - 1 and 0 <= z < D and 0 <= x < W and pas[y, z, x] and pas[y + 1, z, x]

    def standing(y, z, x):
        return y > 0 and (not pas[y - 1, z, x] or water[y, z, x] or ladder[y, z, x] or water[y - 1, z, x])

    start = (gy - y0, gz - z0, gx - x0)
    if not ok(*start):
        print("gate spot is blocked")
        return
    seen = {start}
    q = deque([start])
    while q:
        y, z, x = q.popleft()
        nxt = []
        for dz, dx in ((1, 0), (-1, 0), (0, 1), (0, -1)):
            nz, nx = z + dz, x + dx
            for dy in (1, 0, -1, -2, -3):
                ny = y + dy
                if dy == 1 and not (pas[min(H - 1, y + 2), z, x] or ladder[y, z, x]):
                    continue
                if ok(ny, nz, nx) and standing(ny, nz, nx):
                    nxt.append((ny, nz, nx))
                    break
                if dy <= 0 and not ok(ny, nz, nx):
                    break
        if ladder[y, z, x] or water[y, z, x]:
            for dy in (1, -1):
                if ok(y + dy, z, x):
                    nxt.append((y + dy, z, x))
        for n in nxt:
            if n not in seen:
                seen.add(n)
                q.append(n)
    cy, cz, cx = np.nonzero(chest)
    got = 0
    for y, z, x in zip(cy, cz, cx):
        near = any((y + dy, z + dz, x + dx) in seen for dy in (0, -1, 1) for dz, dx in ((1, 0), (-1, 0), (0, 1), (0, -1)))
        got += near
    cells = {(z, x) for _, z, x in seen}
    print(f"chests reachable {got}/{len(cy)}; walkable columns {len(cells)}")


if __name__ == "__main__":
    main()
