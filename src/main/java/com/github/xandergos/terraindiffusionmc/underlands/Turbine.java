package com.github.xandergos.terraindiffusionmc.underlands;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import com.github.xandergos.terraindiffusionmc.twinscroll.TwinScroll;
import com.github.xandergos.terraindiffusionmc.twinscroll.VramBudgetManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.FloatBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The Turbine v3 cave field ({@code turbine_v3_field.onnx}, "Turbine v1" before 3.8.4): the TwinScroll channel that evaluates the underlands field
 * (3D cave density and ore motherlode noise) for batches of points, on the GPU when possible.
 * Formerly {@code UnderlandsBackend}; configured by the {@code twinscroll.turbine.*} keys, with the
 * old {@code underlands.*} keys still honoured.
 *
 * <p>Two paths compute the same {@link UnderlandsProgram}:</p>
 * <ul>
 *   <li><b>ONNX</b>: the program written as a weightless FP32 ONNX graph with a fixed input size,
 *   run by ONNX Runtime on the CUDA execution provider (the same ONNX Runtime 1.18 / cuDNN 8.9.7
 *   stack the terrain model uses; nothing new is loaded). A single dispatcher thread gathers
 *   requests from all worldgen threads for a short window and runs them together, so one GPU call
 *   usually covers 4 to 8 chunk columns.</li>
 *   <li><b>Java</b>: the fallback, used for small requests, on machines without a GPU provider, and
 *   whenever the GPU fails.</li>
 * </ul>
 *
 * <p>Seams: both paths execute identical IEEE single precision ops in identical order and snap the
 * results to a 1/4096 grid. Before the GPU is trusted, a self-test runs a probe batch on both paths
 * and requires every value to match exactly; if anything differs the whole world uses Java, so a
 * world never mixes chunks from two paths that disagree.</p>
 */
public final class Turbine {
    private static final Logger LOG = LoggerFactory.getLogger(Turbine.class);

    /** Versioned model name. The graph is generated in memory; this is its name and export file name. */
    public static final String MODEL_NAME = "turbine_v3_field";
    public static final String MODEL_FILE = MODEL_NAME + ".onnx";
    /** Graph name written into the ONNX model (metadata only, does not change any output). */
    public static final String GRAPH_NAME = "ttd_turbine_v3_field";

    public static final KernelProgram PROGRAM = UnderlandsProgram.build();

    private static final ThreadLocal<JavaKernelEvaluator> JAVA = ThreadLocal.withInitial(() -> new JavaKernelEvaluator(PROGRAM));

    private static volatile UnderlandsSeed seed;
    private static volatile OnnxRunner runner;
    private static volatile String status = "java (not started)";
    private static volatile int minGpuPoints = 512;

    private static final AtomicLong gpuPoints = new AtomicLong();
    private static final AtomicLong gpuBatches = new AtomicLong();
    private static final AtomicLong gpuNanos = new AtomicLong();
    private static final AtomicLong javaPoints = new AtomicLong();
    private static final AtomicLong javaNanos = new AtomicLong();

    private Turbine() {
    }

    /** Settings the backend was started with. */
    public record Settings(String backend, String inferenceDevice, int batch, int windowMicros, int minGpuPoints) {
    }

    /** (Re)binds the field to a world: seed, layout and backend. */
    public static synchronized void configure(long worldSeed, UnderlandsLayout layout, boolean reachSummits, Settings settings) {
        UnderlandsSeed s = new UnderlandsSeed(worldSeed, layout, reachSummits);
        seed = s;
        minGpuPoints = settings.minGpuPoints();
        OnnxRunner old = runner;
        runner = null;
        if (old != null) old.close();

        String mode = settings.backend();
        boolean cpuOnly = "cpu".equals(settings.inferenceDevice());
        if ("java".equals(mode) || (cpuOnly && !"onnx-cpu".equals(mode))) {
            status = "java";
            LOG.info("Turbine v3 cave field: Java backend ({})", "java".equals(mode) ? "configured" : "inference.device=cpu");
            return;
        }
        boolean wantGpu = !"onnx-cpu".equals(mode);
        try {
            OnnxRunner r = new OnnxRunner(s, settings.batch(), settings.windowMicros(), wantGpu);
            if (wantGpu && !r.onGpu) {
                r.close();
                status = "java (no GPU provider)";
                if ("gpu".equals(mode)) LOG.warn("Turbine v3 cave field: no CUDA/DirectML provider available, using the Java fallback");
                else LOG.info("Turbine v3 cave field: no CUDA/DirectML provider available, using the Java fallback");
                return;
            }
            String check = r.selfTest();
            if (check != null) {
                r.close();
                status = "java (GPU self-test failed: " + check + ")";
                LOG.warn("Turbine v3 cave field: {} self-test did not match the Java fallback ({}); using Java so the world stays seamless",
                        r.provider, check);
                return;
            }
            r.start();
            runner = r;
            status = r.provider + " (batch " + settings.batch() + ", self-test exact)";
            LOG.info("Turbine v3 cave field ({}): ONNX graph on {} with batch {} ({} nodes, self-test matched Java exactly)",
                    MODEL_FILE, r.provider, settings.batch(), PROGRAM.nodes().size());
        } catch (Throwable t) {
            status = "java (ONNX unavailable: " + t.getClass().getSimpleName() + ")";
            LOG.warn("Turbine v3 cave field: ONNX session failed ({}), using the Java fallback", t.toString());
        }
    }

