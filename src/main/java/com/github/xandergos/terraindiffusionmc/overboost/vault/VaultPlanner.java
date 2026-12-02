package com.github.xandergos.terraindiffusionmc.overboost.vault;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

/**
 * Overboost's module assembler for Abyssal Vaults: grows a connected compound of underground
 * modules over the patch of cavern floor that is actually open, so the shape and size follow the
 * cave. Pure and deterministic: the same open-floor grid and seed give the same vault.
 *
 * <p>Same rules as the surface blueprints ({@code Blueprint}): one gatehouse door facing out of the
 * compound onto a clear doorstep, every module reachable from it, and a treasure room at the far
 * end. The difference is the scale: a vault lives in a 6x6 grid of 7-block cells (about 37 blocks
 * across), which is what fits on a cavern floor and inside the area a chunk's decoration may write.</p>
 */
public final class VaultPlanner {
    public static final int G = 6;
    /** Cell spacing in blocks; neighbouring cells share their wall line, so a cell is 7 blocks wide. */
    public static final int CELL = 6;
    /** Sides: 0 north (-z), 1 east (+x), 2 south (+z), 3 west (-x). */
    public static final int[] DX = {0, 1, 0, -1};
    public static final int[] DZ = {-1, 0, 1, 0};
    public static final int MIN_CELLS = 4;

    /** Whether a gate may open through {@code side} of {@code cell} (the doorstep outside is clear). */
    public interface DoorstepCheck {
        boolean ok(int cell, int side);
    }

    /** One placed module: its kind, footprint in cells, height and the side it is entered from. */
    public static final class Room {
        public final int id;
        public VaultModule kind;
        public final int x, z, w, d;
        public int height;
        public boolean treasure;
        /** Side of the room the walk from the gate enters through (-1 for the gate room: its gate side). */
        public int entrySide = -1;
        public int depth;

        Room(int id, VaultModule kind, int x, int z, int w, int d) {
            this.id = id;
            this.kind = kind;
            this.x = x;
            this.z = z;
            this.w = w;
            this.d = d;
        }

        public boolean covers(int cx, int cz) {
            return cx >= x && cx < x + w && cz >= z && cz < z + d;
        }
    }

    public static final class Plan {
        public final int[] room = new int[G * G];
        public final List<Room> rooms = new ArrayList<>();
        /** door[c * 4 + side]: an opening from cell c through that side into the neighbouring room. */
        public final boolean[] door = new boolean[G * G * 4];
        public int gateCell = -1, gateSide = -1;
        public VaultPalette palette;
        public int gateStyle;
        public long seed;

        Plan() {
            java.util.Arrays.fill(room, -1);
        }

        public int cells() {
            int n = 0;
            for (int r : room) if (r >= 0) n++;
            return n;
        }

        public Room roomAt(int c) {
            return room[c] < 0 ? null : rooms.get(room[c]);
        }

        public boolean hasDoor(int c, int side) {
            return door[c * 4 + side];
        }

        /** An ASCII sketch of the layout, for logs and the debug command. */
        public String sketch() {
            StringBuilder sb = new StringBuilder();
            for (int z = 0; z < G; z++) {
                for (int x = 0; x < G; x++) {
                    int c = z * G + x;
                    Room r = roomAt(c);
                    char ch = r == null ? '.' : r.kind.shape == VaultModule.Shape.CORRIDOR ? '+' : (char) ('A' + r.id % 26);
                    if (c == gateCell) ch = '@';
                    else if (r != null && r.treasure) ch = '$';
                    sb.append(ch);
                }
                sb.append('\n');
            }
            for (Room r : rooms) sb.append((char) ('A' + r.id % 26)).append('=').append(r.kind.id()).append(' ');
            return sb.toString().trim();
        }
    }

    private VaultPlanner() {
    }

    static boolean in(int x, int z) {
        return x >= 0 && z >= 0 && x < G && z < G;
    }

