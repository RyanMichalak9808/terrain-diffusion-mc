package com.github.xandergos.terraindiffusionmc.pipeline;

import com.github.xandergos.terraindiffusionmc.infinitetensor.FloatTensor;
import com.github.xandergos.terraindiffusionmc.world.WorldScaleManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
import java.util.Comparator;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.PriorityBlockingQueue;
import com.github.xandergos.terraindiffusionmc.telemetry.InferenceTelemetry;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Provides terrain heightmap and biome data from the local WorldPipeline.
 *
 * <p>When scale=1 the pipeline is sampled at native model resolution directly.
 * When scale>1 the pipeline is sampled at native resolution and the result is
 * bilinearly upsampled, giving 1 block = nativeResolution/scale.
 */
public final class LocalTerrainProvider {
    private static final Logger LOG = LoggerFactory.getLogger(LocalTerrainProvider.class);

    private static final float NATIVE_RESOLUTION = WorldPipelineModelConfig.nativeResolution();

    private static final FastNoiseLite ELEV_NOISE_COARSE = makeFnl(99999, 1f/24f, 3, 2f, 0.5f);
    private static final FastNoiseLite ELEV_NOISE_FINE   = makeFnl(88888, 1f/6f,  2, 2f, 0.6f);

    private static FastNoiseLite makeFnl(int seed, float freq, int oct, float lac, float gain) {
        FastNoiseLite fnl = new FastNoiseLite(seed);
        fnl.SetNoiseType(FastNoiseLite.NoiseType.Perlin);
        fnl.SetFrequency(freq);
        fnl.SetFractalType(FastNoiseLite.FractalType.FBm);
        fnl.SetFractalOctaves(oct);
        fnl.SetFractalLacunarity(lac);
        fnl.SetFractalGain(gain);
        return fnl;
    }

    public static final class HeightmapData {
        public final short[][] heightmap;
        public final short[][] biomeIds;
        public final int width;
        public final int height;

        public HeightmapData(short[][] heightmap, short[][] biomeIds, int width, int height) {
            this.heightmap = heightmap;
            this.biomeIds  = biomeIds;
            this.width     = width;
            this.height    = height;
        }
    }

    private static record CacheKey(int i1, int j1, int i2, int j2) {}
    private static record CacheEntry(HeightmapData data, AtomicLong lastAccessed) {}

