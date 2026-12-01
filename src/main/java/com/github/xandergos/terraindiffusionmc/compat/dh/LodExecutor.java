package com.github.xandergos.terraindiffusionmc.compat.dh;

import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The capped background pool that builds Distant Horizons LODs from TTD terrain.
 *
 * <p>Created lazily on the first LOD request, so a server without DH, or with the bridge off, never
 * starts a thread. The cap ({@code distant_horizons.threads}) also bounds how many LOD tiles can sit
 * in the single terrain inference queue at once, so LODs never starve real chunk generation for
 * more than a tile or two. Threads are low priority daemons and stop after 30 s idle.</p>
 */
final class LodExecutor {
    private static volatile ThreadPoolExecutor pool;
    private static final AtomicInteger THREAD_IDS = new AtomicInteger();

    static final AtomicLong done = new AtomicLong();
    static final AtomicLong failed = new AtomicLong();
    static final AtomicLong skipped = new AtomicLong();
    static final AtomicLong nanos = new AtomicLong();

    private LodExecutor() {
    }

    static ExecutorService get() {
        ThreadPoolExecutor p = pool;
        if (p != null && !p.isShutdown()) return p;
        synchronized (LodExecutor.class) {
            if (pool == null || pool.isShutdown()) {
                int threads = TerrainDiffusionConfig.distantHorizonsThreads();
                ThreadPoolExecutor created = new ThreadPoolExecutor(threads, threads, 30, TimeUnit.SECONDS,
                        new LinkedBlockingQueue<>(), r -> {
                            Thread t = new Thread(r, "TTD-DH-LOD-" + THREAD_IDS.incrementAndGet());
                            t.setDaemon(true);
                            t.setPriority(Thread.NORM_PRIORITY - 2);
                            return t;
                        });
                created.allowCoreThreadTimeOut(true);
                pool = created;
            }
            return pool;
        }
    }

    static void shutdown() {
        synchronized (LodExecutor.class) {
            if (pool != null) {
                // Drop queued requests but let running ones finish quietly (no interrupt), so DH does
                // not log a failed LOD for every task cut off at shutdown.
                pool.getQueue().clear();
                pool.shutdown();
                pool = null;
            }
        }
    }

    /** Whether the pool exists (for tests and status: it must not when the bridge is off). */
    static boolean started() {
        return pool != null;
    }

    static String stats() {
        ThreadPoolExecutor p = pool;
        long n = done.get();
        String avg = n == 0 ? "-" : String.format("%.1f ms", nanos.get() / 1e6 / n);
        return "lods " + n + " built, " + failed.get() + " failed, " + skipped.get() + " skipped, avg " + avg
                + (p == null ? ", pool idle" : ", pool " + p.getPoolSize() + "/" + p.getMaximumPoolSize()
                + " threads, " + p.getQueue().size() + " queued");
    }
}