    public static UnderlandsSeed seed() {
        return seed;
    }

    public static String status() {
        return status;
    }

    public static String stats() {
        long gp = gpuPoints.get(), jp = javaPoints.get(), gb = gpuBatches.get();
        return String.format("onnx: %d points in %d batches, %.1f ms; java: %d points, %.1f ms CPU",
                gp, gb, gpuNanos.get() / 1e6, jp, javaNanos.get() / 1e6);
    }

    /** Cumulative counters: GPU points, GPU batches, GPU nanos, Java points, Java nanos. */
    public static long[] counters() {
        return new long[]{gpuPoints.get(), gpuBatches.get(), gpuNanos.get(), javaPoints.get(), javaNanos.get()};
    }

    public static void resetStats() {
        gpuPoints.set(0);
        gpuBatches.set(0);
        gpuNanos.set(0);
        javaPoints.set(0);
        javaNanos.set(0);
    }

    /**
     * Evaluates {@code n} points. {@code out} receives the four outputs in
     * {@link UnderlandsProgram#OUTPUTS} order, each at least {@code n} long.
     */
    public static void evaluate(int n, float[] x, float[] y, float[] z, float[] surface, float[][] out) {
        if (n == 0) return;
        UnderlandsSeed s = seed;
        if (s == null) throw new IllegalStateException("underlands field not configured");
        OnnxRunner r = runner;
        if (r != null && n >= minGpuPoints) {
            if (r.submit(n, x, y, z, surface, out)) return;
            runner = null;
            status = "java (GPU failed at runtime)";
            r.close();
        }
        evaluateJava(s, n, x, y, z, surface, out);
    }

    /** The Java fallback, directly. */
    public static void evaluateJava(UnderlandsSeed s, int n, float[] x, float[] y, float[] z, float[] surface, float[][] out) {
        long t0 = System.nanoTime();
        Map<String, float[]> in = new HashMap<>(8);
        in.put(UnderlandsProgram.IN_X, x);
        in.put(UnderlandsProgram.IN_Y, y);
        in.put(UnderlandsProgram.IN_Z, z);
        in.put(UnderlandsProgram.IN_SURFACE, surface);
        Map<String, float[]> o = new HashMap<>(8);
        for (int i = 0; i < UnderlandsProgram.OUTPUTS.length; i++) o.put(UnderlandsProgram.OUTPUTS[i], out[i]);
        JAVA.get().run(n, in, s.tables(), o);
        javaPoints.addAndGet(n);
        javaNanos.addAndGet(System.nanoTime() - t0);
    }

    /** Random probe points covering every tier of a layout, for self-tests and benchmarks. */
    public static float[][] probe(UnderlandsLayout layout, int n, long salt) {
        SplittableRandom r = new SplittableRandom(salt);
        float[] x = new float[n], y = new float[n], z = new float[n], s = new float[n];
        for (int i = 0; i < n; i++) {
            x[i] = Math.floorMod(r.nextInt(), UnderlandsProgram.WRAP);
            z[i] = Math.floorMod(r.nextInt(), UnderlandsProgram.WRAP);
            s[i] = r.nextInt(-10, Math.max(80, 63 + 300 * layout.scale()));
            y[i] = r.nextInt(layout.minY(), (int) s[i] + 9);
        }
        return new float[][]{x, y, z, s};
    }

    // ------------------------------------------------------------------------------------------

    /** One ONNX Runtime session over the generated graph, fed by a batching dispatcher thread. */
    static final class OnnxRunner implements AutoCloseable {
        final int batch;
        final int windowMicros;
        final OrtEnvironment env = OrtEnvironment.getEnvironment();
        final OrtSession session;
        final boolean onGpu;
        final String provider;
        final Map<String, OnnxTensor> tableTensors = new HashMap<>();
        final UnderlandsSeed seed;
        private final LinkedBlockingQueue<Piece> queue = new LinkedBlockingQueue<>();
        private volatile boolean closed;
        private volatile boolean failed;
        private Thread thread;
        // Reused input buffers (dispatcher thread only).
        private final float[] bx, by, bz, bs;

