package com.github.xandergos.terraindiffusionmc.overboost;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/** Trail cache per site, planned once on first request (never during a far lookup). */
public final class Trails {
    private static final Logger LOG = LoggerFactory.getLogger(Trails.class);
    private static final Map<Long, CompletableFuture<Optional<Trail>>> CACHE = new ConcurrentHashMap<>();

    private Trails() {
    }

    /**
     * Plans trails off the chunk workers. A trail's A* can expand 100k+ states (over a second on a
     * slow CPU); run inline it stalled a C2ME/worldgen worker at the structure-starts step. The
     * structure-starts step now only queues the plan here, and the feature step (several
     * statuses later) normally finds it done. A daemon thread at low priority so it yields to
     * generation and never keeps the JVM alive.
     */
    private static final java.util.concurrent.ExecutorService PLANNER = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "TTD-Trail-Planner");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY + 1);
        return t;
    });

    /** Queues {@link #get} on the planner thread unless the trail is already planned or queued. */
    public static void prefetch(OverboostPlanner.Plan plan) {
        if (plan.theme() == null || !plan.theme().surface || plan.approximate()) return;
        if (CACHE.containsKey(OverboostPlanner.key(plan.siteChunkX(), plan.siteChunkZ()))) return;
        PLANNER.execute(() -> get(plan));
    }

    static void clear() {
        CACHE.clear();
    }

    public static Trail get(OverboostPlanner.Plan plan) {
        if (plan.theme() == null || !plan.theme().surface || plan.approximate()) return null;
        long k = OverboostPlanner.key(plan.siteChunkX(), plan.siteChunkZ());
        CompletableFuture<Optional<Trail>> mine = new CompletableFuture<>();
        CompletableFuture<Optional<Trail>> f = CACHE.putIfAbsent(k, mine);
        if (f == null) {
            try {
                long t0 = System.nanoTime();
                SwitchbackPlanner.Settings s = SwitchbackPlanner.Settings.fromConfig();
                OverboostPlanner.Ground g = OverboostPlanner.terrainGround();
                SwitchbackPlanner.Route route = SwitchbackPlanner.route(plan, g, s);
                Trail trail = SwitchbackPlanner.build(plan, route, g, s);
                LOG.info("Overboost trail for {} at {},{}: {} ({} nodes, {} blocks, {} hairpins, {} expanded, {} ms)",
                        plan.theme().id, plan.centerX(), plan.centerZ(), route.note(), route.nodes().size(),
                        trail == null ? 0 : trail.length(), trail == null ? 0 : trail.hairpins, route.expanded(),
                        (System.nanoTime() - t0) / 1_000_000);
                mine.complete(Optional.ofNullable(trail));
            } catch (Throwable t) {
                LOG.warn("Overboost trail planning failed at {},{}: {}", plan.centerX(), plan.centerZ(), t.toString());
                mine.complete(Optional.empty());
            }
            if (CACHE.size() > 4096) CACHE.clear();
            f = mine;
        }
        return f.join().orElse(null);
    }
}
