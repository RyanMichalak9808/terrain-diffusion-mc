package com.github.xandergos.terraindiffusionmc.underlands;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntBinaryOperator;

/**
 * Surface cave entrances: occasional openings that cut from the surface down into the first cave
 * tier, so the caves below can be found from above ground.
 *
 * <p>Three kinds, picked per site:</p>
 * <ul>
 *   <li><b>Sloped tunnel</b>: a wide cave mouth on a hillside that runs uphill into the rock and
 *   descends at 25 to 35 degrees, ending in a small chamber.</li>
 *   <li><b>Sinkhole</b>: a funnel-shaped pit that narrows into a slightly leaning shaft.</li>
 *   <li><b>Ravine mouth</b>: a short, steep-walled slot open to the sky, deepest in the middle.</li>
 * </ul>
 *
 * <p>This is a separate carve step applied after the Turbine field (GPU or Java) has been computed,
 * so the Turbine kernel and its ONNX graph are unchanged and stay bit-identical. Everything here is
 * plain Java over the world seed, so both back ends get the same entrances. Sites sit on a
 * {@value #CELL}-block grid, at most one per cell; {@code caves.entrances} scales how many cells get
 * one (0 turns entrances off). Each feature is one wide, smooth shape (no thin noodles) so it
 * survives the 4x8x4 cell interpolation of the cave density.</p>
 *
 * <p>Clean-room design: the idea of caves that open to the surface comes from looking at JJThunder
 * To The Max in game; no file or value of that pack is used.</p>
 */
public final class CaveEntrances {
    /** Site grid in blocks. */
    public static final int CELL = 128;
    /** Share of cells with an entrance at {@code caves.entrances = 1}. */
    static final double BASE_CHANCE = 0.35;
    /** Path samples per tunnel. */
    private static final int SEGMENTS = 14;

    public enum Kind { TUNNEL, SINKHOLE, RAVINE }

    /** One entrance. Coordinates are absolute blocks; {@code anchorY} is the surface at the mouth. */
    public static final class Site {
        public final Kind kind;
        public final int cellX, cellZ;
        public final float mouthX, mouthZ, anchorY;
        /** Horizontal heading (radians) and how far below the mouth the entrance reaches. */
        public final float heading, depth;
        // Tunnel: path points (x, y, z) and radius per point; sinkhole/ravine: shape parameters.
        final float[] px, py, pz, pr;
        final float chamberR, chamberH, mouthR, shaftR, driftX, driftZ, halfLength, halfWidth, wobblePhase;
        // Bounding box for fast rejects.
        final float minX, maxX, minZ, maxZ, minY, maxY;

        Site(Kind kind, int cellX, int cellZ, float mouthX, float mouthZ, float anchorY, float heading, float depth,
             float[] px, float[] py, float[] pz, float[] pr, float chamberR, float chamberH, float mouthR, float shaftR,
             float driftX, float driftZ, float halfLength, float halfWidth, float wobblePhase) {
            this.kind = kind;
            this.cellX = cellX;
            this.cellZ = cellZ;
            this.mouthX = mouthX;
            this.mouthZ = mouthZ;
            this.anchorY = anchorY;
            this.heading = heading;
            this.depth = depth;
            this.px = px;
            this.py = py;
            this.pz = pz;
            this.pr = pr;
            this.chamberR = chamberR;
            this.chamberH = chamberH;
            this.mouthR = mouthR;
            this.shaftR = shaftR;
            this.driftX = driftX;
            this.driftZ = driftZ;
            this.halfLength = halfLength;
            this.halfWidth = halfWidth;
            this.wobblePhase = wobblePhase;
            float x0 = mouthX, x1 = mouthX, z0 = mouthZ, z1 = mouthZ, y0 = anchorY - depth, y1 = anchorY + 12;
            float pad;
            switch (kind) {
                case TUNNEL -> {
                    for (int i = 0; i < px.length; i++) {
                        x0 = Math.min(x0, px[i]);
                        x1 = Math.max(x1, px[i]);
                        z0 = Math.min(z0, pz[i]);
                        z1 = Math.max(z1, pz[i]);
                        y0 = Math.min(y0, py[i]);
                    }
                    pad = Math.max(chamberR, mouthR) + 4;
                    y0 -= chamberH + 4;
                }
                case SINKHOLE -> {
                    x0 = Math.min(x0, mouthX + driftX);
                    x1 = Math.max(x1, mouthX + driftX);
                    z0 = Math.min(z0, mouthZ + driftZ);
                    z1 = Math.max(z1, mouthZ + driftZ);
                    pad = Math.max(mouthR + 12, chamberR) + 4;
                    y0 -= chamberH + 4;
                }
                default -> {
                    pad = halfLength + halfWidth + 8;
                    y0 -= 4;
                    // Ravine walls are open to the sky, so the top is the highest local surface.
                    y1 = Float.MAX_VALUE;
                }
            }
            minX = x0 - pad;
            maxX = x1 + pad;
            minZ = z0 - pad;
            maxZ = z1 + pad;
            minY = y0;
            maxY = y1;
        }

