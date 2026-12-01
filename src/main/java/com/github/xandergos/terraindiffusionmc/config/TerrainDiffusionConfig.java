package com.github.xandergos.terraindiffusionmc.config;

import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

public final class TerrainDiffusionConfig {
    private static final String FILE_NAME = "terrain-diffusion-mc.properties";
    private static final String RESOURCE_PATH = "/" + FILE_NAME;
    private static final Properties PROPERTIES = new Properties();
    private static final String BUILD_VARIANT = readBuildVariant();
    private static final boolean DEFAULT_OFFLOAD_MODELS = true;
    private static final boolean DEFAULT_VALIDATE_MODEL = true;
    private static final int DEFAULT_EXPLORER_PORT = 19801;
    private static final int DEFAULT_TILE_SIZE = 256;

    static {
        loadDefaults();
        Path configPath = resolveConfigPath();
        if (configPath != null) {
            loadOverrides(configPath);
        }
    }

    private TerrainDiffusionConfig() {
    }

    /** Inference device: "cpu", "gpu", or "auto" (try GPU then fall back to CPU). */
    public static String inferenceDevice() {
        String device = readString("inference.device", "gpu");
        // On the CPU build "gpu" is meaningless (no dedicated GPU provider), so treat it as "auto":
        // tries CoreML on macOS, falls back to CPU elsewhere.
        if ("cpu".equals(BUILD_VARIANT)) {
            return "auto";
        }
        return device;
    }

    /** Whether to offload inactive models from VRAM between pipeline stages. */
    public static boolean offloadModels() {
        return readBoolean("inference.offload_models", DEFAULT_OFFLOAD_MODELS);
    }

    /** TCP port for the local terrain explorer HTTP server. */
    public static int explorerPort() {
        return readInt("explorer.port", DEFAULT_EXPLORER_PORT);
    }

    /** Whether to validate SHA-256 for pre-existing local model files before use. */
    public static boolean validateModel() {
        return readBoolean("validate_model", DEFAULT_VALIDATE_MODEL);
    }

    /** Initial coarse-pixel radius for spawn land search (NxN region centered at origin). */
    public static int spawnSearchInitialSize() {
        return readInt("spawn_search.initial_size", 16);
    }

    /** Maximum coarse-pixel region size for spawn land search before giving up. */
    public static int spawnSearchMaxSize() {
        return readInt("spawn_search.max_size", 128);
    }

    /** Region side length in blocks. Must be a positive power of 2 (128, 256, 512, ...). */
    public static int tileSize() {
        int configuredTileSize = readInt("tile_size", DEFAULT_TILE_SIZE);
        if (configuredTileSize <= 0 || !isPowerOfTwo(configuredTileSize)) {
            System.err.println("Invalid tile_size: " + configuredTileSize + ", using default " + DEFAULT_TILE_SIZE);
            return DEFAULT_TILE_SIZE;
        }
        return configuredTileSize;
    }

    /**
     * CPU workers for the biome classifier's per-row passes (ported from Terrain Diffusion Plus,
     * MIT). Zero selects all logical CPUs except one.
     */
    public static int hydrologyWorkerThreads() {
        int available = Math.max(1, Runtime.getRuntime().availableProcessors());
        int automatic = Math.max(1, available - 1);
        int configured = readInt("worldgen.worker_threads", 0);
        if (configured <= 0) return automatic;
        return Math.min(configured, available);
    }

    // ---------------------------------------------------------------------
    // Caves (ported from derekvawdrey/terrain-diffusion-plus, MIT)
    // ---------------------------------------------------------------------

    /**
     * Whether the underlands cave field is cut into the terrain by the
     * {@code terrain-diffusion-mc:cave_density} density function.
     */
    public static boolean noiseCavesEnabled() {
        return readBoolean("caves.noise_caves", true);
    }

    /**
     * Whether carvers (vanilla worm caves and canyons, and other mods' carvers) run in Terrain
     * Diffusion worlds at all. Off by default: the underlands field shapes the whole underground.
     */
    public static boolean vanillaCarversEnabled() {
        return readBoolean("caves.vanilla_carvers", false);
    }

