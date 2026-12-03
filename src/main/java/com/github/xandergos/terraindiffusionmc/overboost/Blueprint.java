package com.github.xandergos.terraindiffusionmc.overboost;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * Turns Overboost's raw grid into a placeable blueprint and repairs what a network can get wrong:
 * exactly one gatehouse that opens outward, a single connected compound reachable from it, floors
 * levelled so neighbouring modules meet at the same height (with stairs where the ground climbs a
 * tier), and doorways cut wherever two neighbours meet.
 */
public final class Blueprint {
    public static final int EMPTY = 0, GATEHOUSE = 1, WALL = 2, CORNER = 3, TOWER = 4, HALL = 5, COURTYARD = 6,
            STAIR = 7, SPAN = 8, PIER = 9, SANCTUM = 10, TERRACE = 11;
    public static final String[] NAMES = {"empty", "gatehouse", "wall", "corner", "tower", "hall", "courtyard",
            "stair", "span", "pier", "sanctum", "terrace"};
    /** (dx, dz) for rotation 0..3 = north, east, south, west. */
    public static final int[] DX = {0, 1, 0, -1};
    public static final int[] DZ = {-1, 0, 1, 0};

    static final int G = Overboost.GRID;

    /** One module: grid cell, kind, rotation (0 = north) and floor level in tiers above the anchor. */
    public record Module(int cellX, int cellZ, int kind, int rot, int level) {
        public String name() {
            return NAMES[kind];
        }
    }

    public final int[] kind = new int[G * G];
    public final int[] rot = new int[G * G];
    public final int[] level = new int[G * G];
    public int gate = -1;
    public final List<String> repairs = new ArrayList<>();

    private Blueprint() {
    }

    /** Argmax over {@code n} channels at one cell. Logits are rounded to 0.01 so near-ties resolve the same everywhere. */
    static int argmax(float[] data, int n, int plane, int cell) {
        int best = 0;
        float bv = Float.NEGATIVE_INFINITY;
        for (int c = 0; c < n; c++) {
            float v = Math.round(data[c * plane + cell] * 100f) / 100f;
            if (v > bv) {
                bv = v;
                best = c;
            }
        }
        return best;
    }

    public static Blueprint decode(Overboost.Output out) {
        Blueprint b = new Blueprint();
        int cells = G * G;
        for (int c = 0; c < cells; c++) {
            b.kind[c] = argmax(out.moduleLogits(), Overboost.CLASSES, cells, c);
            b.rot[c] = argmax(out.rotationLogits(), 4, cells, c);
            b.level[c] = Math.round(Math.max(-20f, Math.min(20f, out.level()[c])));
        }
        b.repairGate(out);
        b.keepGateComponent();
        b.levelFloors();
        return b;
    }

    static boolean inside(int x, int z) {
        return x >= 0 && z >= 0 && x < G && z < G;
    }

    boolean occupied(int x, int z) {
        return inside(x, z) && kind[z * G + x] != EMPTY;
    }

    private int outwardSide(int c) {
        int x = c % G, z = c / G;
        if (!occupied(x + DX[rot[c]], z + DZ[rot[c]])) return rot[c];
        for (int r = 0; r < 4; r++) if (!occupied(x + DX[r], z + DZ[r])) return r;
        return -1;
    }

    private void repairGate(Overboost.Output out) {
        int cells = G * G;
        float best = Float.NEGATIVE_INFINITY;
        for (int c = 0; c < cells; c++) {
            if (kind[c] != GATEHOUSE) continue;
            float v = out.moduleLogits()[GATEHOUSE * cells + c];
            if (gate >= 0 && v <= best) {
                kind[c] = WALL;
                repairs.add("extra gatehouse -> wall");
                continue;
            }
            if (gate >= 0) {
                kind[gate] = WALL;
                repairs.add("extra gatehouse -> wall");
            }
            gate = c;
            best = v;
        }
        if (gate < 0) {
            // No gatehouse: promote the lowest perimeter cell of the biggest piece of the compound.
            int pick = -1;
            for (int c = 0; c < cells; c++) {
                if (kind[c] == EMPTY || kind[c] == SANCTUM || outwardSide(c) < 0) continue;
                if (pick < 0 || level[c] < level[pick] || (level[c] == level[pick] && kind[c] == WALL && kind[pick] != WALL)) pick = c;
            }
            if (pick >= 0) {
                kind[pick] = GATEHOUSE;
                gate = pick;
                repairs.add("no gatehouse -> promoted cell " + pick);
            }
        }
        if (gate >= 0) {
            int side = outwardSide(gate);
            if (side >= 0 && side != rot[gate]) {
                rot[gate] = side;
                repairs.add("gatehouse turned to face out");
            }
        }
    }

