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
 * <p>Clean-room design. The tier layout (sinkholes and fissures near the surface, widening tunnels
 * and flat-floored chambers in the middle, giant pillared caverns at the bottom, halls inside
 * mountains) takes its inspiration from JJThunder To The Max, but no file or value of that pack is
 * used.</p>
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
    public static final int P_FLOOR = 0, P_TOP = 1, P_INV_HEIGHT = 2, P_SEA = 3, P_ROOF_OCEAN = 4, P_ROOF_LAND = 5,
            P_UPPER = 6, P_INV_UPPER = 7, P_REACH = 8, P_INV_MID = 9;
    public static final int P_OFFSETS = 16;
    public static final int PARAM_COUNT = 64;

    /** A noise channel: X/Z frequency, Y frequency (0 = 2-D) and whether Y is terraced in 16-block steps. */
    record Channel(String name, float fxz, float fy, boolean terraced) {
    }

    static final Channel[] CHANNELS = {
            new Channel("cavern", 1f / 128, 1f / 64, false),   // 0 underlands macro shape
            new Channel("cavern_detail", 1f / 64, 1f / 32, false), // 1
            new Channel("dome", 1f / 256, 0f, false),          // 2 dome height / sealed regions (2-D)
            new Channel("pillar", 1f / 16, 1f / 128, false),   // 3 pillars (+) and shafts (-)
            new Channel("tunnel_a", 1f / 64, 1f / 64, false),  // 4
            new Channel("tunnel_b", 1f / 64, 1f / 64, false),  // 5
            new Channel("chamber", 1f / 64, 1f / 32, false),   // 6
            new Channel("terrace", 1f / 64, 1f / 32, true),    // 7 flat floors, ledges and mesas
            new Channel("fissure", 1f / 32, 1f / 128, false),  // 8
            new Channel("fissure_mask", 1f / 128, 0f, false),  // 9 (2-D)
            new Channel("mountain", 1f / 64, 1f / 32, false),  // 10 halls inside peaks
            new Channel("lode", 1f / 128, 1f / 64, false),     // 11 40-80 block deposits
            new Channel("lode_detail", 1f / 32, 1f / 32, false), // 12
            new Channel("lode_kind", 1f / 256, 1f / 256, false), // 13
            new Channel("rough", 1f / 16, 1f / 16, false),     // 14
            new Channel("river", 1f / 128, 0f, false),         // 15 lava rivers (2-D)
    };

    public static final int CHANNEL_COUNT = CHANNELS.length;

    private UnderlandsProgram() {
    }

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
        V terracedY = b.mul(b.floor(b.mul(y, 1f / 16)), 16f);
        for (int c = 0; c < CHANNELS.length; c++) {
            Channel ch = CHANNELS[c];
            V ox = param(b, params, P_OFFSETS + 3 * c);
            V oy = param(b, params, P_OFFSETS + 3 * c + 1);
            V oz = param(b, params, P_OFFSETS + 3 * c + 2);
            pxs.add(b.add(b.mul(x, ch.fxz()), ox));
            pzs.add(b.add(b.mul(z, ch.fxz()), oz));
            V yy = ch.terraced() ? terracedY : y;
            pys.add(b.add(b.mul(yy, ch.fy()), oy));
        }
        V noise = perlin(b, b.concat(pxs), b.concat(pys), b.concat(pzs), perm, gx, gy, gz);
        V[] n = new V[CHANNELS.length];
        for (int c = 0; c < n.length; c++) n[c] = b.slice(noise, c);

        V floorY = param(b, params, P_FLOOR);
        V invHeight = param(b, params, P_INV_HEIGHT);
        V sea = param(b, params, P_SEA);
        V roofOcean = param(b, params, P_ROOF_OCEAN);
        V roofLand = param(b, params, P_ROOF_LAND);
        V upper = param(b, params, P_UPPER);
        V invUpper = param(b, params, P_INV_UPPER);
        V reach = param(b, params, P_REACH);
        V invMid = param(b, params, P_INV_MID);

        V depth = b.sub(surf, y);

        // ---- underlands: a parabolic envelope between the floor and a domed ceiling ----
        V domeFactor = b.sub(1f, b.mul(n[2], 0.2f));
        V u = b.mul(b.mul(b.sub(y, floorY), invHeight), domeFactor);
        V t2 = b.sub(b.mul(u, 2f), 1f);
        V envelope = b.sub(1f, b.mul(t2, t2));
        V open = b.min(b.mul(envelope, 1.6f), 1f);
        V cav = b.add(b.add(b.mul(n[0], 0.75f), b.mul(n[1], 0.25f)), b.mul(n[14], 0.08f));
        V under = b.add(b.add(b.sub(0.55f, b.mul(open, 0.75f)), b.mul(cav, 0.7f)), b.mul(n[7], 0.12f));
        V sealed = b.mul(b.max(b.sub(b.mul(n[2], -1f), 0.35f), 0f), 2f);
        under = b.add(under, sealed);
        V pillars = b.mul(b.sub(n[3], 0.45f), 3f);
        under = b.max(under, pillars);

        // ---- mid tier: tunnels that widen with depth, flat-floored chambers ----
        V depthFrac = b.clamp01(b.mul(depth, invMid));
        V radius = b.add(b.mul(depthFrac, 0.05f), 0.045f);
        V tunnels = b.mul(b.sub(b.max(b.abs(n[4]), b.abs(n[5])), radius), 6f);
        V chambers = b.mul(b.sub(0.6f, b.add(b.mul(n[6], 0.5f), b.mul(n[7], 0.5f))), 3f);
        V nearSurface = b.mul(b.mul(b.max(b.sub(upper, depth), 0f), invUpper), 1.5f);
        V mid = b.add(b.min(tunnels, chambers), nearSurface);

        // ---- upper tier: narrow fissures and vertical sinkholes reaching the surface ----
        V fissureWidth = b.mul(b.sub(1f, b.clamp01(b.mul(b.mul(depth, invUpper), 0.5f))), 0.05f);
        V fissureMask = b.mul(b.max(b.sub(0.3f, n[9]), 0f), 6f);
        V fissures = b.add(b.mul(b.sub(b.abs(n[8]), fissureWidth), 10f), fissureMask);
        V shaftMask = b.mul(b.max(b.sub(0.1f, n[9]), 0f), 6f);
        V shafts = b.add(b.mul(b.add(n[3], 0.62f), 6f), shaftMask);

        // ---- mountain interiors above sea level: passes and hollow halls ----
        V inside = b.clamp01(b.mul(b.sub(depth, 12f), 1f / 48));
        V mountain = b.mul(b.sub(b.add(n[10], 0.34f), b.mul(inside, 0.25f)), 2.5f);
        mountain = b.add(mountain, b.mul(b.max(b.sub(b.add(sea, 8f), y), 0f), 0.25f));
        mountain = b.add(mountain, b.mul(b.sub(1f, reach), 10f));

        // ---- combine and protect ----
        V core = b.min(b.min(under, mid), mountain);
        core = b.max(core, b.mul(b.sub(roofLand, depth), 0.5f));
        V entrances = b.min(fissures, shafts);
        V cave = b.min(core, entrances);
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
