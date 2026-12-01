"""Shared definitions for the Overboost (overboost_v1.onnx) training pipeline.

Overboost turns a local elevation patch, a theme tag and a seeded latent field into a mega-structure
blueprint: a 16x16 grid of 8x8-block cells, each holding a module class, a rotation and a floor level.

Everything here must agree with the Java side
(src/main/java/com/github/xandergos/terraindiffusionmc/overboost/Overboost.java):
  * elevation input  [B, 1, 32, 32]  heights sampled every 4 blocks over the 128x128 block patch,
                                      encoded as clip((h - anchorY) / TIER, -10, 10) / 10
  * theme input      [B, 4]          one-hot, THEMES order
  * latent input     [B, 4, 16, 16]  standard normal, seeded from (worldSeed, chunkX, chunkZ)
  * module_logits    [B, 12, 16, 16]
  * rotation_logits  [B, 4, 16, 16]  0 = north (-z), 1 = east (+x), 2 = south (+z), 3 = west (-x)
  * level            [B, 1, 16, 16]  floor level in tiers (TIER blocks) relative to anchorY
"""
import numpy as np

GRID = 16          # cells per side
CELL = 8           # blocks per cell
SAMPLES = 32       # elevation samples per side (every 4 blocks)
TIER = 6           # blocks per level tier
BATCH = 8          # fixed ONNX batch size
LATENT_CH = 4

THEMES = ["cliffside_fortress", "mountain_temple", "valley_bridge", "underlands_ruin"]

MODULES = [
    "empty",       # 0
    "gatehouse",   # 1  door faces the rotation
    "wall",        # 2  wall along the edge the rotation faces
    "corner",      # 3  walls along the rotation edge and the next clockwise edge
    "tower",       # 4
    "hall",        # 5  door faces the rotation
    "courtyard",   # 6
    "stair",       # 7  climbs one tier toward the rotation
    "span",        # 8  bridge deck along the rotation axis
    "pier",        # 9  bridge deck with a pier the foundation processor extends to rock
    "sanctum",     # 10 the centrepiece: keep, shrine or altar
    "terrace",     # 11 open platform with railings
]
M = {name: i for i, name in enumerate(MODULES)}
DIRS = [(0, -1), (1, 0), (0, 1), (-1, 0)]  # (dx, dz) for N, E, S, W; grid index is [z, x]


def box_blur(a, r=1):
    """Separable box blur with edge clamping, works on [..., H, W]."""
    out = a.astype(np.float32)
    for axis in (-1, -2):
        acc = np.zeros_like(out)
        for d in range(-r, r + 1):
            idx = np.clip(np.arange(out.shape[axis]) + d, 0, out.shape[axis] - 1)
            acc += np.take(out, idx, axis=axis)
        out = acc / (2 * r + 1)
    return out


def cell_tops(h_tiers):
    """Max of each 2x2 sample block: the highest ground in each cell, in tiers. [32,32] -> [16,16]."""
    return h_tiers.reshape(GRID, 2, GRID, 2).max(axis=(1, 3))


def encode_elevation(h_tiers):
    return np.clip(h_tiers, -10, 10) / 10.0


def decode_elevation(enc):
    return enc * 10.0


# ---------------------------------------------------------------------------------------------
# Synthetic terrain, in tiers relative to the anchor
# ---------------------------------------------------------------------------------------------

def fbm(rng, n=SAMPLES, octaves=4, base=4):
    out = np.zeros((n, n), np.float32)
    amp = 1.0
    for o in range(octaves):
        res = base * (2 ** o)
        coarse = rng.normal(size=(res + 1, res + 1)).astype(np.float32)
        xs = np.linspace(0, res, n)
        i0 = np.clip(np.floor(xs).astype(int), 0, res - 1)
        t = xs - i0
        t = t * t * (3 - 2 * t)
        a = coarse[i0][:, i0] * (1 - t)[None, :] + coarse[i0][:, i0 + 1] * t[None, :]
        b = coarse[i0 + 1][:, i0] * (1 - t)[None, :] + coarse[i0 + 1][:, i0 + 1] * t[None, :]
        out += amp * (a * (1 - t)[:, None] + b * t[:, None])
        amp *= 0.5
    return out