    private void keepGateComponent() {
        if (gate < 0) {
            java.util.Arrays.fill(kind, EMPTY);
            return;
        }
        boolean[] seen = new boolean[G * G];
        ArrayDeque<Integer> q = new ArrayDeque<>();
        q.add(gate);
        seen[gate] = true;
        while (!q.isEmpty()) {
            int c = q.poll();
            int x = c % G, z = c / G;
            for (int r = 0; r < 4; r++) {
                int nx = x + DX[r], nz = z + DZ[r];
                if (!occupied(nx, nz)) continue;
                int n = nz * G + nx;
                if (!seen[n]) {
                    seen[n] = true;
                    q.add(n);
                }
            }
        }
        int dropped = 0;
        for (int c = 0; c < G * G; c++) {
            if (kind[c] != EMPTY && !seen[c]) {
                kind[c] = EMPTY;
                dropped++;
            }
        }
        if (dropped > 0) repairs.add("dropped " + dropped + " unconnected cells");
    }

    private static boolean open(int k) {
        return k == COURTYARD || k == TERRACE;
    }

    /**
     * Tiers the ground may stand above a levelled floor before the cell becomes a stair instead: a
     * module set one tier into a slope still opens onto its neighbours (its template box cuts the
     * room out of the hill), deeper than that it would be a buried box.
     */
    static final int MAX_BURY = 1;

    /** The floor level at a cell's edge on side {@code r}: a stair's far end is one tier up. */
    static int edgeLevel(int kind, int rot, int level, int r) {
        if (kind == STAIR && r == rot) return level + 1;
        return level;
    }

    /** Whether a cell can be walked into from side {@code r}: a stair only along its own axis. */
    static boolean opensTo(int kind, int rot, int r) {
        return kind != STAIR || r == rot || r == ((rot + 2) & 3);
    }

    /**
     * Makes the compound walkable. The network's per-cell floor levels follow the ground, so
     * neighbouring modules often sat one or more tiers apart and every boundary between them was
     * a wall face. Walking out from the gatehouse, each cell now takes the floor level of the
     * cell it is entered from; where the ground wants it a tier higher or lower and the cell is an
     * open one (courtyard or terrace), it becomes a stair that climbs or descends that tier
     * instead. Where the ground climbs more than {@link #MAX_BURY} tiers above the floor it would
     * get, any module gives way to a climbing stair, so a compound walks up a peak instead of
     * burying its upper half. Cells only reachable through a stair's walled side are dropped.
     */
    private void levelFloors() {
        if (gate < 0) return;
        int[] raw = level.clone();
        // The network's own stairs are re-derived from the levels, so start them as open floor.
        for (int c = 0; c < G * G; c++) if (kind[c] == STAIR) kind[c] = COURTYARD;
        boolean[] seen = new boolean[G * G];
        ArrayDeque<Integer> q = new ArrayDeque<>();
        q.add(gate);
        seen[gate] = true;
        int stairs = 0, moved = 0, buried = 0, converted = 0;
        while (!q.isEmpty()) {
            int a = q.poll();
            int ax = a % G, az = a / G;
            for (int r = 0; r < 4; r++) {
                if (!opensTo(kind[a], rot[a], r)) continue;
                int bx = ax + DX[r], bz = az + DZ[r];
                if (!occupied(bx, bz)) continue;
                int b = bz * G + bx;
                if (seen[b]) continue;
                int exit = edgeLevel(kind[a], rot[a], level[a], r);
                int want = raw[b];
                if (want != exit && open(kind[b]) || want - exit > MAX_BURY && kind[b] != SANCTUM) {
                    // An open cell takes any one-tier step; any other cell gives way to a stair
                    // only where the ground climbs too far to sink it into the slope.
                    if (!open(kind[b])) converted++;
                    kind[b] = STAIR;
                    if (want > exit) {
                        rot[b] = r;            // climbs away from a
                        level[b] = exit;
                    } else {
                        rot[b] = (r + 2) & 3;  // climbs back toward a, so it descends going in
                        level[b] = exit - 1;
                    }
                    stairs++;
                } else {
                    if (level[b] != exit) moved++;
                    level[b] = exit;
                }
                seen[b] = true;
                q.add(b);
            }
        }
        for (int c = 0; c < G * G; c++) {
            if (kind[c] != EMPTY && !seen[c]) {
                kind[c] = EMPTY;
                buried++;
            }
        }
        if (stairs > 0) repairs.add("added " + stairs + " stairs (" + converted + " in place of buried modules)");
        if (moved > 0) repairs.add("levelled " + moved + " floors to their neighbours");
        if (buried > 0) repairs.add("dropped " + buried + " cells only reachable through a stair's side");
    }