    private static final int MAX_CACHE_SIZE = 64;
    private static final int MAX_CACHE_SIZE_HEADROOM = 8;
    private static final Map<CacheKey, CacheEntry> CACHE = new ConcurrentHashMap<>();
    private static final AtomicLong CACHE_CLOCK = new AtomicLong();
    private static final Map<CacheKey, Future<HeightmapData>> PENDING = new ConcurrentHashMap<>();
    /**
     * Single thread for pipeline.get() so MemoryTileStore is not accessed concurrently. Its queue is
     * ordered by priority, then arrival: tiles for real chunks, searches and the explorer always run
     * before background work such as Distant Horizons LODs (see {@link #lowPriority}).
     */
    private static final ThreadPoolExecutor INFERENCE_EXECUTOR = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            new PriorityBlockingQueue<>(), r -> {
        Thread t = new Thread(r, "terrain-diffusion-inference");
        t.setDaemon(true);
        return t;
    });
    private static final AtomicLong INFERENCE_SEQUENCE = new AtomicLong();
    private static final ThreadLocal<int[]> LOW_PRIORITY_DEPTH = ThreadLocal.withInitial(() -> new int[1]);
    /** Pending tiles that were queued at low priority, so a real chunk asking for one can promote it. */
    private static final Map<CacheKey, Boolean> PENDING_LOW = new ConcurrentHashMap<>();

    /** Queue entry: higher priority first, then first come first served. */
    private record InferenceJob(Runnable task, int priority, long sequence) implements Runnable, Comparable<InferenceJob> {
        @Override
        public void run() {
            task.run();
        }

        @Override
        public int compareTo(InferenceJob o) {
            return priority != o.priority ? Integer.compare(o.priority, priority) : Long.compare(sequence, o.sequence);
        }
    }

    private static final int PRIORITY_NORMAL = 1;
    private static final int PRIORITY_LOW = 0;

    private static void enqueue(Runnable task, int priority) {
        INFERENCE_EXECUTOR.execute(new InferenceJob(task, priority, INFERENCE_SEQUENCE.incrementAndGet()));
    }

    /**
     * Runs {@code work} on the calling thread with any terrain tiles it needs queued behind every
     * normal request, so background work (Distant Horizons LODs) never delays chunk generation.
     */
    public static <T> T lowPriority(java.util.function.Supplier<T> work) {
        int[] depth = LOW_PRIORITY_DEPTH.get();
        depth[0]++;
        try {
            return work.get();
        } finally {
            depth[0]--;
        }
    }

    private static boolean isLowPriority() {
        return LOW_PRIORITY_DEPTH.get()[0] > 0;
    }

    private static volatile LocalTerrainProvider INSTANCE;
    private static long instanceSeed;

    private final WorldPipeline pipeline;

    private static final Object INIT_LOCK = new Object();

    private LocalTerrainProvider(long seed, PipelineModels models) {
        this.pipeline = new WorldPipeline(seed, models);
    }

    /**
     * Signalled by the first {@link #init}. Worldgen threads can ask for terrain while the world is
     * still being constructed (vanilla computes stronghold ring positions asynchronously, which
     * samples biomes), before the server thread has passed the world seed in. They wait here
     * instead of building a provider for seed 0: when that race was lost the whole session
     * generated seed-0 terrain, so chunks from different sessions of one world did not match.
     */
    private static final java.util.concurrent.CountDownLatch SEED_READY = new java.util.concurrent.CountDownLatch(1);
    private static final long SEED_WAIT_SECONDS = 120;

    /** Seed is 64-bit world seed. Creates provider once; later worlds only update seed and clear caches (lightweight). */
    public static void init(long seed) {
        PipelineModels.awaitLoad();
        PipelineModels models = PipelineModels.getInstance();
        if (models == null) throw new IllegalStateException("PipelineModels failed to load");
        synchronized (INIT_LOCK) {
            LOG.info("Terrain pipeline seed {} (provider {})", seed, INSTANCE == null ? "new" : "seed " + instanceSeed);
            if (INSTANCE == null) {
                INSTANCE = new LocalTerrainProvider(seed, models);
                instanceSeed = seed;
            } else if (instanceSeed != seed) {
                INSTANCE.pipeline.setSeed(seed);
                instanceSeed = seed;
                CACHE.clear();
                PENDING.clear();
                PENDING_LOW.clear();
                synchronized (APPROXIMATE_CACHE) {
                    APPROXIMATE_CACHE.clear();
                }
            }
        }
        SEED_READY.countDown();
    }

    public static LocalTerrainProvider getInstance() {
        if (INSTANCE != null) return INSTANCE;

        try {
            if (SEED_READY.await(SEED_WAIT_SECONDS, java.util.concurrent.TimeUnit.SECONDS) && INSTANCE != null) {
                return INSTANCE;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        synchronized(INIT_LOCK) {
            if (INSTANCE != null) return INSTANCE;
            PipelineModels.awaitLoad();
            PipelineModels models = PipelineModels.getInstance();
            if (models == null) throw new IllegalStateException("PipelineModels failed to load");
            LOG.warn("No world seed after {} s; terrain uses seed 0 until a world loads", SEED_WAIT_SECONDS);
            INSTANCE = new LocalTerrainProvider(0L, models);
            instanceSeed = 0L;
        }

        return INSTANCE;
    }

    public static void clearCache() {
        CACHE.clear();
        PENDING.clear();
        PENDING_LOW.clear();
        synchronized (APPROXIMATE_CACHE) {
            APPROXIMATE_CACHE.clear();
        }
    }

    // =========================================================================
    // Far lookups: structure and biome searches over terrain nobody has generated.
    // Ported from Terrain Diffusion Plus by Derek Vawdrey
    // (https://github.com/derekvawdrey/terrain-diffusion-plus, MIT).
    // =========================================================================

    /**
     * Depth of far-lookup scopes open on the current thread, plus when the outermost opened.
     * A structure search ({@code /locate}, a cartographer's explorer map, an eye of ender, the
     * stronghold ring placement) probes hundreds of chunks that may be thousands of blocks from
     * anything loaded. Answering each with a real tile build is seconds of GPU work per tile on
     * the server thread, which is the freeze players see. Inside a scope those probes are answered
     * from the coarse map instead (see {@link #approximateHeightmap}).
     */
    private static final ThreadLocal<int[]> FAR_LOOKUP_DEPTH = ThreadLocal.withInitial(() -> new int[1]);
    private static final ThreadLocal<long[]> FAR_LOOKUP_OPENED = ThreadLocal.withInitial(() -> new long[1]);
    /** A scope left open by an exception in the search stops answering approximately after this. */
    private static final long FAR_LOOKUP_STALE_NANOS = java.util.concurrent.TimeUnit.SECONDS.toNanos(120);

    /**
     * Opens a far-lookup scope on the current thread: until the matching {@link #endFarLookup},
     * terrain that is not already in memory is approximated from the coarse map rather than
     * generated. Only searches may open one; chunk generation must never run inside it.
     */
    public static void beginFarLookup() {
        int[] depth = FAR_LOOKUP_DEPTH.get();
        if (depth[0] <= 0) {
            depth[0] = 0;
            FAR_LOOKUP_OPENED.get()[0] = System.nanoTime();
        }
        depth[0]++;
    }

    /** Closes the scope opened by {@link #beginFarLookup}. */
    public static void endFarLookup() {
        int[] depth = FAR_LOOKUP_DEPTH.get();
        depth[0] = Math.max(0, depth[0] - 1);
    }

    /** Whether the current thread is inside a live far-lookup scope. */
    public static boolean inFarLookup() {
        int[] depth = FAR_LOOKUP_DEPTH.get();
        if (depth[0] <= 0) return false;
        if (System.nanoTime() - FAR_LOOKUP_OPENED.get()[0] > FAR_LOOKUP_STALE_NANOS) {
            depth[0] = 0;
            return false;
        }
        return true;
    }

    /** Native pixels per coarse map cell (same conversion WorldPipeline#computeClimate uses). */
    private static final int COARSE_CELL_NATIVE_PX = 32 * WorldPipelineModelConfig.latentCompression();
    /** Approximate regions kept for the duration of a search; ~260 KB each at the default 256 tile. */
    private static final int APPROXIMATE_CACHE_ENTRIES = 96;
    private record ApproximateKey(int i1, int j1, int i2, int j2, int scale, long seed, float biomeFactor) {}
    private static final Map<ApproximateKey, HeightmapData> APPROXIMATE_CACHE = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<ApproximateKey, HeightmapData> eldest) {
            return size() > APPROXIMATE_CACHE_ENTRIES;
        }
    };

    /**
     * The region's surface and biomes as the coarse map sees them: elevation interpolated between
     * coarse cells, one biome per cell from the climate the coarse map holds. No rivers, no carving,
     * no sub-cell relief. Good enough to decide whether a structure could sit at a chunk, and cheap:
     * a coarse window is usually already computed. Null only when the pipeline is unavailable.
     */
    private HeightmapData approximateHeightmap(int i1, int j1, int i2, int j2) {
        int scale = Math.max(1, WorldScaleManager.getCurrentScale());
        ApproximateKey key = new ApproximateKey(i1, j1, i2, j2, scale, instanceSeed,
                com.github.xandergos.terraindiffusionmc.world.BiomeCompression.effectiveFactor());
        synchronized (APPROXIMATE_CACHE) {
            HeightmapData cached = APPROXIMATE_CACHE.get(key);
            if (cached != null) return cached;
        }
        int cellBlocks = COARSE_CELL_NATIVE_PX * scale;
        // One cell of margin on every side so the interpolation never reads past the slice.
        int ci0 = Math.floorDiv(i1, cellBlocks) - 1;
        int cj0 = Math.floorDiv(j1, cellBlocks) - 1;
        int ci1 = Math.floorDiv(i2 - 1, cellBlocks) + 2;
        int cj1 = Math.floorDiv(j2 - 1, cellBlocks) + 2;
        int cH = ci1 - ci0, cW = cj1 - cj0, plane = cH * cW;
        FloatTensor slice;
        try {
            slice = submitToInferenceThread(() -> pipeline.getCoarseSlice(ci0, cj0, ci1, cj1));
        } catch (Exception e) {
            LOG.warn("Far lookup could not read the coarse map at ({}, {}): {}", j1, i1, e.toString());
            return null;
        }
        float pixelSizeM = NATIVE_RESOLUTION * COARSE_CELL_NATIVE_PX;
        float[] elevationM = new float[plane];
        short[] cellBiome = new short[plane];
        for (int idx = 0; idx < plane; idx++) {
            float w = slice.data[6 * plane + idx];
            float inv = w > 1e-6f ? 1f / w : 0f;
            float elevRaw = slice.data[idx] * inv;
            // Channel 0 is signed-sqrt elevation, the same encoding the explorer decodes.
            float elev = Math.signum(elevRaw) * elevRaw * elevRaw;
            elevationM[idx] = elev;
            float[] climate = {
                    slice.data[2 * plane + idx] * inv,
                    slice.data[3 * plane + idx] * inv,
                    slice.data[4 * plane + idx] * inv,
                    slice.data[5 * plane + idx] * inv,
            };
            float[] padded = new float[9];
            java.util.Arrays.fill(padded, elev);
            int ci = ci0 + idx / cW, cj = cj0 + idx % cW;
            cellBiome[idx] = BiomeClassifier.classify(new float[]{elev}, climate,
                    ci * cellBlocks + cellBlocks / 2, cj * cellBlocks + cellBlocks / 2,
                    padded, 1, 1, pixelSizeM)[0];
        }
        int H = i2 - i1, W = j2 - j1;
        short[][] heightmap = new short[H][W];
        short[][] biomes = new short[H][W];
        for (int r = 0; r < H; r++) {
            float gz = (i1 + r + 0.5f) / cellBlocks - 0.5f - ci0;
            int rz = (int) Math.floor(gz);
            float tz = gz - rz;
            int cellRow = Math.floorDiv(i1 + r, cellBlocks) - ci0;
            for (int c = 0; c < W; c++) {
                float gx = (j1 + c + 0.5f) / cellBlocks - 0.5f - cj0;
                int rx = (int) Math.floor(gx);
                float tx = gx - rx;
                float e00 = elevationM[rz * cW + rx], e01 = elevationM[rz * cW + rx + 1];
                float e10 = elevationM[(rz + 1) * cW + rx], e11 = elevationM[(rz + 1) * cW + rx + 1];
                float e = (e00 * (1 - tx) + e01 * tx) * (1 - tz) + (e10 * (1 - tx) + e11 * tx) * tz;
                heightmap[r][c] = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, Math.round(e)));
                biomes[r][c] = cellBiome[cellRow * cW + Math.floorDiv(j1 + c, cellBlocks) - cj0];
            }
        }
        HeightmapData data = new HeightmapData(heightmap, biomes, W, H);
        synchronized (APPROXIMATE_CACHE) {
            APPROXIMATE_CACHE.put(key, data);
        }
        return data;
    }

    // =========================================================================
    // Explorer API — all pipeline calls routed through INFERENCE_EXECUTOR
    // =========================================================================

    /** Returns the current world seed used by the pipeline. */
    public static long getSeed() {
        return instanceSeed;
    }

    /**
     * Run elevation and climate inference on the inference thread.
     *
     * @return float[2]: [0] = elev (H*W), [1] = climate (5*H*W, or null)
     */
    public static float[][] getPipelineData(int i1, int j1, int i2, int j2, boolean withClimate) throws Exception {
        return submitToInferenceThread(() -> getInstance().pipeline.get(i1, j1, i2, j2, withClimate));
    }

    /**
     * Fetch a coarse tensor slice on the inference thread.
     * Coordinates are in coarse index units (1 unit = 256 native pixels).
     *
     * @return FloatTensor with shape [7, ci1-ci0, cj1-cj0]
     */
    public static FloatTensor getPipelineCoarse(int ci0, int cj0, int ci1, int cj1) throws Exception {
        return submitToInferenceThread(() -> getInstance().pipeline.getCoarseSlice(ci0, cj0, ci1, cj1));
    }

    /**
     * Coarse climate on a grid of native-pixel positions, with the active biome compression applied
     * (see {@link WorldPipeline#compressedCoarseClimate}). Runs on the inference thread.
     */
    public static float[][] getCompressedCoarseClimate(double i0, double j0, double step, int H, int W,
                                                       float[] localElevM) throws Exception {
        return submitToInferenceThread(() -> getInstance().pipeline.compressedCoarseClimate(i0, j0, step, H, W, localElevM));
    }

    /**
     * Change the world seed used by the pipeline and clear all caches.
     * Note: this also affects terrain generation for new Minecraft chunks.
     */
    public static void changeSeedFromExplorer(long newSeed) throws Exception {
        submitToInferenceThread(() -> {
            LocalTerrainProvider provider = getInstance();
            provider.pipeline.setSeed(newSeed);
            instanceSeed = newSeed;
            CACHE.clear();
            PENDING.clear();
            PENDING_LOW.clear();
            return null;
        });
    }

    /** Change to a random new seed; returns the new seed value. */
    public static long generateRandomSeedFromExplorer() throws Exception {
        long newSeed = new Random().nextLong();
        changeSeedFromExplorer(newSeed);
        return newSeed;
    }

    private static <T> T submitToInferenceThread(Callable<T> task) throws Exception {
        FutureTask<T> future = new FutureTask<>(task);
        enqueue(future, isLowPriority() ? PRIORITY_LOW : PRIORITY_NORMAL);
        return future.get();
    }

    /**
     * Fetch heightmap for a block-coordinate region (i=Z, j=X).
     * Coordinates are in block space; scale from config determines blocks per native pixel.
     * Blocks the calling thread until the tile is ready (one tile can take 10–30+ seconds).
     * If the caller is the server or a chunk worker, the game will stall until this returns.
     */
    public HeightmapData fetchHeightmap(int i1, int j1, int i2, int j2) {
        CacheKey key = new CacheKey(i1, j1, i2, j2);
        CacheEntry cached = CACHE.get(key);
        if (cached != null) {
            cached.lastAccessed.set(CACHE_CLOCK.incrementAndGet());
            if (InferenceTelemetry.enabled()) {
                InferenceTelemetry.cacheHit();
                InferenceTelemetry.maybeSummarize(INFERENCE_EXECUTOR.getQueue().size());
            }
            return cached.data;
        }

        // A structure or biome search over terrain nobody has generated gets the coarse map's
        // answer instead of a full tile build per probed chunk; see beginFarLookup. Never stored
        // in the real region cache.
        if (inFarLookup()) {
            HeightmapData approximate = approximateHeightmap(i1, j1, i2, j2);
            if (approximate != null) return approximate;
        }

        return this.genHeightmap(key, i1, j1, i2, j2);
    }

    private HeightmapData genHeightmap(CacheKey key, int i1, int j1, int i2, int j2) {
        int scale = WorldScaleManager.getCurrentScale();
        boolean telemetry = InferenceTelemetry.enabled();
        if (telemetry) InferenceTelemetry.cacheMiss();
        long requestedAt = System.nanoTime();
        FutureTask<HeightmapData> task = new FutureTask<>(() -> {
            // A tile only Distant Horizons asked for runs as background work at the GPU gate.
            com.github.xandergos.terraindiffusionmc.twinscroll.VramBudgetManager.setBackground(PENDING_LOW.containsKey(key));
            try {
                return genHeightmapNow(key, i1, j1, i2, j2, scale, telemetry, requestedAt);
            } finally {
                com.github.xandergos.terraindiffusionmc.twinscroll.VramBudgetManager.setBackground(false);
            }
        });
        return awaitTile(key, task, i1, j1, i2, j2, telemetry, requestedAt);
    }

    private HeightmapData genHeightmapNow(CacheKey key, int i1, int j1, int i2, int j2, int scale,
                                          boolean telemetry, long requestedAt) throws Exception {
        {
            long startedAt = System.nanoTime();
            long[] modelBefore = InferenceTelemetry.modelNanos();
            long computedWindowCountBefore = pipeline.getTotalComputedWindowCount();
            HeightmapData data = scale <= 1
                    ? handle1x(i1, j1, i2, j2)
                    : handleUpsampled(i1, j1, i2, j2, scale);
            long computedWindowCountAfter = pipeline.getTotalComputedWindowCount();

            long newlyComputedWindowCount = computedWindowCountAfter - computedWindowCountBefore;
            int regionWidth = j2 - j1;
            int regionHeight = i2 - i1;
            String timing = telemetry
                    ? InferenceTelemetry.tileDone(newlyComputedWindowCount, startedAt - requestedAt,
                            System.nanoTime() - startedAt, modelBefore)
                    : "";
            LOG.info(
                    "Terrain Diffusion ({}) finished generating region {}x{} ({} newly computed windows{})",
                    OnnxModel.getResolvedInferenceProvider(), regionWidth, regionHeight, newlyComputedWindowCount, timing);
            if (telemetry) InferenceTelemetry.maybeSummarize(INFERENCE_EXECUTOR.getQueue().size());
            CACHE.put(key, new CacheEntry(data, new AtomicLong(CACHE_CLOCK.incrementAndGet())));
            evictLruTo(MAX_CACHE_SIZE);
            PENDING.remove(key);
            PENDING_LOW.remove(key);
            return data;
        }
    }

    private HeightmapData awaitTile(CacheKey key, FutureTask<HeightmapData> task, int i1, int j1, int i2, int j2,
                                    boolean telemetry, long requestedAt) {
        Future<HeightmapData> existing = PENDING.putIfAbsent(key, task);
        FutureTask<HeightmapData> toRun = (existing == null) ? task : (FutureTask<HeightmapData>) existing;
        boolean low = isLowPriority();
        if (existing == null) {
            int regionWidth = j2 - j1;
            int regionHeight = i2 - i1;
            LOG.info(
                    "Terrain Diffusion ({}) uncached region requested: ({}, {})-({}, {}) size {}x{}{}",
                    OnnxModel.getResolvedInferenceProvider(), j1, i1, j2, i2, regionWidth, regionHeight,
                    low ? " (background)" : "");
            if (low) PENDING_LOW.put(key, Boolean.TRUE);
            enqueue(toRun, low ? PRIORITY_LOW : PRIORITY_NORMAL);
        } else if (!low && PENDING_LOW.remove(key) != null) {
            // A real chunk needs a tile that background work queued: queue it again at normal
            // priority. FutureTask runs once, so whichever copy comes second does nothing.
            enqueue(toRun, PRIORITY_NORMAL);
        }
        try {
            HeightmapData result = toRun.get();
            if (telemetry) InferenceTelemetry.callerWaited(low, System.nanoTime() - requestedAt);
            return result;
        } catch (Exception e) {
            PENDING.remove(key);
            PENDING_LOW.remove(key);
            throw new RuntimeException("Terrain tile failed: " + key, e);
        }
    }

    private static void evictLruTo(int maxSize) {
        int headroomHalf = MAX_CACHE_SIZE_HEADROOM / 2;
        if (CACHE.size() > maxSize + headroomHalf) {
            CACHE.entrySet().stream()
                .sorted(Comparator.comparingLong(e -> e.getValue().lastAccessed.get()))
                .limit(MAX_CACHE_SIZE_HEADROOM)
                .map(Map.Entry::getKey)
                .forEach(CACHE::remove);
        }
    }

    // =========================================================================
    // Scale == 1: block coords == native pixel coords
    // =========================================================================

    private HeightmapData handle1x(int i1, int j1, int i2, int j2) {
        int H = i2 - i1, W = j2 - j1;

        float[] elevPadded = pipeline.get(i1 - 1, j1 - 1, i2 + 1, j2 + 1, false)[0];
        float[][] out = pipeline.get(i1, j1, i2, j2, true);
        float[] elevFlat = out[0];
        float[] climate  = out[1];

        short[] biomeFlat = BiomeClassifier.classify(elevFlat, climate, i1, j1, elevPadded, H, W, NATIVE_RESOLUTION);
        return buildHeightmapData(elevFlat, biomeFlat, H, W);
    }

    // =========================================================================
    // Scale > 1: pipeline at native res → bilinear upsample to block res
    // =========================================================================

    private HeightmapData handleUpsampled(int i1, int j1, int i2, int j2, int scale) {
        int H = i2 - i1, W = j2 - j1;
        float pixelSizeM = NATIVE_RESOLUTION / scale;

        // Convert block coords to native pixel coords
        int i1n = Math.floorDiv(i1, scale);
        int j1n = Math.floorDiv(j1, scale);
        int i2n = -Math.floorDiv(-i2, scale);
        int j2n = -Math.floorDiv(-j2, scale);

        // 2-pixel native padding (1 for bilinear + 1 for slope)
        int i1p = i1n - 2, j1p = j1n - 2;
        int i2p = i2n + 2, j2p = j2n + 2;
        int nH = i2p - i1p, nW = j2p - j1p;

        float[][] out = pipeline.get(i1p, j1p, i2p, j2p, true);
        float[] elevNativeFlat    = out[0];
        float[] climateNativeFlat = out[1];

        // Bilinear upsample elevation: (nH, nW) → (nH*scale, nW*scale)
        float[][] elevNative2D = to2D(elevNativeFlat, nH, nW);
        float[][] elevUp = LaplacianUtils.bilinearResize(elevNative2D, nH * scale, nW * scale);

        // Crop offsets in the upsampled array
        int padUp   = 2 * scale;
        int offsetI = i1 - i1n * scale;
        int offsetJ = j1 - j1n * scale;
        int cropI1  = padUp + offsetI;
        int cropJ1  = padUp + offsetJ;

        float[] elevSmooth = cropFlat(elevUp, cropI1,     cropJ1,     H,   W,   nH * scale, nW * scale);
        float[] elevPadded = cropFlat(elevUp, cropI1 - 1, cropJ1 - 1, H+2, W+2, nH * scale, nW * scale);

        // Upsample climate (4, nH, nW) → (4, H, W)
        float[] climate = upsampleClimate(climateNativeFlat, nH, nW, cropI1, cropJ1, H, W, scale, nH * scale, nW * scale);

        float[] elevOut = addElevationNoise(elevSmooth, elevPadded, i1, j1, H, W, pixelSizeM);

        short[] biomeFlat = BiomeClassifier.classify(elevSmooth, climate, i1, j1, elevPadded, H, W, pixelSizeM);
        return buildHeightmapData(elevOut, biomeFlat, H, W);
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private float[] addElevationNoise(float[] elevSmooth, float[] elevPadded,
                                       int i1, int j1, int H, int W, float pixelSizeM) {
        float[] slopeGradient = sobelGradient(elevPadded, H + 2, W + 2, H, W);
        float[] elevOut = elevSmooth.clone();
        float normFactor = 40f * pixelSizeM / NATIVE_RESOLUTION;
        float ampC = 100f * pixelSizeM / NATIVE_RESOLUTION;
        float ampF = 70f  * pixelSizeM / NATIVE_RESOLUTION;

        for (int r = 0; r < H; r++) {
            for (int c = 0; c < W; c++) {
                int idx = r * W + c;
                float e = elevSmooth[idx];
                if (e < 0f) continue;

                float grad = slopeGradient[idx];
                float sf = Math.min(1f, grad / normFactor);
                sf = sf * sf * (float) Math.sqrt(sf);

                float nx = j1 + c, ny = i1 + r;
                elevOut[idx] = e
                        + ELEV_NOISE_COARSE.GetNoise(nx, ny) * ampC * sf
                        + ELEV_NOISE_FINE.GetNoise(nx, ny)   * ampF * sf;
            }
        }
        return elevOut;
    }

    private static float[] sobelGradient(float[] padded, int pH, int pW, int H, int W) {
        final float[] SOBEL_X = {-1,0,1, -2,0,2, -1,0,1};
        final float[] SOBEL_Y = {-1,-2,-1, 0,0,0, 1,2,1};
        float[] result = new float[H * W];
        for (int r = 0; r < H; r++) {
            for (int c = 0; c < W; c++) {
                float dx = 0, dy = 0;
                for (int k = 0; k < 9; k++) {
                    float v = padded[(r + k/3) * pW + (c + k%3)];
                    dx += v * SOBEL_X[k];
                    dy += v * SOBEL_Y[k];
                }
                dx /= 8f; dy /= 8f;
                result[r * W + c] = (float) Math.sqrt(dx * dx + dy * dy);
            }
        }
        return result;
    }

    private static float[] upsampleClimate(float[] climNative, int nH, int nW,
                                            int cropI1, int cropJ1, int H, int W,
                                            int scale, int upH, int upW) {
        if (climNative == null) return null;
        float[] result = new float[4 * H * W];
        for (int ch = 0; ch < 4; ch++) {
            float[][] chNative = new float[nH][nW];
            for (int r = 0; r < nH; r++)
                System.arraycopy(climNative, ch * nH * nW + r * nW, chNative[r], 0, nW);
            float[][] chUp = LaplacianUtils.bilinearResize(chNative, upH, upW);
            for (int r = 0; r < H; r++)
                for (int c = 0; c < W; c++)
                    result[ch * H * W + r * W + c] = chUp[cropI1 + r][cropJ1 + c];
        }
        return result;
    }

    private static float[] cropFlat(float[][] src, int r0, int c0, int H, int W, int srcH, int srcW) {
        float[] out = new float[H * W];
        for (int r = 0; r < H; r++) {
            int sr = Math.max(0, Math.min(srcH - 1, r0 + r));
            for (int c = 0; c < W; c++)
                out[r * W + c] = src[sr][Math.max(0, Math.min(srcW - 1, c0 + c))];
        }
        return out;
    }

    private static float[][] to2D(float[] flat, int H, int W) {
        float[][] a = new float[H][W];
        for (int r = 0; r < H; r++) System.arraycopy(flat, r * W, a[r], 0, W);
        return a;
    }

    private static HeightmapData buildHeightmapData(float[] elevFlat, short[] biomeFlat, int H, int W) {
        short[][] heightmap = new short[H][W];
        short[][] biomeIds  = new short[H][W];
        for (int r = 0; r < H; r++)
            for (int c = 0; c < W; c++) {
                float e = elevFlat[r * W + c];
                heightmap[r][c] = (short) Math.max(-32768, Math.min(32767, (int) Math.floor(e)));
                biomeIds[r][c]  = biomeFlat[r * W + c];
            }
        return new HeightmapData(heightmap, biomeIds, W, H);
    }
}