        public float halfLength() {
            return halfLength;
        }

        public String describe() {
            return String.format("%s at %d %d %d, heading %d deg, %d blocks deep",
                    kind.name().toLowerCase(), Math.round(mouthX), Math.round(anchorY), Math.round(mouthZ),
                    Math.round(Math.toDegrees(heading)), Math.round(depth));
        }

        /**
         * Block columns (x, z) of a vertical section through the entrance: {@code back} blocks
         * before the mouth, then along the tunnel's path (or straight along the heading), then
         * {@code after} blocks past the end. For debug images.
         */
        public int[][] sectionColumns(int back, int after) {
            double hx = Math.cos(heading), hz = Math.sin(heading);
            List<int[]> cols = new ArrayList<>();
            for (int t = -back; t < 0; t++) cols.add(new int[]{(int) Math.floor(mouthX + hx * t), (int) Math.floor(mouthZ + hz * t)});
            double ex = mouthX, ez = mouthZ, dx = hx, dz = hz;
            if (kind == Kind.TUNNEL) {
                for (int i = 1; i + 1 < px.length; i++) {
                    double sx = px[i + 1] - px[i], sz = pz[i + 1] - pz[i], len = Math.hypot(sx, sz);
                    for (double u = 0; u < len; u += 1) {
                        cols.add(new int[]{(int) Math.floor(px[i] + sx * u / len), (int) Math.floor(pz[i] + sz * u / len)});
                    }
                    if (len > 0) {
                        dx = sx / len;
                        dz = sz / len;
                    }
                    ex = px[i + 1];
                    ez = pz[i + 1];
                }
            } else {
                int len = kind == Kind.RAVINE ? Math.round(halfLength) : 0;
                for (int t = 0; t < len; t++) cols.add(new int[]{(int) Math.floor(mouthX + hx * t), (int) Math.floor(mouthZ + hz * t)});
                ex = mouthX + hx * len;
                ez = mouthZ + hz * len;
            }
            for (int t = 0; t < after; t++) cols.add(new int[]{(int) Math.floor(ex + dx * t), (int) Math.floor(ez + dz * t)});
            return cols.toArray(new int[0][]);
        }

        boolean overlaps(float x0, float x1, float z0, float z1) {
            return maxX >= x0 && minX <= x1 && maxZ >= z0 && minZ <= z1;
        }
    }

    private static volatile CaveEntrances current;

    private final long seed;
    private final UnderlandsLayout layout;
    private final double chance;
    private final IntBinaryOperator surface;
    /** The Turbine field, sampled (Java) to aim each entrance at a real cave below it. */
    private final UnderlandsSeed field;
    /** Sites per cell; {@link #NONE} marks a cell without one. */
    private final ConcurrentHashMap<Long, Site> sites = new ConcurrentHashMap<>();
    private static final Site NONE = new Site(Kind.SINKHOLE, 0, 0, 0, 0, 0, 0, 0, null, null, null, null,
            0, 0, 0, 0, 0, 0, 0, 0, 0);