    /**
     * Grows a vault. {@code openHeight[c]} is how many blocks of open cavern stand over cell c's
     * floor (0 when the cell is not usable: rock, a drop, or water). Returns null when the open
     * floor is too small or no gate can open onto a doorstep.
     */
    public static Plan plan(long seed, int[] openHeight, DoorstepCheck doorstep, int depthBand) {
        SplittableRandom rng = new SplittableRandom(seed);
        Plan p = new Plan();
        p.seed = seed;
        p.palette = VaultPalette.pick(rng, depthBand);
        p.gateStyle = rng.nextInt(3);
        int minH = VaultModule.CORRIDOR.minHeight;
        // Start: the usable cell closest to the middle.
        int start = -1;
        double best = Double.MAX_VALUE;
        for (int c = 0; c < G * G; c++) {
            if (openHeight[c] < VaultModule.TREASURY.minHeight) continue;
            double dd = Math.hypot(c % G - 2.5, c / G - 2.5) + rng.nextDouble() * 0.3;
            if (dd < best) {
                best = dd;
                start = c;
            }
        }
        if (start < 0) return null;
        // Reachable usable area decides the size: a big open floor gets a sprawling vault.
        int reach = reachable(openHeight, start, minH);
        if (reach < MIN_CELLS) return null;
        int target = Math.min(reach, 6 + rng.nextInt(Math.max(1, Math.min(reach, 24) - 5)));

        // Hub.
        int sx = start % G, sz = start / G;
        boolean hubPlaced = false;
        if (rng.nextDouble() < 0.7) {
            int[][] corners = {{0, 0}, {-1, 0}, {0, -1}, {-1, -1}};
            shuffle(rng, corners);
            for (int[] o : corners) {
                int bx = sx + o[0], bz = sz + o[1];
                if (fits(p, openHeight, bx, bz, 2, 2, 7)) {
                    VaultModule k = pickKind(rng, VaultModule.Shape.BIG, minOpen(openHeight, bx, bz, 2, 2), null);
                    if (k != null) {
                        add(p, k, bx, bz, 2, 2);
                        hubPlaced = true;
                        break;
                    }
                }
            }
        }
        if (!hubPlaced) {
            VaultModule k = openHeight[start] >= VaultModule.ROTUNDA.minHeight && rng.nextBoolean() ? VaultModule.ROTUNDA : VaultModule.CROSSING;
            if (openHeight[start] < k.minHeight) k = VaultModule.LANTERN_ROOM;
            add(p, k, sx, sz, 1, 1);
        }

        // Growth: pick an open edge of the compound and attach a module through it.
        int guard = 0;
        while (p.cells() < target && guard++ < 200) {
            List<int[]> edges = new ArrayList<>();
            List<Double> weights = new ArrayList<>();
            for (int c = 0; c < G * G; c++) {
                Room r = p.roomAt(c);
                if (r == null) continue;
                for (int s = 0; s < 4; s++) {
                    int nx = c % G + DX[s], nz = c / G + DZ[s];
                    if (!in(nx, nz)) continue;
                    int n = nz * G + nx;
                    if (p.room[n] >= 0 || openHeight[n] < minH) continue;
                    double w = 1.0 + rng.nextDouble();
                    if (r.kind.shape == VaultModule.Shape.CORRIDOR) {
                        // Corridors want to continue: straight on, or turn once.
                        w += corridorDoors(p, c) == 1 ? 3.0 : 0.5;
                    }
                    if (r.kind.leaf) w *= 0.25;
                    // A little pull outward keeps the vault from balling up.
                    w *= 1.0 + 0.15 * Math.hypot(nx - 2.5, nz - 2.5);
                    edges.add(new int[]{c, s, n});
                    weights.add(w);
                }
            }
            if (edges.isEmpty()) break;
            int[] e = edges.get(pickWeighted(rng, weights));
            attach(p, rng, openHeight, e[0], e[1], e[2], target);
        }

        // Corridors that end in nothing become small rooms.
        for (Room r : p.rooms) {
            if (r.kind.shape != VaultModule.Shape.CORRIDOR) continue;
            int c = r.z * G + r.x;
            if (corridorDoors(p, c) <= 1) {
                VaultModule k = pickKind(rng, VaultModule.Shape.SMALL, openHeight[c], null);
                if (k != null) r.kind = k;
            }
        }
        // A few extra doors make loops, so not everything is a tree.
        for (int c = 0; c < G * G; c++) {
            Room a = p.roomAt(c);
            if (a == null) continue;
            for (int s = 1; s <= 2; s++) {
                int nx = c % G + DX[s], nz = c / G + DZ[s];
                if (!in(nx, nz)) continue;
                int n = nz * G + nx;
                Room b = p.roomAt(n);
                if (b == null || b == a || p.door[c * 4 + s]) continue;
                if (a.kind.shape == VaultModule.Shape.CORRIDOR || b.kind.shape == VaultModule.Shape.CORRIDOR) continue;
                if (rng.nextDouble() < 0.18) link(p, c, s);
            }
        }

        if (!pickGate(p, rng, doorstep)) return null;
        walkFromGate(p);
        assignKinds(p, rng, openHeight);
        // Heights: the module's own preference, a little jitter, never more than the cavern allows.
        for (Room r : p.rooms) {
            int open = minOpen(openHeight, r.x, r.z, r.w, r.d);
            int h = r.kind.height + rng.nextInt(3) - 1;
            r.height = Math.max(r.kind.minHeight, Math.min(h, open - 1));
            r.height = Math.min(r.height, open);
        }
        return p.cells() >= MIN_CELLS ? p : null;
    }