def synth_terrain(rng, theme):
    n = SAMPLES
    zz, xx = np.mgrid[0:n, 0:n].astype(np.float32)
    noise = fbm(rng) * rng.uniform(0.3, 1.2)
    if theme == 0:  # cliff: a step along a random line, plateau on one side
        ang = rng.uniform(0, 2 * np.pi)
        off = rng.uniform(-6, 6)
        d = (xx - n / 2) * np.cos(ang) + (zz - n / 2) * np.sin(ang) - off
        step = rng.uniform(3, 9)
        sharp = rng.uniform(0.8, 3.0)
        h = step / (1 + np.exp(-d / sharp)) - step * 0.6
        h += rng.uniform(-0.08, 0.08) * d  # tilt
    elif theme == 1:  # peak
        cx, cz = n / 2 + rng.uniform(-5, 5), n / 2 + rng.uniform(-5, 5)
        r = np.hypot(xx - cx, zz - cz)
        height = rng.uniform(4, 11)
        width = rng.uniform(7, 16)
        h = height * np.exp(-(r / width) ** rng.uniform(1.2, 2.2)) - height * 0.85
        noise *= 0.6
    elif theme == 2:  # valley along x or z
        axis = rng.integers(2)
        ang = rng.uniform(-0.25, 0.25)
        across = (zz - n / 2) if axis == 0 else (xx - n / 2)
        along = (xx - n / 2) if axis == 0 else (zz - n / 2)
        d = across * np.cos(ang) + along * np.sin(ang) + rng.uniform(-3, 3)
        # The trough runs along `along`; the bridge crosses it along `across`.
        depth = rng.uniform(3, 10)
        width = rng.uniform(4, 12)
        h = -depth * np.exp(-(d / width) ** 2) + rng.uniform(0, 1.5)
    else:  # underlands cavern floor: flat with mounds
        h = fbm(rng, base=3) * rng.uniform(0.3, 1.0)
        noise *= 0.25
    h = h + noise
    # Anchor: the encoded patch is relative to the mean of the four centre samples.
    h -= h[15:17, 15:17].mean()
    return h.astype(np.float32)


# ---------------------------------------------------------------------------------------------
# The teacher: a hand-written blueprint designer the network learns to imitate.
# ---------------------------------------------------------------------------------------------

def _empty():
    return (np.zeros((GRID, GRID), np.int64), np.zeros((GRID, GRID), np.int64), np.zeros((GRID, GRID), np.float32))


def _facing_out(cells, z, x):
    """Rotation of the side of (z, x) that borders a cell outside `cells` (first found, N E S W)."""
    for r, (dx, dz) in enumerate(DIRS):
        nz, nx = z + dz, x + dx
        if not (0 <= nz < GRID and 0 <= nx < GRID) or not cells[nz, nx]:
            return r
    return 0


def _latent_rot(lat, z, x):
    v = [lat[2, z, x], lat[3, z, x], -lat[2, z, x], -lat[3, z, x]]
    return int(np.argmax(v))


def teacher(h, theme, latent):
    """h: [32,32] tiers; latent: [4,16,16]. Returns (classes, rotations, levels) on the 16x16 grid."""
    cls, rot, lev = _empty()
    tops = cell_tops(h)
    lat = box_blur(latent, 1) * 1.7  # smooth so choices are spatially coherent and learnable
    g = latent.mean(axis=(1, 2)) * 4.0  # global knobs, roughly N(0, 1)
    zz, xx = np.mgrid[0:GRID, 0:GRID]
    if theme == 0:
        _fortress(tops, lat, g, cls, rot, lev, zz, xx)
    elif theme == 1:
        _temple(tops, lat, g, cls, rot, lev, zz, xx)
    elif theme == 2:
        _bridge(tops, lat, g, cls, rot, lev, zz, xx)
    else:
        _ruin(tops, lat, g, cls, rot, lev, zz, xx)
    lev[cls == 0] = 0.0
    rot[cls == 0] = 0
    return cls, rot, lev


