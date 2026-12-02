package com.github.xandergos.terraindiffusionmc.telemetry;

import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import com.github.xandergos.terraindiffusionmc.twinscroll.VramBudgetManager;
import com.github.xandergos.terraindiffusionmc.underlands.Turbine;
import net.minecraft.world.level.ChunkPos;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.management.NotificationEmitter;
import javax.management.openmbean.CompositeData;
import java.lang.management.BufferPoolMXBean;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.lang.management.MemoryUsage;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAccumulator;

/**
 * Chunk generation diagnostics for {@code latest.log}, next to {@link InferenceTelemetry} (which
 * covers the terrain model). Every {@code telemetry.summary_seconds} while chunks are being made it
 * prints one "Worldgen summary" line:
 * <ul>
 *   <li>chunks per second and, per stage, average and worst time per chunk (biomes, noise fill,
 *   materials, carvers, features, the underlands decoration), so a slow stage stands out;</li>
 *   <li>Turbine cave batches in the interval: GPU batches, points, average batch time, GPU gate
 *   waits, and any points that fell back to the Java path;</li>
 *   <li>memory: heap used and heap left after the last full collection, collections and the share
 *   of time spent in GC, the allocation rate, and direct (off-heap) buffers;</li>
 *   <li>structures: Abyssal Vault tries and builds.</li>
 * </ul>
 * Warnings name a likely cause and a fix: a nearly full heap after GC, heavy GC time, a long GC
 * pause, a chunk stage that took several seconds, and Turbine running on the Java fallback.
 *
 * <p>Measurement only. Every hook is a few atomic adds; the summary runs on its own daemon thread.</p>
 */
public final class WorldgenTelemetry {
    private static final Logger LOG = LoggerFactory.getLogger("TTD-Telemetry");

    /** Chunk stages that are timed. */
    public enum Stage {
        BIOMES("biomes"),
        NOISE("noise fill"),
        MATERIALS("materials"),
        CARVERS("carvers"),
        FEATURES("features"),
        UNDERLANDS_DECOR("vaults+lichen"),
        TURBINE_V2("turbine v2 writer");

        final String label;
        final AtomicLong count = new AtomicLong();
        final AtomicLong nanos = new AtomicLong();
        final AtomicLong cpuNanos = new AtomicLong();
        final LongAccumulator max = new LongAccumulator(Math::max, 0);

        Stage(String label) {
            this.label = label;
        }
    }

    private static final Stage[] STAGES = Stage.values();
    private static final ThreadLocal<long[]> STARTS = ThreadLocal.withInitial(() -> new long[STAGES.length * 2]);
    private static final java.lang.management.ThreadMXBean THREADS = ManagementFactory.getThreadMXBean();
    private static final boolean CPU_TIME = cpuTimeSupported();

    private static boolean cpuTimeSupported() {
        try {
            return THREADS.isCurrentThreadCpuTimeSupported() && THREADS.isThreadCpuTimeEnabled();
        } catch (Throwable t) {
            return false;
        }
    }

    /** CPU time of the current thread, or -1 when the JVM cannot measure it. */
    public static long cpuNow() {
        return CPU_TIME ? THREADS.getCurrentThreadCpuTime() : -1;
    }

    private static final AtomicLong vaultTries = new AtomicLong();
    private static final AtomicLong vaultBuilt = new AtomicLong();
    private static final AtomicLong totalVaults = new AtomicLong();
    private static final AtomicInteger slowWarnings = new AtomicInteger();

    // Turbine counters at the start of the interval.
    private static long[] turbineStart = new long[5];
    private static long[] v3Start = new long[6];
    private static long[] v2Start = new long[6];

    // Memory baselines.
    private static long gcCountStart, gcNanosStart, allocStart, intervalStart;
    private static volatile Thread thread;
    private static volatile boolean gcListening;

    private WorldgenTelemetry() {
    }

    // ------------------------------------------------------------------ hooks

    public static void begin(Stage stage) {
        long[] starts = STARTS.get();
        starts[stage.ordinal() * 2] = System.nanoTime();
        starts[stage.ordinal() * 2 + 1] = cpuNow();
    }

    public static void end(Stage stage, @Nullable ChunkPos pos) {
        long[] starts = STARTS.get();
        long t0 = starts[stage.ordinal() * 2];
        if (t0 == 0) return;
        starts[stage.ordinal() * 2] = 0;
        long c0 = starts[stage.ordinal() * 2 + 1];
        long c1 = c0 < 0 ? -1 : cpuNow();
        record(stage, System.nanoTime() - t0, c0 < 0 || c1 < 0 ? -1 : c1 - c0, pos);
    }

