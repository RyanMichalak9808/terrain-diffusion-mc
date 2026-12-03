package com.github.xandergos.terraindiffusionmc.overboost;

import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.underlands.UnderlandsLayout;
import com.github.xandergos.terraindiffusionmc.world.TerrainColumns;
import com.github.xandergos.terraindiffusionmc.world.WorldScaleManager;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Decides what (if anything) Overboost builds at a structure site and lays out its blueprint.
 *
 * <p>Everything is a pure function of the world seed, the world scale and the site chunk: the
 * terrain heights come from Terrain Diffusion's heightmap (the same one the chunk density uses),
 * the latent comes from (seed, chunkX, chunkZ), so the structure and its trail come out the same
 * no matter which chunk asks first. Plans are cached per site.</p>
 *
 * <p>Theme selection, on the 128x128 block patch around the site:</p>
 * <ul>
 *   <li>a fixed share of sites (by seed hash) go underground: an Underlands Ruin on the floor of the
 *   tallest cavern under the site, if there is one;</li>
 *   <li>otherwise a valley-span detector looks for a trough with rims on both sides along x or z:
 *   Massive Valley Bridge;</li>
 *   <li>else a summit near the middle that stands well above the patch rim: High-Peak Mountain Temple;</li>
 *   <li>else a steep step (a cliff) somewhere in the patch: Cliffside Winter Fortress;</li>
 *   <li>else nothing: flat land and open water get no mega-structure.</li>
 * </ul>
 */
public final class OverboostPlanner {
    private static final Logger LOG = LoggerFactory.getLogger(OverboostPlanner.class);
    static final int G = Overboost.GRID;
    static final int PATCH = G * Overboost.CELL; // 128 blocks
    static final int SEA_LEVEL = 63;

    private static final Map<Long, CompletableFuture<Plan>> CACHE = new ConcurrentHashMap<>();
    private static volatile long cacheSeed = Long.MIN_VALUE;
    private static volatile int cacheScale = -1;

    private OverboostPlanner() {
    }

    /** Ground at a column: the Y of the top solid block. */
    public interface Ground {
        int at(int x, int z);
    }

    /** Finds cavern floors under the site; only structure generation can provide one. */
    public interface CavernProbe {
        /** The Y of the floor block of the tallest open cavern in [minY, maxY] at the column, or Integer.MIN_VALUE. */
        int tallestFloor(int x, int z, int minY, int maxY);

        /** The floor closest to {@code nearY} within {@code range}, or Integer.MIN_VALUE. */
        int floorNear(int x, int z, int nearY, int range);
    }

    /** A site's decision and blueprint. {@code theme == null} means nothing is built here. */
    public record Plan(@Nullable OverboostTheme theme, String reason, int siteChunkX, int siteChunkZ,
                       int originX, int originZ, int anchorY, List<Blueprint.Module> modules,
                       int gateX, int gateY, int gateZ, int gateRot, List<String> repairs, boolean approximate) {
        public int centerX() {
            return originX + PATCH / 2;
        }

        public int centerZ() {
            return originZ + PATCH / 2;
        }

        public int floorY(Blueprint.Module m) {
            return anchorY + Overboost.TIER * m.level();
        }

        public int cellMinX(Blueprint.Module m) {
            return originX + m.cellX() * Overboost.CELL;
        }

        public int cellMinZ(Blueprint.Module m) {
            return originZ + m.cellZ() * Overboost.CELL;
        }
    }

    static Plan none(int cx, int cz, String reason) {
        return new Plan(null, reason, cx, cz, cx * 16 + 8 - PATCH / 2, cz * 16 + 8 - PATCH / 2, 0, List.of(),
                0, 0, 0, 0, List.of(), false);
    }

    static long key(int cx, int cz) {
        return ((long) cx << 32) ^ (cz & 0xFFFFFFFFL);
    }

    /**
     * Share of sites kept for the underlands whatever {@code twinscroll.overboost.underlands_share}
     * says, so lowering that setting thins the ruins without putting more buildings on the surface.
     */
    static final double UNDERGROUND_BAND = 0.25;

    /**
     * Whether the seed hash sends this site underground (whether or not a ruin is then built there).
     * Cheap; the trail stamper uses it to skip sites.
     */
    public static boolean underlandsSite(long seed, int cx, int cz) {
        return hash01(seed, cx, cz, 0x5EEDL) < Math.max(UNDERGROUND_BAND, TerrainDiffusionConfig.overboostUnderlandsShare());
    }

    /** Whether an underground site actually gets a ruin: {@code underlands_share} of all sites do. */
    static boolean underlandsRuinRolled(long seed, int cx, int cz) {
        return hash01(seed, cx, cz, 0x5EEDL) < TerrainDiffusionConfig.overboostUnderlandsShare();
    }