    /**
     * A doorway between two neighbouring modules that meet at the same floor level: a 2-wide,
     * 3-high opening cut through both modules' facing walls (two blocks deep into each). Stairs
     * are open at both ends already, so only their neighbour is cut.
     *
     * @param minX,minZ,maxX,maxZ the cut's columns, inclusive (world, relative to the patch origin)
     * @param level the floor level (tiers) the doorway's floor sits on
     */
    public record Doorway(int minX, int minZ, int maxX, int maxZ, int level) {
    }

    /** Doorways for every pair of 4-neighbours that meet at the same floor level. Offsets are relative to the patch origin. */
    public static List<Doorway> doorways(List<Module> modules) {
        Module[] at = new Module[G * G];
        for (Module m : modules) at[m.cellZ() * G + m.cellX()] = m;
        List<Doorway> out = new ArrayList<>();
        for (Module a : modules) {
            for (int r = 1; r <= 2; r++) { // east and south: each pair once
                int bx = a.cellX() + DX[r], bz = a.cellZ() + DZ[r];
                if (!inside(bx, bz)) continue;
                Module b = at[bz * G + bx];
                if (b == null) continue;
                int rb = (r + 2) & 3;
                if (!opensTo(a.kind(), a.rot(), r) || !opensTo(b.kind(), b.rot(), rb)) continue;
                int la = edgeLevel(a.kind(), a.rot(), a.level(), r);
                if (la != edgeLevel(b.kind(), b.rot(), b.level(), rb)) continue;
                // Columns along the shared edge. A wall or corner keeps a ladder at its local x=3
                // behind the front face, so a cut through one uses columns 1-2 (which never map to
                // local 3 under any rotation); everything else gets the centred 3-4.
                boolean offCentre = frontFaces(a, r) || frontFaces(b, rb);
                int lo = offCentre ? 1 : 3, hi = lo + 1;
                boolean cutA = a.kind() != STAIR, cutB = b.kind() != STAIR;
                if (!cutA && !cutB) continue;
                int ax0 = a.cellX() * CELL, az0 = a.cellZ() * CELL;
                if (r == 1) { // b is east of a: the boundary is at x = ax0 + 8
                    int x0 = ax0 + (cutA ? 6 : 8), x1 = ax0 + (cutB ? 9 : 7);
                    out.add(new Doorway(x0, az0 + lo, x1, az0 + hi, la));
                } else {      // b is south of a: the boundary is at z = az0 + 8
                    int z0 = az0 + (cutA ? 6 : 8), z1 = az0 + (cutB ? 9 : 7);
                    out.add(new Doorway(ax0 + lo, z0, ax0 + hi, z1, la));
                }
            }
        }
        return out;
    }

    static final int CELL = Overboost.CELL;

    /** Whether side {@code r} of a wall or corner module is its solid front (the ladder side). */
    private static boolean frontFaces(Module m, int r) {
        return (m.kind() == WALL || m.kind() == CORNER) && r == m.rot();
    }

    public List<Module> modules() {
        List<Module> list = new ArrayList<>();
        for (int c = 0; c < G * G; c++) {
            if (kind[c] != EMPTY) list.add(new Module(c % G, c / G, kind[c], rot[c], level[c]));
        }
        return list;
    }

    public int count() {
        int n = 0;
        for (int k : kind) if (k != EMPTY) n++;
        return n;
    }
}
