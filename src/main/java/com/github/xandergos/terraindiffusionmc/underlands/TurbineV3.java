package com.github.xandergos.terraindiffusionmc.underlands;

import ai.onnxruntime.OnnxJavaType;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import com.github.xandergos.terraindiffusionmc.telemetry.WorldgenTelemetry;
import com.github.xandergos.terraindiffusionmc.twinscroll.TwinScroll;
import com.github.xandergos.terraindiffusionmc.twinscroll.VramBudgetManager;
import com.github.xandergos.terraindiffusionmc.world.TerrainColumns;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Turbine v3: replaces vanilla's per-block noise fill and block-by-block material pass for Terrain
 * Diffusion chunks. (3.6.0 shipped the fill as "Turbine v2" and 3.8.0 added the material pass as a
 * separate v3 option; since 3.8.3 they are one engine.)
 *
 * <p>Profiling 3.5.4 showed the caves themselves (Turbine v1, cell corners only) are about 2% of
 * chunk CPU time; the expensive part is vanilla's {@code doFill}, which runs the generic density
 * machinery and the aquifer for every block of a 2,000+ block tall column and writes stone one
 * {@code setBlockState} at a time. Turbine v3 keeps v1's cave field (same corners, same GPU batch,
 * same surface entrances) and does the rest itself:</p>
 * <ol>
 *   <li>the per-block step ({@link TurbineV3Graph} on the GPU, or its exact Java twin
 *   {@link TurbineV3Kernel}) only up to the highest surface or sea level in the chunk, emitting
 *   uint8 block ids, per-section uniform ids and counts, and the two worldgen heightmaps;</li>
 *   <li>{@link ChunkColumnWriter} writes sections directly: uniform sections become single-value
 *   palettes in O(1), mixed ones are packed straight into palette storage, sky sections are never
 *   touched;</li>
 *   <li>{@link TurbineV3Materials} then runs the material pass (bedrock, ores, deepslate, surface
 *   blocks) on the same block array on this thread and packs each changed section once.</li>
 * </ol>
 * <p>Water: open water above the terrain surface and below sea level; caves are dry (oceans keep a
 * solid roof over the underlands) (vanilla's aquifer lakes are not reproduced, which is most of the saving). Chunks with
 * terrain-adapting structures (villages, trail ruins: the "beardifier") or old-chunk blending use
 * the vanilla fill, so they still sit correctly. Set {@code twinscroll.turbine.version=1} for the
 * vanilla fill everywhere.</p>
 */
public final class TurbineV3 {
    private static final Logger LOG = LoggerFactory.getLogger("TTD-Turbine");

    private static volatile boolean enabled;
    private static volatile Runner runner;
    private static volatile String status = "off";

    private static final AtomicLong chunks = new AtomicLong();
    private static final AtomicLong vanillaFallbacks = new AtomicLong();
    private static final AtomicLong gpuChunks = new AtomicLong();
    private static final AtomicLong sectionsUniform = new AtomicLong();
    private static final AtomicLong sectionsMixed = new AtomicLong();
    private static final AtomicLong sectionsSkipped = new AtomicLong();

    private static final ThreadLocal<TurbineV3Kernel.Column> COLUMN = ThreadLocal.withInitial(TurbineV3Kernel.Column::new);
    private static final ThreadLocal<float[]> CORNERS = ThreadLocal.withInitial(() -> new float[0]);
    private static final ThreadLocal<int[]> SURFACE = ThreadLocal.withInitial(() -> new int[256]);

    private TurbineV3() {
    }

    public static boolean enabled() {
        return enabled;
    }

    public static String status() {
        return status;
    }

    /** Counters for the worldgen summary: v3 chunks, vanilla fallbacks, GPU chunks, uniform/mixed/skipped sections. */
    public static long[] counters() {
        return new long[]{chunks.get(), vanillaFallbacks.get(), gpuChunks.get(), sectionsUniform.get(), sectionsMixed.get(), sectionsSkipped.get()};
    }

    public static void countVanillaFallback() {
        vanillaFallbacks.incrementAndGet();
    }

    /** (Re)configures for a loaded world. Call after {@link Turbine#configure}. */
    public static synchronized void configure(UnderlandsLayout layout) {
        Runner old = runner;
        runner = null;
        if (old != null) old.close();
        enabled = TerrainDiffusionConfig.turbineVersion() >= 2;
        if (!enabled) {
            status = "off (twinscroll.turbine.version=1, vanilla noise fill)";
            LOG.info("Turbine v3: off, chunks use vanilla's noise fill");
            return;
        }
        String mode = TerrainDiffusionConfig.turbineV3Kernel();
        boolean cpuOnly = "cpu".equals(TerrainDiffusionConfig.inferenceDevice());
        if ("java".equals(mode) || (cpuOnly && !"onnx-cpu".equals(mode))) {
            status = "java";
            LOG.info("Turbine v3 ({}): direct chunk writer with the Java kernel", TurbineV3Graph.MODEL_FILE);
            return;
        }
        boolean wantGpu = !"onnx-cpu".equals(mode);
        try {
            int batch = TerrainDiffusionConfig.turbineV3Batch();
            int window = TerrainDiffusionConfig.turbineV3WindowMicros();
            boolean graph = wantGpu && TerrainDiffusionConfig.cudaGraphs();
            Runner r = new Runner(batch, window, wantGpu, graph, layout);
            if (wantGpu && !r.onGpu) {
                r.close();
                status = "java (no GPU provider)";
                LOG.info("Turbine v3: no CUDA/DirectML provider, direct chunk writer with the Java kernel");
                return;
            }
            String check;
            try {
                check = r.selfTest();
            } catch (OrtException e) {
                if (!r.cudaGraph) throw e;
                // ONNX Runtime refuses CUDA graph capture when inputs live in CPU memory (the Java API
                // cannot bind GPU buffers), so fall back to normal kernel launches.
                LOG.info("Turbine v3: CUDA graph capture not possible here ({}), using normal kernel launches", e.getMessage());
                r.close();
                r = new Runner(batch, window, wantGpu, false, layout);
                check = r.selfTest();
            }
            if (check != null) {
                r.close();
                status = "java (" + r.provider + " self-test failed: " + check + ")";
                LOG.warn("Turbine v3: the {} graph did not match the Java kernel ({}); using Java so every chunk is identical", r.provider, check);
                return;
            }
            r.start();
            runner = r;
            status = r.provider + " (batch " + r.batch + (r.cudaGraph ? ", CUDA graph" : "") + ", self-test exact)";
            LOG.info("Turbine v3 ({}): per-block graph on {} with batch {}, self-test matched the Java kernel exactly", TurbineV3Graph.MODEL_FILE, r.provider, r.batch);
        } catch (Throwable t) {
            status = "java (ONNX unavailable: " + t.getClass().getSimpleName() + ")";
            LOG.warn("Turbine v3: ONNX session failed ({}), using the Java kernel", t.toString());
        }
    }

    /**
     * Fills a chunk's terrain (stone, air, water, lava) in place of vanilla's {@code doFill}.
     *
     * @param volume the chunk's full noise volume (16 x height x 16, block steps)
     */
    public static void fill(ChunkAccess chunk, DensityVolume volume) {
        long t0 = System.nanoTime();
        long c0 = WorldgenTelemetry.cpuNow();
        int minX = volume.minBlockX(), minZ = volume.minBlockZ(), minY = volume.minBlockY();
        int height = volume.sizeY();
        int sea = UnderlandsLayout.SEA_LEVEL;
        UnderlandsLayout layout = UnderlandsLayout.current();
        int lavaLevel = layout.minY() + 10;

        int[] surface = SURFACE.get();
        TerrainColumns.Cursor cursor = new TerrainColumns.Cursor();
        int maxSurface = Integer.MIN_VALUE;
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int s = cursor.surfaceY(minX + x, minZ + z);
                surface[z * 16 + x] = s;
                if (s > maxSurface) maxSurface = s;
            }
        }
        int top = Math.max(maxSurface, sea - 1);
        int maxSections = height >> 4;
        int sections = Math.max(1, Math.min(maxSections, Math.floorDiv(top - minY, 16) + 1));
        int cornerRows = 2 * sections + 1;

        float[] corners = CORNERS.get();
        if (corners.length < cornerRows * 25) {
            corners = new float[(2 * maxSections + 1) * 25];
            CORNERS.set(corners);
        }
        float[] cave = TerrainDiffusionConfig.noiseCavesEnabled() ? UnderlandsFields.cachedChannel(UnderlandsFields.CAVE, cellVolume(volume)) : null;
        if (cave != null) {
            DensityVolume cv = cellVolume(volume);
            for (int cy = 0; cy < cornerRows; cy++) {
                for (int z = 0; z < 5; z++) {
                    for (int x = 0; x < 5; x++) corners[(cy * 5 + z) * 5 + x] = cave[cv.indexUnchecked(x, cy, z)];
                }
            }
        } else {
            java.util.Arrays.fill(corners, 0, cornerRows * 25, 2f);
        }

        TurbineV3Kernel.Column column = COLUMN.get();
        Runner r = runner;
        boolean done = false;
        if (r != null) {
            if (r.submit(corners, surface, minY, sections, column)) {
                done = true;
                gpuChunks.incrementAndGet();
            } else {
                runner = null;
                status = "java (GPU failed at runtime)";
                r.close();
            }
        }
        if (!done) TurbineV3Kernel.run(corners, surface, minY, sections, sea, lavaLevel, column);
        ChunkColumnWriter.Stats st = ChunkColumnWriter.write(chunk, column, minY);
        TurbineV3Materials.offer(chunk, column, minY);
        sectionsUniform.addAndGet(st.uniform());
        sectionsMixed.addAndGet(st.mixed());
        sectionsSkipped.addAndGet(st.skipped() + (maxSections - sections));
        chunks.incrementAndGet();
        long c1 = c0 < 0 ? -1 : WorldgenTelemetry.cpuNow();
        WorldgenTelemetry.record(WorldgenTelemetry.Stage.TURBINE_V3, System.nanoTime() - t0, c0 < 0 || c1 < 0 ? -1 : c1 - c0, chunk.getPos());
    }

    /** The cell-corner volume vanilla's {@code minecraft:interpolated} (4x8x4) samples for this chunk. */
    static DensityVolume cellVolume(DensityVolume v) {
        int minCellX = Math.floorDiv(v.minBlockX(), 4), minCellY = Math.floorDiv(v.minBlockY(), 8), minCellZ = Math.floorDiv(v.minBlockZ(), 4);
        int maxX = v.minBlockX() + v.sizeX() - 1, maxY = v.minBlockY() + v.sizeY() - 1, maxZ = v.minBlockZ() + v.sizeZ() - 1;
        int cx = Math.floorDiv(maxX, 4) - minCellX + 1, cy = Math.floorDiv(maxY, 8) - minCellY + 1, cz = Math.floorDiv(maxZ, 4) - minCellZ + 1;
        return new DensityVolume(
                Math.floorMod(maxX, 4) == 0 ? cx : cx + 1,
                Math.floorMod(maxY, 8) == 0 ? cy : cy + 1,
                Math.floorMod(maxZ, 4) == 0 ? cz : cz + 1,
                minCellX * 4, minCellY * 8, minCellZ * 4, 4, 8, 4);
    }

    // ------------------------------------------------------------------------------------------

    /** ONNX session over the v3 graph, fed by a batching dispatcher, with pinned output buffers per height bucket. */
    static final class Runner implements AutoCloseable {
        final int batch, windowMicros;
        final OrtEnvironment env = OrtEnvironment.getEnvironment();
        final OrtSession session;
        final boolean onGpu, cudaGraph;
        final String provider;
        final UnderlandsLayout layout;
        private final LinkedBlockingQueue<Request> queue = new LinkedBlockingQueue<>();
        private final Map<Integer, Bucket> buckets = new LinkedHashMap<>(16, 0.75f, true);
        private final OnnxTensor seaTensor, lavaTensor, surfaceTensor;
        private final FloatBuffer surfaceBuf;
        private volatile boolean closed, failed;
        private Thread thread;

        Runner(int batch, int windowMicros, boolean wantGpu, boolean useGraph, UnderlandsLayout layout) throws OrtException {
            this.batch = batch;
            this.windowMicros = windowMicros;
            this.layout = layout;
            byte[] model = TurbineV3Graph.build(batch);
            String prov = "CPU (ONNX)";
            boolean gpu = false;
            OrtSession.SessionOptions opts = new OrtSession.SessionOptions();
            // Only constant folding and dead-node removal: no rewrite may change the op order.
            opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT);
            if (wantGpu) {
                String p = TwinScroll.addGpuProvider(opts, VramBudgetManager.budget().turbineBytes(), useGraph);
                if (p != null) {
                    prov = p;
                    gpu = true;
                }
            }
            OrtSession s = env.createSession(model, opts);
            boolean graph = useGraph && gpu;
            this.session = s;
            this.onGpu = gpu;
            this.provider = prov;
            this.cudaGraph = graph;
            seaTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(new float[]{UnderlandsLayout.SEA_LEVEL}), new long[]{1});
            lavaTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(new float[]{layout.minY() + 10}), new long[]{1});
            surfaceBuf = ByteBuffer.allocateDirect(batch * 256 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
            surfaceTensor = OnnxTensor.createTensor(env, surfaceBuf, new long[]{batch, 16, 16});
        }

        /** Reused direct input and pinned output tensors for one section count S. */
        final class Bucket implements AutoCloseable {
            final int sections;
            final FloatBuffer corners, blockY;
            final ByteBuffer ids;
            final ShortBuffer uniform, nonEmpty, heightmaps;
            final OnnxTensor tCorners, tBlockY, tIds, tUniform, tNonEmpty, tHeightmaps;
            final Map<String, OnnxTensor> inputs = new HashMap<>();
            final Map<String, OnnxTensor> outputs = new HashMap<>();
            int blockYMin = Integer.MIN_VALUE;

            Bucket(int sections) throws OrtException {
                this.sections = sections;
                int rows = 2 * sections + 1;
                corners = ByteBuffer.allocateDirect(batch * rows * 25 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
                blockY = ByteBuffer.allocateDirect(sections * 16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
                ids = ByteBuffer.allocateDirect(batch * sections * 4096).order(ByteOrder.nativeOrder());
                uniform = ByteBuffer.allocateDirect(batch * sections * 2).order(ByteOrder.nativeOrder()).asShortBuffer();
                nonEmpty = ByteBuffer.allocateDirect(batch * sections * 2).order(ByteOrder.nativeOrder()).asShortBuffer();
                heightmaps = ByteBuffer.allocateDirect(batch * 512 * 2).order(ByteOrder.nativeOrder()).asShortBuffer();
                tCorners = OnnxTensor.createTensor(env, corners, new long[]{batch, rows, 5, 5});
                tBlockY = OnnxTensor.createTensor(env, blockY, new long[]{1, sections * 16L, 1, 1});
                tIds = OnnxTensor.createTensor(env, ids, new long[]{batch, sections, 4096}, OnnxJavaType.UINT8);
                tUniform = OnnxTensor.createTensor(env, uniform, new long[]{batch, sections});
                tNonEmpty = OnnxTensor.createTensor(env, nonEmpty, new long[]{batch, sections});
                tHeightmaps = OnnxTensor.createTensor(env, heightmaps, new long[]{batch, 2, 256});
                inputs.put(TurbineV3Graph.IN_CORNERS, tCorners);
                inputs.put(TurbineV3Graph.IN_SURFACE, surfaceTensor);
                inputs.put(TurbineV3Graph.IN_BLOCK_Y, tBlockY);
                inputs.put(TurbineV3Graph.IN_SEA, seaTensor);
                inputs.put(TurbineV3Graph.IN_LAVA, lavaTensor);
                outputs.put(TurbineV3Graph.OUT_IDS, tIds);
                outputs.put(TurbineV3Graph.OUT_UNIFORM, tUniform);
                outputs.put(TurbineV3Graph.OUT_NON_EMPTY, tNonEmpty);
                outputs.put(TurbineV3Graph.OUT_HEIGHTMAPS, tHeightmaps);
            }

            @Override
            public void close() {
                for (OnnxTensor t : new OnnxTensor[]{tCorners, tBlockY, tIds, tUniform, tNonEmpty, tHeightmaps}) t.close();
            }
        }

        private Bucket bucket(int sections) throws OrtException {
            Bucket b = buckets.get(sections);
            if (b == null) {
                b = new Bucket(sections);
                buckets.put(sections, b);
                if (buckets.size() > 8) {
                    Integer eldest = buckets.keySet().iterator().next();
                    buckets.remove(eldest).close();
                }
            }
            return b;
        }

        /** Runs one batch (dispatcher thread or self-test) and copies each request's slice out. */
        void runBatch(List<Request> reqs) throws OrtException {
            int sections = 0;
            int minY = reqs.get(0).minY;
            for (Request q : reqs) sections = Math.max(sections, q.sections);
            Bucket b = bucket(sections);
            int rows = 2 * sections + 1;
            for (int i = 0; i < batch; i++) {
                Request q = i < reqs.size() ? reqs.get(i) : null;
                int base = i * rows * 25;
                int have = q == null ? 0 : (2 * q.sections + 1) * 25;
                for (int k = 0; k < rows * 25; k++) b.corners.put(base + k, k < have ? q.corners[k] : 2f);
                for (int k = 0; k < 256; k++) surfaceBuf.put(i * 256 + k, q == null ? 0f : q.surface[k]);
            }
            if (b.blockYMin != minY) {
                for (int r = 0; r < sections * 16; r++) b.blockY.put(r, (float) (minY + r));
                b.blockYMin = minY;
            }
            try (VramBudgetManager.Permit gate = VramBudgetManager.acquire(onGpu);
                 OrtSession.Result ignored = session.run(b.inputs, b.outputs)) {
                // Results are in the pinned buffers.
            }
            for (int i = 0; i < reqs.size(); i++) {
                Request q = reqs.get(i);
                TurbineV3Kernel.Column out = q.out;
                out.ensure(q.sections);
                int n = q.sections * 4096;
                b.ids.get(i * sections * 4096, out.ids, 0, n);
                for (int s = 0; s < q.sections; s++) {
                    out.uniform[s] = b.uniform.get(i * sections + s);
                    out.nonEmpty[s] = b.nonEmpty.get(i * sections + s);
                }
                b.heightmaps.get(i * 512, out.heightmaps, 0, 512);
                // A column whose top lies above this chunk's own sections cannot happen (S covers it),
                // but heightmaps from padded rows above S would: clamp to the chunk's own range.
                int limit = minY + q.sections * 16;
                for (int k = 0; k < 512; k++) if (out.heightmaps[k] > limit) out.heightmaps[k] = (short) limit;
            }
        }

        String selfTest() throws OrtException {
            SplittableRandom rnd = new SplittableRandom(0x7B2E57L ^ layout.minY());
            List<Request> reqs = new ArrayList<>();
            int minY = layout.minY();
            int span = Math.max(3, ((UnderlandsLayout.SEA_LEVEL + 40 - minY) >> 4) + 2);
            for (int i = 0; i < batch; i++) {
                int sections = 2 + rnd.nextInt(span);
                float[] c = new float[(2 * sections + 1) * 25];
                for (int k = 0; k < c.length; k++) c[k] = (float) (rnd.nextDouble() * 3 - 1.5);
                int[] s = new int[256];
                int top = minY + sections * 16 - 1;
                for (int k = 0; k < 256; k++) s[k] = rnd.nextInt(minY + 2, Math.max(minY + 3, top));
                reqs.add(new Request(c, s, minY, sections, new TurbineV3Kernel.Column(), null));
            }
            runBatch(reqs);
            int bad = 0;
            for (Request q : reqs) {
                TurbineV3Kernel.Column cpu = new TurbineV3Kernel.Column();
                TurbineV3Kernel.run(q.corners, q.surface, minY, q.sections, UnderlandsLayout.SEA_LEVEL, layout.minY() + 10, cpu);
                for (int k = 0; k < q.sections * 4096; k++) if (cpu.ids[k] != q.out.ids[k]) bad++;
                for (int s = 0; s < q.sections; s++) {
                    if (cpu.uniform[s] != q.out.uniform[s] || cpu.nonEmpty[s] != q.out.nonEmpty[s]) bad++;
                }
                for (int k = 0; k < 512; k++) if (cpu.heightmaps[k] != q.out.heightmaps[k]) bad++;
            }
            return bad == 0 ? null : bad + " values differ";
        }

        void start() {
            thread = new Thread(this::loop, "TTD-TwinScroll-TurbineV3");
            thread.setDaemon(true);
            thread.start();
        }

        boolean submit(float[] corners, int[] surface, int minY, int sections, TurbineV3Kernel.Column out) {
            if (failed || closed) return false;
            Request q = new Request(corners, surface, minY, sections, out, new CountDownLatch(1));
            queue.add(q);
            try {
                while (!q.done.await(5, TimeUnit.SECONDS)) {
                    if (failed || closed) break;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return q.ok;
        }

        private void loop() {
            List<Request> taken = new ArrayList<>();
            while (!closed) {
                try {
                    taken.clear();
                    Request first = queue.poll(1, TimeUnit.SECONDS);
                    if (first == null) continue;
                    taken.add(first);
                    long deadline = System.nanoTime() + windowMicros * 1000L;
                    while (taken.size() < batch) {
                        long wait = deadline - System.nanoTime();
                        Request next = wait > 0 ? queue.poll(wait, TimeUnit.NANOSECONDS) : queue.poll();
                        if (next == null) break;
                        taken.add(next);
                    }
                    runBatch(taken);
                    for (Request q : taken) {
                        q.ok = true;
                        q.done.countDown();
                    }
                } catch (InterruptedException e) {
                    break;
                } catch (Throwable t) {
                    LOG.error("Turbine v3 GPU batch failed, switching to the Java kernel", t);
                    failed = true;
                    for (Request q : taken) q.done.countDown();
                    Request q;
                    while ((q = queue.poll()) != null) q.done.countDown();
                    break;
                }
            }
        }

        @Override
        public void close() {
            closed = true;
            if (thread != null) {
                thread.interrupt();
                try {
                    thread.join(5000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            Request q;
            while ((q = queue.poll()) != null) q.done.countDown();
            for (Bucket b : buckets.values()) b.close();
            buckets.clear();
            seaTensor.close();
            lavaTensor.close();
            surfaceTensor.close();
            try {
                session.close();
            } catch (OrtException ignored) {
            }
        }
    }

    private static final class Request {
        final float[] corners;
        final int[] surface;
        final int minY, sections;
        final TurbineV3Kernel.Column out;
        final CountDownLatch done;
        volatile boolean ok;

        Request(float[] corners, int[] surface, int minY, int sections, TurbineV3Kernel.Column out, CountDownLatch done) {
            this.corners = corners;
            this.surface = surface;
            this.minY = minY;
            this.sections = sections;
            this.out = out;
            this.done = done;
        }
    }
}