    static double hash01(long seed, int cx, int cz, long salt) {
        long h = seed ^ salt * 0x9E3779B97F4A7C15L;
        h ^= (long) cx * 0xD6E8FEB86659FD93L;
        h = Long.rotateLeft(h, 29) ^ (long) cz * 0xBF58476D1CE4E5B9L;
        h = (h ^ (h >>> 31)) * 0x94D049BB133111EBL;
        h ^= h >>> 29;
        return (h >>> 11) * 0x1.0p-53;
    }

    /** The cached plan for a site, computing it once. {@code probe} is only needed for underground sites. */
    public static Plan plan(long seed, int cx, int cz, @Nullable CavernProbe probe) {
        int scale = WorldScaleManager.getCurrentScale();
        if (seed != cacheSeed || scale != cacheScale) {
            synchronized (CACHE) {
                if (seed != cacheSeed || scale != cacheScale) {
                    CACHE.clear();
                    Trails.clear();
                    cacheSeed = seed;
                    cacheScale = scale;
                }
            }
        }
        if (LocalTerrainProvider.inFarLookup()) {
            // A /locate or explorer-map search: answer from whatever the far lookup sees and never
            // cache it, since uncached terrain is only approximated there.
            CompletableFuture<Plan> done = CACHE.get(key(cx, cz));
            if (done != null && done.isDone()) return done.join();
            return classifyOnly(seed, cx, cz, probe);
        }
        boolean under = underlandsSite(seed, cx, cz);
        if (under && !underlandsRuinRolled(seed, cx, cz)) return none(cx, cz, "underground site without a ruin (underlands_share)");
        if (under && probe == null) return none(cx, cz, "underground site (needs a cavern probe)");
        long k = key(cx, cz);
        CompletableFuture<Plan> mine = new CompletableFuture<>();
        CompletableFuture<Plan> f = CACHE.putIfAbsent(k, mine);
        if (f == null) {
            try {
                mine.complete(under ? planUnderlands(seed, cx, cz, probe) : planSurface(seed, cx, cz));
            } catch (Throwable t) {
                LOG.warn("Overboost: planning site {},{} failed: {}", cx, cz, t.toString());
                mine.complete(none(cx, cz, "planning failed: " + t));
            }
            if (CACHE.size() > 4096) CACHE.clear();
            f = mine;
        }
        return f.join();
    }

    static void clearCache() {
        CACHE.clear();
    }

    // ------------------------------------------------------------------------------------------
    // Surface sites
    // ------------------------------------------------------------------------------------------

    static Ground terrainGround() {
        TerrainColumns.Cursor cursor = new TerrainColumns.Cursor();
        return (x, z) -> cursor.surfaceY(x, z) - 1;
    }

    /** 16x16 heights at 8-block spacing over the patch centred on (cx, cz): rows z, columns x. */
    static int[][] coarse(Ground g, int centerX, int centerZ) {
        int[][] h = new int[G][G];
        int ox = centerX - PATCH / 2 + 4, oz = centerZ - PATCH / 2 + 4;
        for (int i = 0; i < G; i++) for (int j = 0; j < G; j++) h[i][j] = g.at(ox + j * 8, oz + i * 8);
        return h;
    }

    record Choice(OverboostTheme theme, int centerX, int centerZ, String reason) {
    }

    /** Patch centres tried around a site: the site itself, then 48 blocks out in 8 directions. */
    static final int[][] OFFSETS = {{0, 0}, {48, 0}, {-48, 0}, {0, 48}, {0, -48}, {48, 48}, {-48, -48}, {48, -48}, {-48, 48}};

    /**
     * Looks at the site and eight shifted patches around it, and takes the rarest landform any of
     * them shows (bridge over temple over fortress), so a peak or gorge just off the site still counts.
     */
    static Choice classify(Ground g, int cx, int cz) {
        Choice[] best = new Choice[3];
        Choice first = null;
        for (int[] o : OFFSETS) {
            Choice c = classifyAt(g, cx * 16 + 8 + o[0], cz * 16 + 8 + o[1]);
            if (first == null) first = c;
            if (c.theme == null) continue;
            int rank = c.theme == OverboostTheme.VALLEY_BRIDGE ? 0 : c.theme == OverboostTheme.MOUNTAIN_TEMPLE ? 1 : 2;
            if (best[rank] == null) best[rank] = c;
            if (rank == 0) break;
        }
        for (Choice c : best) if (c != null) return c;
        return first;
    }

