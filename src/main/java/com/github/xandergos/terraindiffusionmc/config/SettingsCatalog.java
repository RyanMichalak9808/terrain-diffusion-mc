package com.github.xandergos.terraindiffusionmc.config;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Every user-facing setting in {@code terrain-diffusion-mc.properties}, with its type, allowed range,
 * category and when a change takes effect. The in-game settings screen, the {@code /td-config}
 * chat menu and the presets all read this one list, so a new key only has to be added here (and
 * to the bundled properties file) to show up everywhere.
 */
public final class SettingsCatalog {

    public enum Type { BOOL, INT, DOUBLE, CHOICE }

    /** When a saved change reaches the running game. */
    public enum Applies {
        /** Applied as soon as it is saved (settings re-read and Turbine sessions rebuilt). */
        NOW("applies now"),
        /** Applied at once, but only chunks generated from now on look different. */
        NEW_CHUNKS("new chunks only"),
        /** Saved to the file; the running game keeps the old value until it restarts. */
        RESTART("needs restart"),
        /** Only read when a world is created; existing worlds keep the value they were made with. */
        NEW_WORLDS("new worlds only");

        public final String label;

        Applies(String label) {
            this.label = label;
        }
    }

    public record Category(String id, String title) {
    }

    public record Setting(String key, Category category, String label, Type type, Applies applies,
                          double min, double max, List<String> choices, String help) {

        /** Returns the normalized value, or null when {@code raw} is not valid for this setting. */
        public String normalize(String raw) {
            if (raw == null) return null;
            String v = raw.trim();
            switch (type) {
                case BOOL -> {
                    String l = v.toLowerCase(Locale.ROOT);
                    if (l.equals("true") || l.equals("on") || l.equals("yes")) return "true";
                    if (l.equals("false") || l.equals("off") || l.equals("no")) return "false";
                    return null;
                }
                case INT -> {
                    try {
                        long n = Long.parseLong(v);
                        if (n < min || n > max) return null;
                        return Long.toString(n);
                    } catch (NumberFormatException e) {
                        return null;
                    }
                }
                case DOUBLE -> {
                    try {
                        double d = Double.parseDouble(v);
                        if (!Double.isFinite(d) || d < min || d > max) return null;
                        return Double.toString(d);
                    } catch (NumberFormatException e) {
                        return null;
                    }
                }
                case CHOICE -> {
                    for (String c : choices) {
                        if (c.equalsIgnoreCase(v)) return c;
                    }
                    return null;
                }
            }
            return null;
        }

        /** Human-readable range or choice list, for tooltips and error messages. */
        public String rangeText() {
            return switch (type) {
                case BOOL -> "true or false";
                case INT -> (long) min + " to " + (long) max;
                case DOUBLE -> trim(min) + " to " + trim(max);
                case CHOICE -> String.join(", ", choices);
            };
        }

        private static String trim(double d) {
            return d == Math.rint(d) ? Long.toString((long) d) : Double.toString(d);
        }
    }

    public static final Category PERFORMANCE = new Category("performance", "GPU & Performance");
    public static final Category TURBINE = new Category("turbine", "Turbine (caves engine)");
    public static final Category CAVES = new Category("caves", "Caves, Underlands & Ores");
    public static final Category WORLD = new Category("world", "Biomes & Spawn");
    public static final Category OVERBOOST = new Category("overboost", "Overboost Structures");
    public static final Category LOD = new Category("lod", "Distant Horizons & Voxy");
    public static final Category TRAVEL = new Category("travel", "Travel");
    public static final Category TELEMETRY = new Category("telemetry", "Logging & Tools");

    public static final List<Category> CATEGORIES = List.of(PERFORMANCE, TURBINE, CAVES, WORLD, OVERBOOST, LOD, TRAVEL, TELEMETRY);

    private static final Map<String, Setting> BY_KEY = new LinkedHashMap<>();

