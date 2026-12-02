package com.github.xandergos.terraindiffusionmc.underlands;

import java.util.Arrays;

/**
 * Coarse map of the underlands cavern air under one square of columns, for LOD bridges that would
 * otherwise draw everything below the surface as solid rock.
 *
 * <p>The cave field is sampled once per 4x4 columns and every 8 blocks of height across the
 * underlands band (the same 8-block vertical step the chunk generator interpolates over), through
 * {@link Turbine#evaluate}, so the GPU graph serves it when it is available. Upper cave tiers and
 * surface entrances are left out on purpose: at LOD distance only the big caverns matter.</p>
 */
public final class CavernMask {
    public static final int STEP_XZ = 4;
    public static final int STEP_Y = 8;
    /** Rock kept between the surface and the highest sampled point. */
    private static final int SURFACE_CLEARANCE = 16;

    private static final int[] NONE = new int[0];

    private final int cells;
    /** Per coarse cell: absolute Y pairs [bottom, top) of air, bottom-up. */
    private final int[][] runs;

    private CavernMask(int cells, int[][] runs) {
        this.cells = cells;
        this.runs = runs;
    }

    /**
     * Samples the caverns under a {@code side} x {@code side} square starting at block
     * ({@code originX}, {@code originZ}). {@code surfaces} holds each column's surface Y, row-major
     * by Z then X. Returns an empty mask before a world is loaded.
     */
    public static CavernMask sample(int originX, int originZ, int side, int[] surfaces) {
        int cells = Math.max(1, side / STEP_XZ);
        int[][] runs = new int[cells * cells][];
        Arrays.fill(runs, NONE);
        UnderlandsSeed seed = Turbine.seed();
        if (seed == null) return new CavernMask(cells, runs);
        UnderlandsLayout layout = seed.layout;
        int yLo = layout.floorY() + STEP_Y / 2;
        int yHi = layout.topY();
        int levels = Math.max(0, (yHi - yLo) / STEP_Y + 1);
        if (levels == 0) return new CavernMask(cells, runs);

        int max = cells * cells * levels;
        float[] xs = new float[max], ys = new float[max], zs = new float[max], ss = new float[max];
        int[] cellOf = new int[max], levelOf = new int[max];
        int n = 0;
        for (int cz = 0; cz < cells; cz++) {
            for (int cx = 0; cx < cells; cx++) {
                int lx = cx * STEP_XZ + STEP_XZ / 2, lz = cz * STEP_XZ + STEP_XZ / 2;
                int surface = surfaces[Math.min(side - 1, lz) * side + Math.min(side - 1, lx)];
                // Lowest surface in the cell, so a cliff edge never gets air poking through it.
                for (int dz = 0; dz < STEP_XZ; dz++) {
                    for (int dx = 0; dx < STEP_XZ; dx++) {
                        int x = cx * STEP_XZ + dx, z = cz * STEP_XZ + dz;
                        if (x < side && z < side) surface = Math.min(surface, surfaces[z * side + x]);
                    }
                }
                float wx = Math.floorMod(originX + lx, UnderlandsProgram.WRAP);
                float wz = Math.floorMod(originZ + lz, UnderlandsProgram.WRAP);
                for (int l = 0; l < levels; l++) {
                    int y = yLo + l * STEP_Y;
                    if (y > surface - SURFACE_CLEARANCE) break;
                    xs[n] = wx;
                    ys[n] = y;
                    zs[n] = wz;
                    ss[n] = surface;
                    cellOf[n] = cz * cells + cx;
                    levelOf[n] = l;
                    n++;
                }
            }
        }
        if (n == 0) return new CavernMask(cells, runs);
        float[][] out = new float[4][n];
        Turbine.evaluate(n, xs, ys, zs, ss, out);

        boolean[] air = new boolean[cells * cells * levels];
        for (int i = 0; i < n; i++) {
            if (out[UnderlandsFields.CAVE][i] < 0f) air[cellOf[i] * levels + levelOf[i]] = true;
        }
        int[] scratch = new int[levels * 2 + 2];
        for (int c = 0; c < cells * cells; c++) {
            int k = 0;
            int l = 0;
            while (l < levels) {
                if (!air[c * levels + l]) {
                    l++;
                    continue;
                }
                int start = l;
                while (l < levels && air[c * levels + l]) l++;
                // Each sample stands for the 8 blocks around it.
                scratch[k++] = yLo + start * STEP_Y - STEP_Y / 2;
                scratch[k++] = yLo + (l - 1) * STEP_Y + STEP_Y / 2;
            }
            if (k > 0) runs[c] = Arrays.copyOf(scratch, k);
        }
        return new CavernMask(cells, runs);
    }

    /** Number of air runs over all coarse cells (for logs and tests). */
    public int runCount() {
        int n = 0;
        for (int[] r : runs) n += r.length / 2;
        return n;
    }

    /** Air runs (absolute Y pairs, bottom-up) for the column at local ({@code x}, {@code z}). */
    public int[] runs(int x, int z) {
        int cx = Math.min(cells - 1, x / STEP_XZ), cz = Math.min(cells - 1, z / STEP_XZ);
        return runs[cz * cells + cx];
    }
}