    /**
     * Whether carver altitudes are moved from the vanilla-height world they were authored for into
     * the scaled world, so caves reach the terrain instead of stopping in a band near the floor.
     * Never has any effect at world scale 1.
     */
    public static boolean liftCarversToTerrain() {
        return readBoolean("caves.lift_carvers", true);
    }

    /**
     * Whether a carver whose altitude range was stretched also gets its per-chunk spawn chance raised
     * by the same factor, keeping caves as frequent per vertical slab as the author intended.
     */
    public static boolean caveDensityCompensation() {
        return readBoolean("caves.density_compensation", true);
    }

    /**
     * Whether every carver band whose authored top is above sea level runs to the top of the world,
     * so caves reach the summits of tall mountains.
     */
    public static boolean carversReachSummits() {
        return readBoolean("caves.reach_summits", true);
    }

    /**
     * Where the underlands field (cave density and ore motherlode noise) is computed:
     * {@code auto} (GPU when a CUDA/DirectML session passes its self-test, otherwise Java),
     * {@code gpu} (same, but log loudly if the GPU is unavailable), {@code onnx-cpu} (the ONNX graph on
     * the CPU execution provider) or {@code java} (the Java fallback). All give identical output.
     */
    public static String underlandsBackend() {
        return readString("underlands.backend", "auto");
    }

    /** Fixed number of points per GPU batch (the ONNX graph's static input size). */
    public static int underlandsGpuBatch() {
        int v = readInt("underlands.gpu_batch", 32768);
        return Math.max(4096, Math.min(262144, v));
    }

    /** How long the GPU dispatcher waits to gather chunks from several worldgen threads, in microseconds. */
    public static int underlandsBatchWindowMicros() {
        return Math.max(0, Math.min(20000, readInt("underlands.batch_window_us", 1500)));
    }

    /** Requests smaller than this many points are computed in Java even when the GPU is active. */
    public static int underlandsGpuMinPoints() {
        return Math.max(0, readInt("underlands.gpu_min_points", 512));
    }

    /** Ore motherlodes, host rock and cave lighting from the underlands material rule. */
    public static boolean motherlodesEnabled() {
        return readBoolean("ores.motherlodes", true);
    }

    /**
     * What happens to vanilla's small ore blobs in Terrain Diffusion worlds: {@code keep},
     * {@code reduced} (one in four kept) or {@code off}.
     */
    public static String vanillaOreBlobs() {
        return readString("ores.vanilla_blobs", "reduced");
    }

    /** Simple Abyssal Vault structures on underlands cavern floors. */
    public static boolean abyssalVaultsEnabled() {
        return readBoolean("underlands.abyssal_vaults", true);
    }

    /**
     * Scale biome noise with the world scale, so biome patches keep the same size relative to the
     * terrain at every scale (tuned at scale 2). Off = the noise is fixed in blocks, as before 3.2.
     */
    public static boolean scaleAwareBiomes() {
        return readBoolean("worldgen.scale_aware_biomes", true);
    }

    /** Macro-regional provinces (Wildwood, Heartland, Highlands) that tilt which biomes a region favours. */
    public static boolean provincesEnabled() {
        return readBoolean("worldgen.provinces", true);
    }

    /**
     * Extra walking speed on shovel-made dirt paths, as a fraction of base speed (0.3 = +30%).
     * Zero turns the boost off. Server-side attribute modifier, so vanilla clients see it too.
     */
    public static double dirtPathSpeedBoost() {
        return clampDouble(readDouble("travel.dirt_path_speed_boost", 0.30), 0.0, 2.0);
    }

    /**
     * Top speed of a ridden minecart on long straight, level track, in blocks per second
     * (vanilla: 8). Curves, slopes, junction-free track ends and water still use vanilla's limit.
     * 8 or less turns the boost off.
     */
    public static double minecartMaxSpeed() {
        return clampDouble(readDouble("travel.minecart_max_speed", 24.0), 1.0, 40.0);
    }

