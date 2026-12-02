package com.github.xandergos.terraindiffusionmc.overboost;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import com.github.xandergos.terraindiffusionmc.twinscroll.TwinScroll;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Overboost ({@code overboost_v1.onnx}): the TwinScroll channel that turns a local elevation patch,
 * a theme and a seeded latent field into a mega-structure blueprint.
 *
 * <p>The model is a small FP32 conditional U-Net (about 1.76M parameters, 7 MB) trained on CPU by
 * {@code tools/overboost/train.py}. Inputs and outputs, all with a fixed batch of {@link #BATCH}:</p>
 * <ul>
 *   <li>{@code elevation [8,1,32,32]}: ground sampled every 4 blocks over the 128x128 block patch,
 *   {@code clip((h - anchorY) / 6, -10, 10) / 10}</li>
 *   <li>{@code theme [8,4]}: one-hot {@link OverboostTheme}</li>
 *   <li>{@code latent [8,4,16,16]}: standard normal noise seeded from (worldSeed, chunkX, chunkZ)</li>
 *   <li>{@code module_logits [8,12,16,16]}, {@code rotation_logits [8,4,16,16]}, {@code level [8,1,16,16]}</li>
 * </ul>
 *
 * <p>The session runs on the GPU through {@link TwinScroll#addGpuProvider} (CUDA with the TwinScroll
 * arena settings, kept resident: nothing is offloaded between calls) or on ONNX Runtime's CPU
 * execution provider. A whole structure costs one batch, so the CPU path is fast enough to be the
 * fallback. At load a fixed probe batch is compared with the answer the exporter recorded, so a GPU
 * whose kernels disagree with the CPU (and would change blueprints) is noticed and dropped.</p>
 */
public final class Overboost {
    private static final Logger LOG = LoggerFactory.getLogger(Overboost.class);

    public static final String MODEL_FILE = TwinScroll.Channel.OVERBOOST.modelFile;
    static final String MODEL_RESOURCE = "/ttd/models/" + MODEL_FILE;
    static final String PROBE_RESOURCE = "/ttd/models/overboost_v1.probe.bin";

    public static final int BATCH = 8;
    public static final int GRID = 16;
    public static final int CELL = 8;
    public static final int SAMPLES = 32;
    public static final int LATENT = 4;
    public static final int CLASSES = 12;
    public static final int THEMES = 4;
    public static final int TIER = 6;

    private static final AtomicLong RUNS = new AtomicLong();
    private static final AtomicLong BLUEPRINTS = new AtomicLong();
    private static final AtomicLong NANOS = new AtomicLong();
    private static volatile Runner runner;
    private static volatile String failure;

    private Overboost() {
    }

    /** One blueprint request. */
    public record Input(float[] elevation, int theme, float[] latent) {
    }

    /** One blueprint answer, channel-major on the 16x16 grid (index {@code c * 256 + z * 16 + x}). */
    public record Output(float[] moduleLogits, float[] rotationLogits, float[] level) {
    }

    /** Runs the model over any number of requests, {@link #BATCH} at a time. */
    public static List<Output> run(List<Input> inputs) {
        Runner r = runner();
        List<Output> out = new ArrayList<>(inputs.size());
        for (int i = 0; i < inputs.size(); i += BATCH) {
            List<Input> part = inputs.subList(i, Math.min(inputs.size(), i + BATCH));
            long t0 = System.nanoTime();
            try {
                out.addAll(r.run(part));
            } catch (OrtException e) {
                if (!r.onGpu) throw new IllegalStateException("Overboost inference failed", e);
                LOG.warn("Overboost: GPU inference failed ({}); switching to the CPU execution provider", e.toString());
                r = fallBackToCpu();
                try {
                    out.addAll(r.run(part));
                } catch (OrtException e2) {
                    throw new IllegalStateException("Overboost inference failed", e2);
                }
            }
            NANOS.addAndGet(System.nanoTime() - t0);
            RUNS.incrementAndGet();
            BLUEPRINTS.addAndGet(part.size());
        }
        return out;
    }

    /** The latent field for one structure: standard normal, seeded only from the world seed and chunk. */
    public static float[] latent(long worldSeed, int chunkX, int chunkZ) {
        long h = worldSeed * 0x9E3779B97F4A7C15L;
        h ^= (long) chunkX * 0xC2B2AE3D27D4EB4FL;
        h = Long.rotateLeft(h, 31) ^ (long) chunkZ * 0x165667B19E3779F9L;
        h ^= 0x0BEB005700000001L;
        SplittableRandom rng = new SplittableRandom(h);
        float[] z = new float[LATENT * GRID * GRID];
        // Box-Muller on the SplittableRandom stream: fully specified, so every JVM gets the same field.
        for (int i = 0; i < z.length; i += 2) {
            double u1 = rng.nextDouble();
            double u2 = rng.nextDouble();
            double r = Math.sqrt(-2.0 * Math.log(1.0 - u1));
            z[i] = (float) (r * StrictMath.cos(2 * Math.PI * u2));
            if (i + 1 < z.length) z[i + 1] = (float) (r * StrictMath.sin(2 * Math.PI * u2));
        }
        return z;
    }

    public static String status() {
        if (failure != null) return "failed (" + failure + ")";
        Runner r = runner;
        if (r == null) return "idle";
        return r.provider + (r.probeNote == null ? "" : ", " + r.probeNote);
    }

    public static String stats() {
        long runs = RUNS.get();
        if (runs == 0) return "0 runs";
        return runs + " runs, " + BLUEPRINTS.get() + " blueprints, " + String.format("%.2f", NANOS.get() / 1e6 / runs) + " ms/batch";
    }

    static synchronized Runner runner() {
        if (runner != null) return runner;
        String backend = TerrainDiffusionConfig.overboostBackend();
        boolean wantGpu = !backend.equals("cpu")
                && (backend.equals("gpu") || TerrainDiffusionConfig.inferenceDevice().equals("gpu"));
        try {
            byte[] model = readResource(MODEL_RESOURCE);
            Runner r = new Runner(model, wantGpu);
            String probe = r.checkProbe();
            if (r.onGpu && probe != null && probe.startsWith("mismatch")) {
                LOG.warn("Overboost: GPU probe {}; using the CPU execution provider so blueprints stay stable", probe);
                r.close();
                r = new Runner(model, false);
                probe = r.checkProbe();
            }
            r.probeNote = probe;
            LOG.info("Overboost {} loaded on {} ({})", MODEL_FILE, r.provider, probe);
            runner = r;
            failure = null;
            return r;
        } catch (Exception e) {
            failure = e.toString();
            throw new IllegalStateException("Overboost model could not be loaded", e);
        }
    }

    private static synchronized Runner fallBackToCpu() {
        try {
            Runner old = runner;
            Runner r = new Runner(readResource(MODEL_RESOURCE), false);
            r.probeNote = "GPU failed at runtime";
            runner = r;
            if (old != null) old.close();
            return r;
        } catch (Exception e) {
            failure = e.toString();
            throw new IllegalStateException("Overboost CPU fallback failed", e);
        }
    }

    static byte[] readResource(String path) throws IOException {
        try (InputStream in = Overboost.class.getResourceAsStream(path)) {
            if (in == null) throw new IOException("missing resource " + path);
            return in.readAllBytes();
        }
    }

    /** The probe batch the exporter also ran (tools/overboost/probe.py): smooth trig patterns, no RNG. */
    static List<Input> probeInputs() {
        List<Input> list = new ArrayList<>(BATCH);
        for (int b = 0; b < BATCH; b++) {
            float[] e = new float[SAMPLES * SAMPLES];
            for (int i = 0; i < SAMPLES; i++) {
                for (int j = 0; j < SAMPLES; j++) {
                    e[i * SAMPLES + j] = (float) (0.6 * StrictMath.sin(0.3 * i + b) * StrictMath.cos(0.25 * j - b));
                }
            }
            float[] z = new float[LATENT * GRID * GRID];
            for (int c = 0; c < LATENT; c++) {
                for (int i = 0; i < GRID; i++) {
                    for (int j = 0; j < GRID; j++) {
                        z[(c * GRID + i) * GRID + j] = (float) (1.2 * StrictMath.sin(1.7 * i + 2.3 * j + 0.9 * c + 0.31 * b));
                    }
                }
            }
            list.add(new Input(e, b % THEMES, z));
        }
        return list;
    }

    // ------------------------------------------------------------------------------------------

    static final class Runner implements AutoCloseable {
        final OrtEnvironment env = OrtEnvironment.getEnvironment();
        final OrtSession session;
        final boolean onGpu;
        final String provider;
        volatile String probeNote;

        Runner(byte[] model, boolean wantGpu) throws OrtException {
            OrtSession.SessionOptions opts = new OrtSession.SessionOptions();
            opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
            opts.setMemoryPatternOptimization(true);
            String prov = "CPU (ONNX)";
            boolean gpu = false;
            if (wantGpu) {
                String gpuProvider = TwinScroll.addGpuProvider(opts,
                        com.github.xandergos.terraindiffusionmc.twinscroll.VramBudgetManager.budget().overboostBytes(), false);
                if (gpuProvider != null) {
                    prov = gpuProvider;
                    gpu = true;
                }
            }
            if (!gpu) opts.setIntraOpNumThreads(Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 2)));
            this.onGpu = gpu;
            this.provider = prov;
            this.session = env.createSession(model, opts);
        }

        synchronized List<Output> run(List<Input> part) throws OrtException {
            int plane = SAMPLES * SAMPLES;
            int lat = LATENT * GRID * GRID;
            float[] elev = new float[BATCH * plane];
            float[] theme = new float[BATCH * THEMES];
            float[] latent = new float[BATCH * lat];
            for (int b = 0; b < part.size(); b++) {
                Input in = part.get(b);
                System.arraycopy(in.elevation(), 0, elev, b * plane, plane);
                theme[b * THEMES + in.theme()] = 1f;
                System.arraycopy(in.latent(), 0, latent, b * lat, lat);
            }
            Map<String, OnnxTensor> feed = new HashMap<>();
            try {
                feed.put("elevation", OnnxTensor.createTensor(env, FloatBuffer.wrap(elev), new long[]{BATCH, 1, SAMPLES, SAMPLES}));
                feed.put("theme", OnnxTensor.createTensor(env, FloatBuffer.wrap(theme), new long[]{BATCH, THEMES}));
                feed.put("latent", OnnxTensor.createTensor(env, FloatBuffer.wrap(latent), new long[]{BATCH, LATENT, GRID, GRID}));
                try (OrtSession.Result result = session.run(feed)) {
                    float[] ml = flat(result, "module_logits");
                    float[] rl = flat(result, "rotation_logits");
                    float[] lv = flat(result, "level");
                    int cells = GRID * GRID;
                    List<Output> out = new ArrayList<>(part.size());
                    for (int b = 0; b < part.size(); b++) {
                        float[] m = new float[CLASSES * cells];
                        float[] r = new float[4 * cells];
                        float[] l = new float[cells];
                        System.arraycopy(ml, b * CLASSES * cells, m, 0, m.length);
                        System.arraycopy(rl, b * 4 * cells, r, 0, r.length);
                        System.arraycopy(lv, b * cells, l, 0, l.length);
                        out.add(new Output(m, r, l));
                    }
                    return out;
                }
            } finally {
                for (OnnxTensor t : feed.values()) t.close();
            }
        }

        private static float[] flat(OrtSession.Result result, String name) throws OrtException {
            OnnxTensor t = (OnnxTensor) result.get(name).orElseThrow(() -> new OrtException("missing output " + name));
            FloatBuffer fb = t.getFloatBuffer();
            float[] a = new float[fb.remaining()];
            fb.get(a);
            return a;
        }

        /** Compares the probe batch's module and rotation choices with the exporter's record. */
        String checkProbe() {
            byte[] expected;
            try {
                expected = readResource(PROBE_RESOURCE);
            } catch (IOException e) {
                return "no probe record";
            }
            try {
                List<Output> out = run(probeInputs());
                int cells = GRID * GRID;
                int same = 0, total = 0;
                for (int b = 0; b < BATCH; b++) {
                    for (int c = 0; c < cells; c++) {
                        int kind = Blueprint.argmax(out.get(b).moduleLogits(), CLASSES, cells, c);
                        int rot = Blueprint.argmax(out.get(b).rotationLogits(), 4, cells, c);
                        if (kind == (expected[b * cells + c] & 0xFF)) same++;
                        if (rot == (expected[BATCH * cells + b * cells + c] & 0xFF)) same++;
                        total += 2;
                    }
                }
                // Exact ties between two logits can flip between kernels; 99.5% agreement is the bar.
                return (same >= total * 0.995 ? "probe ok " : "mismatch ") + same + "/" + total;
            } catch (OrtException e) {
                return "mismatch: probe failed " + e.getMessage();
            }
        }

        @Override
        public void close() {
            try {
                session.close();
            } catch (OrtException ignored) {
            }
        }
    }
}