    static {
        // GPU & Performance
        choice("inference.device", PERFORMANCE, "Inference device", Applies.RESTART, List.of("gpu", "auto", "cpu"),
                "Where the terrain model runs. auto tries the GPU first, then falls back to the CPU. Ignored by the CPU build.");
        bool("inference.offload_models", PERFORMANCE, "Offload models from VRAM", Applies.RESTART,
                "On: only one terrain model sits in VRAM at a time (1.5-2 GB peak) but each stage switch reloads a session. Off: faster, needs about 2.5 GB free VRAM. Off is best on 6 GB+ cards.");
        choice("tile_size", PERFORMANCE, "Region tile size", Applies.RESTART, List.of("128", "256", "512", "1024"),
                "Blocks per generated region side. Bigger = more chunks per second in bulk, more memory and slower first chunks.");
        intSetting("worldgen.worker_threads", PERFORMANCE, "Biome classifier threads", Applies.RESTART, 0, 64,
                "CPU threads for the biome classifier. 0 = all logical CPUs except one.");
        intSetting("inference.gpu_concurrency", PERFORMANCE, "GPU runs at once", Applies.NOW, 0, 8,
                "Terrain model and Turbine runs allowed at the same time. 1 leaves room for shaders and LOD mods, 2 suits headless pre-generation, 0 = no limit.");
        intSetting("inference.diffusion.vram_limit_mb", PERFORMANCE, "Terrain model VRAM (MB)", Applies.NOW, 256, 16384,
                "VRAM reserved for the terrain model inside the ceiling below (reserved, not enforced).");
        intSetting("inference.turbine.vram_limit_mb", PERFORMANCE, "Turbine/Overboost VRAM (MB)", Applies.NOW, 128, 8192,
                "Hard VRAM cap for Turbine and Overboost sessions.");
        intSetting("inference.total_vram_ceiling_mb", PERFORMANCE, "Total VRAM ceiling (MB)", Applies.NOW, 0, 32768,
                "If the two limits above add up to more than this, both are scaled down to fit. 0 = no ceiling.");
        choice("inference.cuda.arena_extend_strategy", PERFORMANCE, "CUDA arena growth", Applies.NOW, List.of("kSameAsRequested", "kNextPowerOfTwo"),
                "kSameAsRequested keeps the smallest VRAM footprint.");
        choice("inference.cuda.cudnn_algo_search", PERFORMANCE, "cuDNN algorithm search", Applies.NOW, List.of("HEURISTIC", "DEFAULT", "EXHAUSTIVE"),
                "HEURISTIC starts fastest. EXHAUSTIVE benchmarks kernels on first use.");
        bool("inference.cuda.enable_cuda_graph", PERFORMANCE, "Try CUDA graphs", Applies.NOW,
                "ONNX Runtime 1.18's Java API cannot keep inputs on the GPU, so this falls back to normal launches. Leave off.");
        intSetting("twinscroll.device_id", PERFORMANCE, "GPU device index", Applies.RESTART, 0, 16,
                "Which GPU TTD's own models use, if you have more than one.");
        bool("validate_model", PERFORMANCE, "Verify model files", Applies.RESTART,
                "Check SHA-256 of downloaded model files at startup. Turn off only for custom models.");

        // Turbine
        choice("twinscroll.turbine.v3_kernel", TURBINE, "Turbine v3 kernel", Applies.NOW, List.of("auto", "gpu", "onnx-cpu", "java"),
                "Where the per-block step runs. All give identical worlds.");
        intSetting("twinscroll.turbine.v3_batch", TURBINE, "Turbine v3 chunks per batch", Applies.NOW, 1, 32,
                "4 for normal play, 8-16 for pre-generation.");
        intSetting("twinscroll.turbine.v3_window_us", TURBINE, "Turbine v3 batch wait (us)", Applies.NOW, 0, 20000,
                "How long the dispatcher waits to fill a batch.");
        choice("twinscroll.turbine.backend", TURBINE, "Turbine v3 cave field backend", Applies.NOW, List.of("auto", "gpu", "onnx-cpu", "java"),
                "Where the cave and ore field runs. All give identical worlds.");
        intSetting("twinscroll.turbine.gpu_batch", TURBINE, "Turbine v3 cave field max batch (points)", Applies.NOW, 4096, 262144,
                "32768 covers roughly 4-8 chunks.");
        intSetting("twinscroll.turbine.batch_window_us", TURBINE, "Turbine v3 cave field batch wait (us)", Applies.NOW, 0, 20000,
                "How long the dispatcher collects chunks from several worldgen threads.");
        intSetting("twinscroll.turbine.gpu_min_points", TURBINE, "Turbine v3 cave field GPU minimum", Applies.NOW, 0, 262144,
                "Requests smaller than this run in Java (single columns, structure probes).");

        // Caves, underlands, ores
        bool("caves.noise_caves", CAVES, "Underlands caves", Applies.NEW_CHUNKS,
                "The layered cave field and the underlands. Off = no noise caves at all.");
        doubleSetting("caves.entrances", CAVES, "Surface cave entrances", Applies.NEW_CHUNKS, 0, 2.5,
                "Tunnels, sinkholes and ravine mouths into the first cave tier. 0.1 = default, 1 = ten times as many, 0 = off.");
        bool("caves.vanilla_carvers", CAVES, "Vanilla carvers", Applies.NEW_CHUNKS,
                "Old worm caves and canyons, plus other mods' carvers. The next three only matter when on.");
        bool("caves.lift_carvers", CAVES, "Lift carvers into mountains", Applies.NEW_CHUNKS,
                "Move carver altitudes up into the taller world.");
        bool("caves.density_compensation", CAVES, "Carver density compensation", Applies.NEW_CHUNKS,
                "Raise lifted carvers' spawn chance so caves stay as common.");
        bool("caves.reach_summits", CAVES, "Carvers reach summits", Applies.NEW_CHUNKS,
                "Carver bands above sea level run to the top of the world.");
        bool("underlands.abyssal_vaults", CAVES, "Abyssal Vaults", Applies.NEW_CHUNKS,
                "Modular vaults on underlands cavern floors, assembled from 32 underground rooms.");
        doubleSetting("underlands.abyssal_vault_rate", CAVES, "Abyssal Vault rate", Applies.NEW_CHUNKS, 0, 20,
                "0.07 = default (about one try per 800 underlands chunks), 1 = one per 56. 0 = none.");
        bool("ores.motherlodes", CAVES, "Ore motherlodes", Applies.NEW_CHUNKS,
                "Rare 40-80 block deposits tied to the terrain above. Diamonds and emeralds come in a few small clusters per deposit.");
        choice("ores.vanilla_blobs", CAVES, "Vanilla ore blobs", Applies.NEW_CHUNKS, List.of("keep", "reduced", "off"),
                "reduced keeps one in four (diamonds one in eight).");

        // Biomes & spawn
        bool("worldgen.provinces", WORLD, "Provinces", Applies.NEW_CHUNKS,
                "Three large regions (Wildwood, Heartland, Highlands) with their own climate and favourite biomes.");
        bool("worldgen.scale_aware_biomes", WORLD, "Scale-aware biomes", Applies.NEW_CHUNKS,
                "Biome patterns grow with the world scale.");
        bool("worldgen.compress_biomes", WORLD, "Compress biomes", Applies.NEW_WORLDS,
                "Shrinks biome patches so more biomes fit in a small area. Mountains and slopes are unchanged. "
                        + "Singleplayer worlds set this on the Create World > Customize screen; this is the default "
                        + "for worlds a server creates. Existing worlds keep their own setting.");
        doubleSetting("worldgen.biome_scrunch", WORLD, "Biome scrunch factor", Applies.NEW_WORLDS, 0, 6,
                "How much smaller biomes get (1-6). 0 = recommended for the scale: 1->1.5, 2->3, 3->3.5, 4->4, 5->4.5, 6->5.");
        intSetting("spawn_search.initial_size", WORLD, "Spawn search start size", Applies.NOW, 4, 512,
                "Coarse pixels searched for land around (0,0) for a new world's spawn.");
        intSetting("spawn_search.max_size", WORLD, "Spawn search max size", Applies.NOW, 8, 2048,
                "Largest search area before giving up.");

        // Overboost
        bool("twinscroll.overboost.enabled", OVERBOOST, "Overboost mega-structures", Applies.NEW_CHUNKS,
                "Cliff fortresses, peak temples, valley bridges and underlands ruins.");
        choice("twinscroll.overboost.backend", OVERBOOST, "Overboost backend", Applies.NOW, List.of("auto", "gpu", "cpu"),
                "auto = GPU when available, else CPU (fast enough either way).");
        doubleSetting("twinscroll.overboost.underlands_share", OVERBOOST, "Underlands ruin share", Applies.NEW_CHUNKS, 0, 1,
                "Share of sites built as ruins in the cavern below. 0.02 = default (was 0.25); lowering it does not add surface buildings.");
        intSetting("twinscroll.overboost.min_modules", OVERBOOST, "Minimum modules", Applies.NEW_CHUNKS, 1, 200,
                "Smallest blueprint that gets built.");
        intSetting("twinscroll.overboost.bridge_min_depth", OVERBOOST, "Bridge valley depth", Applies.NEW_CHUNKS, 4, 256,
                "Valley depth (blocks) needed for a bridge.");
        intSetting("twinscroll.overboost.peak_min_prominence", OVERBOOST, "Temple peak prominence", Applies.NEW_CHUNKS, 4, 256,
                "Summit prominence (blocks) needed for a temple.");
        intSetting("twinscroll.overboost.cliff_min_step", OVERBOOST, "Fortress cliff step", Applies.NEW_CHUNKS, 2, 128,
                "Height change over 8 blocks needed for a cliff fortress.");
        bool("twinscroll.overboost.trails", OVERBOOST, "Switchback trails", Applies.NEW_CHUNKS,
                "A* dirt-path trails from the valley to each surface structure.");
        intSetting("twinscroll.overboost.trail_min_radius", OVERBOOST, "Trailhead min distance", Applies.NEW_CHUNKS, 32, 1024,
                "Closest trailhead, in blocks from the structure.");
        intSetting("twinscroll.overboost.trail_max_radius", OVERBOOST, "Trailhead max distance", Applies.NEW_CHUNKS, 32, 1024,
                "Farthest trailhead, in blocks from the structure.");
        choice("twinscroll.overboost.trail_grid", OVERBOOST, "Trail grid (blocks)", Applies.NEW_CHUNKS, List.of("4", "2"),
                "A* grid spacing. 2 is finer and slower.");
        doubleSetting("twinscroll.overboost.trail_max_grade", OVERBOOST, "Trail max grade", Applies.NEW_CHUNKS, 0.1, 1.0,
                "Steepest rise/run a trail may take.");
        doubleSetting("twinscroll.overboost.trail_slope_penalty", OVERBOOST, "Trail slope penalty", Applies.NEW_CHUNKS, 0, 100,
                "Exponential cost near the grade ceiling.");
        doubleSetting("twinscroll.overboost.trail_turn_penalty", OVERBOOST, "Trail turn penalty", Applies.NEW_CHUNKS, 0, 100,
                "Cost of a 90 degree turn.");

        // LOD bridges
        bool("distant_horizons.enabled", LOD, "Distant Horizons bridge", Applies.RESTART,
                "Build DH LODs straight from the terrain model. Off = DH makes LODs its own way.");
        intSetting("distant_horizons.threads", LOD, "DH LOD threads", Applies.RESTART, 1, 32,
                "Background threads building DH LODs. Keep small so the GPU serves nearby chunks first.");
        bool("distant_horizons.include_underlands", LOD, "DH: include underlands", Applies.NOW,
                "Put coarse cavern air into DH LODs. Costs an extra cave pass per LOD.");
        bool("voxy.enabled", LOD, "Voxy bridge", Applies.RESTART,
                "Write far LODs into Voxy (single player or LAN host).");
        intSetting("voxy.threads", LOD, "Voxy LOD threads", Applies.RESTART, 1, 32,
                "Background threads building Voxy LODs.");
        intSetting("voxy.radius", LOD, "Voxy LOD radius (chunks)", Applies.NOW, 16, 1024,
                "How far out TTD fills Voxy LODs around each player.");

        // Travel
        doubleSetting("travel.dirt_path_speed_boost", TRAVEL, "Dirt path speed boost", Applies.NOW, 0, 2,
                "Extra walking/riding speed on dirt paths. 0.3 = +30%, 0 = off.");
        doubleSetting("travel.minecart_max_speed", TRAVEL, "Minecart top speed", Applies.NOW, 1, 40,
                "Blocks per second on long straight track (vanilla 8).");

        // Telemetry & tools
        bool("telemetry.enabled", TELEMETRY, "Telemetry in latest.log", Applies.NOW,
                "Per-region timing and periodic summaries while terrain generates.");
        intSetting("telemetry.summary_seconds", TELEMETRY, "Summary every (seconds)", Applies.NOW, 10, 3600,
                "How often the summary is printed.");
        intSetting("telemetry.summary_tiles", TELEMETRY, "Summary every (tiles)", Applies.NOW, 10, 100000,
                "Or after this many generated tiles.");
        bool("telemetry.gpu_query", TELEMETRY, "Query nvidia-smi", Applies.NOW,
                "Add VRAM and GPU load to summaries on NVIDIA cards.");
        intSetting("telemetry.slow_chunk_ms", TELEMETRY, "Slow chunk warning (ms)", Applies.NOW, 0, 600000,
                "Warn when a chunk stage takes longer than this. 0 = off.");
        intSetting("telemetry.gc_pause_warn_ms", TELEMETRY, "GC pause warning (ms)", Applies.NOW, 0, 600000,
                "Warn on garbage-collection pauses longer than this. 0 = off.");
        bool("telemetry.log_structures", TELEMETRY, "Log each Abyssal Vault", Applies.NOW,
                "One log line per vault built.");
        intSetting("explorer.port", TELEMETRY, "Explorer web port", Applies.RESTART, 1024, 65535,
                "Port for the /td-explore map in your browser.");
    }

