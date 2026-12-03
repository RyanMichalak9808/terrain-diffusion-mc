package com.github.xandergos.terraindiffusionmc.telemetry;

import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAccumulator;

/**
 * Lightweight timing for the terrain model pipeline, so {@code latest.log} shows whether chunk
 * generation waits on GPU compute, on model swaps, on the single inference queue, or on CPU work.
 *
 * <p>Model calls are timed around {@code OnnxModel.runModel} from {@code WorldPipeline} (the ONNX
 * loader itself is untouched). With {@code inference.offload_models=true} only one model sits on the
 * GPU at a time and switching models rebuilds its GPU session, so calls that follow a different model
 * are counted separately as "switch" calls: if they dominate, turning offload off is the fix.</p>
 *
 * <p>All counters are atomics; the summary is printed by whichever thread notices the interval has
 * passed, at most once per interval and only when tiles were requested in it.</p>
 */
public final class InferenceTelemetry {
    private static final Logger LOG = LoggerFactory.getLogger("TTD-Telemetry");

    public static final int COARSE = 0, BASE = 1, DECODER = 2;
    private static final String[] MODEL_NAMES = {"coarse", "base", "decoder"};

    // Cumulative model time (never reset; tiles take deltas).
    private static final AtomicLong[] MODEL_NANOS = {new AtomicLong(), new AtomicLong(), new AtomicLong()};
    private static final AtomicLong[] MODEL_CALLS = {new AtomicLong(), new AtomicLong(), new AtomicLong()};
    private static volatile int lastModel = -1;

    // Interval counters (reset at each summary).
    private static final AtomicLong requests = new AtomicLong();
    private static final AtomicLong cacheHits = new AtomicLong();
    private static final AtomicLong rebuilt = new AtomicLong();      // tile built with 0 new windows
    private static final AtomicLong fresh = new AtomicLong();        // tile that ran diffusion windows
    private static final AtomicLong windows = new AtomicLong();
    private static final AtomicLong tileNanos = new AtomicLong();
    private static final LongAccumulator tileMaxNanos = new LongAccumulator(Math::max, 0);
    private static final AtomicLong gpuNanos = new AtomicLong();
    private static final AtomicLong switchCalls = new AtomicLong();
    private static final AtomicLong switchNanos = new AtomicLong();
    private static final AtomicLong queueNanos = new AtomicLong();
    private static final AtomicLong queued = new AtomicLong();
    private static final AtomicLong chunkWaits = new AtomicLong();
    private static final AtomicLong chunkWaitNanos = new AtomicLong();
    private static final LongAccumulator chunkWaitMax = new LongAccumulator(Math::max, 0);
    private static final AtomicLong bgWaits = new AtomicLong();
    private static final AtomicLong bgWaitNanos = new AtomicLong();
    private static final long[] intervalModelNanosStart = new long[3];
    private static final long[] intervalModelCallsStart = new long[3];

    private static final AtomicLong lastSummaryNanos = new AtomicLong(System.nanoTime());
    private static final AtomicLong tilesSinceSummary = new AtomicLong();
    private static final AtomicLong totalTiles = new AtomicLong();

    private InferenceTelemetry() {
    }

    public static boolean enabled() {
        return TerrainDiffusionConfig.telemetryEnabled();
    }

    // ------------------------------------------------------------------ model calls

    public static long start() {
        return System.nanoTime();
    }

    /** Records one model call that started at {@code t0}. */
    public static void modelCall(int model, long t0) {
        long dt = System.nanoTime() - t0;
        MODEL_NANOS[model].addAndGet(dt);
        MODEL_CALLS[model].incrementAndGet();
        int prev = lastModel;
        lastModel = model;
        if (prev != -1 && prev != model && TerrainDiffusionConfig.offloadModels()
                && !"CPU".equalsIgnoreCase(com.github.xandergos.terraindiffusionmc.pipeline.OnnxModel.getResolvedInferenceProvider())) {
            switchCalls.incrementAndGet();
            switchNanos.addAndGet(dt);
        }
    }

    /** Snapshot of cumulative per-model time, for one tile's delta. */
    public static long[] modelNanos() {
        return new long[]{MODEL_NANOS[0].get(), MODEL_NANOS[1].get(), MODEL_NANOS[2].get()};
    }