    /** Records a stage measured by the caller ({@code cpuNanos} &lt; 0 = unknown). */
    public static void record(Stage stage, long nanos, long cpuNanos, @Nullable ChunkPos pos) {
        stage.count.incrementAndGet();
        stage.nanos.addAndGet(nanos);
        if (cpuNanos > 0) stage.cpuNanos.addAndGet(cpuNanos);
        stage.max.accumulate(nanos);
        long slowMs = TerrainDiffusionConfig.telemetrySlowChunkMs();
        if (slowMs > 0 && nanos >= slowMs * 1_000_000L && slowWarnings.getAndIncrement() < 5) {
            boolean waited = cpuNanos >= 0 && cpuNanos < nanos / 2;
            LOG.warn("Slow chunk stage: {} took {} ms ({} ms of it working on the CPU){}. {}", stage.label, nanos / 1_000_000L,
                    cpuNanos < 0 ? "?" : String.valueOf(cpuNanos / 1_000_000L),
                    pos == null ? "" : " at chunk " + pos.x() + ", " + pos.z() + " (block " + pos.getMinBlockX() + ", " + pos.getMinBlockZ() + ")",
                    waited ? "Most of it was waiting, not working: usually for a terrain tile (see the Inference summary) or the GPU gate."
                            : hint(stage));
        }
        ensureStarted();
    }

    private static String hint(Stage stage) {
        return switch (stage) {
            case NOISE -> "Likely cause: the chunk waited for a terrain tile (see the Inference summary for chunk-worker waits) or for the GPU gate.";
            case MATERIALS -> "Likely cause: CPU contention (too many worldgen threads for the cores) or GC pauses; see the memory part of the Worldgen summary.";
            case FEATURES -> "Likely cause: big structures or features (Overboost, Vast Structures) in this chunk, or GC pauses.";
            case BIOMES -> "Likely cause: the chunk waited for a terrain tile to finish.";
            default -> "Likely cause: CPU contention or GC pauses.";
        };
    }

    /** One Abyssal Vault roll that passed the rate check, and whether a vault was built. */
    public static void vault(com.github.xandergos.terraindiffusionmc.overboost.vault.VaultBuilder.Result built, int blockX, int blockZ) {
        vaultTries.incrementAndGet();
        if (built != null) {
            vaultBuilt.incrementAndGet();
            long n = totalVaults.incrementAndGet();
            if (TerrainDiffusionConfig.telemetryLogStructures()) {
                LOG.info("Abyssal Vault #{} built at x={} y={} z={}: {}", n, built.centerX(), built.floorY(), built.centerZ(), built.describe());
            }
        }
    }

    // ------------------------------------------------------------------ summary thread

    private static void ensureStarted() {
        if (thread != null || !InferenceTelemetry.enabled()) return;
        synchronized (WorldgenTelemetry.class) {
            if (thread != null) return;
            resetBaselines();
            listenForGcPauses();
            Thread t = new Thread(WorldgenTelemetry::loop, "TTD-Telemetry");
            t.setDaemon(true);
            t.setPriority(Thread.MIN_PRIORITY);
            thread = t;
            t.start();
        }
    }

    private static void loop() {
        while (true) {
            try {
                Thread.sleep(TerrainDiffusionConfig.telemetrySummarySeconds() * 1000L);
            } catch (InterruptedException e) {
                return;
            }
            try {
                summarize();
            } catch (Throwable t) {
                LOG.debug("Worldgen summary failed", t);
            }
        }
    }