def _rect_perimeter(cls, rot, lev, tops, z0, x0, h_, w_, corner_kind):
    inside = np.zeros((GRID, GRID), bool)
    inside[z0:z0 + h_, x0:x0 + w_] = True
    for z in range(z0, z0 + h_):
        for x in range(x0, x0 + w_):
            edge_n, edge_s = z == z0, z == z0 + h_ - 1
            edge_w, edge_e = x == x0, x == x0 + w_ - 1
            if (edge_n or edge_s) and (edge_w or edge_e):
                cls[z, x] = corner_kind
                # corner: rotation r has walls on r and r+1 (clockwise)
                rot[z, x] = {(True, False, True, False): 3, (True, False, False, True): 0,
                             (False, True, False, True): 1, (False, True, True, False): 2}[(edge_n, edge_s, edge_w, edge_e)]
            elif edge_n or edge_s or edge_w or edge_e:
                cls[z, x] = M["wall"]
                rot[z, x] = 0 if edge_n else 2 if edge_s else 3 if edge_w else 1
    return inside


def _fortress(tops, lat, g, cls, rot, lev, zz, xx):
    # High side: direction whose half of the patch is highest.
    halves = [tops[:8].mean(), tops[:, 8:].mean(), tops[8:].mean(), tops[:, :8].mean()]
    hi = int(np.argmax(halves))
    lo = (hi + 2) % 4
    w_ = int(np.clip(round(6 + 1.2 * g[0]), 5, 9))
    h_ = int(np.clip(round(6 + 1.2 * g[1]), 5, 9))
    # Centre the compound on the high side, its far wall a cell or two short of the patch edge.
    cz, cx = 8, 8
    dx, dz = DIRS[hi]
    cz += dz * 2
    cx += dx * 2
    z0 = int(np.clip(cz - h_ // 2, 1, GRID - 1 - h_))
    x0 = int(np.clip(cx - w_ // 2, 1, GRID - 1 - w_))
    inside = _rect_perimeter(cls, rot, lev, tops, z0, x0, h_, w_, M["tower"] if g[2] > -0.6 else M["corner"])
    interior = inside.copy()
    interior[z0, :] = interior[z0 + h_ - 1, :] = False
    interior[:, x0] = interior[:, x0 + w_ - 1] = False
    # Gate in the middle of the wall that faces the high side (away from the drop).
    gdx, gdz = DIRS[hi]
    if gdz == -1:
        gz, gx = z0, x0 + w_ // 2
    elif gdz == 1:
        gz, gx = z0 + h_ - 1, x0 + w_ // 2
    elif gdx == 1:
        gz, gx = z0 + h_ // 2, x0 + w_ - 1
    else:
        gz, gx = z0 + h_ // 2, x0
    cls[gz, gx] = M["gatehouse"]
    rot[gz, gx] = hi
    # Mid-wall towers on long walls.
    if w_ >= 7 and g[3] > -0.3:
        for z in (z0, z0 + h_ - 1):
            x = x0 + w_ // 2 + (1 if (z, x0 + w_ // 2) == (gz, gx) else 0)
            if cls[z, x] == M["wall"] and (z, x) != (gz, gx):
                cls[z, x] = M["tower"]
    # Interior: keep on the highest cell, halls and courtyards from the latent.
    iz, ix = np.nonzero(interior)
    keep = int(np.argmax(tops[iz, ix] - 0.02 * (np.abs(iz - 8) + np.abs(ix - 8))))
    for k in range(len(iz)):
        z, x = iz[k], ix[k]
        if k == keep:
            cls[z, x] = M["sanctum"]
            rot[z, x] = lo
        elif lat[1, z, x] > -0.15:
            cls[z, x] = M["hall"]
            rot[z, x] = _latent_rot(lat, z, x)
        else:
            cls[z, x] = M["courtyard"]
    base = np.median(tops[inside])
    lev[inside] = np.clip(np.round(tops[inside]), base - 2, base + 3)
    # The gate sits on the ground in front of it.
    lev[gz, gx] = np.round(tops[gz, gx])


def _temple(tops, lat, g, cls, rot, lev, zz, xx):
    sm = box_blur(tops, 1)
    best, sz, sx = -1e9, 7, 7
    for z in range(4, 11):
        for x in range(4, 11):
            v = sm[z:z + 2, x:x + 2].sum()
            if v > best:
                best, sz, sx = v, z, x
    summit = np.round(tops[sz:sz + 2, sx:sx + 2].max())
    for z in range(sz - 2, sz + 4):
        for x in range(sx - 2, sx + 4):
            ring = max(max(sz - z, z - (sz + 1)), max(sx - x, x - (sx + 1)))
            if ring <= 0:
                cls[z, x] = M["sanctum"]
                lev[z, x] = summit
                rot[z, x] = 0
            elif ring == 1:
                cls[z, x] = M["terrace"]
                lev[z, x] = summit - 1
            else:
                corner = (z in (sz - 2, sz + 3)) and (x in (sx - 2, sx + 3))
                if corner:
                    cls[z, x] = M["tower"]
                elif lat[1, z, x] > 0.2:
                    cls[z, x] = M["hall"]
                elif lat[0, z, x] > -0.5:
                    cls[z, x] = M["terrace"]
                else:
                    continue
                lev[z, x] = min(summit - 2, max(np.round(tops[z, x]), summit - 3))
    # Rotations for halls and towers in ring 2: face away from the sanctum.
    for z in range(GRID):
        for x in range(GRID):
            if cls[z, x] in (M["hall"], M["tower"]):
                dz, dx = z - (sz + 0.5), x - (sx + 0.5)
                rot[z, x] = (2 if dz > 0 else 0) if abs(dz) >= abs(dx) else (1 if dx > 0 else 3)
    # Grand stair down the gentlest side to a gatehouse.
    sides = []
    for r, (dx, dz) in enumerate(DIRS):
        z = (sz + 0.5) + dz * 4.5
        x = (sx + 0.5) + dx * 4.5
        zi, xi = int(np.clip(z, 0, 15)), int(np.clip(x, 0, 15))
        sides.append(tops[zi, xi] + 0.3 * lat[2, zi, xi])
    r = int(np.argmin(sides))
    dx, dz = DIRS[r]
    # Stair column/row through the middle of the sanctum's side (pick the left of the two).
    if dz != 0:
        x = sx
        z = sz - 2 if dz == -1 else sz + 3
    else:
        z = sz
        x = sx - 2 if dx == -1 else sx + 3
    level = summit - 2
    length = int(np.clip(round(2.5 + 0.8 * g[0] + 0.3 * (summit - tops[int(np.clip(z + 3 * dz, 0, 15)), int(np.clip(x + 3 * dx, 0, 15))])), 2, 4))
    room = 0
    while 0 <= z + (room + 1) * dz < GRID and 0 <= x + (room + 1) * dx < GRID:
        room += 1
    length = max(1, min(length, room))
    for _ in range(length):
        if not (0 <= z < GRID and 0 <= x < GRID):
            break
        cls[z, x] = M["stair"]
        rot[z, x] = (r + 2) % 4  # climbs back toward the sanctum
        level -= 1
        lev[z, x] = level
        z += dz
        x += dx
    if 0 <= z < GRID and 0 <= x < GRID:
        cls[z, x] = M["gatehouse"]
        rot[z, x] = r
        lev[z, x] = level


def _bridge(tops, lat, g, cls, rot, lev, zz, xx):
    mid = slice(6, 10)
    px = tops[mid, :].mean(axis=0)  # profile along x
    pz = tops[:, mid].mean(axis=1)  # profile along z

    def depth(p):
        return min(p[:8].max(), p[8:].max()) - p[4:12].min()

    along_x = depth(px) >= depth(pz)
    p = px if along_x else pz
    a = int(np.argmax(p[:7])) if p[:7].size else 0
    b = 9 + int(np.argmax(p[9:]))
    a = max(3, min(a, 6))
    b = min(12, max(b, 9))
    deck = np.round(min(p[a], p[b]))
    width_rows = [7, 8] if g[0] < 0.8 else [6, 7, 8]
    axis_rot = 1 if along_x else 2
    for i in range(a, b + 1):
        for j in width_rows:
            z, x = (j, i) if along_x else (i, j)
            ground = tops[z, x]
            if i in (a, b):
                cls[z, x] = M["tower"]
            elif deck - ground >= 2 and (i - a) % (3 if g[1] > 0 else 2) == 0:
                cls[z, x] = M["pier"]
            else:
                cls[z, x] = M["span"]
            rot[z, x] = axis_rot
            lev[z, x] = deck
    # Plazas beyond each end and a gatehouse on the lower end.
    ends = [(a - 1, -1), (b + 1, 1)]
    low_end = 0 if p[a] <= p[b] else 1
    for k, (i, sgn) in enumerate(ends):
        if not (0 <= i < GRID):
            continue
        for j in width_rows + [width_rows[0] - 1, width_rows[-1] + 1]:
            z, x = (j, i) if along_x else (i, j)
            if not (0 <= z < GRID and 0 <= x < GRID):
                continue
            cls[z, x] = M["terrace"]
            lev[z, x] = np.round(max(tops[z, x], deck - 1))
        i2 = i + sgn
        if k == low_end and 0 <= i2 < GRID:
            j = width_rows[0]
            z, x = (j, i2) if along_x else (i2, j)
            cls[z, x] = M["gatehouse"]
            rot[z, x] = (1 if sgn > 0 else 3) if along_x else (2 if sgn > 0 else 0)
            lev[z, x] = np.round(tops[z, x])
        elif 0 <= i2 < GRID and lat[0, 8, 8] > -0.3:
            for j in width_rows:
                z, x = (j, i2) if along_x else (i2, j)
                cls[z, x] = M["hall"]
                rot[z, x] = (1 if sgn > 0 else 3) if along_x else (2 if sgn > 0 else 0)
                lev[z, x] = np.round(tops[z, x])


def _ruin(tops, lat, g, cls, rot, lev, zz, xx):
    r = np.hypot(zz - 7.5, xx - 7.5)
    field = lat[0] * 0.8 - (r / (3.4 + 0.4 * g[0])) ** 2 + 1.0
    occ = field > 0
    # Keep the component holding the centre.
    seen = np.zeros_like(occ)
    stack = [(7, 7)] if occ[7, 7] else []
    if not stack:
        occ[7:9, 7:9] = True
        stack = [(7, 7)]
    while stack:
        z, x = stack.pop()
        if seen[z, x] or not occ[z, x]:
            continue
        seen[z, x] = True
        for dx, dz in DIRS:
            nz, nx = z + dz, x + dx
            if 0 <= nz < GRID and 0 <= nx < GRID:
                stack.append((nz, nx))
    occ = seen
    for z in range(GRID):
        for x in range(GRID):
            if not occ[z, x]:
                continue
            border = any(not (0 <= z + dz < GRID and 0 <= x + dx < GRID) or not occ[z + dz, x + dx] for dx, dz in DIRS)
            if border:
                if lat[3, z, x] > 0.55:
                    cls[z, x] = M["tower"]
                else:
                    cls[z, x] = M["wall"]
                    rot[z, x] = _facing_out(occ, z, x)
            elif lat[1, z, x] > 0.25:
                cls[z, x] = M["hall"]
                rot[z, x] = _latent_rot(lat, z, x)
            elif lat[1, z, x] < -0.45:
                cls[z, x] = M["terrace"]
            else:
                cls[z, x] = M["courtyard"]
    cls[7:9, 7:9][occ[7:9, 7:9]] = M["sanctum"]
    # Gate: the border wall cell closest to the south edge centre.
    best, gz, gx = 1e9, None, None
    for z in range(GRID):
        for x in range(GRID):
            if cls[z, x] == M["wall"] and rot[z, x] == 2:
                d = abs(x - 7.5) - z * 2
                if d < best:
                    best, gz, gx = d, z, x
    if gz is not None:
        cls[gz, gx] = M["gatehouse"]
        rot[gz, gx] = 2
    base = np.median(tops[occ])
    lev[occ] = np.clip(np.round(tops[occ]), base - 1, base + 1)