    /**
     * @param field     the world's Turbine tables (seed and layout)
     * @param frequency {@code caves.entrances}: 0.1 is the default (1 before 3.8.5), 0 is off, up to 2.5 (nearly every cell)
     * @param surface   surface Y of a block column (x, z), used to anchor each entrance's mouth
     */
    public CaveEntrances(UnderlandsSeed field, double frequency, IntBinaryOperator surface) {
        this.field = field;
        this.seed = field.seed;
        UnderlandsLayout layout = field.layout;
        this.layout = layout;
        this.chance = Math.max(0, Math.min(0.9, BASE_CHANCE * frequency));
        this.surface = surface;
    }

    public static void configure(CaveEntrances entrances) {
        current = entrances;
    }

    /** The entrances of the loaded world, or null when off or before a world is loaded. */
    public static CaveEntrances current() {
        return current;
    }

    public boolean enabled() {
        return chance > 0;
    }

    // ------------------------------------------------------------------------------------------

    /** Upper bound of how far (in blocks) any feature reaches from its own cell. */
    private int reach() {
        return (int) Math.ceil(maxDepth() * 2.2f + 40);
    }

    private float minDepth() {
        return layout.upperDepth() + 12;
    }

    private float maxDepth() {
        return layout.upperDepth() + 28 + layout.tierSpan();
    }

    /** Turbine cave density (Java) at one point, without entrances. */
    private float turbine(int x, float y, int z) {
        float[][] out = new float[4][1];
        Turbine.evaluateJava(field, 1, new float[]{Math.floorMod(x, UnderlandsProgram.WRAP)}, new float[]{y},
                new float[]{Math.floorMod(z, UnderlandsProgram.WRAP)}, new float[]{surface.applyAsInt(x, z)}, out);
        return out[0][0];
    }

    /**
     * How deep an entrance should go: the first depth (from {@link #minDepth()}) where the Turbine
     * field is open air at the entrance's end, plus a few blocks so the two join; or the fallback
     * when no cave is in reach (the entrance then ends in its own chamber).
     *
     * @param slopeRun horizontal blocks the end moves per block of depth (0 for a vertical shaft)
     */
    private float aimDepth(float mx, float mz, float anchor, float hx, float hz, float slopeRun, float fallback) {
        for (float d = minDepth(); d <= maxDepth(); d += 3) {
            int ex = Math.round(mx + hx * slopeRun * d), ez = Math.round(mz + hz * slopeRun * d);
            if (turbine(ex, anchor - d, ez) < -0.05f) return d + 4;
        }
        return fallback;
    }

    /** All sites whose bounds touch the XZ box. */
    public List<Site> sitesNear(float x0, float x1, float z0, float z1) {
        List<Site> out = new ArrayList<>(4);
        if (!enabled()) return out;
        int r = reach();
        int cx0 = Math.floorDiv((int) Math.floor(x0) - r, CELL), cx1 = Math.floorDiv((int) Math.ceil(x1) + r, CELL);
        int cz0 = Math.floorDiv((int) Math.floor(z0) - r, CELL), cz1 = Math.floorDiv((int) Math.ceil(z1) + r, CELL);
        for (int cz = cz0; cz <= cz1; cz++) {
            for (int cx = cx0; cx <= cx1; cx++) {
                Site s = site(cx, cz);
                if (s != null && s.overlaps(x0, x1, z0, z1)) out.add(s);
            }
        }
        return out;
    }