    private static synchronized void summarize() {
        long now = System.nanoTime();
        double span = (now - intervalStart) / 1e9;
        long chunks = Stage.NOISE.count.get() + Stage.TURBINE_V2.count.get();
        long decorated = Stage.FEATURES.count.get();
        if (chunks == 0 && decorated == 0 && Stage.BIOMES.count.get() == 0) {
            resetBaselines();
            return;
        }
        StringBuilder sb = new StringBuilder("Worldgen summary (last ").append(Math.round(span)).append(" s): ");
        sb.append(chunks).append(" chunks terrain-filled (").append(fmt(chunks / span)).append("/s), ")
                .append(decorated).append(" decorated (").append(fmt(decorated / span)).append("/s) | per chunk ms, avg wall (avg CPU) max wall:");
        for (Stage s : STAGES) {
            long c = s.count.getAndSet(0);
            long n = s.nanos.getAndSet(0);
            long cpu = s.cpuNanos.getAndSet(0);
            long m = s.max.getThenReset();
            if (c == 0) continue;
            sb.append(' ').append(s.label).append(' ').append(fmt(n / 1e6 / c));
            if (cpu > 0) sb.append(" (").append(fmt(cpu / 1e6 / c)).append(')');
            sb.append(' ').append(m / 1_000_000L).append(';');
        }
        slowWarnings.set(0);

        // Turbine
        long[] t = Turbine.counters();
        long gb = t[1] - turbineStart[1], gp = t[0] - turbineStart[0], gn = t[2] - turbineStart[2];
        long jp = t[3] - turbineStart[3], jn = t[4] - turbineStart[4];
        turbineStart = t;
        sb.append(" | Turbine ").append(Turbine.status()).append(": ");
        if (gb > 0) {
            sb.append(gb).append(" GPU batches, ").append(gp).append(" points, ").append(fmt(gn / 1e6 / gb)).append(" ms/batch");
        } else {
            sb.append("0 GPU batches");
        }
        if (jp > 0) sb.append(", Java ").append(jp).append(" points in ").append(Math.round(jn / 1e6)).append(" ms CPU");
        long[] v2 = com.github.xandergos.terraindiffusionmc.underlands.TurbineV2.counters();
        if (com.github.xandergos.terraindiffusionmc.underlands.TurbineV2.enabled()) {
            long c = v2[0] - v2Start[0], fb = v2[1] - v2Start[1], g = v2[2] - v2Start[2];
            long un = v2[3] - v2Start[3], mx = v2[4] - v2Start[4], sk = v2[5] - v2Start[5];
            sb.append(" | Turbine v2 ").append(com.github.xandergos.terraindiffusionmc.underlands.TurbineV2.status()).append(": ")
                    .append(c).append(" chunks written directly (").append(g).append(" via GPU), ")
                    .append(fb).append(" used vanilla fill (structures/blending); sections: ")
                    .append(un).append(" uniform, ").append(mx).append(" mixed, ").append(sk).append(" untouched air");
        }
        v2Start = v2;
        long[] v3 = com.github.xandergos.terraindiffusionmc.underlands.TurbineV3Materials.counters();
        if (com.github.xandergos.terraindiffusionmc.underlands.TurbineV3Materials.enabled()) {
            sb.append(" | Turbine v3 materials: ").append(v3[0] - v3Start[0]).append(" chunks fused, sections ")
                    .append(v3[1] - v3Start[1]).append(" repacked, ").append(v3[2] - v3Start[2]).append(" unchanged");
            if (v3[3] > v3Start[3]) sb.append(", ").append(v3[3] - v3Start[3]).append(" writes above the array");
            if (v3[4] > v3Start[4]) sb.append(", verify ").append(v3[4] - v3Start[4]).append(" chunks checked, ")
                    .append(v3[5] - v3Start[5]).append(" differ");
        }
        v3Start = v3;
        String gate = VramBudgetManager.intervalLine();
        if (gate != null) sb.append(" | GPU gate ").append(gate);

        // Vaults
        long vt = vaultTries.getAndSet(0), vb = vaultBuilt.getAndSet(0);
        if (vt > 0) sb.append(" | vaults ").append(vb).append(" built of ").append(vt).append(" tries (rate x")
                .append(fmt(TerrainDiffusionConfig.abyssalVaultRate())).append(')');

        // Memory
        Memory mem = memory(span);
        sb.append(" | ").append(mem.line);
        LOG.info(sb.toString());

        if (mem.afterGcFraction > 0.85) {
            LOG.warn("Heap is nearly full even right after garbage collection ({} of {} MB). The game will stutter and may crash. "
                            + "Likely cause: too many chunks held in memory at once (Chunky, C2ME, Distant Horizons/Voxy LOD threads, a high view distance). "
                            + "Fix: give Minecraft more memory (-Xmx), lower Chunky's speed or DH/C2ME thread counts, or lower the view distance.",
                    mem.afterGcMb, mem.maxMb);
        }
        if (mem.gcShare > 0.15) {
            LOG.warn("Garbage collection took {}% of the last {} s. Likely cause: the heap is too small for the chunk load, or a very high "
                    + "allocation rate ({} MB/s). Fix: more memory (-Xmx) or fewer worldgen threads.", Math.round(mem.gcShare * 100), Math.round(span), Math.round(mem.allocMbPerSec));
        }
        if (jp > 0 && gb == 0 && !Turbine.status().startsWith("java")) {
            LOG.warn("Turbine evaluated {} cave points on the CPU although a GPU session is open: requests were below "
                    + "twinscroll.turbine.gpu_min_points ({}).", jp, TerrainDiffusionConfig.turbineGpuMinPoints());
        }
        resetBaselines();
    }

    private record Memory(String line, double afterGcFraction, long afterGcMb, long maxMb, double gcShare, double allocMbPerSec) {
    }