    // ------------------------------------------------------------------ tiles

    public static void cacheHit() {
        requests.incrementAndGet();
        cacheHits.incrementAndGet();
    }

    /** A tile request that missed the region cache (it may still join one already pending). */
    public static void cacheMiss() {
        requests.incrementAndGet();
    }

    /**
     * Records a finished tile and returns the suffix for its log line, e.g.
     * {@code " in 1840 ms: GPU 1500 ms (base 1400, decoder 80, coarse 20), 120 ms queued"}.
     */
    public static String tileDone(long newWindows, long queuedNanos, long buildNanos, long[] modelBefore) {
        long[] after = modelNanos();
        long c = after[COARSE] - modelBefore[COARSE];
        long b = after[BASE] - modelBefore[BASE];
        long d = after[DECODER] - modelBefore[DECODER];
        long gpu = c + b + d;
        tileNanos.addAndGet(buildNanos);
        tileMaxNanos.accumulate(buildNanos);
        queueNanos.addAndGet(queuedNanos);
        queued.incrementAndGet();
        gpuNanos.addAndGet(gpu);
        if (newWindows > 0) {
            fresh.incrementAndGet();
            windows.addAndGet(newWindows);
        } else {
            rebuilt.incrementAndGet();
        }
        tilesSinceSummary.incrementAndGet();
        totalTiles.incrementAndGet();
        StringBuilder sb = new StringBuilder(" in ").append(ms(buildNanos)).append(" ms");
        if (gpu > 0) {
            sb.append(": model ").append(ms(gpu)).append(" ms (");
            boolean first = true;
            long[] parts = {b, d, c};
            String[] names = {"base", "decoder", "coarse"};
            for (int i = 0; i < 3; i++) {
                if (parts[i] <= 0) continue;
                if (!first) sb.append(", ");
                sb.append(names[i]).append(' ').append(ms(parts[i]));
                first = false;
            }
            sb.append("), CPU ").append(ms(Math.max(0, buildNanos - gpu))).append(" ms");
        }
        if (queuedNanos >= 1_000_000L) sb.append(", ").append(ms(queuedNanos)).append(" ms queued");
        return sb.toString();
    }

    /** How long a caller blocked on a tile that was not cached (its own or one already pending). */
    public static void callerWaited(boolean background, long nanos) {
        if (background) {
            bgWaits.incrementAndGet();
            bgWaitNanos.addAndGet(nanos);
        } else {
            chunkWaits.incrementAndGet();
            chunkWaitNanos.addAndGet(nanos);
            chunkWaitMax.accumulate(nanos);
        }
    }

    // ------------------------------------------------------------------ summary

    /**
     * Prints the periodic summary when the interval passed, or after {@code telemetry.summary_tiles}
     * tiles. {@code queueDepth} &lt; 0 means unknown.
     */
    public static void maybeSummarize(int queueDepth) {
        if (!enabled()) return;
        long now = System.nanoTime();
        long last = lastSummaryNanos.get();
        long intervalNanos = TerrainDiffusionConfig.telemetrySummarySeconds() * 1_000_000_000L;
        boolean byTime = now - last >= intervalNanos;
        boolean byCount = tilesSinceSummary.get() >= TerrainDiffusionConfig.telemetrySummaryTiles();
        if (!byTime && !byCount) return;
        if (requests.get() == 0) {
            lastSummaryNanos.set(now);
            return;
        }
        if (!lastSummaryNanos.compareAndSet(last, now)) return;
        tilesSinceSummary.set(0);
        LOG.info(summary(now - last, queueDepth));
        GpuMonitor.requestRefresh();
    }