    // ------------------------------------------------------------------------------------------

    private static int reachable(int[] openHeight, int start, int minH) {
        boolean[] seen = new boolean[G * G];
        ArrayDeque<Integer> q = new ArrayDeque<>();
        q.add(start);
        seen[start] = true;
        int n = 0;
        while (!q.isEmpty()) {
            int c = q.poll();
            n++;
            for (int s = 0; s < 4; s++) {
                int nx = c % G + DX[s], nz = c / G + DZ[s];
                if (!in(nx, nz)) continue;
                int m = nz * G + nx;
                if (!seen[m] && openHeight[m] >= minH) {
                    seen[m] = true;
                    q.add(m);
                }
            }
        }
        return n;
    }

    static int minOpen(int[] openHeight, int x, int z, int w, int d) {
        int m = Integer.MAX_VALUE;
        for (int i = x; i < x + w; i++) for (int j = z; j < z + d; j++) m = Math.min(m, openHeight[j * G + i]);
        return m;
    }

    private static boolean fits(Plan p, int[] openHeight, int x, int z, int w, int d, int minH) {
        for (int i = x; i < x + w; i++) {
            for (int j = z; j < z + d; j++) {
                if (!in(i, j)) return false;
                int c = j * G + i;
                if (p.room[c] >= 0 || openHeight[c] < minH) return false;
            }
        }
        return true;
    }

    private static Room add(Plan p, VaultModule k, int x, int z, int w, int d) {
        Room r = new Room(p.rooms.size(), k, x, z, w, d);
        p.rooms.add(r);
        for (int i = x; i < x + w; i++) for (int j = z; j < z + d; j++) p.room[j * G + i] = r.id;
        return r;
    }

    static void link(Plan p, int c, int side) {
        int n = (c / G + DZ[side]) * G + (c % G + DX[side]);
        p.door[c * 4 + side] = true;
        p.door[n * 4 + ((side + 2) & 3)] = true;
    }

    private static int corridorDoors(Plan p, int c) {
        int n = 0;
        for (int s = 0; s < 4; s++) if (p.door[c * 4 + s]) n++;
        if (c == p.gateCell) n++;
        return n;
    }

