package com.github.xandergos.terraindiffusionmc.world;

import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider.HeightmapData;
import net.minecraft.world.level.dimension.DimensionType;

/**
 * Column lookups shared by the terrain density functions: the generated surface Y of a block column.
 *
 * <p>A small cursor remembers the last tile so that walking through a chunk only fetches each tile once.
 */
public final class TerrainColumns {
    /** Lowest surface Y the pipeline can produce at any world scale (deepest ocean floor). */
    public static final int MIN_SURFACE_Y = HeightConverter.convertToMinecraftHeight(Short.MIN_VALUE, WorldScaleManager.MAX_SCALE);
    /**
     * Highest surface Y the pipeline can produce at any world scale. At scale 6 this is about y=2063,
     * which is why the old fixed density range of 1024 was wrong.
     */
    public static final int MAX_SURFACE_Y = HeightConverter.getMaxGeneratedYForScale(WorldScaleManager.MAX_SCALE);

    private TerrainColumns() {
    }

    /** Fallback surface when no tile is available: sea level, so the world stays sane. */
    private static final int FALLBACK_SURFACE_Y = 63;

    public static int surfaceY(int blockX, int blockZ) {
        return new Cursor().surfaceY(blockX, blockZ);
    }

    /** Lower bound of {@code surfaceY - y} anywhere a dimension can exist. */
    public static float minRelativeDensity() {
        return Math.min(MIN_SURFACE_Y, FALLBACK_SURFACE_Y) - (float) DimensionType.MAX_Y;
    }

    /** Upper bound of {@code surfaceY - y} anywhere a dimension can exist. */
    public static float maxRelativeDensity() {
        return Math.max(MAX_SURFACE_Y, FALLBACK_SURFACE_Y) - (float) DimensionType.MIN_Y;
    }

    /** Reusable per-call tile cursor. Not thread safe; create one per sampling pass. */
    public static final class Cursor {
        private int blockStartX = Integer.MIN_VALUE, blockStartZ = Integer.MIN_VALUE;
        private int tileSize = -1;
        private HeightmapData data;

        public int surfaceY(int x, int z) {
            int size = TerrainDiffusionConfig.tileSize();
            if (size != tileSize || x < blockStartX || x >= blockStartX + size || z < blockStartZ || z >= blockStartZ + size) {
                int shift = Integer.numberOfTrailingZeros(size);
                tileSize = size;
                blockStartX = (x >> shift) << shift;
                blockStartZ = (z >> shift) << shift;
                data = LocalTerrainProvider.getInstance()
                        .fetchHeightmap(blockStartZ, blockStartX, blockStartZ + size, blockStartX + size);
            }
            if (data == null || data.heightmap == null) {
                return FALLBACK_SURFACE_Y;
            }
            int localX = Math.max(0, Math.min(data.width - 1, x - blockStartX));
            int localZ = Math.max(0, Math.min(data.height - 1, z - blockStartZ));
            return HeightConverter.convertToMinecraftHeight(data.heightmap[localZ][localX]);
        }
    }
}