        OnnxRunner(UnderlandsSeed seed, int batch, int windowMicros, boolean wantGpu) throws OrtException {
            this.seed = seed;
            this.batch = batch;
            this.windowMicros = windowMicros;
            byte[] model = OnnxGraphWriter.write(PROGRAM, batch);
            OrtSession.SessionOptions opts = new OrtSession.SessionOptions();
            // Only constant folding and dead-node removal: no rewrite may change the op order.
            opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT);
            // enable_mem_pattern = 1: fixed shapes let ORT plan every buffer once.
            opts.setMemoryPatternOptimization(true);
            String prov = "CPU (ONNX)";
            boolean gpu = false;
            if (wantGpu) {
                // Provider options (device, CUDA arena strategy) come from the TwinScroll umbrella.
                String gpuProvider = TwinScroll.addGpuProvider(opts);
                if (gpuProvider != null) {
                    prov = gpuProvider;
                    gpu = true;
                }
            }
            this.onGpu = gpu;
            this.provider = prov;
            this.session = env.createSession(model, opts);
            this.bx = new float[batch];
            this.by = new float[batch];
            this.bz = new float[batch];
            this.bs = new float[batch];
            tableTensors.put(UnderlandsProgram.T_PERM, OnnxTensor.createTensor(env, LongBuffer.wrap(seed.perm), new long[]{512}));
            tableTensors.put(UnderlandsProgram.T_GX, OnnxTensor.createTensor(env, FloatBuffer.wrap(seed.gx), new long[]{256}));
            tableTensors.put(UnderlandsProgram.T_GY, OnnxTensor.createTensor(env, FloatBuffer.wrap(seed.gy), new long[]{256}));
            tableTensors.put(UnderlandsProgram.T_GZ, OnnxTensor.createTensor(env, FloatBuffer.wrap(seed.gz), new long[]{256}));
            tableTensors.put(UnderlandsProgram.T_PARAMS, OnnxTensor.createTensor(env, FloatBuffer.wrap(seed.params), new long[]{UnderlandsProgram.PARAM_COUNT}));
        }

        /**
         * The number of points a batch holding {@code used} points runs with: the next power of two
         * (at least 1024, at most {@code batch}), so the GPU only computes what was asked for while
         * the session sees a handful of shapes. Before 3.8.4 every batch ran all {@code batch} points.
         */
        int runSize(int used) {
            int n = Integer.highestOneBit(Math.max(1024, used) - 1) << 1;
            return Math.min(batch, Math.max(n, 1024));
        }

        /** Runs one batch of {@code len} points synchronously; inputs must be at least {@code len} long. */
        float[][] runBatch(float[] x, float[] y, float[] z, float[] s, int len) throws OrtException {
            Map<String, OnnxTensor> feed = new HashMap<>(tableTensors);
            List<OnnxTensor> owned = new ArrayList<>(4);
            try {
                long[] shape = {len};
                owned.add(put(feed, UnderlandsProgram.IN_X, x, shape, len));
                owned.add(put(feed, UnderlandsProgram.IN_Y, y, shape, len));
                owned.add(put(feed, UnderlandsProgram.IN_Z, z, shape, len));
                owned.add(put(feed, UnderlandsProgram.IN_SURFACE, s, shape, len));
                try (VramBudgetManager.Permit gate = VramBudgetManager.acquire(onGpu);
                     OrtSession.Result result = session.run(feed)) {
                    float[][] out = new float[UnderlandsProgram.OUTPUTS.length][];
                    for (int i = 0; i < out.length; i++) {
                        OnnxTensor t = (OnnxTensor) result.get(UnderlandsProgram.OUTPUTS[i]).orElseThrow();
                        FloatBuffer fb = t.getFloatBuffer();
                        out[i] = new float[fb.remaining()];
                        fb.get(out[i]);
                    }
                    return out;
                }
            } finally {
                for (OnnxTensor t : owned) t.close();
            }
        }

        private OnnxTensor put(Map<String, OnnxTensor> feed, String name, float[] data, long[] shape, int len) throws OrtException {
            OnnxTensor t = OnnxTensor.createTensor(env, FloatBuffer.wrap(data, 0, len), shape);
            feed.put(name, t);
            return t;
        }

        /** Returns null when a probe batch matches the Java fallback exactly, else a description. */
        String selfTest() throws OrtException {
            String full = selfTest(batch);
            if (full != null) return full;
            return selfTest(runSize(1));
        }