    private static Memory memory(double span) {
        Runtime rt = Runtime.getRuntime();
        long used = (rt.totalMemory() - rt.freeMemory()) >> 20;
        long max = rt.maxMemory() >> 20;
        long afterGc = -1;
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            if (pool.getType() != MemoryType.HEAP) continue;
            MemoryUsage u = pool.getCollectionUsage();
            if (u == null) continue;
            String n = pool.getName().toLowerCase(Locale.ROOT);
            if (n.contains("old") || n.contains("tenured") || n.contains("zgc") || n.contains("shenandoah")) {
                afterGc = Math.max(afterGc, 0) + (u.getUsed() >> 20);
            }
        }
        long gcCount = 0, gcMillis = 0;
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            gcCount += Math.max(0, gc.getCollectionCount());
            gcMillis += Math.max(0, gc.getCollectionTime());
        }
        long dCount = gcCount - gcCountStart;
        double gcShare = span > 0 ? (gcMillis - gcNanosStart) / 1000.0 / span : 0;
        long alloc = allocatedBytes();
        double allocRate = alloc >= 0 && allocStart >= 0 && span > 0 ? (alloc - allocStart) / 1048576.0 / span : -1;
        long direct = 0;
        for (BufferPoolMXBean b : ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class)) {
            if ("direct".equals(b.getName())) direct = b.getMemoryUsed() >> 20;
        }
        StringBuilder sb = new StringBuilder("heap ").append(used).append('/').append(max).append(" MB");
        if (afterGc >= 0) sb.append(" (").append(afterGc).append(" MB live after last full GC)");
        sb.append(", GC ").append(dCount).append("x, ").append(Math.round(gcShare * 100)).append("% of time");
        if (allocRate >= 0) sb.append(", allocating ").append(Math.round(allocRate)).append(" MB/s");
        sb.append(", direct buffers ").append(direct).append(" MB");
        sb.append(", threads ").append(Thread.activeCount());
        return new Memory(sb.toString(), afterGc >= 0 && max > 0 ? (double) afterGc / max : 0, afterGc, max, gcShare, allocRate);
    }

    private static long allocatedBytes() {
        try {
            if (ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean t) return t.getTotalThreadAllocatedBytes();
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private static void resetBaselines() {
        intervalStart = System.nanoTime();
        long c = 0, ms = 0;
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            c += Math.max(0, gc.getCollectionCount());
            ms += Math.max(0, gc.getCollectionTime());
        }
        gcCountStart = c;
        gcNanosStart = ms;
        allocStart = allocatedBytes();
        turbineStart = Turbine.counters();
        v2Start = com.github.xandergos.terraindiffusionmc.underlands.TurbineV2.counters();
        for (Stage s : STAGES) {
            s.count.set(0);
            s.nanos.set(0);
            s.cpuNanos.set(0);
            s.max.reset();
        }
    }

    /** Logs every stop-the-world pause longer than {@code telemetry.gc_pause_warn_ms}, with the heap before and after. */
    private static void listenForGcPauses() {
        if (gcListening) return;
        gcListening = true;
        try {
            List<GarbageCollectorMXBean> gcs = ManagementFactory.getGarbageCollectorMXBeans();
            for (GarbageCollectorMXBean gc : gcs) {
                if (!(gc instanceof NotificationEmitter emitter)) continue;
                emitter.addNotificationListener((n, handback) -> {
                    if (!"com.sun.management.gc.notification".equals(n.getType())) return;
                    try {
                        com.sun.management.GarbageCollectionNotificationInfo info =
                                com.sun.management.GarbageCollectionNotificationInfo.from((CompositeData) n.getUserData());
                        long d = info.getGcInfo().getDuration();
                        long warnMs = TerrainDiffusionConfig.telemetryGcPauseWarnMs();
                        // Concurrent cycles (ZGC/Shenandoah "Cycles", G1 "Concurrent") do not stop the game.
                        String name = info.getGcName();
                        if (warnMs <= 0 || d < warnMs || name.contains("Cycles") || name.contains("Concurrent")) return;
                        long before = 0, after = 0;
                        for (MemoryUsage u : info.getGcInfo().getMemoryUsageBeforeGc().values()) before += u.getUsed();
                        for (MemoryUsage u : info.getGcInfo().getMemoryUsageAfterGc().values()) after += u.getUsed();
                        LOG.warn("Long GC pause: {} ({}) took {} ms, heap {} -> {} MB of {} MB. {}", name, info.getGcCause(), d,
                                before >> 20, after >> 20, Runtime.getRuntime().maxMemory() >> 20,
                                after > Runtime.getRuntime().maxMemory() * 0.8
                                        ? "The heap is still nearly full afterwards: too much is kept in memory (see the Worldgen summary)."
                                        : "Memory was freed, so this was allocation pressure: lots of short-lived data from chunk generation.");
                    } catch (Throwable ignored) {
                    }
                }, null, null);
            }
        } catch (Throwable t) {
            LOG.debug("GC pause listener unavailable", t);
        }
    }

    private static String fmt(double v) {
        return v >= 100 ? String.valueOf(Math.round(v)) : String.format(Locale.ROOT, "%.1f", v);
    }
}