    /** Attaches a module at neighbour cell {@code n}, entered from cell {@code from} through {@code side}. */
    private static void attach(Plan p, SplittableRandom rng, int[] openHeight, int from, int side, int n, int target) {
        int nx = n % G, nz = n / G;
        int room = p.cells();
        double roll = rng.nextDouble();
        Room fromRoom = p.roomAt(from);
        boolean fromCorridor = fromRoom.kind.shape == VaultModule.Shape.CORRIDOR;
        // 2x2 hall: needs the 2x2 block that holds n and extends away from `from`.
        if (roll < 0.12 && target - room >= 4) {
            int[][] opts = side % 2 == 0
                    ? new int[][]{{nx, side == 0 ? nz - 1 : nz}, {nx - 1, side == 0 ? nz - 1 : nz}}
                    : new int[][]{{side == 3 ? nx - 1 : nx, nz}, {side == 3 ? nx - 1 : nx, nz - 1}};
            for (int[] o : opts) {
                if (fits(p, openHeight, o[0], o[1], 2, 2, 6)) {
                    VaultModule k = pickKind(rng, VaultModule.Shape.BIG, minOpen(openHeight, o[0], o[1], 2, 2), p);
                    if (k == null) continue;
                    add(p, k, o[0], o[1], 2, 2);
                    link(p, from, side);
                    return;
                }
            }
        }
        // 1x2 room running away from the door.
        if (roll < 0.45 && target - room >= 2) {
            int fx = nx + DX[side], fz = nz + DZ[side];
            int x = Math.min(nx, fx), z = Math.min(nz, fz), w = side % 2 == 1 ? 2 : 1, d = side % 2 == 0 ? 2 : 1;
            if (fits(p, openHeight, x, z, w, d, 5)) {
                VaultModule k = pickKind(rng, VaultModule.Shape.LONG, minOpen(openHeight, x, z, w, d), p);
                if (k != null) {
                    add(p, k, x, z, w, d);
                    link(p, from, side);
                    return;
                }
            }
        }
        // Corridor, more likely off a big room or to continue a corridor that is not too long.
        if (roll < 0.75 && openHeight[n] >= VaultModule.CORRIDOR.minHeight && (!fromCorridor || rng.nextDouble() < 0.6)) {
            add(p, VaultModule.CORRIDOR, nx, nz, 1, 1);
            link(p, from, side);
            return;
        }
        VaultModule k = pickKind(rng, VaultModule.Shape.SMALL, openHeight[n], p);
        if (k == null) {
            if (openHeight[n] < VaultModule.CORRIDOR.minHeight) return;
            k = VaultModule.CORRIDOR;
        }
        add(p, k, nx, nz, 1, 1);
        link(p, from, side);
    }

    /** The gate: an outer wall of the compound whose doorstep is clear, preferring a short walk to the hub. */
    private static boolean pickGate(Plan p, SplittableRandom rng, DoorstepCheck doorstep) {
        double best = -1;
        for (int c = 0; c < G * G; c++) {
            Room r = p.roomAt(c);
            if (r == null) continue;
            for (int s = 0; s < 4; s++) {
                int nx = c % G + DX[s], nz = c / G + DZ[s];
                if (in(nx, nz) && p.room[nz * G + nx] >= 0) continue;
                if (!doorstep.ok(c, s)) continue;
                double score = rng.nextDouble();
                if (r.kind.shape == VaultModule.Shape.CORRIDOR) score += 0.6;
                if (r.kind.leaf) score -= 0.4;
                // The middle of a long wall reads as an entrance better than a corner.
                if (r.w * r.d > 1) score += 0.2;
                if (score > best) {
                    best = score;
                    p.gateCell = c;
                    p.gateSide = s;
                }
            }
        }
        return p.gateCell >= 0;
    }

    /** Breadth-first from the gate: each room's depth and the side it is entered from. */
    private static void walkFromGate(Plan p) {
        for (Room r : p.rooms) r.depth = -1;
        Room g = p.roomAt(p.gateCell);
        g.depth = 0;
        g.entrySide = p.gateSide;
        ArrayDeque<Room> q = new ArrayDeque<>();
        q.add(g);
        while (!q.isEmpty()) {
            Room r = q.poll();
            for (int i = r.x; i < r.x + r.w; i++) {
                for (int j = r.z; j < r.z + r.d; j++) {
                    int c = j * G + i;
                    for (int s = 0; s < 4; s++) {
                        if (!p.door[c * 4 + s]) continue;
                        int n = (j + DZ[s]) * G + (i + DX[s]);
                        Room b = p.roomAt(n);
                        if (b == null || b == r || b.depth >= 0) continue;
                        b.depth = r.depth + 1;
                        b.entrySide = (s + 2) & 3;
                        q.add(b);
                    }
                }
            }
        }
    }

    private static int doorCount(Plan p, Room r) {
        int n = 0;
        for (int i = r.x; i < r.x + r.w; i++) {
            for (int j = r.z; j < r.z + r.d; j++) {
                int c = j * G + i;
                for (int s = 0; s < 4; s++) {
                    if (!p.door[c * 4 + s]) continue;
                    int m = (j + DZ[s]) * G + (i + DX[s]);
                    if (p.room[m] != r.id) n++;
                }
            }
        }
        if (r.covers(p.gateCell % G, p.gateCell / G)) n++;
        return n;
    }

