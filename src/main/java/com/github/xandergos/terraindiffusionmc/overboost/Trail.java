package com.github.xandergos.terraindiffusionmc.overboost;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A planned trail: one sample per block of arc length (x, z, floor y, flags) plus a per-chunk index,
 * so each chunk stamps exactly its own piece no matter which side the player comes from.
 */
public final class Trail {
    /** Ribbon half width: a 3-block trail. Edge columns (retaining walls) reach one block further. */
    public static final float HALF_WIDTH = 1.5f;
    static final int REACH = 3;

    public final int siteChunkX, siteChunkZ;
    public final float[] x, z, y;
    /** Bit 1: hairpin apex, bit 2: within two blocks of one. */
    public final byte[] flags;
    public final int hairpins;
    public final SwitchbackPlanner.Route route;
    private final Map<Long, int[]> byChunk = new HashMap<>();

    Trail(int siteChunkX, int siteChunkZ, float[] x, float[] z, float[] y, byte[] flags, int hairpins, SwitchbackPlanner.Route route) {
        this.siteChunkX = siteChunkX;
        this.siteChunkZ = siteChunkZ;
        this.x = x;
        this.z = z;
        this.y = y;
        this.flags = flags;
        this.hairpins = hairpins;
        this.route = route;
        Map<Long, List<Integer>> tmp = new HashMap<>();
        for (int i = 0; i < x.length; i++) {
            int cx0 = Math.floorDiv((int) Math.floor(x[i]) - REACH, 16), cx1 = Math.floorDiv((int) Math.floor(x[i]) + REACH, 16);
            int cz0 = Math.floorDiv((int) Math.floor(z[i]) - REACH, 16), cz1 = Math.floorDiv((int) Math.floor(z[i]) + REACH, 16);
            for (int cx = cx0; cx <= cx1; cx++) {
                for (int cz = cz0; cz <= cz1; cz++) {
                    tmp.computeIfAbsent(OverboostPlanner.key(cx, cz), k -> new ArrayList<>()).add(i);
                }
            }
        }
        tmp.forEach((k, v) -> byChunk.put(k, v.stream().mapToInt(Integer::intValue).toArray()));
    }

    /** Sample indices that can touch the chunk, or null. */
    public int[] samplesIn(int chunkX, int chunkZ) {
        return byChunk.get(OverboostPlanner.key(chunkX, chunkZ));
    }

    public int length() {
        return x.length;
    }

    public float drop() {
        return y[0] - y[y.length - 1];
    }

    public int chunks() {
        return byChunk.size();
    }
}
