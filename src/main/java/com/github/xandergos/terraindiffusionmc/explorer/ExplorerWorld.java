package com.github.xandergos.terraindiffusionmc.explorer;

import com.github.xandergos.terraindiffusionmc.pipeline.WorldPipelineModelConfig;
import com.github.xandergos.terraindiffusionmc.world.HeightConverter;
import com.github.xandergos.terraindiffusionmc.world.TerrainColumns;
import com.github.xandergos.terraindiffusionmc.world.WorldScaleManager;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

/**
 * What the explorer needs to know about the running world to turn pipeline metres into the
 * Minecraft Y a player sees: the world scale, sea level, and the overworld's real floor and
 * ceiling. The floor and ceiling are read from the live dimension rather than assumed, so a
 * scale-dependent world height (deeper floors at larger scales) is picked up automatically.
 */
final class ExplorerWorld {

    private static final int FALLBACK_SEA_LEVEL = 63;
    private static final int FALLBACK_MIN_Y = -64;

    private static volatile MinecraftServer server;

    private ExplorerWorld() {}

    static void bind(MinecraftServer s) {
        server = s;
    }

    static void unbind() {
        server = null;
    }

    private static ServerLevel overworld() {
        MinecraftServer s = server;
        if (s == null) return null;
        try {
            return s.overworld();
        } catch (RuntimeException e) {
            return null;
        }
    }

    static int scale() {
        return Math.max(1, WorldScaleManager.getCurrentScale());
    }

    /** Blocks per native pipeline pixel along X and Z. */
    static int blocksPerPixel() {
        return scale();
    }

    static float nativeResolution() {
        return WorldPipelineModelConfig.nativeResolution();
    }

    /** Native pipeline pixels per coarse-map cell. */
    static int coarseCellPixels() {
        return 32 * WorldPipelineModelConfig.latentCompression();
    }

    static int seaLevel() {
        ServerLevel level = overworld();
        return level != null ? level.getSeaLevel() : FALLBACK_SEA_LEVEL;
    }

    /** Lowest block Y of the overworld. */
    static int minY() {
        ServerLevel level = overworld();
        return level != null ? level.getMinY() : FALLBACK_MIN_Y;
    }

    /** Highest block Y of the overworld. */
    static int maxY() {
        ServerLevel level = overworld();
        return level != null ? level.getMaxY() : TerrainColumns.MAX_SURFACE_Y;
    }

    /**
     * The Y a player stands at on the generated surface for an elevation in metres: the same
     * conversion world generation uses ({@link HeightConverter}, {@link TerrainColumns}), kept
     * inside the dimension's floor and ceiling.
     */
    static int surfaceY(float meters) {
        short m = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, Math.floor(meters)));
        int y = Math.min(HeightConverter.convertToMinecraftHeight(m, scale()), TerrainColumns.MAX_SURFACE_Y);
        // Keep at least one solid block above the floor, and room to stand under the ceiling.
        return Math.max(minY() + 1, Math.min(maxY() - 2, y));
    }

    /**
     * A safe teleport Y for a column whose highest nearby elevation is {@code maxNearbyMeters}:
     * on the ground for land, on the water surface for sea. In game, slopes get extra block-scale
     * noise of up to 170 m x {@code slopeFactor} (0 on flat ground, 1 on steep slopes; see
     * LocalTerrainProvider#addElevationNoise), so steep ground gets that much head room.
     */
    static int teleportY(float maxNearbyMeters, float slopeFactor) {
        int ground = surfaceY(maxNearbyMeters);
        float noiseBlocks = 170f * Math.max(0f, Math.min(1f, slopeFactor)) / Math.max(1f, nativeResolution());
        int y = Math.max(ground, seaLevel()) + 1 + (int) Math.ceil(noiseBlocks);
        return Math.min(maxY() - 1, y);
    }
}
