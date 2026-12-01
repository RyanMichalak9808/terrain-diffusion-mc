package com.github.xandergos.terraindiffusionmc.underlands;

import com.github.xandergos.terraindiffusionmc.underlands.KernelProgram.V;

import java.util.ArrayList;
import java.util.List;

/**
 * The underlands field, written once as a {@link KernelProgram}: cave density for every tier plus
 * the ore-motherlode, lode-kind and lava-river channels.
 *
 * <p>All noise is 3-D improved Perlin noise on a 256-cell lattice with a seeded permutation table.
 * Every noise channel uses power-of-two frequencies and the X/Z inputs are wrapped to
 * [0, {@value #WRAP}) before they reach the kernel, so every coordinate stays exactly representable
 * in FP32. All channels are evaluated together as one long vector (one "lane" per channel), which
 * keeps the ONNX graph at a few hundred nodes however many channels there are.</p>
 *
 * <p>Clean-room design. The cave idea (tiers sized by the rock overhead, two cave styles, solid
 * regions, hollow mountains) follows JJThunder To The Max, but no file or value of that pack is
 * used; see {@link #build()}.</p>
 */
public final class UnderlandsProgram {
    /** X/Z period of the whole field in blocks (256 lattice cells at the lowest frequency 1/256). */
    public static final int WRAP = 65536;
    /** Outputs are snapped to this grid on both back ends, which absorbs last-bit rounding drift. */
    public static final float SNAP = 4096f;

    public static final String IN_X = "x", IN_Y = "y", IN_Z = "z", IN_SURFACE = "surface";
    public static final String T_PERM = "perm", T_GX = "gx", T_GY = "gy", T_GZ = "gz", T_PARAMS = "params";
    public static final String OUT_CAVE = "cave", OUT_LODE = "lode", OUT_KIND = "kind", OUT_RIVER = "river";
    public static final String[] OUTPUTS = {OUT_CAVE, OUT_LODE, OUT_KIND, OUT_RIVER};

    // Parameter slots (float table "params").
    public static final int P_FLOOR = 0, P_TOP = 1, P_HEIGHT = 2, P_SEA = 3, P_ROOF_OCEAN = 4, P_ROOF_LAND = 5,
            P_UPPER = 6, P_INV_UPPER = 7, P_REACH = 8, P_TIER_START = 9, P_TIER_SPAN = 10, P_INV_TIER_SPAN = 11,
            P_HOLLOW_DEPTH = 12;
    public static final int P_OFFSETS = 16;
    public static final int PARAM_COUNT = 72;

    /** A noise channel: X/Z frequency and Y frequency (0 = 2-D). */
    record Channel(String name, float fxz, float fy) {
    }

    static final Channel[] CHANNELS = {
            new Channel("blob_small", 1f / 32, 1f / 32),     // 0 rounded caverns, one per tier
            new Channel("blob_medium", 1f / 64, 1f / 64),    // 1
            new Channel("blob_large", 1f / 128, 1f / 128),   // 2
            new Channel("layer_small", 1f / 32, 1f / 64),    // 3 breaks up the stacked galleries
            new Channel("layer_medium", 1f / 64, 1f / 128),  // 4
            new Channel("layer_large", 1f / 128, 1f / 256),  // 5
            new Channel("layer_warp", 1f / 256, 0f),         // 6 tilts and bends the rock layers (2-D)
            new Channel("jagged", 1f / 8, 0f),               // 7 rough, streaked walls (2-D)
            new Channel("style", 1f / 256, 1f / 256),        // 8 blob caverns vs stacked galleries
            new Channel("solid", 1f / 256, 1f / 128),        // 9 regions with no caves at all
            new Channel("hollow", 1f / 128, 1f / 64),        // 10 underlands arches, islands, overhangs
            new Channel("lode", 1f / 128, 1f / 64),          // 11 40-80 block deposits
            new Channel("lode_detail", 1f / 32, 1f / 32),    // 12
            new Channel("lode_kind", 1f / 256, 1f / 256),    // 13
            new Channel("hollow_detail", 1f / 32, 1f / 32),  // 14
            new Channel("river", 1f / 128, 0f),              // 15 lava rivers (2-D)
            new Channel("floor", 1f / 128, 0f),              // 16 underlands floor relief (2-D)
    };