    static Choice classifyAt(Ground g, int centerX, int centerZ) {
        int[][] h = coarse(g, centerX, centerZ);
        int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE;
        for (int[] row : h) for (int v : row) {
            min = Math.min(min, v);
            max = Math.max(max, v);
        }
        int relief = max - min;
        // Valley-span detector: a trough crossing the middle with a rim on each side.
        int bestDepth = 0, bestAxis = -1, bestFloorIdx = 8;
        for (int axis = 0; axis < 2; axis++) {
            float[] p = new float[G];
            for (int i = 0; i < G; i++) {
                float s = 0;
                for (int w = 6; w < 10; w++) s += axis == 0 ? h[w][i] : h[i][w];
                p[i] = s / 4;
            }
            float rimA = Float.NEGATIVE_INFINITY, rimB = Float.NEGATIVE_INFINITY, floor = Float.POSITIVE_INFINITY;
            int floorIdx = 8;
            for (int i = 0; i < 6; i++) rimA = Math.max(rimA, p[i]);
            for (int i = 10; i < G; i++) rimB = Math.max(rimB, p[i]);
            for (int i = 4; i < 12; i++) if (p[i] < floor) {
                floor = p[i];
                floorIdx = i;
            }
            int depth = (int) (Math.min(rimA, rimB) - floor);
            if (Math.min(rimA, rimB) >= SEA_LEVEL + 3 && depth > bestDepth) {
                bestDepth = depth;
                bestAxis = axis;
                bestFloorIdx = floorIdx;
            }
        }
        if (bestDepth >= TerrainDiffusionConfig.overboostBridgeMinDepth()) {
            // Centre the patch on the valley floor across the span.
            int shift = Math.max(-3, Math.min(3, bestFloorIdx - 8)) * 8;
            return new Choice(OverboostTheme.VALLEY_BRIDGE, centerX + (bestAxis == 0 ? shift : 0),
                    centerZ + (bestAxis == 1 ? shift : 0), "valley " + bestDepth + " deep along " + (bestAxis == 0 ? "x" : "z"));
        }
        int centre = h[7][7] + h[7][8] + h[8][7] + h[8][8];
        if (centre / 4 < SEA_LEVEL + 1) return new Choice(null, centerX, centerZ, "water or shore");
        // Peak: the patch's highest ground sits in the middle and stands well above the rim.
        int innerMax = Integer.MIN_VALUE, pi = 8, pj = 8;
        for (int i = 4; i < 12; i++) for (int j = 4; j < 12; j++) if (h[i][j] > innerMax) {
            innerMax = h[i][j];
            pi = i;
            pj = j;
        }
        long rimSum = 0;
        int rimN = 0;
        for (int i = 0; i < G; i++) for (int j = 0; j < G; j++) {
            if (i == 0 || j == 0 || i == G - 1 || j == G - 1) {
                rimSum += h[i][j];
                rimN++;
            }
        }
        int prominence = innerMax - (int) (rimSum / rimN);
        if (innerMax >= max - 4 && prominence >= TerrainDiffusionConfig.overboostPeakMinProminence()) {
            int sx = centerX + Math.max(-32, Math.min(32, (pj - 8) * 8 + 4));
            int sz = centerZ + Math.max(-32, Math.min(32, (pi - 8) * 8 + 4));
            return new Choice(OverboostTheme.MOUNTAIN_TEMPLE, sx, sz, "peak " + prominence + " above the rim");
        }
        int step = 0;
        for (int i = 0; i < G; i++) for (int j = 0; j < G; j++) {
            if (j + 1 < G) step = Math.max(step, Math.abs(h[i][j + 1] - h[i][j]));
            if (i + 1 < G) step = Math.max(step, Math.abs(h[i + 1][j] - h[i][j]));
        }
        if (step >= TerrainDiffusionConfig.overboostCliffMinStep() && relief >= 20) {
            return new Choice(OverboostTheme.CLIFFSIDE_FORTRESS, centerX, centerZ, "cliff step " + step + ", relief " + relief);
        }
        return new Choice(null, centerX, centerZ, "too gentle (relief " + relief + ", step " + step + ", valley " + bestDepth + ")");
    }

    static Plan classifyOnly(long seed, int cx, int cz, @Nullable CavernProbe probe) {
        OverboostTheme theme;
        int x = cx * 16 + 8, z = cz * 16 + 8, y = 64;
        String reason;
        if (underlandsSite(seed, cx, cz)) {
            if (!underlandsRuinRolled(seed, cx, cz)) return none(cx, cz, "underground site without a ruin (underlands_share)");
            if (probe == null) return none(cx, cz, "underground site");
            UnderlandsLayout layout = UnderlandsLayout.current();
            y = probe.tallestFloor(x, z, layout.floorY() + 2, layout.topY());
            if (y == Integer.MIN_VALUE) return none(cx, cz, "no cavern");
            theme = OverboostTheme.UNDERLANDS_RUIN;
            reason = "cavern (approximate)";
        } else {
            Ground g = terrainGround();
            Choice c = classify(g, cx, cz);
            if (c.theme == null) return none(cx, cz, c.reason);
            theme = c.theme;
            x = c.centerX;
            z = c.centerZ;
            y = g.at(x, z);
            reason = c.reason + " (approximate)";
        }
        List<Blueprint.Module> one = List.of(new Blueprint.Module(G / 2, G / 2, Blueprint.SANCTUM, 0, 0));
        return new Plan(theme, reason, cx, cz, x - PATCH / 2, z - PATCH / 2, y, one, x, y + 1, z, 0, List.of(), true);
    }

