package com.github.xandergos.terraindiffusionmc.overboost;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * Turns Overboost's raw grid into a placeable blueprint and repairs what a network can get wrong:
 * exactly one gatehouse that opens outward, a single connected compound reachable from it, and a
 * stair wherever two neighbouring floors are one tier apart.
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
        b.repairStairs();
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

    /** Walks out from the gatehouse; a one-tier step between open floors becomes a stair. */
    private void repairStairs() {
        if (gate < 0) return;
        boolean[] seen = new boolean[G * G];
        ArrayDeque<Integer> q = new ArrayDeque<>();
        q.add(gate);
        seen[gate] = true;
        int made = 0;
        while (!q.isEmpty()) {
            int a = q.poll();
            int ax = a % G, az = a / G;
            for (int r = 0; r < 4; r++) {
                int bx = ax + DX[r], bz = az + DZ[r];
                if (!occupied(bx, bz)) continue;
                int b = bz * G + bx;
                if (seen[b]) continue;
                seen[b] = true;
                q.add(b);
                int d = level[b] - level[a];
                if (Math.abs(d) != 1 || kind[a] == STAIR || kind[b] == STAIR) continue;
                if (d == 1 && open(kind[b])) {
                    // b becomes a stair entered from a at a's level, climbing away from a.
                    kind[b] = STAIR;
                    rot[b] = r;
                    level[b] = level[a];
                    made++;
                } else if (d == -1 && open(kind[b])) {
                    // Going down: b becomes a stair that climbs back toward a.
                    kind[b] = STAIR;
                    rot[b] = (r + 2) & 3;
                    made++;
                }
            }
        }
        if (made > 0) repairs.add("added " + made + " stairs");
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
