package com.github.xandergos.terraindiffusionmc.config;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Quick presets: each one is a set of setting values written over the user's config in one go.
 * Values are based on the 3.6.0 defaults and Ryan's first GPU playtest (GTX 1070 Ti, 12 GB heap):
 * pre-generation was CPU and memory bound, not GPU bound, and keeping all three terrain models in
 * VRAM ({@code inference.offload_models=false}) avoids a ~1 GB session reload on every stage switch
 * on an 8 GB card.
 */
public final class ConfigPresets {

    /** {@code server} presets are listed on dedicated servers, the others in single player / LAN. */
    public record Preset(String id, String title, String summary, boolean server, Map<String, String> values) {
    }

    /** Settings key recording which preset was applied last ("custom" after a hand edit). */
    public static final String ACTIVE_KEY = "preset.active";

    public static final Preset PREGEN = new Preset("pregen", "Pre-generate",
            "Chunky / pre-generation throughput: big batches, two GPU runs at once, LOD bridges off "
                    + "(they compete for the GPU and heap), telemetry summaries every 30 s. For 6 GB+ GPUs.",
            false, map(
                    "inference.offload_models", "false",
                    "tile_size", "512",
                    "inference.gpu_concurrency", "2",
                    "twinscroll.turbine.v3_batch", "16",
                    "twinscroll.turbine.v3_window_us", "2000",
                    "twinscroll.turbine.gpu_batch", "65536",
                    "twinscroll.turbine.batch_window_us", "2000",
                    "distant_horizons.enabled", "false",
                    "voxy.enabled", "false",
                    "telemetry.enabled", "true",
                    "telemetry.summary_seconds", "30",
                    "telemetry.gpu_query", "true",
                    "telemetry.log_structures", "false",
                    "telemetry.slow_chunk_ms", "5000"));

    public static final Preset GAMEPLAY = new Preset("gameplay", "Gameplay",
            "Balanced for playing: small batches so nearby chunks come first, one GPU run at a time "
                    + "(room for shaders), LOD bridges on with few threads, quiet logs. Lower heap use.",
            false, map(
                    "inference.offload_models", "false",
                    "tile_size", "256",
                    "inference.gpu_concurrency", "1",
                    "twinscroll.turbine.v3_batch", "4",
                    "twinscroll.turbine.v3_window_us", "1000",
                    "twinscroll.turbine.gpu_batch", "32768",
                    "twinscroll.turbine.batch_window_us", "1500",
                    "distant_horizons.enabled", "true",
                    "distant_horizons.threads", "2",
                    "voxy.enabled", "true",
                    "voxy.threads", "1",
                    "voxy.radius", "128",
                    "telemetry.enabled", "true",
                    "telemetry.summary_seconds", "300",
                    "telemetry.gpu_query", "false",
                    "telemetry.log_structures", "false",
                    "telemetry.slow_chunk_ms", "3000"));

    public static final Preset SHOWCASE = new Preset("showcase", "Showcase",
            "Gameplay settings plus more of everything to look at: more cave entrances and vaults, "
                    + "underlands in DH LODs, a wider Voxy radius. Heavier; new chunks only.",
            false, withBase(GAMEPLAY.values(), map(
                    "caves.noise_caves", "true",
                    "caves.entrances", "0.3",
                    "underlands.abyssal_vaults", "true",
                    "underlands.abyssal_vault_rate", "0.2",
                    "twinscroll.overboost.underlands_share", "0.06",
                    "ores.motherlodes", "true",
                    "twinscroll.overboost.enabled", "true",
                    "twinscroll.overboost.trails", "true",
                    "worldgen.provinces", "true",
                    "distant_horizons.include_underlands", "true",
                    "voxy.radius", "256")));

    // Dedicated-server presets (Ryan's spec, 2026-12-02): split by latency vs. batch throughput on
    // a GPU host, plus a GPU-less profile. No shaders compete for VRAM on a server, so the caps are
    // higher than single player's, with ~1.3-1.8 GB left below an 8 GB card for the driver, cuDNN
    // workspaces and the protected terrain-model loader (which allocate outside the CUDA arena).
    // Every key here applies without a restart (offload_models is the same in both GPU presets),
    // so ops can flip between live and pregen with /td-config preset.

    public static final Preset SERVER_LIVE = new Preset("server-live", "Server: Live",
            "Multiplayer on a GPU host: small Turbine batches so chunks reach flying players quickly, "
                    + "terrain model and Turbine may overlap (gpu_concurrency 2), 2.5 GB + 2 GB VRAM caps "
                    + "under a 6 GB ceiling (8 GB card).",
            true, map(
                    "inference.device", "gpu",
                    "twinscroll.turbine.backend", "auto",
                    "twinscroll.overboost.backend", "auto",
                    "inference.offload_models", "false",
                    "twinscroll.turbine.version", "3",
                    "twinscroll.turbine.v3_kernel", "auto",
                    "twinscroll.turbine.v3_batch", "4",
                    "twinscroll.turbine.v3_window_us", "1000",
                    "inference.diffusion.vram_limit_mb", "2560",
                    "inference.turbine.vram_limit_mb", "2048",
                    "inference.total_vram_ceiling_mb", "6144",
                    "inference.gpu_concurrency", "2",
                    "telemetry.enabled", "true",
                    "telemetry.summary_seconds", "300",
                    "telemetry.gpu_query", "true"));