    public static final int CHANNEL_COUNT = CHANNELS.length;

    /** Vertical period of the stacked gallery layers, in blocks, per tier. */
    static final float[] LAYER_PERIOD = {24f, 48f, 96f};

    private UnderlandsProgram() {
    }

    /**
     * Builds the field.
     *
     * <p>The idea, after JJThunder To The Max (studied, nothing copied): caves are sized by how much
     * rock is above them, not by absolute height. Just below the surface there are none; deeper they
     * grow from small to medium to large (each tier is the same pattern at twice the scale, blended
     * smoothly), and under enough rock they open into the underlands. In every tier a slow noise
     * picks one of two styles: rounded caverns from a single smooth noise, or stacked horizontal
     * galleries from a wave in height that a gentle 2-D noise bends and a fine 2-D noise roughens.
     * Another slow noise leaves whole regions solid, so cave systems come in clusters. The
     * underlands are the band at the bottom of the world plus the hollow interiors of tall
     * mountains; their floors follow the surface above them.</p>
     */
    public static KernelProgram build() {
        KernelProgram b = new KernelProgram();
        V x = b.input(IN_X);
        V y = b.input(IN_Y);
        V z = b.input(IN_Z);
        V surf = b.input(IN_SURFACE);
        V perm = b.table(T_PERM, KernelProgram.Type.I64, 512);
        V gx = b.table(T_GX, KernelProgram.Type.F32, 256);
        V gy = b.table(T_GY, KernelProgram.Type.F32, 256);
        V gz = b.table(T_GZ, KernelProgram.Type.F32, 256);
        V params = b.table(T_PARAMS, KernelProgram.Type.F32, PARAM_COUNT);

        // ---- lanes: one coordinate triple per channel ----
        List<V> pxs = new ArrayList<>(), pys = new ArrayList<>(), pzs = new ArrayList<>();
        for (int c = 0; c < CHANNELS.length; c++) {
            Channel ch = CHANNELS[c];
            V ox = param(b, params, P_OFFSETS + 3 * c);
            V oy = param(b, params, P_OFFSETS + 3 * c + 1);
            V oz = param(b, params, P_OFFSETS + 3 * c + 2);
            pxs.add(b.add(b.mul(x, ch.fxz()), ox));
            pzs.add(b.add(b.mul(z, ch.fxz()), oz));
            pys.add(b.add(b.mul(y, ch.fy()), oy));
        }
        V noise = perlin(b, b.concat(pxs), b.concat(pys), b.concat(pzs), perm, gx, gy, gz);
        V[] n = new V[CHANNELS.length];
        for (int c = 0; c < n.length; c++) n[c] = b.slice(noise, c);

        V floorY = param(b, params, P_FLOOR);
        V topY = param(b, params, P_TOP);
        V height = param(b, params, P_HEIGHT);
        V sea = param(b, params, P_SEA);
        V roofOcean = param(b, params, P_ROOF_OCEAN);
        V roofLand = param(b, params, P_ROOF_LAND);
        V upper = param(b, params, P_UPPER);
        V invUpper = param(b, params, P_INV_UPPER);
        V reach = param(b, params, P_REACH);
        V tierStart = param(b, params, P_TIER_START);
        V tierSpan = param(b, params, P_TIER_SPAN);
        V invTierSpan = param(b, params, P_INV_TIER_SPAN);
        V hollowDepth = param(b, params, P_HOLLOW_DEPTH);

        V depth = b.sub(surf, y);

        // ---- cave tiers: blob or gallery style, small -> medium -> large with depth ----
        V style = smooth(b, b.clamp01(b.add(b.mul(n[8], 4f), 0.5f)));
        V layerY = b.add(y, b.mul(n[6], 32f));
        V[] tier = new V[3];
        for (int t = 0; t < 3; t++) {
            V blob = b.mul(b.add(n[t], 0.12f), 3f);
            V phase = b.mul(layerY, 1f / LAYER_PERIOD[t]);
            V frac = b.sub(phase, b.floor(phase));
            V tri = b.abs(b.sub(b.mul(frac, 2f), 1f));
            V wave = b.sub(b.mul(smooth(b, tri), 2f), 1f);
            V layers = b.add(b.add(b.add(b.mul(wave, 0.8f), b.mul(n[3 + t], 1.6f)), b.mul(n[7], 0.3f)), 0.1f);
            tier[t] = b.lerp(style, blob, layers);
        }
        V w1 = smooth(b, b.clamp01(b.mul(b.sub(depth, tierStart), invTierSpan)));
        V w2 = smooth(b, b.clamp01(b.mul(b.sub(b.sub(depth, tierStart), tierSpan), invTierSpan)));
        V caves = b.lerp(w2, b.lerp(w1, tier[0], tier[1]), tier[2]);
        V active = smooth(b, b.clamp01(b.mul(b.add(n[9], 0.2f), 5f)));
        caves = b.lerp(active, b.c(0.6f), caves);

        // ---- underlands: band at the bottom and hollow mountains, floors follow the surface ----
        V relief = b.add(b.mul(n[10], 1.1f), b.mul(n[14], 0.3f));
        V above = b.sub(surf, sea);
        V echo = b.mul(above, 0.1f);
        echo = b.max(b.min(echo, b.mul(height, 0.2f)), b.mul(height, -0.08f));
        V bandFloor = b.add(b.add(floorY, b.mul(height, 0.2f)), b.add(echo, b.mul(b.mul(n[16], height), 0.12f)));
        V bandCeiling = b.add(b.sub(topY, b.mul(height, 0.08f)), b.mul(b.mul(n[6], height), 0.3f));
        V bandOpen = b.max(b.mul(b.sub(bandFloor, y), 1f / 24), b.mul(b.sub(y, bandCeiling), 1f / 24));
        V band = b.add(b.max(bandOpen, b.c(-0.45f)), relief);
        V bandW = smooth(b, b.clamp01(b.mul(b.sub(b.add(bandCeiling, 32f), y), 1f / 48)));
        V hollowFloor = b.add(b.add(sea, b.mul(b.sub(above, hollowDepth), 0.35f)), b.mul(n[16], 24f));
        V hollow = b.add(b.max(b.mul(b.sub(hollowFloor, y), 1f / 24), b.c(-0.45f)), relief);
        V hollowW = b.mul(smooth(b, b.clamp01(b.mul(b.sub(depth, hollowDepth), 1f / 64))), reach);
        V cave = b.min(b.lerp(bandW, caves, band), b.lerp(hollowW, caves, hollow));

        // ---- protect the surface, the sea floor and the bedrock floor ----
        cave = b.max(cave, b.mul(b.mul(b.sub(upper, depth), invUpper), 1.2f));
        cave = b.max(cave, b.mul(b.sub(roofLand, depth), 0.5f));
        V underWater = b.less(surf, sea);
        cave = b.max(cave, b.where(underWater, b.mul(b.sub(roofOcean, depth), 0.5f), b.c(-10f)));
        cave = b.max(cave, b.mul(b.sub(floorY, y), 0.25f));
        cave = b.clamp(cave, -1.5f, 1.5f);

        b.output(OUT_CAVE, b.snap(cave, SNAP));
        b.output(OUT_LODE, b.snap(b.add(b.mul(n[11], 0.8f), b.mul(n[12], 0.2f)), SNAP));
        b.output(OUT_KIND, b.snap(n[13], SNAP));
        b.output(OUT_RIVER, b.snap(n[15], SNAP));
        return b;
    }