    private SettingsCatalog() {
    }

    private static void add(Setting s) {
        BY_KEY.put(s.key(), s);
    }

    private static void bool(String key, Category c, String label, Applies a, String help) {
        add(new Setting(key, c, label, Type.BOOL, a, 0, 1, List.of(), help));
    }

    private static void intSetting(String key, Category c, String label, Applies a, int min, int max, String help) {
        add(new Setting(key, c, label, Type.INT, a, min, max, List.of(), help));
    }

    private static void doubleSetting(String key, Category c, String label, Applies a, double min, double max, String help) {
        add(new Setting(key, c, label, Type.DOUBLE, a, min, max, List.of(), help));
    }

    private static void choice(String key, Category c, String label, Applies a, List<String> choices, String help) {
        add(new Setting(key, c, label, Type.CHOICE, a, 0, 0, List.copyOf(choices), help));
    }

    public static Setting get(String key) {
        return BY_KEY.get(key);
    }

    public static List<Setting> all() {
        return List.copyOf(BY_KEY.values());
    }

    public static List<Setting> in(Category category) {
        List<Setting> out = new ArrayList<>();
        for (Setting s : BY_KEY.values()) {
            if (s.category().equals(category)) out.add(s);
        }
        return out;
    }

    public static Category category(String id) {
        for (Category c : CATEGORIES) {
            if (c.id().equalsIgnoreCase(id)) return c;
        }
        return null;
    }

    /** Keys that only take effect after a restart; the running game keeps their startup values. */
    public static Set<String> restartKeys() {
        java.util.LinkedHashSet<String> keys = new java.util.LinkedHashSet<>();
        for (Setting s : BY_KEY.values()) {
            if (s.applies() == Applies.RESTART) keys.add(s.key());
        }
        return Collections.unmodifiableSet(keys);
    }
}