    /**
     * Final module choice: the deepest dead end holds the treasure; other dead ends get the
     * rooms that like being dead ends; through-rooms get halls, wells and crossings. Kinds already
     * used are avoided so a vault rarely repeats a room.
     */
    private static void assignKinds(Plan p, SplittableRandom rng, int[] openHeight) {
        Room treasure = null;
        double bestScore = Double.NEGATIVE_INFINITY;
        for (Room r : p.rooms) {
            if (r.kind.shape == VaultModule.Shape.CORRIDOR || r.depth <= 0) continue;
            double score = r.depth * 2 + (doorCount(p, r) == 1 ? 3 : 0) + (r.kind.shape == VaultModule.Shape.SMALL ? 1 : 0) + rng.nextDouble();
            if (score > bestScore) {
                bestScore = score;
                treasure = r;
            }
        }
        if (treasure == null) {
            for (Room r : p.rooms) if (r.kind.shape != VaultModule.Shape.CORRIDOR && (treasure == null || r.depth > treasure.depth)) treasure = r;
        }
        Map<VaultModule, Integer> used = new EnumMap<>(VaultModule.class);
        if (treasure != null) {
            treasure.treasure = true;
            if (treasure.kind.shape == VaultModule.Shape.SMALL) treasure.kind = VaultModule.TREASURY;
            else if (treasure.kind == VaultModule.PRISON) treasure.kind = VaultModule.CRYPT;
            used.merge(treasure.kind, 1, Integer::sum);
        }
        for (Room r : p.rooms) {
            if (r == treasure) continue;
            int open = minOpen(openHeight, r.x, r.z, r.w, r.d);
            if (r.kind.shape == VaultModule.Shape.CORRIDOR) {
                double roll = rng.nextDouble();
                r.kind = roll < 0.4 ? VaultModule.CORRIDOR : roll < 0.65 ? VaultModule.COLONNADE
                        : roll < 0.82 ? VaultModule.CHASM_BRIDGE : VaultModule.RUINED_PASSAGE;
                if (open < r.kind.minHeight) r.kind = VaultModule.CORRIDOR;
                continue;
            }
            boolean deadEnd = doorCount(p, r) <= 1;
            VaultModule best = null;
            double bw = -1;
            for (VaultModule k : VaultModule.values()) {
                if (k.shape != r.kind.shape || k == VaultModule.TREASURY || open < k.minHeight) continue;
                // Treasure chests go against the back wall; a prison's cells would wall them in.
                if (r.treasure && k == VaultModule.PRISON) continue;
                double w = 1 + rng.nextDouble() * 1.5;
                if (deadEnd ? k.leaf : k.through) w += 1.5;
                if (!deadEnd && !k.through) w -= 2;
                w -= 2.5 * used.getOrDefault(k, 0);
                if (w > bw) {
                    bw = w;
                    best = k;
                }
            }
            if (best != null) r.kind = best;
            used.merge(r.kind, 1, Integer::sum);
        }
    }

    static VaultModule pickKind(SplittableRandom rng, VaultModule.Shape shape, int open, Plan p) {
        List<VaultModule> ok = new ArrayList<>();
        for (VaultModule k : VaultModule.values()) if (k.shape == shape && k != VaultModule.TREASURY && open >= k.minHeight) ok.add(k);
        return ok.isEmpty() ? null : ok.get(rng.nextInt(ok.size()));
    }

    private static int pickWeighted(SplittableRandom rng, List<Double> w) {
        double sum = 0;
        for (double v : w) sum += v;
        double r = rng.nextDouble() * sum;
        for (int i = 0; i < w.size(); i++) {
            r -= w.get(i);
            if (r <= 0) return i;
        }
        return w.size() - 1;
    }

    private static void shuffle(SplittableRandom rng, int[][] a) {
        for (int i = a.length - 1; i > 0; i--) {
            int j = rng.nextInt(i + 1);
            int[] t = a[i];
            a[i] = a[j];
            a[j] = t;
        }
    }
}
