package com.github.xandergos.terraindiffusionmc.overboost;

import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The switchback trail from a mega-structure's gatehouse down to a valley trailhead. CPU only, no AI.
 *
 * <ol>
 *   <li><b>Anchor and trailhead.</b> The trail starts outside the gatehouse door. The trailhead is
 *   the lowest gentle, dry ground on rings 150-400 blocks out (Terrain Diffusion's heightmap).</li>
 *   <li><b>Slope-constrained A*</b> on a coarse grid (4x4 blocks by default) with 16 move directions.
 *   A move steeper than the grade ceiling costs infinity; below it the cost rises exponentially as the
 *   grade nears the ceiling, so a straight climb up a steep face is never cheapest and the search
 *   hugs the contours and doubles back in hairpins on its own. The heading is part of the search
 *   state and every change of direction costs a little, which turns sawtooth steps into long ramps
 *   with deliberate hairpins. Deep water is impassable, shallow water expensive, the structure's own
 *   footprint off limits.</li>
 *   <li><b>Smoothing.</b> Centripetal Catmull-Rom through the A* nodes, resampled every block; the
 *   height profile is the smoothed ground with the grade clamped to 1 in 2 from the gate down.</li>
 * </ol>
 * Stamping (cut and fill, retaining walls, dirt_path and slabs) is {@link TrailStamper}'s job.
 */
public final class SwitchbackPlanner {
    private SwitchbackPlanner() {
    }

    // 16 headings: 8 king moves and 8 knight moves.
    static final int[] MDX = {1, 2, 1, 1, 0, -1, -1, -2, -1, -2, -1, -1, 0, 1, 1, 2};
    static final int[] MDZ = {0, 1, 1, 2, 1, 2, 1, 1, 0, -1, -1, -2, -1, -2, -1, -1};
    static final double[] ANGLE = new double[16];
    static final double[] LEN = new double[16];

    static {
        for (int d = 0; d < 16; d++) {
            ANGLE[d] = Math.atan2(MDZ[d], MDX[d]);
            LEN[d] = Math.hypot(MDX[d], MDZ[d]);
        }
    }

    /** Settings, read from the config. */
    public record Settings(int minRadius, int maxRadius, int grid, double maxGrade, double slopePenalty,
                           double turnPenalty, double stampGrade) {
        /** Fallback pass: grade ceiling raised to 1 in 1 (cut-and-fill does the rest). */
        Settings relaxed() {
            return new Settings(minRadius, maxRadius, grid, Math.max(maxGrade, 1.0), slopePenalty, turnPenalty, stampGrade);
        }

        public static Settings fromConfig() {
            return new Settings(TerrainDiffusionConfig.overboostTrailMinRadius(), TerrainDiffusionConfig.overboostTrailMaxRadius(),
                    TerrainDiffusionConfig.overboostTrailGrid(), TerrainDiffusionConfig.overboostTrailMaxGrade(),
                    TerrainDiffusionConfig.overboostTrailSlopePenalty(), TerrainDiffusionConfig.overboostTrailTurnPenalty(), 0.5);
        }
    }

    /** The A* answer before smoothing (kept for the debug command and the tests). */
    public record Route(int startX, int startZ, int headX, int headZ, int headY, List<int[]> nodes, int expanded,
                        double cost, String note) {
    }

    /** Lowest gentle dry spots on the rings, best first, at least 64 blocks apart. */
    static List<int[]> trailheads(OverboostPlanner.Ground g, int cx, int cz, Settings s) {
        List<int[]> cands = new ArrayList<>();
        for (int r = s.minRadius(); r <= s.maxRadius(); r += 16) {
            int n = Math.max(16, (int) Math.round(2 * Math.PI * r / 24));
            for (int k = 0; k < n; k++) {
                double a = 2 * Math.PI * k / n;
                int x = cx + (int) Math.round(r * Math.cos(a));
                int z = cz + (int) Math.round(r * Math.sin(a));
                int h = g.at(x, z);
                if (h < OverboostPlanner.SEA_LEVEL) continue;
                int slope = Math.max(Math.max(Math.abs(g.at(x + 6, z) - h), Math.abs(g.at(x - 6, z) - h)),
                        Math.max(Math.abs(g.at(x, z + 6) - h), Math.abs(g.at(x, z - 6) - h)));
                if (slope > 2) continue; // gentler than 1 in 3
                cands.add(new int[]{x, z, h, r});
            }
        }
        cands.sort((a, b) -> a[2] != b[2] ? Integer.compare(a[2], b[2]) : Integer.compare(a[3], b[3]));
        List<int[]> picked = new ArrayList<>();
        for (int[] c : cands) {
            boolean far = true;
            for (int[] p : picked) if (Math.hypot(p[0] - c[0], p[1] - c[1]) < 64) far = false;
            if (far) picked.add(c);
            if (picked.size() >= 4) break;
        }
        return picked;
    }

    /** Runs the whole search: trailhead candidates in order until one connects. */
    public static Route route(OverboostPlanner.Plan plan, OverboostPlanner.Ground g, Settings s) {
        int dx = Blueprint.DX[plan.gateRot()], dz = Blueprint.DZ[plan.gateRot()];
        int sx = plan.gateX() + dx * 8, sz = plan.gateZ() + dz * 8;
        List<int[]> heads = trailheads(g, plan.centerX(), plan.centerZ(), s);
        if (heads.isEmpty()) return new Route(sx, sz, 0, 0, 0, List.of(), 0, 0, "no gentle dry trailhead within " + s.maxRadius());
        String last = "";
        int expandedTotal = 0;
        // First under the real grade ceiling. If a sheer cliff walls the gate in on every side, try
        // again with the ceiling relaxed: the route stays continuous and the stamper's cut-and-fill
        // (grade clamped to 1 in 2, retaining walls) turns the steep legs into walkable ramps.
        for (Settings pass : new Settings[]{s, s.relaxed()}) {
            for (int[] head : heads) {
                Route r = astar(plan, g, pass, sx, sz, head);
                expandedTotal += r.expanded();
                if (!r.nodes().isEmpty()) {
                    String note = pass == s ? r.note() : "ok with relaxed grade " + pass.maxGrade();
                    return new Route(r.startX(), r.startZ(), r.headX(), r.headZ(), r.headY(), r.nodes(), expandedTotal, r.cost(), note);
                }
                last = r.note();
            }
        }
        return new Route(sx, sz, 0, 0, 0, List.of(), expandedTotal, 0, "no route (" + last + ")");
    }

    static Route astar(OverboostPlanner.Plan plan, OverboostPlanner.Ground g, Settings s, int sx, int sz, int[] head) {
        int cell = s.grid();
        int margin = 160;
        int x0 = Math.min(sx, head[0]) - margin, z0 = Math.min(sz, head[1]) - margin;
        int x1 = Math.max(sx, head[0]) + margin, z1 = Math.max(sz, head[1]) + margin;
        int w = Math.min(320, (x1 - x0) / cell + 1), hgt = Math.min(320, (z1 - z0) / cell + 1);
        int n = w * hgt;
        int[] height = new int[n];
        boolean[] blocked = new boolean[n];
        // The structure's footprint (plus the 2-block margin) as a box, to skip the per-module test away from it.
        int fx0 = Integer.MAX_VALUE, fz0 = Integer.MAX_VALUE, fx1 = Integer.MIN_VALUE, fz1 = Integer.MIN_VALUE;
        for (Blueprint.Module m : plan.modules()) {
            fx0 = Math.min(fx0, plan.cellMinX(m) - 2);
            fz0 = Math.min(fz0, plan.cellMinZ(m) - 2);
            fx1 = Math.max(fx1, plan.cellMinX(m) + 10);
            fz1 = Math.max(fz1, plan.cellMinZ(m) + 10);
        }
        for (int i = 0; i < hgt; i++) {
            for (int j = 0; j < w; j++) {
                int bx = x0 + j * cell + cell / 2, bz = z0 + i * cell + cell / 2;
                height[i * w + j] = g.at(bx, bz);
                if (bx < fx0 || bx >= fx1 || bz < fz0 || bz >= fz1) continue;
                for (Blueprint.Module m : plan.modules()) {
                    int mx = plan.cellMinX(m), mz = plan.cellMinZ(m);
                    if (bx >= mx - 2 && bx < mx + 10 && bz >= mz - 2 && bz < mz + 10) {
                        blocked[i * w + j] = true;
                        break;
                    }
                }
            }
        }
        int start = idx(sx, sz, x0, z0, cell, w, hgt), goal = idx(head[0], head[1], x0, z0, cell, w, hgt);
        if (start < 0 || goal < 0) return new Route(sx, sz, head[0], head[1], head[2], List.of(), 0, 0, "outside grid");
        blocked[start] = false;
        int states = n * 17;
        float[] gCost = new float[states];
        Arrays.fill(gCost, Float.POSITIVE_INFINITY);
        int[] parent = new int[states];
        boolean[] closed = new boolean[states];
        Heap open = new Heap(1 << 16);
        int s0 = start * 17 + 16;
        gCost[s0] = 0;
        parent[s0] = -1;
        int gzc = goal / w, gxc = goal % w;
        open.push(s0, (float) (Math.hypot((start % w) - gxc, (start / w) - gzc) * cell));
        double gradeMax = s.maxGrade();
        double expE = Math.exp(4.0) - 1;
        int expanded = 0, limit = 2_500_000;
        int found = -1;
        while (open.size > 0 && expanded < limit) {
            int st = open.pop();
            if (closed[st]) continue;
            closed[st] = true;
            expanded++;
            int c = st / 17, hd = st % 17;
            if (c == goal) {
                found = st;
                break;
            }
            int cx = c % w, cz = c / w;
            int h0 = height[c];
            for (int d = 0; d < 16; d++) {
                int nx = cx + MDX[d], nz = cz + MDZ[d];
                if (nx < 0 || nz < 0 || nx >= w || nz >= hgt) continue;
                int nc = nz * w + nx;
                if (blocked[nc]) continue;
                int h1 = height[nc];
                if (h1 < OverboostPlanner.SEA_LEVEL - 5) continue; // deep water
                double len = LEN[d] * cell;
                double grade = Math.abs(h1 - h0) / len;
                if (Math.abs(MDX[d]) + Math.abs(MDZ[d]) == 3) {
                    // Knight move: check the cell it passes over too.
                    int mx = cx + Integer.signum(MDX[d]) * (Math.abs(MDX[d]) == 2 ? 1 : 0);
                    int mz = cz + Integer.signum(MDZ[d]) * (Math.abs(MDZ[d]) == 2 ? 1 : 0);
                    int mc = mz * w + mx;
                    if (blocked[mc]) continue;
                    double half = len / 2;
                    grade = Math.max(grade, Math.max(Math.abs(height[mc] - h0), Math.abs(h1 - height[mc])) / half);
                }
                if (grade > gradeMax) continue; // hard grade ceiling
                double cost = len * (1 + s.slopePenalty() * (Math.exp(4.0 * grade / gradeMax) - 1) / expE);
                if (h1 < OverboostPlanner.SEA_LEVEL) cost *= 12; // shallow water
                if (hd < 16) {
                    double turn = Math.abs(ANGLE[d] - ANGLE[hd]);
                    if (turn > Math.PI) turn = 2 * Math.PI - turn;
                    cost += s.turnPenalty() * turn / (Math.PI / 2);
                }
                int ns = nc * 17 + d;
                float ng = (float) (gCost[st] + cost);
                if (ng < gCost[ns] && !closed[ns]) {
                    gCost[ns] = ng;
                    parent[ns] = st;
                    open.push(ns, ng + (float) (Math.hypot(nx - gxc, nz - gzc) * cell));
                }
            }
        }
        if (found < 0) {
            return new Route(sx, sz, head[0], head[1], head[2], List.of(), expanded, 0,
                    expanded >= limit ? "search limit" : "unreachable under grade " + gradeMax);
        }
        List<int[]> nodes = new ArrayList<>();
        for (int st = found; st >= 0; st = parent[st]) {
            int c = st / 17;
            nodes.add(new int[]{x0 + (c % w) * cell + cell / 2, z0 + (c / w) * cell + cell / 2});
        }
        java.util.Collections.reverse(nodes);
        return new Route(sx, sz, head[0], head[1], head[2], nodes, expanded, gCost[found], "ok");
    }

    static int idx(int x, int z, int x0, int z0, int cell, int w, int h) {
        int j = Math.floorDiv(x - x0, cell), i = Math.floorDiv(z - z0, cell);
        if (j < 0 || i < 0 || j >= w || i >= h) return -1;
        return i * w + j;
    }

    /** Builds the stamped trail: door lead-in, smoothed A* nodes, graded height profile. */
    public static Trail build(OverboostPlanner.Plan plan, Route route, OverboostPlanner.Ground g, Settings s) {
        if (route.nodes().isEmpty()) return null;
        List<double[]> ctrl = new ArrayList<>();
        ctrl.add(new double[]{plan.gateX(), plan.gateZ()});
        // Keep turning nodes and every third node; Catmull-Rom does the rest.
        List<int[]> nodes = route.nodes();
        for (int i = 0; i < nodes.size(); i++) {
            boolean turn = i > 0 && i + 1 < nodes.size()
                    && (nodes.get(i)[0] - nodes.get(i - 1)[0]) * (nodes.get(i + 1)[1] - nodes.get(i)[1])
                    != (nodes.get(i)[1] - nodes.get(i - 1)[1]) * (nodes.get(i + 1)[0] - nodes.get(i)[0]);
            if (i == 0 || i == nodes.size() - 1 || turn || i % 3 == 0) ctrl.add(new double[]{nodes.get(i)[0], nodes.get(i)[1]});
        }
        List<double[]> dense = catmullRom(ctrl, 8);
        // Resample at 1 block of arc length.
        List<double[]> pts = new ArrayList<>();
        pts.add(dense.get(0));
        double carry = 0;
        for (int i = 1; i < dense.size(); i++) {
            double[] a = dense.get(i - 1), b = dense.get(i);
            double seg = Math.hypot(b[0] - a[0], b[1] - a[1]);
            double t = 1.0 - carry;
            while (t <= seg) {
                double f = t / seg;
                pts.add(new double[]{a[0] + (b[0] - a[0]) * f, a[1] + (b[1] - a[1]) * f});
                t += 1.0;
            }
            carry = seg - (t - 1.0);
        }
        int m = pts.size();
        float[] xs = new float[m], zs = new float[m], ys = new float[m];
        float[] ground = new float[m];
        for (int i = 0; i < m; i++) {
            xs[i] = (float) pts.get(i)[0];
            zs[i] = (float) pts.get(i)[1];
            ground[i] = g.at((int) Math.floor(xs[i]), (int) Math.floor(zs[i]));
        }
        // Smooth the ground, then clamp the grade walking down from the gate floor.
        float[] target = new float[m];
        for (int i = 0; i < m; i++) {
            float sum = 0;
            int k = 0;
            for (int j = Math.max(0, i - 4); j <= Math.min(m - 1, i + 4); j++) {
                sum += ground[j];
                k++;
            }
            target[i] = sum / k;
        }
        float grade = (float) s.stampGrade();
        ys[0] = plan.gateY();
        for (int i = 1; i < m; i++) ys[i] = Math.max(ys[i - 1] - grade, Math.min(ys[i - 1] + grade, target[i]));
        byte[] flags = new byte[m];
        int hairpins = 0;
        for (int i = 3; i + 3 < m; i++) {
            double ax = xs[i] - xs[i - 3], az = zs[i] - zs[i - 3], bx = xs[i + 3] - xs[i], bz = zs[i + 3] - zs[i];
            double cos = (ax * bx + az * bz) / Math.max(1e-6, Math.hypot(ax, az) * Math.hypot(bx, bz));
            if (cos < Math.cos(Math.toRadians(70))) {
                flags[i] = 1;
                if (flags[i - 1] == 0) hairpins++;
            }
        }
        for (int i = 0; i < m; i++) if (flags[i] == 1) for (int j = Math.max(0, i - 2); j <= Math.min(m - 1, i + 2); j++) flags[j] |= 2;
        return new Trail(plan.siteChunkX(), plan.siteChunkZ(), xs, zs, ys, flags, hairpins, route);
    }

    /** Centripetal Catmull-Rom through the control points, {@code steps} samples per segment. */
    static List<double[]> catmullRom(List<double[]> p, int steps) {
        List<double[]> out = new ArrayList<>();
        if (p.size() < 2) return new ArrayList<>(p);
        for (int i = 0; i + 1 < p.size(); i++) {
            double[] p0 = i == 0 ? reflect(p.get(1), p.get(0)) : p.get(i - 1);
            double[] p1 = p.get(i), p2 = p.get(i + 1);
            double[] p3 = i + 2 < p.size() ? p.get(i + 2) : reflect(p.get(i), p.get(i + 1));
            double t0 = 0, t1 = t0 + knot(p0, p1), t2 = t1 + knot(p1, p2), t3 = t2 + knot(p2, p3);
            for (int k = 0; k < steps; k++) {
                double t = t1 + (t2 - t1) * k / steps;
                out.add(point(p0, p1, p2, p3, t0, t1, t2, t3, t));
            }
        }
        out.add(p.get(p.size() - 1));
        return out;
    }

    static double[] reflect(double[] a, double[] about) {
        return new double[]{2 * about[0] - a[0], 2 * about[1] - a[1]};
    }

    static double knot(double[] a, double[] b) {
        return Math.max(1e-3, Math.sqrt(Math.hypot(b[0] - a[0], b[1] - a[1])));
    }

    static double[] point(double[] p0, double[] p1, double[] p2, double[] p3, double t0, double t1, double t2, double t3, double t) {
        double[] a1 = lerp(p0, p1, t0, t1, t), a2 = lerp(p1, p2, t1, t2, t), a3 = lerp(p2, p3, t2, t3, t);
        double[] b1 = lerp(a1, a2, t0, t2, t), b2 = lerp(a2, a3, t1, t3, t);
        return lerp(b1, b2, t1, t2, t);
    }

    static double[] lerp(double[] a, double[] b, double ta, double tb, double t) {
        double f = (t - ta) / (tb - ta);
        return new double[]{a[0] + (b[0] - a[0]) * f, a[1] + (b[1] - a[1]) * f};
    }

    /** Binary min-heap of (state, priority). */
    static final class Heap {
        int[] st;
        float[] pr;
        int size;

        Heap(int cap) {
            st = new int[cap];
            pr = new float[cap];
        }

        void push(int s, float p) {
            if (size == st.length) {
                st = Arrays.copyOf(st, size * 2);
                pr = Arrays.copyOf(pr, size * 2);
            }
            int i = size++;
            while (i > 0) {
                int up = (i - 1) >> 1;
                if (pr[up] <= p) break;
                st[i] = st[up];
                pr[i] = pr[up];
                i = up;
            }
            st[i] = s;
            pr[i] = p;
        }

        int pop() {
            int top = st[0];
            int s = st[--size];
            float p = pr[size];
            int i = 0;
            while (true) {
                int l = 2 * i + 1;
                if (l >= size) break;
                int r = l + 1;
                int c = r < size && pr[r] < pr[l] ? r : l;
                if (pr[c] >= p) break;
                st[i] = st[c];
                pr[i] = pr[c];
                i = c;
            }
            st[i] = s;
            pr[i] = p;
            return top;
        }
    }
}
