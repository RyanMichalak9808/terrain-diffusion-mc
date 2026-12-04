package com.github.xandergos.terraindiffusionmc.world;

import java.util.concurrent.atomic.AtomicReference;

/**
 * In-memory handoff for world-creation scale selection.
 *
 * <p>In single-player, client and integrated server run in the same JVM, so this allows
 * the world-creation UI to pass an initial scale to server-side world initialization.
 */
public final class WorldScaleSelectionState {
    private static final AtomicReference<Integer> PENDING_SCALE = new AtomicReference<>();

    private WorldScaleSelectionState() {
    }

    /**
     * Stores a pending scale selected in world creation UI.
     */
    public static void setPendingScale(int selectedScale) {
        PENDING_SCALE.set(WorldScaleManager.clampScale(selectedScale));
    }

    /**
     * Returns and clears the pending scale, if any.
     */
    public static Integer consumePendingScale() {
        return PENDING_SCALE.getAndSet(null);
    }

    /**
     * Returns the currently selected pending scale, or the default if none is set.
     */
    public static int getPendingScaleOrDefault() {
        Integer pendingScale = PENDING_SCALE.get();
        return pendingScale != null ? pendingScale : WorldScaleManager.DEFAULT_SCALE;
    }

    /** Biome compression picked on the Create World screen. */
    public record BiomeChoice(boolean compress, float scrunch) {
    }

    private static final AtomicReference<BiomeChoice> PENDING_BIOMES = new AtomicReference<>();

    public static void setPendingBiomes(boolean compress, float scrunch) {
        PENDING_BIOMES.set(new BiomeChoice(compress, BiomeCompression.clampFactor(scrunch)));
    }

    /** Returns and clears the pending biome choice, if any. */
    public static BiomeChoice consumePendingBiomes() {
        return PENDING_BIOMES.getAndSet(null);
    }

    /** The pending choice without clearing it, or null. */
    public static BiomeChoice peekPendingBiomes() {
        return PENDING_BIOMES.get();
    }

    /** Whether the screen already stored a scale (so it can be shown again). */
    public static boolean hasPendingScale() {
        return PENDING_SCALE.get() != null;
    }
}