        private String selfTest(int len) throws OrtException {
            float[][] p = probe(seed.layout, len, seed.seed ^ 0x5E1F7E57L ^ len);
            float[][] gpu = runBatch(p[0], p[1], p[2], p[3], len);
            float[][] cpu = new float[UnderlandsProgram.OUTPUTS.length][len];
            evaluateJava(seed, len, p[0], p[1], p[2], p[3], cpu);
            int mismatches = 0;
            float maxDiff = 0;
            for (int o = 0; o < cpu.length; o++) {
                for (int i = 0; i < len; i++) {
                    if (cpu[o][i] != gpu[o][i]) {
                        mismatches++;
                        maxDiff = Math.max(maxDiff, Math.abs(cpu[o][i] - gpu[o][i]));
                    }
                }
            }
            return mismatches == 0 ? null : mismatches + " of " + (cpu.length * len) + " values differ at " + len + " points, max " + maxDiff;
        }

        void start() {
            thread = new Thread(this::loop, "TTD-TwinScroll-Turbine");
            thread.setDaemon(true);
            thread.start();
        }

        /** Splits a request into batch-sized pieces, queues them and waits. False if the GPU failed. */
        boolean submit(int n, float[] x, float[] y, float[] z, float[] s, float[][] out) {
            if (failed || closed) return false;
            int pieces = (n + batch - 1) / batch;
            CountDownLatch done = new CountDownLatch(pieces);
            Piece[] all = new Piece[pieces];
            for (int p = 0; p < pieces; p++) {
                int start = p * batch;
                all[p] = new Piece(start, Math.min(batch, n - start), x, y, z, s, out, done);
                queue.add(all[p]);
            }
            try {
                while (!done.await(5, TimeUnit.SECONDS)) {
                    if (failed || closed) break;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            for (Piece piece : all) {
                if (!piece.ok) return false;
            }
            return true;
        }

        private void loop() {
            List<Piece> taken = new ArrayList<>();
            Piece carry = null;
            while (!closed) {
                try {
                    taken.clear();
                    Piece first = carry != null ? carry : queue.poll(1, TimeUnit.SECONDS);
                    carry = null;
                    if (first == null) continue;
                    taken.add(first);
                    int used = first.count;
                    long deadline = System.nanoTime() + windowMicros * 1000L;
                    while (used < batch) {
                        long wait = deadline - System.nanoTime();
                        Piece next = wait > 0 ? queue.poll(wait, TimeUnit.NANOSECONDS) : queue.poll();
                        if (next == null) break;
                        if (used + next.count > batch) {
                            carry = next;
                            break;
                        }
                        taken.add(next);
                        used += next.count;
                    }
                    long t0 = System.nanoTime();
                    int at = 0;
                    for (Piece p : taken) {
                        System.arraycopy(p.x, p.start, bx, at, p.count);
                        System.arraycopy(p.y, p.start, by, at, p.count);
                        System.arraycopy(p.z, p.start, bz, at, p.count);
                        System.arraycopy(p.s, p.start, bs, at, p.count);
                        at += p.count;
                    }
                    int len = runSize(used);
                    java.util.Arrays.fill(bx, at, len, 0f);
                    java.util.Arrays.fill(by, at, len, 0f);
                    java.util.Arrays.fill(bz, at, len, 0f);
                    java.util.Arrays.fill(bs, at, len, 0f);
                    float[][] res = runBatch(bx, by, bz, bs, len);
                    at = 0;
                    for (Piece p : taken) {
                        for (int o = 0; o < res.length; o++) System.arraycopy(res[o], at, p.out[o], p.start, p.count);
                        at += p.count;
                        p.ok = true;
                        p.done.countDown();
                    }
                    gpuNanos.addAndGet(System.nanoTime() - t0);
                    gpuPoints.addAndGet(used);
                    gpuBatches.incrementAndGet();
                } catch (InterruptedException e) {
                    break;
                } catch (Throwable t) {
                    LOG.error("Turbine GPU batch failed, switching to the Java fallback", t);
                    failed = true;
                    for (Piece p : taken) p.done.countDown();
                    if (carry != null) carry.done.countDown();
                    Piece q;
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
            Piece q;
            while ((q = queue.poll()) != null) q.done.countDown();
            for (OnnxTensor t : tableTensors.values()) t.close();
            try {
                session.close();
            } catch (OrtException ignored) {
            }
        }
    }

    private static final class Piece {
        final int start, count;
        final float[] x, y, z, s;
        final float[][] out;
        final CountDownLatch done;
        volatile boolean ok;

        Piece(int start, int count, float[] x, float[] y, float[] z, float[] s, float[][] out, CountDownLatch done) {
            this.start = start;
            this.count = count;
            this.x = x;
            this.y = y;
            this.z = z;
            this.s = s;
            this.out = out;
            this.done = done;
        }
    }
}