    /** Smoothstep 3t^2 - 2t^3 as t*t*(3-2t), for t already in [0, 1]. */
    private static V smooth(KernelProgram b, V t) {
        return b.mul(b.mul(t, t), b.sub(3f, b.mul(t, 2f)));
    }

    private static V param(KernelProgram b, V params, int index) {
        return b.gather(params, b.ci(index));
    }

    /** Improved Perlin noise (Ken Perlin, 2002) with a gradient lookup table, in fixed op order. */
    static V perlin(KernelProgram b, V px, V py, V pz, V perm, V gx, V gy, V gz) {
        V fx = b.floor(px), fy = b.floor(py), fz = b.floor(pz);
        V tx = b.sub(px, fx), ty = b.sub(py, fy), tz = b.sub(pz, fz);
        V ix = b.castI64(wrap(b, fx)), iy = b.castI64(wrap(b, fy)), iz = b.castI64(wrap(b, fz));
        V one = b.ci(1);

        V a = b.add(b.gather(perm, ix), iy);
        V bb = b.add(b.gather(perm, b.add(ix, one)), iy);
        V aa = b.add(b.gather(perm, a), iz);
        V ab = b.add(b.gather(perm, b.add(a, one)), iz);
        V ba = b.add(b.gather(perm, bb), iz);
        V b2 = b.add(b.gather(perm, b.add(bb, one)), iz);

        V tx1 = b.sub(tx, 1f), ty1 = b.sub(ty, 1f), tz1 = b.sub(tz, 1f);
        V g000 = grad(b, b.gather(perm, aa), tx, ty, tz, gx, gy, gz);
        V g100 = grad(b, b.gather(perm, ba), tx1, ty, tz, gx, gy, gz);
        V g010 = grad(b, b.gather(perm, ab), tx, ty1, tz, gx, gy, gz);
        V g110 = grad(b, b.gather(perm, b2), tx1, ty1, tz, gx, gy, gz);
        V g001 = grad(b, b.gather(perm, b.add(aa, one)), tx, ty, tz1, gx, gy, gz);
        V g101 = grad(b, b.gather(perm, b.add(ba, one)), tx1, ty, tz1, gx, gy, gz);
        V g011 = grad(b, b.gather(perm, b.add(ab, one)), tx, ty1, tz1, gx, gy, gz);
        V g111 = grad(b, b.gather(perm, b.add(b2, one)), tx1, ty1, tz1, gx, gy, gz);

        V u = fade(b, tx), v = fade(b, ty), w = fade(b, tz);
        V l00 = b.lerp(u, g000, g100);
        V l10 = b.lerp(u, g010, g110);
        V l01 = b.lerp(u, g001, g101);
        V l11 = b.lerp(u, g011, g111);
        V m0 = b.lerp(v, l00, l10);
        V m1 = b.lerp(v, l01, l11);
        return b.lerp(w, m0, m1);
    }

    /** Lattice index modulo 256, done in float (exact for whole numbers below 2^24). */
    private static V wrap(KernelProgram b, V f) {
        return b.sub(f, b.mul(b.floor(b.mul(f, 1f / 256)), 256f));
    }

    private static V grad(KernelProgram b, V hash, V dx, V dy, V dz, V gx, V gy, V gz) {
        return b.add(b.add(b.mul(b.gather(gx, hash), dx), b.mul(b.gather(gy, hash), dy)), b.mul(b.gather(gz, hash), dz));
    }

    /** 6t^5 - 15t^4 + 10t^3 as t*t*t*(t*(t*6-15)+10). */
    private static V fade(KernelProgram b, V t) {
        V inner = b.add(b.mul(b.sub(b.mul(t, 6f), 15f), t), 10f);
        return b.mul(b.mul(b.mul(t, t), t), inner);
    }
}
