package com.github.xandergos.terraindiffusionmc.underlands;

import com.github.xandergos.terraindiffusionmc.world.TerrainColumns;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;

/**
 * Fills density volumes from the underlands field.
 *
 * <p>Minecraft asks for each channel separately (cave density during the noise fill, the lode
 * channels in the material rule), usually over the same 4x8x4 cell grid of a chunk. The first
 * request computes all four channels for the whole grid in one batch and keeps them in a per-thread
 * cache, so later requests for another channel or a lower part of the column are copies. Points more
 * than 8 blocks above the local surface are never computed: there is nothing to carve there.
 * Surface entrances ({@link CaveEntrances}) are cut into the cave channel right after Turbine.</p>
 */
public final class UnderlandsFields {
    public static final int CAVE = 0, LODE = 1, KIND = 2, RIVER = 3;
    /** Values for points that are not computed (high above the surface, or before a world is loaded). */
    static final float[] SKIPPED = {1.5f, -1f, 0f, 1f};

    private static final ThreadLocal<Cache> CACHE = ThreadLocal.withInitial(Cache::new);

    private UnderlandsFields() {
    }

    private static final class Cache {
        DensityVolume volume;
        UnderlandsSeed seed;
        float[][] values = new float[4][];
        // scratch
        float[] x = new float[0], y = new float[0], z = new float[0], s = new float[0];
        int[] index = new int[0], bx = new int[0], bz = new int[0];
    }

    public static void fill(int channel, DensityBuffer output, DensityVolume volume) {
        UnderlandsSeed seed = Turbine.seed();
        if (seed == null) {
            for (int i = 0, n = volume.size(); i < n; i++) output.set(i, SKIPPED[channel]);
            return;
        }
        Cache cache = CACHE.get();
        if (cache.seed == seed && cache.volume != null && copySubset(cache, channel, output, volume)) return;
        compute(cache, seed, volume);
        float[] v = cache.values[channel];
        for (int i = 0, n = volume.size(); i < n; i++) output.set(i, v[i]);
    }

    /**
     * The per-thread cached values of one channel over {@code volume} (computing them if needed),
     * indexed by {@link DensityVolume#indexUnchecked}. Shared and overwritten by the next call on this
     * thread: read it right away. Null before a world is loaded. Used by Turbine v3, which asks for the
     * same cell grid vanilla's interpolation would, so the material pass later hits the same cache.
     */
    public static float[] cachedChannel(int channel, DensityVolume volume) {
        UnderlandsSeed seed = Turbine.seed();
        if (seed == null) return null;
        Cache cache = CACHE.get();
        if (cache.seed != seed || cache.volume == null || !cache.volume.equals(volume)) compute(cache, seed, volume);
        return cache.values[channel];
    }

    /** Serves {@code volume} from the cache if it is the cached grid or a vertical slice of it. */
    private static boolean copySubset(Cache cache, int channel, DensityBuffer output, DensityVolume volume) {
        DensityVolume c = cache.volume;
        if (c.equals(volume)) {
            float[] v = cache.values[channel];
            for (int i = 0, n = volume.size(); i < n; i++) output.set(i, v[i]);
            return true;
        }
        if (c.minBlockX() != volume.minBlockX() || c.minBlockZ() != volume.minBlockZ()
                || c.sizeX() != volume.sizeX() || c.sizeZ() != volume.sizeZ()
                || c.stepBlockX() != volume.stepBlockX() || c.stepBlockZ() != volume.stepBlockZ()
                || c.stepBlockY() != volume.stepBlockY()) {
            return false;
        }
        int dy = volume.minBlockY() - c.minBlockY();
        if (dy < 0 || dy % c.stepBlockY() != 0) return false;
        int offY = dy / c.stepBlockY();
        if (offY + volume.sizeY() > c.sizeY()) return false;
        float[] v = cache.values[channel];
        for (int zi = 0; zi < volume.sizeZ(); zi++) {
            for (int xi = 0; xi < volume.sizeX(); xi++) {
                int src = c.indexUnchecked(xi, offY, zi);
                int dst = volume.indexUnchecked(xi, 0, zi);
                for (int yi = 0; yi < volume.sizeY(); yi++) output.set(dst + yi, v[src + yi]);
            }
        }
        return true;
    }

    private static void compute(Cache cache, UnderlandsSeed seed, DensityVolume volume) {
        int total = volume.size();
        for (int ch = 0; ch < 4; ch++) {
            if (cache.values[ch] == null || cache.values[ch].length < total) cache.values[ch] = new float[total];
        }
        if (cache.x.length < total) {
            cache.x = new float[total];
            cache.y = new float[total];
            cache.z = new float[total];
            cache.s = new float[total];
            cache.index = new int[total];
            cache.bx = new int[total];
            cache.bz = new int[total];
        }
        int n = 0;
        TerrainColumns.Cursor cursor = new TerrainColumns.Cursor();
        for (int zi = 0; zi < volume.sizeZ(); zi++) {
            int bz = volume.blockZ(zi);
            float wz = Math.floorMod(bz, UnderlandsProgram.WRAP);
            for (int xi = 0; xi < volume.sizeX(); xi++) {
                int bx = volume.blockX(xi);
                float wx = Math.floorMod(bx, UnderlandsProgram.WRAP);
                int surface = cursor.surfaceY(bx, bz);
                int base = volume.indexUnchecked(xi, 0, zi);
                for (int yi = 0; yi < volume.sizeY(); yi++) {
                    int by = volume.blockY(yi);
                    int idx = base + yi;
                    if (by > surface + 8) {
                        for (int ch = 0; ch < 4; ch++) cache.values[ch][idx] = SKIPPED[ch];
                        continue;
                    }
                    cache.x[n] = wx;
                    cache.y[n] = by;
                    cache.z[n] = wz;
                    cache.s[n] = surface;
                    cache.index[n] = idx;
                    cache.bx[n] = bx;
                    cache.bz[n] = bz;
                    n++;
                }
            }
        }
        if (n > 0) {
            float[][] out = new float[4][n];
            Turbine.evaluate(n, cache.x, cache.y, cache.z, cache.s, out);
            // Surface entrances: a separate Java step after Turbine, so both back ends agree.
            CaveEntrances entrances = CaveEntrances.current();
            if (entrances != null) entrances.carve(n, cache.bx, cache.y, cache.bz, cache.s, out[0], null);
            for (int i = 0; i < n; i++) {
                int idx = cache.index[i];
                cache.values[0][idx] = out[0][i];
                cache.values[1][idx] = out[1][i];
                cache.values[2][idx] = out[2][i];
                cache.values[3][idx] = out[3][i];
            }
        }
        cache.volume = volume;
        cache.seed = seed;
    }

    /** Single point, for code outside the volume path (vault placement, debug). Java only. */
    public static float[] samplePoint(int x, int y, int z, int surface) {
        UnderlandsSeed seed = Turbine.seed();
        if (seed == null || y > surface + 8) return SKIPPED.clone();
        float[][] out = new float[4][1];
        Turbine.evaluateJava(seed, 1,
                new float[]{Math.floorMod(x, UnderlandsProgram.WRAP)}, new float[]{y},
                new float[]{Math.floorMod(z, UnderlandsProgram.WRAP)}, new float[]{surface}, out);
        CaveEntrances entrances = CaveEntrances.current();
        if (entrances != null) {
            entrances.carve(1, new int[]{x}, new float[]{y}, new int[]{z}, new float[]{surface}, out[0], null);
        }
        return new float[]{out[0][0], out[1][0], out[2][0], out[3][0]};
    }
}
