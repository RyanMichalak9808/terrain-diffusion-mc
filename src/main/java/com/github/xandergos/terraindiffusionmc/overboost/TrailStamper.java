package com.github.xandergos.terraindiffusionmc.overboost;

import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.chunk.ChunkAccess;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Stamps the switchback trails into a chunk, before its features (so trees do not grow on the path)
 * and once more after them (to clear leaves and logs that neighbours dropped into the headroom).
 *
 * <p>Per column of the 3-block ribbon: excavate 5 blocks of headroom, fill below the path down to
 * ground (dirt under the surface, stone masonry deeper), and lay the surface: {@code dirt_path} on
 * whole-block heights, a bottom slab on half-block heights so a 1-in-2 climb never needs a jump, and
 * gravel and cobblestone around hairpins. Edge columns over a drop of 3+ get a stone-brick retaining
 * wall with a cobblestone wall rail. Every decision reads only the trail plan and the column's own
 * ground, so chunks agree at their borders.</p>
 */
public final class TrailStamper {
    private static final Logger LOG = LoggerFactory.getLogger(TrailStamper.class);
    static final int HEADROOM = 5;
    static final int MAX_FILL = 48;

    private TrailStamper() {
    }

    public static void stamp(WorldGenLevel level, ChunkAccess chunk, boolean afterFeatures) {
        if (!TerrainDiffusionConfig.overboostEnabled() || !TerrainDiffusionConfig.overboostTrails() || !OverboostSites.active()) return;
        ChunkPos cp = chunk.getPos();
        int reach = TerrainDiffusionConfig.overboostTrailMaxRadius() + OverboostPlanner.PATCH / 2 + 48;
        long seed = level.getSeed();
        for (ChunkPos site : OverboostSites.sitesNear(cp.getMiddleBlockX(), cp.getMiddleBlockZ(), reach)) {
            if (OverboostPlanner.underlandsSite(seed, site.x(), site.z())) continue;
            try {
                OverboostPlanner.Plan plan = OverboostPlanner.plan(seed, site.x(), site.z(), null);
                if (plan.theme() == null || !plan.theme().surface) continue;
                Trail trail = Trails.get(plan);
                if (trail == null) continue;
                int[] idx = trail.samplesIn(cp.x(), cp.z());
                if (idx != null) stampChunk(level, cp, trail, idx, afterFeatures);
            } catch (Throwable t) {
                LOG.warn("Overboost trail stamp failed in chunk {}: {}", cp, t.toString());
            }
        }
    }

    /** Plans (and caches) every site plan that can reach this chunk, and queues their trails on the planner thread. */
    public static void warm(long seed, ChunkPos cp) {
        if (!TerrainDiffusionConfig.overboostEnabled() || !TerrainDiffusionConfig.overboostTrails() || !OverboostSites.active()) return;
        int reach = TerrainDiffusionConfig.overboostTrailMaxRadius() + OverboostPlanner.PATCH / 2 + 48;
        for (ChunkPos site : OverboostSites.sitesNear(cp.getMiddleBlockX(), cp.getMiddleBlockZ(), reach)) {
            if (OverboostPlanner.underlandsSite(seed, site.x(), site.z())) continue;
            try {
                OverboostPlanner.Plan plan = OverboostPlanner.plan(seed, site.x(), site.z(), null);
                if (plan.theme() != null && plan.theme().surface) Trails.prefetch(plan);
            } catch (Throwable t) {
                LOG.warn("Overboost trail warm-up failed for site {}: {}", site, t.toString());
            }
        }
    }