    /** The site of one grid cell, or null. Deterministic in the seed. */
    public Site site(int cx, int cz) {
        long key = ((long) cx << 32) ^ (cz & 0xFFFFFFFFL);
        Site s = sites.get(key);
        if (s == null) {
            s = build(cx, cz);
            if (sites.size() > 65536) sites.clear();
            sites.put(key, s);
        }
        return s == NONE ? null : s;
    }

    private Site build(int cx, int cz) {
        Rng r = new Rng(seed ^ 0x656E_7472_616E_6365L, cx, cz); // "entrance"
        if (r.next() >= chance) return NONE;
        float mx = cx * CELL + 16 + r.next() * (CELL - 32);
        float mz = cz * CELL + 16 + r.next() * (CELL - 32);
        int ix = Math.round(mx), iz = Math.round(mz);
        int anchor = surface.applyAsInt(ix, iz);
        int sea = layout.seaLevel();
        if (anchor < sea + 3) return NONE; // no entrances on beaches, in rivers or under the sea
        // Local slope, to point tunnels into the hill.
        float gx = surface.applyAsInt(ix + 12, iz) - surface.applyAsInt(ix - 12, iz);
        float gz = surface.applyAsInt(ix, iz + 12) - surface.applyAsInt(ix, iz - 12);
        float roll = r.next();
        Kind kind = roll < 0.5f ? Kind.TUNNEL : roll < 0.8f ? Kind.SINKHOLE : Kind.RAVINE;
        float depth = layout.upperDepth() + 16 + r.next() * (12 + 0.5f * layout.tierSpan());
        float slopeDeg = 25 + r.next() * 10;
        float lean = r.next() * 0.35f;
        float heading = (float) (r.next() * Math.PI * 2);
        float slopeLen = (float) Math.sqrt(gx * gx + gz * gz);
        if (kind == Kind.TUNNEL && slopeLen > 3) {
            // Into the hill, give or take 35 degrees.
            heading = (float) (Math.atan2(gz, gx) + (r.next() - 0.5f) * 1.2f);
        }
        float hx = (float) Math.cos(heading), hz = (float) Math.sin(heading);
        // Reach down to the first real cave below (tunnels along their slope, sinkholes along their lean).
        depth = switch (kind) {
            case TUNNEL -> aimDepth(mx, mz, anchor, hx, hz, 1f / (float) Math.tan(Math.toRadians(slopeDeg)), depth);
            case SINKHOLE -> aimDepth(mx, mz, anchor, hx, hz, lean, depth);
            case RAVINE -> aimDepth(mx, mz, anchor, hx, hz, 0, depth);
        };
        float wobble = r.next() * 6.283f;
        float mouthR = 5f + r.next() * 2.5f;
        float chamberR = 8f + r.next() * 5f;
        float chamberH = 6f + r.next() * 3f;
        switch (kind) {
            case TUNNEL -> {
                float slope = (float) Math.toRadians(slopeDeg);
                // Wider tunnels in bigger worlds: about 9 blocks across at scale 2, 12 at scale 6.
                float tubeR = 3.6f + 0.4f * layout.scale();
                mouthR = Math.max(mouthR, tubeR + 1);
                float len = depth / (float) Math.tan(slope);
                float bend = (r.next() - 0.5f) * 0.3f;
                int n = SEGMENTS + 1;
                float[] px = new float[n + 1], py = new float[n + 1], pz = new float[n + 1], pr = new float[n + 1];
                // Point 0 sits outside the hill, above the mouth, so the opening is clean.
                px[0] = mx - hx * 6;
                pz[0] = mz - hz * 6;
                py[0] = anchor + 3;
                pr[0] = mouthR + 1;
                for (int i = 0; i < n; i++) {
                    float t = i / (float) (n - 1);
                    float side = bend * len * (float) Math.sin(Math.PI * t);
                    px[i + 1] = mx + hx * len * t - hz * side;
                    pz[i + 1] = mz + hz * len * t + hx * side;
                    // Ease in so the mouth is not a vertical drop, then a steady grade.
                    float ease = t < 0.15f ? t * t / 0.3f : t - 0.075f;
                    py[i + 1] = anchor + 1 - depth * ease / 0.925f;
                    pr[i + 1] = (mouthR + (tubeR - mouthR) * Math.min(1, t * 3)) * (1 + 0.15f * (float) Math.sin(t * 9 + wobble));
                }
                return new Site(kind, cx, cz, mx, mz, anchor, heading, depth, px, py, pz, pr, chamberR, chamberH,
                        mouthR, tubeR, 0, 0, len, 0, wobble);
            }
            case SINKHOLE -> {
                float drift = lean * depth;
                return new Site(kind, cx, cz, mx, mz, anchor, heading, depth, null, null, null, null, chamberR, chamberH,
                        7f + r.next() * 6f, 4.5f + r.next() * 1.5f, hx * drift, hz * drift, 0, 0, wobble);
            }
            default -> {
                float halfLength = 22f + r.next() * 26f;
                float halfWidth = 4.5f + r.next() * 2f;
                return new Site(kind, cx, cz, mx, mz, anchor, heading, depth, null, null, null, null, 0, 0,
                        0, 0, 0, 0, halfLength, halfWidth, wobble);
            }
        }
    }

