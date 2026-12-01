package com.github.xandergos.terraindiffusionmc.compat.dh;

import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Entry point of the optional Distant Horizons bridge.
 *
 * <p>This class never touches a Distant Horizons type, so TTD loads and runs with DH absent. Only when
 * {@code distant_horizons.enabled=true} and the {@code distanthorizons} mod is loaded does it call
 * {@link DhHooks}, the one class that links against the DH API. With the bridge off nothing is
 * registered with DH or Fabric and no LOD thread is ever created.</p>
 */
public final class DistantHorizonsBridge {
    private static final Logger LOG = LoggerFactory.getLogger("TTD-DistantHorizons");
    static final String DH_MOD_ID = "distanthorizons";

    private enum State { OFF_CONFIG, NOT_INSTALLED, FAILED, ACTIVE }

    private static volatile State state = State.OFF_CONFIG;
    private static volatile String failure = "";

    private DistantHorizonsBridge() {
    }

    /** Called once from the mod initializer. */
    public static void init() {
        if (!TerrainDiffusionConfig.distantHorizonsEnabled()) {
            state = State.OFF_CONFIG;
            LOG.info("Distant Horizons bridge off (distant_horizons.enabled=false): no hooks, no LOD threads");
            return;
        }
        if (!FabricLoader.getInstance().isModLoaded(DH_MOD_ID)) {
            state = State.NOT_INSTALLED;
            LOG.info("Distant Horizons not installed; bridge idle");
            return;
        }
        try {
            DhHooks.register();
            ServerLifecycleEvents.SERVER_STOPPED.register(server -> LodExecutor.shutdown());
            state = State.ACTIVE;
            LOG.info("Distant Horizons bridge on: TTD terrain feeds DH LODs on up to {} background thread(s)",
                    TerrainDiffusionConfig.distantHorizonsThreads());
        } catch (Throwable t) {
            // An incompatible DH version must never take the mod down with it.
            state = State.FAILED;
            failure = t.toString();
            LOG.warn("Distant Horizons bridge could not hook into DH ({}); DH will generate LODs on its own", t.toString());
        }
    }

    /** One line for {@code /td-status}. */
    public static String status() {
        return switch (state) {
            case OFF_CONFIG -> "dh=off";
            case NOT_INSTALLED -> "dh=not installed";
            case FAILED -> "dh=failed (" + failure + ")";
            case ACTIVE -> "dh=on [" + DhHooks.generatorStatus() + "; " + LodExecutor.stats() + "]";
        };
    }
}