    /** Current interval as text (also used by /td-status-style commands); resets the interval. */
    private static synchronized String summary(long spanNanos, int queueDepth) {
        long req = requests.getAndSet(0);
        long hits = cacheHits.getAndSet(0);
        long reb = rebuilt.getAndSet(0);
        long fr = fresh.getAndSet(0);
        long win = windows.getAndSet(0);
        long tNanos = tileNanos.getAndSet(0);
        long tMax = tileMaxNanos.getThenReset();
        long gNanos = gpuNanos.getAndSet(0);
        long sw = switchCalls.getAndSet(0);
        long swNanos = switchNanos.getAndSet(0);
        long qNanos = queueNanos.getAndSet(0);
        long q = queued.getAndSet(0);
        long cw = chunkWaits.getAndSet(0);
        long cwNanos = chunkWaitNanos.getAndSet(0);
        long cwMax = chunkWaitMax.getThenReset();
        long bw = bgWaits.getAndSet(0);
        long bwNanos = bgWaitNanos.getAndSet(0);
        long tiles = reb + fr;

        StringBuilder sb = new StringBuilder("Inference summary (last ").append(Math.round(spanNanos / 1e9)).append(" s): ");
        sb.append(hits).append(" lookups served from the region cache, ").append(req - hits).append(" misses -> ")
                .append(tiles).append(" tiles built: ");
        sb.append(reb).append(" from already computed windows (").append(pct(reb, tiles)).append("), ")
                .append(fr).append(" with fresh inference (").append(win).append(" windows");
        if (win > 0) sb.append(", ").append(String.format("%.1f", gNanos / 1e6 / win)).append(" ms model time per window");
        sb.append(")");
        if (tiles > 0) {
            sb.append(" | tile build avg ").append(ms(tNanos / tiles)).append(" ms, max ").append(ms(tMax)).append(" ms");
            sb.append(", model time ").append(ms(gNanos)).append(" ms of ").append(ms(tNanos)).append(" ms (").append(pct(gNanos, tNanos)).append(")");
        }
        if (sw > 0) {
            sb.append(" | ").append(sw).append(" model switches (offload_models=true) took ").append(ms(swNanos)).append(" ms");
        }
        sb.append(" | per model:");
        synchronized (intervalModelNanosStart) {
            for (int i = 0; i < 3; i++) {
                long n = MODEL_NANOS[i].get(), c = MODEL_CALLS[i].get();
                long dn = n - intervalModelNanosStart[i], dc = c - intervalModelCallsStart[i];
                intervalModelNanosStart[i] = n;
                intervalModelCallsStart[i] = c;
                sb.append(' ').append(MODEL_NAMES[i]).append(' ').append(dc).append("x");
                if (dc > 0) sb.append('/').append(ms(dn / dc)).append("ms");
            }
        }
        if (q > 0) sb.append(" | inference queue wait avg ").append(ms(qNanos / q)).append(" ms");
        if (queueDepth >= 0) sb.append(", ").append(queueDepth).append(" queued now");
        if (cw > 0) {
            sb.append(" | chunk-worker wait on uncached tiles: ").append(cw).append("x, avg ").append(ms(cwNanos / cw))
                    .append(" ms, max ").append(ms(cwMax)).append(" ms");
        }
        if (bw > 0) sb.append(" | background (LOD) wait avg ").append(ms(bwNanos / bw)).append(" ms over ").append(bw);
        if (com.github.xandergos.terraindiffusionmc.underlands.Turbine.seed() != null) {
            sb.append(" | Turbine v3 cave field since start: ").append(com.github.xandergos.terraindiffusionmc.underlands.Turbine.stats());
        }
        if (com.github.xandergos.terraindiffusionmc.underlands.TurbineV3.enabled()) {
            long[] v3 = com.github.xandergos.terraindiffusionmc.underlands.TurbineV3.counters();
            long[] mat = com.github.xandergos.terraindiffusionmc.underlands.TurbineV3Materials.counters();
            sb.append(" | Turbine v3 since start: ").append(v3[0]).append(" chunks written (").append(v3[2]).append(" via GPU, ")
                    .append(mat[0]).append(" with fused materials), ").append(v3[1]).append(" vanilla fill");
        }
        String gpu = GpuMonitor.latestLine();
        if (gpu != null) sb.append(" | GPU ").append(gpu);
        sb.append(" | heap ").append(heapLine());
        return sb.toString();
    }

    static String heapLine() {
        Runtime rt = Runtime.getRuntime();
        long used = (rt.totalMemory() - rt.freeMemory()) >> 20;
        return used + "/" + (rt.maxMemory() >> 20) + " MB";
    }

    private static long ms(long nanos) {
        return Math.round(nanos / 1e6);
    }

    private static String pct(long part, long whole) {
        return whole <= 0 ? "-" : String.format("%.0f%%", 100.0 * part / whole);
    }

    public static long totalTiles() {
        return totalTiles.get();
    }
}