    // ------------------------------------------------------------------------------------------

    /**
     * Carves entrances into {@code cave} (density, negative = air) for {@code n} points. Points
     * whose column surface is below sea level + 2 are left alone within 16 blocks of that surface,
     * so lakes, rivers and the sea never drain into an entrance.
     */
    public void carve(int n, int[] bx, float[] y, int[] bz, float[] surf, float[] cave, int[] index) {
        if (n == 0 || !enabled()) return;
        float x0 = Float.MAX_VALUE, x1 = -Float.MAX_VALUE, z0 = Float.MAX_VALUE, z1 = -Float.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            x0 = Math.min(x0, bx[i]);
            x1 = Math.max(x1, bx[i]);
            z0 = Math.min(z0, bz[i]);
            z1 = Math.max(z1, bz[i]);
        }
        List<Site> near = sitesNear(x0, x1, z0, z1);
        if (near.isEmpty()) return;
        int sea = layout.seaLevel();
        for (int i = 0; i < n; i++) {
            float s = surf[i], py = y[i];
            if (s < sea + 2 && s - py < 16) continue;
            float d = 10f;
            for (Site site : near) d = Math.min(d, density(site, bx[i], py, bz[i], s));
            if (d < 10f) {
                int k = index == null ? i : index[i];
                cave[k] = Math.min(cave[k], Math.max(-1.5f, Math.min(1.5f, d)));
            }
        }
    }

    /** Signed density of one site at a point: negative inside, about 1/8 per block outside. 10 = far. */
    static float density(Site site, float x, float y, float z, float surface) {
        if (x < site.minX || x > site.maxX || z < site.minZ || z > site.maxZ || y < site.minY || y > site.maxY) return 10f;
        return switch (site.kind) {
            case TUNNEL -> tunnel(site, x, y, z);
            case SINKHOLE -> sinkhole(site, x, y, z);
            case RAVINE -> ravine(site, x, y, z, surface);
        };
    }

    private static float tunnel(Site s, float x, float y, float z) {
        float best = Float.MAX_VALUE;
        for (int i = 0; i + 1 < s.px.length; i++) {
            float ax = s.px[i], ay = s.py[i], az = s.pz[i];
            float dx = s.px[i + 1] - ax, dy = s.py[i + 1] - ay, dz = s.pz[i + 1] - az;
            float len2 = dx * dx + dy * dy + dz * dz;
            float t = len2 > 0 ? ((x - ax) * dx + (y - ay) * dy + (z - az) * dz) / len2 : 0;
            t = Math.max(0, Math.min(1, t));
            float cx = ax + dx * t - x, cy = (ay + dy * t - y) * 1.25f, cz = az + dz * t - z;
            float r = s.pr[i] + (s.pr[i + 1] - s.pr[i]) * t;
            float dist = (float) Math.sqrt(cx * cx + cy * cy + cz * cz) - r;
            best = Math.min(best, dist);
        }
        int last = s.px.length - 1;
        float ex = (x - s.px[last]) / s.chamberR, ey = (y - s.py[last] - s.chamberH * 0.3f) / s.chamberH, ez = (z - s.pz[last]) / s.chamberR;
        float chamber = ((float) Math.sqrt(ex * ex + ey * ey + ez * ez) - 1) * s.chamberR;
        return Math.min(best, chamber) / 8f;
    }

    private static float sinkhole(Site s, float x, float y, float z) {
        float d = s.anchorY - y; // depth below the mouth
        float t = Math.max(0, Math.min(1, d / s.depth));
        float cx = s.mouthX + s.driftX * t, cz = s.mouthZ + s.driftZ * t;
        float dx = x - cx, dz = z - cz;
        float h = (float) Math.sqrt(dx * dx + dz * dz);
        float angle = (float) Math.atan2(dz, dx);
        float wobble = 1 + 0.12f * (float) Math.sin(angle * 3 + s.wobblePhase + d * 0.05f);
        float r;
        if (d < 0) r = s.mouthR - d * 1.2f;                            // flared lip above the mouth
        else if (d < 14) r = s.mouthR + (s.shaftR - s.mouthR) * smooth(d / 14f); // funnel
        else r = s.shaftR;
        float shaft = d <= s.depth ? h - r * wobble : Float.MAX_VALUE;
        float ex = (x - (s.mouthX + s.driftX)) / s.chamberR;
        float ey = (y - (s.anchorY - s.depth + s.chamberH * 0.3f)) / s.chamberH;
        float ez = (z - (s.mouthZ + s.driftZ)) / s.chamberR;
        float chamber = ((float) Math.sqrt(ex * ex + ey * ey + ez * ez) - 1) * s.chamberR;
        return Math.min(shaft, chamber) / 8f;
    }

    private static float ravine(Site s, float x, float y, float z, float surface) {
        float hx = (float) Math.cos(s.heading), hz = (float) Math.sin(s.heading);
        float rx = x - s.mouthX, rz = z - s.mouthZ;
        float along = (rx * hx + rz * hz) / s.halfLength;   // -1 .. 1 end to end
        if (along <= -1 || along >= 1) return 10f;
        float across = -rx * hz + rz * hx;
        // Walls wander a little along the slot; jag a little with height.
        across += 2.5f * (float) Math.sin(along * 4 + s.wobblePhase) + 0.8f * (float) Math.sin(y * 0.35f + s.wobblePhase);
        float profile = 1 - along * along;
        // The floor follows the ground, so both ends taper out to the surface.
        float floor = surface - s.depth * profile;
        if (y < floor - 3) return 10f;
        // V-shaped: full width at the surface, about 40% of it at the floor.
        float topY = surface;
        float f = Math.max(0, Math.min(1, (y - floor) / Math.max(1, topY - floor)));
        float half = s.halfWidth * (0.4f + 0.6f * f) * (0.6f + 0.4f * profile);
        float side = Math.abs(across) - half;
        float bottom = floor - y;
        return Math.max(side, bottom) / 8f;
    }

    private static float smooth(float t) {
        t = Math.max(0, Math.min(1, t));
        return t * t * (3 - 2 * t);
    }

    /** Small counter-based generator: same values for the same seed and cell on every machine. */
    private static final class Rng {
        private long state;

        Rng(long seed, int cx, int cz) {
            state = UnderlandsSeed.mix(seed ^ UnderlandsSeed.mix(((long) cx << 32) ^ (cz & 0xFFFFFFFFL)));
        }

        float next() {
            state += 0x9E3779B97F4A7C15L;
            return (UnderlandsSeed.mix(state) >>> 40) / (float) (1L << 24);
        }
    }
}
