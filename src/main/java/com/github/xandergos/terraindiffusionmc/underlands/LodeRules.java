package com.github.xandergos.terraindiffusionmc.underlands;

/**
 * The ore motherlode decision for one block, without Minecraft types so the offline estimator
 * ({@code ./gradlew underlandsKernelCheck -PuseCpu=true -PkernelMode=ores}) runs exactly the code the
 * material rule runs. {@link UnderlandsMaterialRule} maps the result to block states.
 *
 * <p>A lode has three parts: the core (ore mixed into the lode's filler rock), a rim of host rock
 * around it, and nothing outside. Common ores are mixed through the core. Rare ores (diamond,
 * emerald) only come as small clusters of a few ores scattered through the core, so a deposit
 * keeps its size and look but holds a fixed number of clusters per volume instead of thousands of
 * ores: before 3.8.5 one deposit under a big mountain could hold tens of thousands of diamonds.</p>
 */
public final class LodeRules {
    /** Ore kinds, in the same order as {@code UnderlandsMaterialRule.Lode}. */
    public enum Kind { COAL, IRON, COPPER, GOLD, LAPIS, REDSTONE, DIAMOND, EMERALD }

    /** What one block becomes. */
    public enum Part { NONE, RIM, FILLER, ORE, RAW }

    /** Side of the cubic cells that hold at most one rare-ore cluster each. */
    static final int CLUSTER_CELL = 8;

    /**
     * Balance knobs. {@code oreShare} scales the share of core blocks that are ore, per kind (in
     * {@link Kind} order); the rest of the core stays filler rock. {@code clusterChance} > 0 turns a
     * kind into cluster mode: each {@value #CLUSTER_CELL}-block cell inside the core holds a cluster
     * of about 3-8 ores with that chance, and no other ore.
     */
    public record Tuning(float threshold, float rimWidth, float deepMountainBonus, float mountainBonus,
                         float diamondCut, float diamondMountain, float richnessBase, float richnessRange,
                         float rawShare, float[] oreShare, float[] clusterChance) {
    }

    private static final float[] NONE8 = {0, 0, 0, 0, 0, 0, 0, 0};

    /** 3.1.0 - 3.8.4 values, kept for the estimator's before/after comparison. */
    public static final Tuning LEGACY = new Tuning(0.48f, 0.045f, 0.12f, 0.05f, 0.1f, 0.6f, 0.22f, 0.25f, 0.012f,
            new float[]{1, 1, 1, 1, 1, 1, 1, 1}, NONE8);

    /**
     * 3.8.5 (Ryan's playtest: "all the diamonds in one area"): deposits under mountains grow less,
     * fewer deep lodes are diamond, diamonds and emeralds come in small clusters (see the class
     * comment), gold, lapis and redstone are a third as dense and coal, iron and copper about half.
     */
    public static final Tuning DEFAULT = new Tuning(0.48f, 0.045f, 0.05f, 0.03f, 0.2f, 0.4f, 0.22f, 0.25f, 0.004f,
            new float[]{0.4f, 0.35f, 0.4f, 0.25f, 0.3f, 0.35f, 1f, 1f},
            new float[]{0, 0, 0, 0, 0, 0, 0.035f, 0.06f});

    private LodeRules() {
    }

    /** Deterministic per-block random in [0, 1). */
    public static float hash01(long seed, int x, int y, int z) {
        long h = seed ^ (x * 0x9E3779B97F4A7C15L) ^ (y * 0xC2B2AE3D27D4EB4FL) ^ (z * 0x165667B19E3779F9L);
        h = UnderlandsSeed.mix(h);
        return (h >>> 40) / (float) (1L << 24);
    }

    /** Lowest lode value that can matter, before the mountain lookup (which is costly). */
    public static float earliest(Tuning t) {
        return t.threshold() - Math.max(t.deepMountainBonus(), t.mountainBonus()) - t.rimWidth();
    }