    public static final Preset SERVER_PREGEN = new Preset("server-pregen", "Server: Pregen",
            "Chunky or /dh pregen with no players online: 16-chunk Turbine batches (8 when the heap is "
                    + "under 6 GB) and a 2.5 ms window so C2ME workers fill them, 3 GB + 2.5 GB VRAM caps "
                    + "under a 6.5 GB ceiling, summaries every 30 s.",
            true, map(
                    "inference.device", "gpu",
                    "twinscroll.turbine.backend", "auto",
                    "twinscroll.overboost.backend", "auto",
                    "inference.offload_models", "false",
                    "twinscroll.turbine.version", "3",
                    "twinscroll.turbine.v3_kernel", "auto",
                    "twinscroll.turbine.v3_batch", "16",
                    "twinscroll.turbine.v3_window_us", "2500",
                    "inference.diffusion.vram_limit_mb", "3072",
                    "inference.turbine.vram_limit_mb", "2560",
                    "inference.total_vram_ceiling_mb", "6656",
                    "inference.gpu_concurrency", "2",
                    "telemetry.enabled", "true",
                    "telemetry.summary_seconds", "30",
                    "telemetry.gpu_query", "true",
                    "telemetry.log_structures", "false",
                    "telemetry.slow_chunk_ms", "5000"));

    public static final Preset SERVER_CPU = new Preset("server-cpu", "Server: No GPU",
            "GPU-less host: the Java Turbine v3 kernel (no ONNX CPU overhead; still cuts the noise fill "
                    + "from ~15 ms to ~4 ms per chunk), Java Turbine and CPU Overboost, no GPU gate, no "
                    + "nvidia-smi queries. VRAM caps are left alone (nothing uses them).",
            true, map(
                    "inference.device", "cpu",
                    "twinscroll.turbine.version", "3",
                    "twinscroll.turbine.v3_kernel", "java",
                    "twinscroll.turbine.backend", "java",
                    "twinscroll.overboost.backend", "cpu",
                    "twinscroll.turbine.v3_batch", "4",
                    "twinscroll.turbine.v3_window_us", "1000",
                    "inference.gpu_concurrency", "0",
                    "telemetry.enabled", "true",
                    "telemetry.summary_seconds", "300",
                    "telemetry.gpu_query", "false"));

    public static final List<Preset> ALL = List.of(PREGEN, GAMEPLAY, SHOWCASE, SERVER_LIVE, SERVER_PREGEN, SERVER_CPU);

    /** The presets listed for this kind of game: dedicated server or single player / LAN host. */
    public static List<Preset> forEnvironment(boolean dedicated) {
        return ALL.stream().filter(p -> p.server() == dedicated).toList();
    }

    /**
     * The values a preset writes on this machine. Server: Pregen drops to 8-chunk batches when the
     * Java heap is under 6 GB, since 16 chunks of buffers per batch crowd a small heap.
     */
    public static Map<String, String> resolve(Preset preset) {
        Map<String, String> m = new LinkedHashMap<>(preset.values());
        if (preset == SERVER_PREGEN && Runtime.getRuntime().maxMemory() < 6L * 1024 * 1024 * 1024) {
            m.put("twinscroll.turbine.v3_batch", "8");
        }
        return m;
    }

    /**
     * The preset a fresh install starts with: on a dedicated server Server: Live with a GPU build
     * (CUDA or DirectML) or Server: No GPU with the CPU build; in single player, Gameplay.
     */
    public static Preset detect(boolean dedicatedServer, String buildVariant) {
        if (!dedicatedServer) return GAMEPLAY;
        boolean gpuBuild = "cuda".equals(buildVariant) || "windows".equals(buildVariant);
        return gpuBuild ? SERVER_LIVE : SERVER_CPU;
    }

    private ConfigPresets() {
    }

    /** Readable name for a {@code preset.active} value: a preset's title, "Custom" or "None". */
    public static String displayName(String id) {
        Preset p = byId(id);
        if (p != null) return p.title();
        if (id == null || id.isBlank() || id.equals("none")) return "None";
        if (id.equals("custom")) return "Custom";
        return id;
    }

    public static Preset byId(String id) {
        for (Preset p : ALL) {
            if (p.id().equalsIgnoreCase(id)) return p;
        }
        return null;
    }

    private static Map<String, String> map(String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            if (SettingsCatalog.get(kv[i]) == null) throw new IllegalStateException("Preset uses unknown key " + kv[i]);
            m.put(kv[i], kv[i + 1]);
        }
        return java.util.Collections.unmodifiableMap(m);
    }

    private static Map<String, String> withBase(Map<String, String> base, Map<String, String> extra) {
        Map<String, String> m = new LinkedHashMap<>(base);
        m.putAll(extra);
        return java.util.Collections.unmodifiableMap(m);
    }
}
