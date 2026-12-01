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
