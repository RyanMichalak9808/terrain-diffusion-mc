package com.github.xandergos.terraindiffusionmc.world;

import java.util.Locale;

/**
 * Runtime access for the per-world "compress biomes" setting.
 *
 * <p>Compression shrinks biome patches without touching the terrain: the climate the biome rules
 * read (temperature, seasonality, rainfall) is sampled from the coarse map at {@code position * factor}
 * instead of at {@code position}, and every biome noise field (variants, cherry groves, provinces...)
 * is sampled the same way. Elevation, rivers, coasts and mountains come from the real position, so
 * slopes and heights are exactly what the world scale gives; only the climate pattern laid over them
 * is denser. Temperature is corrected from the borrowed climate's elevation to the local one, so
 * peaks stay snowy and valleys stay warm.</p>
 *
 * <p>Stored per world ({@link WorldScaleSettingsState}); a world made before this setting existed
 * keeps its biomes exactly as they were.</p>
 */
public final class BiomeCompression {
    public static final float MIN_FACTOR = 1.0f;
    public static final float MAX_FACTOR = 6.0f;
    /** Slider and config step. */
    public static final float STEP = 0.5f;

    private static volatile boolean enabled = false;
    private static volatile float factor = 1.0f;

    private BiomeCompression() {
    }

    /**
     * Recommended scrunch factor for a world scale, chosen so a biome changes roughly every
     * 200-350 blocks on land (small variant patches included), with at least two biomes in nearly
     * every 1024-block square. Measured from the coarse map (seed 12345, 8192-block windows); the
     * numbers are in the 3.9.0 changelog.
     */
    public static float recommendedFactor(int scale) {
        return switch (WorldScaleManager.clampScale(scale)) {
            case 1 -> 1.5f;
            case 2 -> 3.0f;
            case 3 -> 3.5f;
            case 4 -> 4.0f;
            case 5 -> 4.5f;
            default -> 5.0f;
        };
    }

    /** Clamps to the supported range and rounds to the {@link #STEP} grid. */
    public static float clampFactor(double raw) {
        if (!Double.isFinite(raw)) return MIN_FACTOR;
        double clamped = Math.max(MIN_FACTOR, Math.min(MAX_FACTOR, raw));
        return (float) (Math.round(clamped / STEP) * STEP);
    }

    /** Sets the active world's values (called when the overworld loads). */
    public static void set(boolean compress, float scrunch) {
        factor = clampFactor(scrunch);
        enabled = compress;
    }

    public static boolean enabled() {
        return enabled;
    }

    /** The stored factor, even when compression is off. */
    public static float storedFactor() {
        return factor;
    }

    /** Factor the biome pipeline applies: 1 when compression is off. */
    public static float effectiveFactor() {
        return enabled ? factor : 1.0f;
    }

    /**
     * Temporarily replaces the active values, for debug commands; returns the previous values to
     * hand back to {@link #restore}.
     */
    public static Object[] override(boolean compress, float scrunch) {
        Object[] previous = {enabled, factor};
        set(compress, scrunch);
        return previous;
    }

    public static void restore(Object[] previous) {
        set((Boolean) previous[0], (Float) previous[1]);
    }

    public static String describe() {
        return enabled ? String.format(Locale.ROOT, "biomes compressed x%.1f", factor) : "biomes not compressed";
    }

    /** "3" for 3.0, "3.5" for 3.5. */
    public static String format(float value) {
        return value == Math.rint(value) ? Integer.toString((int) value) : String.format(Locale.ROOT, "%.1f", value);
    }
}