    /**
     * Replaces one setting for the running game, or restores the file's value when {@code value}
     * is null. Only the operator-only analysis commands use this, to compare worldgen settings
     * side by side on a test server.
     */
    public static synchronized String setRuntimeOverride(String key, String value) {
        Object previous = value == null ? PROPERTIES.remove(key) : PROPERTIES.setProperty(key, value);
        return previous == null ? null : previous.toString();
    }

    /** Test-only: let the minecart boost apply to any passenger (set by /td-traveltest, never in the file). */
    public static boolean debugAnyPassenger() {
        return readBoolean("travel.debug_any_passenger", false);
    }

    private static void loadDefaults() {
        boolean loadedFromResource = false;
        try (InputStream in = TerrainDiffusionConfig.class.getResourceAsStream(RESOURCE_PATH)) {
            if (in != null) {
                PROPERTIES.load(in);
                loadedFromResource = true;
            }
        } catch (IOException e) {
            System.err.println("Failed to load default config from resource: " + e.getMessage());
        }

        if (!loadedFromResource) {
            PROPERTIES.setProperty("inference.device", "gpu");
            PROPERTIES.setProperty("validate_model", String.valueOf(DEFAULT_VALIDATE_MODEL));
            PROPERTIES.setProperty("tile_size", String.valueOf(DEFAULT_TILE_SIZE));
        }
    }

    private static String readString(String key, String defaultValue) {
        String value = PROPERTIES.getProperty(key);
        return value != null ? value.trim().toLowerCase() : defaultValue;
    }

    private static Path resolveConfigPath() {
        try {
            return FabricLoader.getInstance().getConfigDir().resolve(FILE_NAME);
        } catch (RuntimeException e) {
            System.err.println("Fabric Loader config directory unavailable: " + e.getMessage());
            return null;
        }
    }

    private static void loadOverrides(Path configPath) {
        try {
            Files.createDirectories(configPath.getParent());
            if (Files.exists(configPath)) {
                try (InputStream in = Files.newInputStream(configPath)) {
                    Properties overrides = new Properties();
                    overrides.load(in);
                    PROPERTIES.putAll(overrides);
                }
            } else {
                writeConfig(configPath);
            }
        } catch (IOException e) {
            System.err.println("Failed to read config file: " + e.getMessage());
        }
    }

    private static void writeConfig(Path configPath) {
        try (InputStream defaultConfigInputStream = TerrainDiffusionConfig.class.getResourceAsStream(RESOURCE_PATH)) {
            if (defaultConfigInputStream != null) {
                Files.copy(defaultConfigInputStream, configPath);
                return;
            }
            System.err.println("Default config resource not found: " + RESOURCE_PATH);
        } catch (IOException e) {
            System.err.println("Failed to copy default config resource: " + e.getMessage());
        }
    }

    private static boolean readBoolean(String key, boolean defaultValue) {
        String value = PROPERTIES.getProperty(key);
        return value != null ? Boolean.parseBoolean(value.trim()) : defaultValue;
    }

    private static double readDouble(String key, double defaultValue) {
        String value = PROPERTIES.getProperty(key);
        if (value == null) return defaultValue;
        try {
            double parsed = Double.parseDouble(value.trim());
            return Double.isFinite(parsed) ? parsed : defaultValue;
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    private static double clampDouble(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    private static int readInt(String key, int defaultValue) {
        String value = PROPERTIES.getProperty(key);
        if (value == null) return defaultValue;
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            System.err.println("Invalid int for " + key + ": " + value + ", using default " + defaultValue);
            return defaultValue;
        }
    }

    private static boolean isPowerOfTwo(int value) {
        return (value & (value - 1)) == 0;
    }

    private static String readBuildVariant() {
        try (InputStream in = TerrainDiffusionConfig.class.getResourceAsStream("/build-variant.properties")) {
            if (in == null) return "unknown";
            Properties props = new Properties();
            props.load(in);
            return props.getProperty("build.variant", "unknown");
        } catch (IOException e) {
            return "unknown";
        }
    }

}