    static void stampChunk(WorldGenLevel level, ChunkPos cp, Trail t, int[] idx, boolean after) {
        int bx = cp.getMinBlockX(), bz = cp.getMinBlockZ();
        float[] best = new float[256];
        int[] bestI = new int[256];
        java.util.Arrays.fill(best, Float.MAX_VALUE);
        float edge = Trail.HALF_WIDTH + 1.0f;
        for (int i : idx) {
            float sx = t.x[i], sz = t.z[i];
            int x0 = Math.max(bx, (int) Math.floor(sx - edge)), x1 = Math.min(bx + 15, (int) Math.floor(sx + edge));
            int z0 = Math.max(bz, (int) Math.floor(sz - edge)), z1 = Math.min(bz + 15, (int) Math.floor(sz + edge));
            for (int x = x0; x <= x1; x++) {
                for (int z = z0; z <= z1; z++) {
                    float dx = x + 0.5f - sx, dz = z + 0.5f - sz;
                    float d2 = dx * dx + dz * dz;
                    int c = (z - bz) * 16 + (x - bx);
                    // Nearest sample wins; ties go to the lower index so every chunk picks the same one.
                    if (d2 < best[c] || (d2 == best[c] && i < bestI[c])) {
                        best[c] = d2;
                        bestI[c] = i;
                    }
                }
            }
        }
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int c = 0; c < 256; c++) {
            if (best[c] == Float.MAX_VALUE) continue;
            float d = (float) Math.sqrt(best[c]);
            int x = bx + (c & 15), z = bz + (c >> 4);
            int i = bestI[c];
            float half = Math.round(t.y[i] * 2f) / 2f;
            int floor = (int) Math.floor(half);
            boolean slab = half != floor;
            int top = slab ? floor + 1 : floor; // highest block the trail places in this column
            if (d <= Trail.HALF_WIDTH) {
                if (after) {
                    clearHeadroom(level, p, x, z, top, true);
                } else {
                    paveColumn(level, p, x, z, floor, slab, (t.flags[i] & 2) != 0);
                }
            } else if (d <= edge && !after) {
                edgeColumn(level, p, x, z, top);
            }
        }
    }

    static void paveColumn(WorldGenLevel level, BlockPos.MutableBlockPos p, int x, int z, int floor, boolean slab, boolean hairpin) {
        int top = slab ? floor + 1 : floor;
        clearHeadroom(level, p, x, z, top, false);
        BlockState surface;
        if (hairpin) {
            surface = ((x * 31 + z * 17) & 3) == 0 ? Blocks.COBBLESTONE.defaultBlockState() : Blocks.GRAVEL.defaultBlockState();
        } else {
            surface = Blocks.DIRT_PATH.defaultBlockState();
        }
        if (slab) {
            set(level, p, x, floor, z, hairpin ? Blocks.COBBLESTONE.defaultBlockState() : Blocks.PACKED_MUD.defaultBlockState());
            set(level, p, x, floor + 1, z, Blocks.COBBLESTONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM));
        } else {
            set(level, p, x, floor, z, surface);
        }
        // Fill under the path down to ground: dirt right below, masonry deeper.
        for (int y = floor - 1, k = 0; k < MAX_FILL; y--, k++) {
            p.set(x, y, z);
            if (y <= level.getMinY() || FoundationProcessor.isGround(level.getBlockState(p))) break;
            set(level, p, x, y, z, k == 0 ? Blocks.DIRT.defaultBlockState()
                    : ((x + y + z) % 5 == 0 ? Blocks.MOSSY_STONE_BRICKS.defaultBlockState() : Blocks.STONE_BRICKS.defaultBlockState()));
        }
    }

    static void edgeColumn(WorldGenLevel level, BlockPos.MutableBlockPos p, int x, int z, int top) {
        int ground = groundBelow(level, p, x, z, top + HEADROOM, top - MAX_FILL);
        if (ground >= top - 1) return; // level with the path or a cut face uphill: leave the rock
        int drop = top - ground;
        for (int y = ground + 1; y <= top; y++) {
            set(level, p, x, y, z, (x + y + z) % 4 == 0 ? Blocks.MOSSY_STONE_BRICKS.defaultBlockState() : Blocks.STONE_BRICKS.defaultBlockState());
        }
        if (drop >= 3) {
            set(level, p, x, top + 1, z, Blocks.COBBLESTONE_WALL.defaultBlockState());
            // Worldgen writes don't update neighbour shapes, so a wall placed here stays a lone post
            // (most visible over caves, where every edge column gets one). Mark it so the chunk
            // joins it to its neighbours (also across chunk borders) when it becomes a full chunk.
            p.set(x, top + 1, z);
            if (p.getY() > level.getMinY() && p.getY() < level.getMaxY()) level.getChunk(p).markPosForPostProcessing(p.immutable());
        }
    }

    static void clearHeadroom(WorldGenLevel level, BlockPos.MutableBlockPos p, int x, int z, int top, boolean onlyVegetation) {
        for (int y = top + 1; y <= top + HEADROOM; y++) {
            p.set(x, y, z);
            BlockState s = level.getBlockState(p);
            if (s.isAir() || !s.getFluidState().isEmpty()) continue;
            if (onlyVegetation && !(s.is(BlockTags.LEAVES) || s.is(BlockTags.LOGS) || s.canBeReplaced())) continue;
            level.setBlock(p, Blocks.AIR.defaultBlockState(), 2);
        }
    }

    static int groundBelow(WorldGenLevel level, BlockPos.MutableBlockPos p, int x, int z, int from, int to) {
        for (int y = from; y >= to; y--) {
            p.set(x, y, z);
            if (FoundationProcessor.isGround(level.getBlockState(p))) return y;
        }
        return to;
    }

    static void set(WorldGenLevel level, BlockPos.MutableBlockPos p, int x, int y, int z, BlockState s) {
        if (y <= level.getMinY() || y >= level.getMaxY()) return;
        p.set(x, y, z);
        level.setBlock(p, s, 2);
    }
}
