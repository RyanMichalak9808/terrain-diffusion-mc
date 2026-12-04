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
    /** Only what the user's config file set, so a renamed key can fall back to its old name there. */
    private static final Properties USER = new Properties();
    private static final String BUILD_VARIANT = readBuildVariant();
    private static final boolean DEFAULT_OFFLOAD_MODELS = true;
    private static final boolean DEFAULT_VALIDATE_MODEL = true;
    private static final int DEFAULT_EXPLORER_PORT = 19801;
    private static final int DEFAULT_TILE_SIZE = 256;

    /** True when this launch wrote a fresh config file (first start), so a detected preset may be applied. */
    private static boolean createdThisBoot;

    /** Values of the restart-only settings as the game started; reloads keep these until a restart. */
    private static final Properties STARTUP = new Properties();

    static {
        loadDefaults();
        Path configPath = resolveConfigPath();
        if (configPath != null) {
            loadOverrides(configPath);
        }
        for (String key : SettingsCatalog.restartKeys()) {
            String v = PROPERTIES.getProperty(key);
            if (v != null) STARTUP.setProperty(key, v);
        }
    }

    /**
     * Re-reads the bundled defaults and the user's config file (for {@code /td-reload}). Settings
     * that are read when a world loads (scale, cave layout) only change for new worlds; the
     * inference ones (VRAM caps, Turbine backend and batch, GPU gate) apply when the sessions are
     * rebuilt by the reload command.
     */
    public static synchronized void reload() {
        Properties fresh = new Properties();
        Properties user = new Properties();
        try (InputStream in = TerrainDiffusionConfig.class.getResourceAsStream(RESOURCE_PATH)) {
            if (in != null) fresh.load(in);
        } catch (IOException e) {
            System.err.println("Failed to reload default config: " + e.getMessage());
        }
        Path configPath = resolveConfigPath();
        if (configPath != null && Files.exists(configPath)) {
            try (InputStream in = Files.newInputStream(configPath)) {
                user.load(in);
            } catch (IOException e) {
                System.err.println("Failed to reload config file: " + e.getMessage());
            }
        }
        fresh.putAll(user);
        // Restart-only settings (device, tile size, LOD bridge threads, ...) keep the value the game
        // started with: changing them under a running world would mix tile sizes or orphan threads.
        for (String key : SettingsCatalog.restartKeys()) {
            String started = STARTUP.getProperty(key);
            if (started != null) fresh.setProperty(key, started);
            else fresh.remove(key);
        }
        PROPERTIES.clear();
        PROPERTIES.putAll(fresh);
        USER.clear();
        USER.putAll(user);
    }

    /** Whether this launch created the config file (a fresh install). */
    public static boolean createdThisBoot() {
        return createdThisBoot;
    }

    /** "cuda", "windows" (DirectML) or "cpu": which jar this is. */
    public static String buildVariant() {
        return BUILD_VARIANT;
    }

    /**
     * Takes the file's restart-only values as the startup values. Only for the first-boot preset,
     * which is written during mod initialization before anything has read those settings.
     */
    public static synchronized void adoptRestartSettingsNow() {
        reload();
        STARTUP.clear();
        for (String key : SettingsCatalog.restartKeys()) {
            String v = USER.getProperty(key, DEFAULTS.getProperty(key));
            if (v != null) {
                STARTUP.setProperty(key, v);
                PROPERTIES.setProperty(key, v);
            }
        }
    }

    /** The value the running game uses for {@code key} (file value, or the bundled default). */
    public static synchronized String runningValue(String key) {
        String v = PROPERTIES.getProperty(key);
        return v != null ? v.trim() : defaultValue(key);
    }

    /**
     * The value saved in the user's config file for {@code key}, or the bundled default. Differs
     * from {@link #runningValue} only for restart-only settings changed since startup.
     */
    public static synchronized String savedValue(String key) {
        String v = USER.getProperty(key);
        if (v == null) {
            String legacy = LEGACY_KEYS.get(key);
            if (legacy != null) v = USER.getProperty(legacy);
        }
        return v != null ? v.trim() : defaultValue(key);
    }

    /** The bundled default for {@code key} (from the properties file shipped in the jar), or null. */
    public static String defaultValue(String key) {
        String v = DEFAULTS.getProperty(key);
        return v != null ? v.trim() : null;
    }

    private static final java.util.Map<String, String> LEGACY_KEYS = java.util.Map.of(
            "twinscroll.turbine.backend", "underlands.backend",
            "twinscroll.turbine.gpu_batch", "underlands.gpu_batch",
            "twinscroll.turbine.batch_window_us", "underlands.batch_window_us",
            "twinscroll.turbine.gpu_min_points", "underlands.gpu_min_points",
            "inference.cuda.arena_extend_strategy", "twinscroll.arena_extend_strategy",
            "distant_horizons.include_underlands", "dh_bridge.include_underlands",
            "twinscroll.turbine.v3_kernel", "twinscroll.turbine.v2_kernel",
            "twinscroll.turbine.v3_batch", "twinscroll.turbine.v2_batch",
            "twinscroll.turbine.v3_window_us", "twinscroll.turbine.v2_window_us");

    private static final Properties DEFAULTS = new Properties();

    static {
        try (InputStream in = TerrainDiffusionConfig.class.getResourceAsStream(RESOURCE_PATH)) {
            if (in != null) DEFAULTS.load(in);
        } catch (IOException e) {
            System.err.println("Failed to read bundled config defaults: " + e.getMessage());
        }
    }

    /** Where the user's config file lives (config/terrain-diffusion-mc.properties), or null. */
    public static Path configFile() {
        return resolveConfigPath();
    }

    /**
     * Writes {@code values} into the user's config file, keeping its comments and layout: a key that
     * is already in the file has its line replaced, a missing key is appended at the end. A renamed
     * key's old name is commented out so it cannot shadow the new value. Then re-reads the file.
     * Callers validate values first (see {@link SettingsCatalog.Setting#normalize}).
     */
    public static synchronized void saveUserValues(java.util.Map<String, String> values) throws IOException {
        if (values.isEmpty()) return;
        Path path = resolveConfigPath();
        if (path == null) throw new IOException("config directory unavailable");
        Files.createDirectories(path.getParent());
        if (!Files.exists(path)) writeConfig(path);
        java.util.List<String> lines = Files.exists(path)
                ? new java.util.ArrayList<>(Files.readAllLines(path, java.nio.charset.StandardCharsets.ISO_8859_1))
                : new java.util.ArrayList<>();
        java.util.Map<String, String> pending = new java.util.LinkedHashMap<>(values);
        java.util.Set<String> legacyNames = new java.util.HashSet<>();
        for (String key : values.keySet()) {
            String legacy = LEGACY_KEYS.get(key);
            if (legacy != null) legacyNames.add(legacy);
        }
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) continue;
            int sep = indexOfSeparator(trimmed);
            String key = (sep < 0 ? trimmed : trimmed.substring(0, sep)).trim();
            if (values.containsKey(key)) {
                lines.set(i, key + "=" + values.get(key));
                pending.remove(key);
            } else if (legacyNames.contains(key)) {
                lines.set(i, "# " + trimmed + "   (renamed; see the new key)");
            }
        }
        if (!pending.isEmpty()) {
            lines.add("");
            lines.add("# Set from the in-game TTD settings menu");
            for (var e : pending.entrySet()) lines.add(e.getKey() + "=" + e.getValue());
        }
        Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
        Files.write(tmp, lines, java.nio.charset.StandardCharsets.ISO_8859_1);
        try {
            Files.move(tmp, path, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(tmp, path, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        reload();
    }

    private static int indexOfSeparator(String line) {
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\\') {
                i++;
                continue;
            }
            if (c == '=' || c == ':' || Character.isWhitespace(c)) return i;
        }
        return -1;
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
     * How often surface cave entrances (sloped tunnels, sinkholes, ravine mouths) cut down into the
     * first cave tier. 0.1 is the default (3.8.5; 1 before), 0 turns them off, 2.5 is the most.
     */
    public static double caveEntrances() {
        return Math.max(0, Math.min(2.5, readDouble("caves.entrances", 0.1)));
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

    // ---------------------------------------------------------------------
    // Distant Horizons bridge (optional, ported from Terrain Diffusion Horizons, MPL-2.0)
    // ---------------------------------------------------------------------

    /**
     * Whether TTD terrain feeds Distant Horizons LODs when DH is installed. Off: no DH hooks are
     * registered and no LOD thread is ever created. Needs a restart to change.
     */
    public static boolean distantHorizonsEnabled() {
        return readBoolean("distant_horizons.enabled", true);
    }

    /** Cap on background threads building DH LODs from TTD terrain (1 to logical CPUs minus one). */
    public static int distantHorizonsThreads() {
        int max = Math.max(1, Runtime.getRuntime().availableProcessors() - 1);
        return Math.max(1, Math.min(max, readInt("distant_horizons.threads", 2)));
    }

    /**
     * Whether DH LODs also carry coarse underlands cavern air (sampled every 4 blocks across and 8
     * down), so the deep caverns are not drawn as solid rock past the render distance. Off by
     * default: it adds a Turbine pass per LOD. DH keeps LODs it already built, so delete the DH
     * database (or use a new world) to see it on terrain DH has already covered.
     */
    public static boolean distantHorizonsIncludeUnderlands() {
        String v = readAliased("distant_horizons.include_underlands", "dh_bridge.include_underlands");
        return v != null && Boolean.parseBoolean(v.trim());
    }

    // ---------------------------------------------------------------------
    // Voxy bridge (optional)
    // ---------------------------------------------------------------------

    /**
     * Whether TTD terrain is written straight into Voxy's LOD store when Voxy runs in the same game
     * (single player, a LAN host, or a server with a server-side Voxy add-on). Off: no Voxy hooks,
     * no tick listener and no LOD thread. Needs a restart to change.
     */
    public static boolean voxyEnabled() {
        return readBoolean("voxy.enabled", true);
    }

    /** Cap on background threads building Voxy LODs from TTD terrain (1 to logical CPUs minus one). */
    public static int voxyThreads() {
        int max = Math.max(1, Runtime.getRuntime().availableProcessors() - 1);
        return Math.max(1, Math.min(max, readInt("voxy.threads", 2)));
    }

    /** How far out, in chunks, TTD fills Voxy LODs around each player (16 to 1024). */
    public static int voxyRadiusChunks() {
        return Math.max(16, Math.min(1024, readInt("voxy.radius", 128)));
    }

    // ---------------------------------------------------------------------
    // TwinScroll: custom TTD ONNX models (Turbine now, Overboost in Phase 4)
    // ---------------------------------------------------------------------

    /** GPU device index TwinScroll places its models on. */
    public static int twinScrollDeviceId() {
        return Math.max(0, readInt("twinscroll.device_id", 0));
    }

    /**
     * ONNX Runtime CUDA arena growth for TwinScroll models: {@code kSameAsRequested} (default, grows
     * only by what a model asks for, smallest VRAM footprint) or {@code kNextPowerOfTwo}.
     */
    public static String twinScrollArenaExtendStrategy() {
        String v = readAliased("inference.cuda.arena_extend_strategy", "twinscroll.arena_extend_strategy");
        if (v != null && v.trim().equalsIgnoreCase("kNextPowerOfTwo")) return "kNextPowerOfTwo";
        return "kSameAsRequested";
    }

    // ---------------------------------------------------------------------
    // VRAM budget and GPU gate (Turbine v3)
    // ---------------------------------------------------------------------

    /** VRAM the three diffusion models may use, in MB (reserved in the ceiling; their loader is guarded). */
    public static int diffusionVramLimitMb() {
        return Math.max(256, readInt("inference.diffusion.vram_limit_mb", 1536));
    }

    /** VRAM cap for the Turbine (and Overboost) sessions, in MB, applied as CUDA gpu_mem_limit. */
    public static int turbineVramLimitMb() {
        return Math.max(128, readInt("inference.turbine.vram_limit_mb", 1024));
    }

    /** Combined ceiling: if diffusion + turbine exceed it, both are scaled down proportionally (0 = no ceiling). */
    public static int totalVramCeilingMb() {
        return Math.max(0, readInt("inference.total_vram_ceiling_mb", 3072));
    }

    /** cuDNN convolution algorithm search for TwinScroll sessions: HEURISTIC (default), DEFAULT or EXHAUSTIVE. */
    public static String cudnnAlgoSearch() {
        String v = PROPERTIES.getProperty("inference.cuda.cudnn_algo_search", "HEURISTIC").trim().toUpperCase(java.util.Locale.ROOT);
        return v.equals("EXHAUSTIVE") || v.equals("DEFAULT") ? v : "HEURISTIC";
    }

    /**
     * Ask ONNX Runtime to capture Turbine v3 as a CUDA graph. ONNX Runtime only allows that when the
     * inputs and outputs already live in GPU memory, which its Java API (1.18) cannot arrange, so the
     * session falls back to normal launches when the capture is refused. Off by default.
     */
    public static boolean cudaGraphs() {
        return readBoolean("inference.cuda.enable_cuda_graph", false);
    }

    /** How many GPU model runs (diffusion and Turbine) may overlap: 1 (default), 2 for headless pregen, 0 = no gate. */
    public static int gpuConcurrency() {
        return Math.max(0, Math.min(8, readInt("inference.gpu_concurrency", 1)));
    }

    /**
     * Where the Turbine v3 cave field (cave density and ore motherlode graph, {@code turbine_v3_field.onnx}) runs:
     * {@code auto} (GPU when a CUDA/DirectML session passes its self-test, otherwise Java),
     * {@code gpu} (same, but log loudly if the GPU is unavailable), {@code onnx-cpu} (the ONNX graph on
     * the CPU execution provider) or {@code java} (the Java fallback). All give identical output.
     * Old key: {@code underlands.backend}.
     */
    public static String turbineBackend() {
        String v = readAliased("twinscroll.turbine.backend", "underlands.backend");
        return v != null ? v.trim().toLowerCase() : "auto";
    }

    /** Fixed number of points per Turbine GPU batch (the graph's static input size). Old key: {@code underlands.gpu_batch}. */
    public static int turbineGpuBatch() {
        int v = readAliasedInt("twinscroll.turbine.gpu_batch", "underlands.gpu_batch", 32768);
        return Math.max(4096, Math.min(262144, v));
    }

    /** How long the Turbine dispatcher gathers chunks from several worldgen threads, in microseconds. Old key: {@code underlands.batch_window_us}. */
    public static int turbineBatchWindowMicros() {
        return Math.max(0, Math.min(20000, readAliasedInt("twinscroll.turbine.batch_window_us", "underlands.batch_window_us", 1500)));
    }

    /** Requests smaller than this many points are computed in Java even when the GPU is active. Old key: {@code underlands.gpu_min_points}. */
    /** Turbine v3 check: run vanilla's material pass too and log any block where the fused pass differs. Slow, testing only. */
    public static boolean turbineV3Verify() {
        return readBoolean("twinscroll.turbine.v3_verify", false);
    }

    /**
     * 3 (default): Turbine v3 writes Terrain Diffusion chunks' terrain directly and builds their
     * materials on the same block array. 1: vanilla noise fill (3.5.4 behaviour). An old config's 2
     * counts as 3. Changing it on an existing world can leave small seams where old and new chunks meet.
     */
    public static int turbineVersion() {
        // Turbine v3 is the only engine since 3.8.4; an old twinscroll.turbine.version (1, 2 or 3) is ignored.
        return 3;
    }

    /** Where the Turbine v3 per-block kernel runs: auto (GPU if available), gpu, onnx-cpu or java. Identical output. */
    public static String turbineV3Kernel() {
        String v = readAliased("twinscroll.turbine.v3_kernel", "twinscroll.turbine.v2_kernel");
        if (v == null) v = "auto";
        v = v.trim();
        return switch (v) {
            case "gpu", "onnx-cpu", "java" -> v;
            default -> "auto";
        };
    }

    /** Chunks per Turbine v3 GPU batch: 4 for live play, 8 or 16 for headless pre-generation. */
    public static int turbineV3Batch() {
        return Math.max(1, Math.min(32, readAliasedInt("twinscroll.turbine.v3_batch", "twinscroll.turbine.v2_batch", 4)));
    }

    /** Microseconds the Turbine v3 dispatcher waits to fill a batch. */
    public static int turbineV3WindowMicros() {
        return Math.max(0, Math.min(20000, readAliasedInt("twinscroll.turbine.v3_window_us", "twinscroll.turbine.v2_window_us", 1000)));
    }

    public static int turbineGpuMinPoints() {
        return Math.max(0, readAliasedInt("twinscroll.turbine.gpu_min_points", "underlands.gpu_min_points", 512));
    }

    // ---------------------------------------------------------------------
    // Overboost (Phase 4): mega-structures and switchback trails
    // ---------------------------------------------------------------------

    /** Overboost mega-structures (and their trails) in new chunks. */
    public static boolean overboostEnabled() {
        return readBoolean("twinscroll.overboost.enabled", true);
    }

    /**
     * Where the Overboost model runs: {@code auto} (GPU when {@code inference.device=gpu} and a
     * CUDA/DirectML session loads, otherwise the CPU execution provider), {@code gpu} or {@code cpu}.
     */
    public static String overboostBackend() {
        String v = readString("twinscroll.overboost.backend", "auto");
        return v.equals("gpu") || v.equals("cpu") ? v : "auto";
    }

    /** Share of Overboost sites (0..1) that look for an underlands cavern instead of the surface. */
    public static double overboostUnderlandsShare() {
        return clampDouble(readDouble("twinscroll.overboost.underlands_share", 0.02), 0.0, 1.0);
    }

    /** Blueprints with fewer modules than this (after repair) are not built. */
    public static int overboostMinModules() {
        return Math.max(1, Math.min(200, readInt("twinscroll.overboost.min_modules", 20)));
    }

    /** Valley depth (blocks, rim to floor) that makes a site a valley bridge. */
    public static int overboostBridgeMinDepth() {
        return Math.max(4, readInt("twinscroll.overboost.bridge_min_depth", 18));
    }

    /** Height a summit must stand above the patch rim (blocks) for a mountain temple. */
    public static int overboostPeakMinProminence() {
        return Math.max(4, readInt("twinscroll.overboost.peak_min_prominence", 16));
    }

    /** Height change over 8 blocks (blocks) that counts as a cliff for a cliffside fortress. */
    public static int overboostCliffMinStep() {
        return Math.max(2, readInt("twinscroll.overboost.cliff_min_step", 8));
    }

    /** A* switchback trails from each surface mega-structure's gatehouse to a valley trailhead. */
    public static boolean overboostTrails() {
        return readBoolean("twinscroll.overboost.trails", true);
    }

    public static int overboostTrailMinRadius() {
        return Math.max(32, Math.min(1024, readInt("twinscroll.overboost.trail_min_radius", 150)));
    }

    public static int overboostTrailMaxRadius() {
        return Math.max(overboostTrailMinRadius(), Math.min(1024, readInt("twinscroll.overboost.trail_max_radius", 400)));
    }

    /** A* grid cell size in blocks (2 or 4). */
    public static int overboostTrailGrid() {
        return readInt("twinscroll.overboost.trail_grid", 4) <= 2 ? 2 : 4;
    }

    /** Hard grade ceiling for A* moves (rise over run); 0.4 is about 1 up per 2.5 forward. */
    public static double overboostTrailMaxGrade() {
        return clampDouble(readDouble("twinscroll.overboost.trail_max_grade", 0.4), 0.1, 1.0);
    }

    /** Extra cost multiplier at the grade ceiling; the penalty grows exponentially toward it. */
    public static double overboostTrailSlopePenalty() {
        return clampDouble(readDouble("twinscroll.overboost.trail_slope_penalty", 6.0), 0.0, 100.0);
    }

    /** Cost (in blocks of travel) of a 90 degree change of heading. */
    public static double overboostTrailTurnPenalty() {
        return clampDouble(readDouble("twinscroll.overboost.trail_turn_penalty", 12.0), 0.0, 100.0);
    }

    /** Ore motherlodes, host rock and cave lighting from the underlands material rule. */
    public static boolean motherlodesEnabled() {
        return readBoolean("ores.motherlodes", true);
    }

    /**
     * What happens to vanilla's small ore blobs in Terrain Diffusion worlds: {@code keep},
     * {@code reduced} (one in four kept, diamonds one in eight) or {@code off}.
     */
    public static String vanillaOreBlobs() {
        return readString("ores.vanilla_blobs", "reduced");
    }

    // ---------------------------------------------------------------------
    // Telemetry (inference timing, cache hits, GPU memory in latest.log)
    // ---------------------------------------------------------------------

    /** Per-tile timing on the "finished generating region" lines plus the periodic summary. */
    public static boolean telemetryEnabled() {
        return readBoolean("telemetry.enabled", true);
    }

    /** Seconds between inference summaries while tiles are being requested (10 to 3600). */
    public static int telemetrySummarySeconds() {
        return Math.max(10, Math.min(3600, readInt("telemetry.summary_seconds", 60)));
    }

    /** A summary is also printed after this many built tiles, whichever comes first. */
    public static int telemetrySummaryTiles() {
        return Math.max(10, readInt("telemetry.summary_tiles", 100));
    }

    /** Read VRAM and GPU load from nvidia-smi for the summaries (NVIDIA cards only). */
    public static boolean telemetryGpuQuery() {
        return readBoolean("telemetry.gpu_query", true);
    }

    /** A chunk stage slower than this many ms gets a warning with the likely cause (0 = off). */
    public static long telemetrySlowChunkMs() {
        return Math.max(0, readInt("telemetry.slow_chunk_ms", 3000));
    }

    /** Stop-the-world GC pauses longer than this many ms are logged with heap before/after (0 = off). */
    public static long telemetryGcPauseWarnMs() {
        return Math.max(0, readInt("telemetry.gc_pause_warn_ms", 500));
    }

    /** One log line per Abyssal Vault built, with its position. */
    public static boolean telemetryLogStructures() {
        return readBoolean("telemetry.log_structures", true);
    }

    /** Modular Abyssal Vaults on underlands cavern floors (see overboost.vault.VaultPlanner). */
    public static boolean abyssalVaultsEnabled() {
        return readBoolean("underlands.abyssal_vaults", true);
    }

    /**
     * How often chunks over an underlands floor try for an Abyssal Vault, as a multiplier of the
     * base chance (1 in 56 chunks). Default 0.07 (3.8.5; 1 before). 0 = none. Each try
     * still needs a flat, open cavern floor, so the real count depends on the caves. Clamped 0 to 20.
     */
    public static double abyssalVaultRate() {
        return clampDouble(readDouble("underlands.abyssal_vault_rate", 0.07), 0.0, 20.0);
    }

    /**
     * Scale biome noise with the world scale, so biome patches keep the same size relative to the
     * terrain at every scale (tuned at scale 2). Off = the noise is fixed in blocks, as before 3.2.
     */
    public static boolean scaleAwareBiomes() {
        return readBoolean("worldgen.scale_aware_biomes", true);
    }

    /** Default "compress biomes" for a world created without the Create World screen (dedicated servers). */
    public static boolean newWorldCompressBiomes() {
        return readBoolean("worldgen.compress_biomes", false);
    }

    /**
     * Default scrunch factor for a newly created world: 0 (or anything below 1) means the
     * recommended factor for its scale, see {@link com.github.xandergos.terraindiffusionmc.world.BiomeCompression#recommendedFactor}.
     */
    public static double newWorldBiomeScrunch() {
        return readDouble("worldgen.biome_scrunch", 0.0);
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
                    USER.putAll(overrides);
                }
            } else {
                writeConfig(configPath);
                createdThisBoot = true;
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

    /**
     * Reads a renamed key. The user's file wins over the bundled defaults, and within the user's file
     * the new name wins over the old one, so an existing config keeps working after a rename.
     */
    private static String readAliased(String key, String legacyKey) {
        String v = USER.getProperty(key);
        if (v == null) v = USER.getProperty(legacyKey);
        if (v == null) v = PROPERTIES.getProperty(key);
        if (v == null) v = PROPERTIES.getProperty(legacyKey);
        return v;
    }

    private static int readAliasedInt(String key, String legacyKey, int defaultValue) {
        String v = readAliased(key, legacyKey);
        if (v == null) return defaultValue;
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            System.err.println("Invalid int for " + key + ": " + v + ", using default " + defaultValue);
            return defaultValue;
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