    static Plan planSurface(long seed, int cx, int cz) {
        Ground g = terrainGround();
        Choice c = classify(g, cx, cz);
        if (c.theme == null) return none(cx, cz, c.reason);
        int ox = c.centerX - PATCH / 2, oz = c.centerZ - PATCH / 2;
        int[] samples = new int[Overboost.SAMPLES * Overboost.SAMPLES];
        for (int i = 0; i < Overboost.SAMPLES; i++) {
            for (int j = 0; j < Overboost.SAMPLES; j++) {
                samples[i * Overboost.SAMPLES + j] = g.at(ox + j * 4 + 2, oz + i * 4 + 2);
            }
        }
        return finish(seed, cx, cz, c.theme, c.reason, ox, oz, samples);
    }

    // ------------------------------------------------------------------------------------------
    // Underlands sites
    // ------------------------------------------------------------------------------------------

    static Plan planUnderlands(long seed, int cx, int cz, CavernProbe probe) {
        UnderlandsLayout layout = UnderlandsLayout.current();
        int centerX = cx * 16 + 8, centerZ = cz * 16 + 8;
        int anchor = probe.tallestFloor(centerX, centerZ, layout.floorY() + 2, layout.topY());
        if (anchor == Integer.MIN_VALUE) return none(cx, cz, "no open cavern under the site");
        int ox = centerX - PATCH / 2, oz = centerZ - PATCH / 2;
        // Probe an 8x8 grid of floors near the anchor, then fill the 32x32 samples from it.
        int n = 8;
        int[] floors = new int[n * n];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                int f = probe.floorNear(ox + j * 16 + 8, oz + i * 16 + 8, anchor, 24);
                floors[i * n + j] = f == Integer.MIN_VALUE ? anchor - 60 : f;
            }
        }
        int[] samples = new int[Overboost.SAMPLES * Overboost.SAMPLES];
        for (int i = 0; i < Overboost.SAMPLES; i++) {
            for (int j = 0; j < Overboost.SAMPLES; j++) {
                samples[i * Overboost.SAMPLES + j] = floors[(i / 4) * n + (j / 4)];
            }
        }
        // The anchor is the four centre samples' mean, like the training data.
        return finish(seed, cx, cz, OverboostTheme.UNDERLANDS_RUIN, "cavern floor at y=" + anchor, ox, oz, samples);
    }

    // ------------------------------------------------------------------------------------------

    static Plan finish(long seed, int cx, int cz, OverboostTheme theme, String reason, int ox, int oz, int[] samples) {
        int s = Overboost.SAMPLES;
        int anchor = Math.round((samples[15 * s + 15] + samples[15 * s + 16] + samples[16 * s + 15] + samples[16 * s + 16]) / 4f);
        float[] elev = new float[s * s];
        for (int i = 0; i < elev.length; i++) {
            float tiers = (samples[i] - anchor) / (float) Overboost.TIER;
            elev[i] = Math.max(-10f, Math.min(10f, tiers)) / 10f;
        }
        float[] latent = Overboost.latent(seed, cx, cz);
        Overboost.Output out = Overboost.run(List.of(new Overboost.Input(elev, theme.ordinal(), latent))).get(0);
        Blueprint bp = Blueprint.decode(out);
        int count = bp.count();
        if (count < TerrainDiffusionConfig.overboostMinModules()) {
            return none(cx, cz, theme.id + " blueprint too small (" + count + " modules; " + bp.repairs + ")");
        }
        List<Blueprint.Module> modules = bp.modules();
        int gx = bp.gate % G, gz = bp.gate / G, gr = bp.rot[bp.gate];
        int floor = anchor + Overboost.TIER * bp.level[bp.gate];
        // Trail start: just outside the gatehouse door, at its floor.
        int doorX = ox + gx * Overboost.CELL + 4 + Blueprint.DX[gr] * 5;
        int doorZ = oz + gz * Overboost.CELL + 4 + Blueprint.DZ[gr] * 5;
        return new Plan(theme, reason, cx, cz, ox, oz, anchor, modules, doorX, floor, doorZ, gr, bp.repairs, false);
    }
}
