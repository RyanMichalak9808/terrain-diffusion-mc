package com.github.xandergos.terraindiffusionmc.underlands;

import java.util.HashMap;
import java.util.Map;

/**
 * Seed- and layout-dependent tables fed to the underlands kernel: the Perlin permutation, the
 * gradient table, per-channel offsets and the layout parameters. Built once per world.
 */
public final class UnderlandsSeed {
    /** The 12 edge directions of improved Perlin noise. */
    private static final float[][] DIRECTIONS = {
            {1, 1, 0}, {-1, 1, 0}, {1, -1, 0}, {-1, -1, 0},
            {1, 0, 1}, {-1, 0, 1}, {1, 0, -1}, {-1, 0, -1},
            {0, 1, 1}, {0, -1, 1}, {0, 1, -1}, {0, -1, -1},
    };

    public final long seed;
    public final UnderlandsLayout layout;
    public final boolean reachSummits;
    public final long[] perm = new long[512];
    public final float[] gx = new float[256], gy = new float[256], gz = new float[256];
    public final float[] params = new float[UnderlandsProgram.PARAM_COUNT];

    public UnderlandsSeed(long seed, UnderlandsLayout layout, boolean reachSummits) {
        this.seed = seed;
        this.layout = layout;
        this.reachSummits = reachSummits;
        long state = seed ^ 0x7464_756E_6465_726CL; // "tdunderl"
        int[] p = new int[256];
        for (int i = 0; i < 256; i++) p[i] = i;
        for (int i = 255; i > 0; i--) {
            state = mix(state + 0x9E3779B97F4A7C15L);
            int j = (int) Long.remainderUnsigned(state, i + 1);
            int t = p[i];
            p[i] = p[j];
            p[j] = t;
        }
        for (int i = 0; i < 512; i++) perm[i] = p[i & 255];
        for (int i = 0; i < 256; i++) {
            state = mix(state + 0x9E3779B97F4A7C15L);
            float[] d = DIRECTIONS[(int) Long.remainderUnsigned(state, 12)];
            gx[i] = d[0];
            gy[i] = d[1];
            gz[i] = d[2];
        }
        for (int c = 0; c < UnderlandsProgram.CHANNEL_COUNT * 3; c++) {
            state = mix(state + 0x9E3779B97F4A7C15L);
            // Multiples of 1/1024 below 256 keep every lattice coordinate exact in FP32.
            params[UnderlandsProgram.P_OFFSETS + c] = (float) ((state >>> 46) & 0x3FFFF) / 1024f;
        }
        params[UnderlandsProgram.P_FLOOR] = layout.floorY();
        params[UnderlandsProgram.P_TOP] = layout.topY();
        params[UnderlandsProgram.P_HEIGHT] = layout.underlandsHeight();
        params[UnderlandsProgram.P_SEA] = layout.seaLevel();
        params[UnderlandsProgram.P_ROOF_OCEAN] = layout.roofOcean();
        params[UnderlandsProgram.P_ROOF_LAND] = layout.roofLand();
        params[UnderlandsProgram.P_UPPER] = layout.upperDepth();
        params[UnderlandsProgram.P_INV_UPPER] = 1f / layout.upperDepth();
        params[UnderlandsProgram.P_REACH] = reachSummits ? 1f : 0f;
        params[UnderlandsProgram.P_TIER_START] = layout.tierStart();
        params[UnderlandsProgram.P_TIER_SPAN] = layout.tierSpan();
        params[UnderlandsProgram.P_INV_TIER_SPAN] = 1f / layout.tierSpan();
        params[UnderlandsProgram.P_HOLLOW_DEPTH] = layout.hollowDepth();
    }

    public Map<String, Object> tables() {
        Map<String, Object> t = new HashMap<>();
        t.put(UnderlandsProgram.T_PERM, perm);
        t.put(UnderlandsProgram.T_GX, gx);
        t.put(UnderlandsProgram.T_GY, gy);
        t.put(UnderlandsProgram.T_GZ, gz);
        t.put(UnderlandsProgram.T_PARAMS, params);
        return t;
    }

    static long mix(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }
}
