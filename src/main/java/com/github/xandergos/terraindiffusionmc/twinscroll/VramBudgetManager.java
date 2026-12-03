package com.github.xandergos.terraindiffusionmc.twinscroll;

import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Locale;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAccumulator;

/**
 * VRAM budget and GPU contention gate for every ONNX session TTD runs (Turbine v3 step 1).
 *
 * <h2>Budgets</h2>
 * {@code inference.diffusion.vram_limit_mb} and {@code inference.turbine.vram_limit_mb} cap each
 * family of sessions; when their sum is above {@code inference.total_vram_ceiling_mb} both are scaled
 * down by the same factor so the total fits. The Turbine cap is applied as CUDA {@code gpu_mem_limit}
 * on the Turbine and Overboost sessions (Overboost gets a quarter of it, at most 256 MB).
 *
 * <p>The diffusion sessions are created by the guarded {@code OnnxModel} loader, which must not
 * change (it is part of the cuDNN 8.9.7 setup that is known to work on Pascal cards). Their cap is
 * therefore only reserved in the ceiling arithmetic and reported, not enforced; the shared gate below
 * is what keeps their activations from overlapping with Turbine's.</p>
 *
 * <h2>Gate</h2>
 * A fair semaphore with {@code inference.gpu_concurrency} permits (default 1; 2 suits headless
 * pre-generation; 0 turns the gate off) wraps every diffusion and Turbine {@code session.run}, so
 * peak activation memory of two models never stacks on top of shaders and LOD mods. Wait time is
 * counted for the worldgen summary.
 *
 * <p>Everything here is plain Java around the existing ONNX Runtime 1.18 API: no native code is
 * loaded and no CUDA, cuDNN or ONNX Runtime file changes.</p>
 */
public final class VramBudgetManager {
    private static final Logger LOG = LoggerFactory.getLogger("TTD-TwinScroll");

    private static volatile Semaphore gate;
    private static volatile int permits = -1;

    private static final AtomicLong waits = new AtomicLong();
    private static final AtomicLong waitNanos = new AtomicLong();
    private static final LongAccumulator waitMax = new LongAccumulator(Math::max, 0);
    private static final AtomicLong holds = new AtomicLong();
    private static final AtomicLong holdNanos = new AtomicLong();

    private VramBudgetManager() {
    }

    /** Effective per-family budgets after the ceiling is applied, in MB. */
    public record Budget(int diffusionMb, int turbineMb, int ceilingMb, boolean scaled) {
        public long turbineBytes() {
            return (long) turbineMb << 20;
        }

        /** Overboost is tiny (7 MB of weights); it gets a slice of the Turbine budget. */
        public long overboostBytes() {
            return (long) Math.max(64, Math.min(256, turbineMb / 4)) << 20;
        }
    }

    public static Budget budget() {
        int diffusion = TerrainDiffusionConfig.diffusionVramLimitMb();
        int turbine = TerrainDiffusionConfig.turbineVramLimitMb();
        int ceiling = TerrainDiffusionConfig.totalVramCeilingMb();
        if (ceiling > 0 && diffusion + turbine > ceiling) {
            double f = (double) ceiling / (diffusion + turbine);
            return new Budget((int) Math.floor(diffusion * f), (int) Math.floor(turbine * f), ceiling, true);
        }
        return new Budget(diffusion, turbine, ceiling, false);
    }

    /** Logs the budget once per (re)configuration. */
    public static void logBudget() {
        Budget b = budget();
        LOG.info("VRAM budget: Turbine/Overboost {} MB (enforced as gpu_mem_limit), diffusion {} MB (reserved only: the guarded "
                        + "diffusion loader keeps its own settings), ceiling {} MB{}; GPU gate {} permit(s); CUDA graphs {}",
                b.turbineMb(), b.diffusionMb(), b.ceilingMb(), b.scaled() ? " (both scaled down to fit the ceiling)" : "",
                gatePermits() == 0 ? "off," : gatePermits(), TerrainDiffusionConfig.cudaGraphs() ? "requested" : "off");
    }

    private static int gatePermits() {
        return TerrainDiffusionConfig.gpuConcurrency();
    }

    private static Semaphore gate() {
        int p = gatePermits();
        Semaphore g = gate;
        if (p != permits) {
            synchronized (VramBudgetManager.class) {
                if (p != permits) {
                    gate = g = p <= 0 ? null : new Semaphore(p, true);
                    permits = p;
                }
            }
        }
        return g;
    }

    /** A held gate permit; close it right after {@code session.run}. */
    public interface Permit extends AutoCloseable {
        @Override
        void close();
    }

    private static final Permit NONE = () -> {
    };

    /**
     * Blocks until a GPU permit is free. {@code onGpu=false} (CPU sessions) never waits. Always use in
     * try-with-resources around a single {@code session.run}.
     */
    /** Set on the inference thread while it runs a background (Distant Horizons LOD) tile. */
    private static final ThreadLocal<Boolean> BACKGROUND = ThreadLocal.withInitial(() -> Boolean.FALSE);
    /** Chunk work (Turbine batches, foreground tiles, Overboost) currently waiting for the gate. */
    private static final java.util.concurrent.atomic.AtomicInteger foregroundWaiting = new java.util.concurrent.atomic.AtomicInteger();
    private static final AtomicLong backgroundYields = new AtomicLong();

    /** Marks the calling thread's GPU runs as background work, which lets chunk work go first at the gate. */
    public static void setBackground(boolean background) {
        BACKGROUND.set(background);
    }

    public static Permit acquire(boolean onGpu) {
        if (!onGpu) return NONE;
        Semaphore g = gate();
        if (g == null) return NONE;
        long t0 = System.nanoTime();
        if (BACKGROUND.get()) {
            // Background LOD tiles step aside while any chunk work is waiting for the GPU.
            boolean yielded = false;
            while (true) {
                if (foregroundWaiting.get() > 0) {
                    yielded = true;
                    java.util.concurrent.locks.LockSupport.parkNanos(200_000L);
                    continue;
                }
                try {
                    if (g.tryAcquire(1, java.util.concurrent.TimeUnit.MILLISECONDS)) break;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    g.acquireUninterruptibly();
                    break;
                }
            }
            if (yielded) backgroundYields.incrementAndGet();
        } else {
            foregroundWaiting.incrementAndGet();
            try {
                g.acquireUninterruptibly();
            } finally {
                foregroundWaiting.decrementAndGet();
            }
        }
        long t1 = System.nanoTime();
        long w = t1 - t0;
        if (w > 50_000L) {
            waits.incrementAndGet();
            waitNanos.addAndGet(w);
            waitMax.accumulate(w);
        }
        return () -> {
            holds.incrementAndGet();
            holdNanos.addAndGet(System.nanoTime() - t1);
            g.release();
        };
    }

    /** The interval's gate activity for the worldgen summary, or null when nothing ran; resets it. */
    public static String intervalLine() {
        long h = holds.getAndSet(0);
        long hn = holdNanos.getAndSet(0);
        long w = waits.getAndSet(0);
        long wn = waitNanos.getAndSet(0);
        long wm = waitMax.getThenReset();
        long y = backgroundYields.getAndSet(0);
        if (h == 0) return null;
        return String.format(Locale.ROOT, "%d GPU runs, busy %d ms; %d waited avg %.1f ms, max %d ms%s",
                h, Math.round(hn / 1e6), w, w == 0 ? 0.0 : wn / 1e6 / w, Math.round(wm / 1e6),
                y == 0 ? "" : "; LOD tiles let chunk work go first " + y + "x");
    }
}