    /**
     * Picks the ore of a lode from depth and terrain: {@code depthFrac} is 0 at the world floor and 1
     * at sea level (above 1 = inside a mountain), {@code mountain} is 0..1 for how mountainous the
     * region above is, {@code kind} the lode-kind noise.
     */
    public static Kind pick(Tuning t, float depthFrac, float mountain, float kind) {
        if (depthFrac > 1f) {
            if (kind < -0.15f) return Kind.COAL;
            if (kind < 0.2f) return Kind.IRON;
            return mountain > 0.3f ? Kind.EMERALD : Kind.COPPER;
        }
        if (depthFrac > 0.6f) {
            if (kind < -0.15f) return Kind.COPPER;
            if (kind < 0.2f) return Kind.IRON;
            return Kind.COAL;
        }
        if (depthFrac > 0.3f) {
            if (kind < -0.25f) return Kind.IRON;
            if (kind < 0.05f) return Kind.GOLD;
            if (kind < 0.3f) return Kind.LAPIS;
            return Kind.REDSTONE;
        }
        if (kind + mountain * t.diamondMountain() > t.diamondCut()) return Kind.DIAMOND;
        return kind < -0.25f ? Kind.GOLD : Kind.REDSTONE;
    }

    /** The lode threshold here: deposits under high ground are bigger, most of all in the deep rock. */
    public static float threshold(Tuning t, float depthFrac, float mountain) {
        return t.threshold() - mountain * (depthFrac < 0.3f ? t.deepMountainBonus() : t.mountainBonus());
    }

    /**
     * The part of a lode at block ({@code x}, {@code y}, {@code z}). {@code r} is the block's own
     * random in [0, 1). {@code kindOut[0]} receives the ore kind when the result is not
     * {@link Part#NONE}.
     */
    public static Part decide(Tuning t, long seed, int x, int y, int z, float lode, float kindNoise,
                              float mountain, float depthFrac, float r, Kind[] kindOut) {
        float threshold = threshold(t, depthFrac, mountain);
        if (lode <= threshold - t.rimWidth()) return Part.NONE;
        Kind type = pick(t, depthFrac, mountain, kindNoise);
        kindOut[0] = type;
        if (lode <= threshold) return r < 0.85f ? Part.RIM : Part.NONE;
        int k = type.ordinal();
        float cluster = t.clusterChance()[k];
        if (cluster > 0) {
            if (inCluster(seed, x, y, z, cluster) && r < 0.7f) return Part.ORE;
            return r < 0.08f ? Part.RIM : Part.FILLER;
        }
        float richness = (t.richnessBase() + t.richnessRange() * Math.min(1f, (lode - threshold) / 0.15f))
                * t.oreShare()[k];
        if (r < richness) {
            if (r < t.rawShare() * t.oreShare()[k]) return Part.RAW;
            return Part.ORE;
        }
        return r < richness + 0.08f ? Part.RIM : Part.FILLER;
    }

    /**
     * Whether a block lies in its cell's cluster: a cell holds one with probability {@code chance},
     * as a ball of radius 1.3-1.8 around a point kept 2 blocks inside the cell, so a cluster never
     * crosses a cell (or chunk) edge in a way that depends on generation order.
     */
    static boolean inCluster(long seed, int x, int y, int z, float chance) {
        int cx = Math.floorDiv(x, CLUSTER_CELL), cy = Math.floorDiv(y, CLUSTER_CELL), cz = Math.floorDiv(z, CLUSTER_CELL);
        long h = UnderlandsSeed.mix(seed ^ 0xC1C1L ^ (cx * 0x9E3779B97F4A7C15L) ^ (cy * 0xC2B2AE3D27D4EB4FL) ^ (cz * 0x165667B19E3779F9L));
        if ((h >>> 40) / (float) (1L << 24) >= chance) return false;
        int ox = cx * CLUSTER_CELL + 2 + (int) (h & 3);
        int oy = cy * CLUSTER_CELL + 2 + (int) ((h >>> 2) & 3);
        int oz = cz * CLUSTER_CELL + 2 + (int) ((h >>> 4) & 3);
        float rad = 1.3f + 0.5f * ((h >>> 6) & 7) / 7f;
        int dx = x - ox, dy = y - oy, dz = z - oz;
        return dx * dx + dy * dy + dz * dz <= rad * rad;
    }
}
