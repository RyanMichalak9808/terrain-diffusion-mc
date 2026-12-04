package com.github.xandergos.terraindiffusionmc.world;

import net.minecraft.server.level.ServerLevel;

/**
 * Runtime access for world-scoped terrain scale.
 */
public final class WorldScaleManager {
    public static final int DEFAULT_SCALE = 2;
    private static final int MIN_SCALE = 1;
    public static final int MAX_SCALE = 6;

    private static volatile int currentScale = DEFAULT_SCALE;

    private WorldScaleManager() {
    }

    /**
     * Loads or creates per-world scale settings and sets the active runtime value.
     *
     * <p>If the world has no explicit stored scale yet, this applies pending
     * world-creation selection when present, otherwise falls back to {@value #DEFAULT_SCALE}.
     */
    public static void initializeForWorld(ServerLevel serverWorld) {
        WorldScaleSettingsState worldScaleSettingsState = serverWorld.getDataStorage()
                .computeIfAbsent(WorldScaleSettingsState.TYPE);

        // A world without a stored scale is being created right now (worlds made by any TTD
        // version since per-world scale store one on their first load).
        boolean newWorld = !worldScaleSettingsState.hasExplicitScale();
        if (newWorld) {
            Integer pendingScale = WorldScaleSelectionState.consumePendingScale();
            int resolvedScale = pendingScale != null ? pendingScale : scaleFromDimensionType(serverWorld);
            worldScaleSettingsState.setScale(resolvedScale);
        }

        currentScale = clampScale(worldScaleSettingsState.getScale());

        if (!worldScaleSettingsState.hasExplicitBiomes()) {
            WorldScaleSelectionState.BiomeChoice pending = WorldScaleSelectionState.consumePendingBiomes();
            if (newWorld) {
                // Create World screen choice first, then the config defaults (dedicated servers).
                boolean compress = pending != null ? pending.compress()
                        : com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig.newWorldCompressBiomes();
                double scrunch = pending != null ? pending.scrunch()
                        : com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig.newWorldBiomeScrunch();
                if (scrunch < BiomeCompression.MIN_FACTOR) scrunch = BiomeCompression.recommendedFactor(currentScale);
                worldScaleSettingsState.setBiomeCompression(compress, (float) scrunch);
            } else {
                // Made before biome compression existed: keep its biomes exactly as they were.
                worldScaleSettingsState.setBiomeCompression(false, BiomeCompression.recommendedFactor(currentScale));
            }
        } else {
            WorldScaleSelectionState.consumePendingBiomes();
        }
        BiomeCompression.set(worldScaleSettingsState.compressBiomes(), worldScaleSettingsState.biomeScrunch());
    }

    /**
     * A dedicated server picks its scale through the world preset
     * ({@code level-type=terrain-diffusion-mc:terrain_diffusion_scale_N}), whose dimension type is
     * {@code terrain_diffusion_scale_N}. Anything else gets the default scale.
     */
    private static int scaleFromDimensionType(ServerLevel serverWorld) {
        String path = serverWorld.dimensionTypeRegistration().unwrapKey()
                .map(key -> key.identifier().getPath()).orElse("");
        int at = path.lastIndexOf("_scale_");
        if (at >= 0) {
            try {
                return clampScale(Integer.parseInt(path.substring(at + 7)));
            } catch (NumberFormatException ignored) {
            }
        }
        return DEFAULT_SCALE;
    }

    /**
     * Returns the currently active world scale.
     */
    public static int getCurrentScale() {
        return currentScale;
    }

    /**
     * Updates world scale for the currently loaded world and persists it immediately.
     */
    public static void setCurrentScale(ServerLevel serverWorld, int configuredScale) {
        int clampedScale = clampScale(configuredScale);
        WorldScaleSettingsState worldScaleSettingsState = serverWorld.getDataStorage()
                .computeIfAbsent(WorldScaleSettingsState.TYPE);
        worldScaleSettingsState.setScale(clampedScale);
        currentScale = clampedScale;
    }

    /**
     * Clamps world scale to supported runtime bounds.
     */
    public static int clampScale(int configuredScale) {
        return Math.max(MIN_SCALE, Math.min(MAX_SCALE, configuredScale));
    }
}
