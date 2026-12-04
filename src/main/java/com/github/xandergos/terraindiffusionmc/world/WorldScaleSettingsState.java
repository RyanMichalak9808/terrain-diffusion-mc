package com.github.xandergos.terraindiffusionmc.world;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.resources.Identifier;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

/**
 * Persisted per-world settings for terrain diffusion.
 *
 * <p>This is stored in the world save via Minecraft's saved-data storage.
 */
public final class WorldScaleSettingsState extends SavedData {
    private static final Codec<WorldScaleSettingsState> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.INT.optionalFieldOf("scale", WorldScaleManager.DEFAULT_SCALE).forGetter(WorldScaleSettingsState::getScale),
            Codec.BOOL.optionalFieldOf("explicit_scale", false).forGetter(WorldScaleSettingsState::hasExplicitScale),
            // Since 3.9.0. Worlds saved before have none of these and load as "not compressed".
            Codec.BOOL.optionalFieldOf("compress_biomes", false).forGetter(WorldScaleSettingsState::compressBiomes),
            Codec.FLOAT.optionalFieldOf("biome_scrunch", 1.0f).forGetter(WorldScaleSettingsState::biomeScrunch),
            Codec.BOOL.optionalFieldOf("explicit_biomes", false).forGetter(WorldScaleSettingsState::hasExplicitBiomes)
    ).apply(instance, WorldScaleSettingsState::new));

    private int scale;
    private boolean explicitScale;
    private boolean compressBiomes;
    private float biomeScrunch;
    private boolean explicitBiomes;

    private WorldScaleSettingsState(int configuredScale, boolean hasExplicitScale,
                                    boolean compressBiomes, float biomeScrunch, boolean explicitBiomes) {
        this.scale = WorldScaleManager.clampScale(configuredScale);
        this.explicitScale = hasExplicitScale;
        this.compressBiomes = compressBiomes;
        this.biomeScrunch = BiomeCompression.clampFactor(biomeScrunch);
        this.explicitBiomes = explicitBiomes;
    }

    /**
     * Creates a default state for worlds that do not yet have saved terrain diffusion settings.
     */
    public static WorldScaleSettingsState createDefault() {
        return new WorldScaleSettingsState(WorldScaleManager.DEFAULT_SCALE, false, false, 1.0f, false);
    }

    /**
     * Type descriptor used by the saved-data storage.
     */
    public static final SavedDataType<WorldScaleSettingsState> TYPE =
            new SavedDataType<>(
                    Identifier.fromNamespaceAndPath("terrain-diffusion-mc", "terrain_diffusion_world_settings"),
                    WorldScaleSettingsState::createDefault,
                    CODEC,
                    DataFixTypes.LEVEL);

    /**
     * Returns the currently persisted world scale.
     */
    public int getScale() {
        return scale;
    }

    /**
     * Returns whether this world has an explicitly chosen scale.
     */
    public boolean hasExplicitScale() {
        return explicitScale;
    }

    /**
     * Applies a new persisted world scale and marks the state dirty.
     */
    public void setScale(int configuredScale) {
        this.scale = WorldScaleManager.clampScale(configuredScale);
        this.explicitScale = true;
        setDirty();
    }

    public boolean compressBiomes() {
        return compressBiomes;
    }

    public float biomeScrunch() {
        return biomeScrunch;
    }

    /** Whether this world's biome compression was decided (at creation, or on first load after 3.9.0). */
    public boolean hasExplicitBiomes() {
        return explicitBiomes;
    }

    /** Stores this world's biome compression and marks the state dirty. */
    public void setBiomeCompression(boolean compress, float scrunch) {
        this.compressBiomes = compress;
        this.biomeScrunch = BiomeCompression.clampFactor(scrunch);
        this.explicitBiomes = true;
        setDirty();
    }
}
