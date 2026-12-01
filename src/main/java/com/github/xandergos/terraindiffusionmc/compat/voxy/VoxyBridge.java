package com.github.xandergos.terraindiffusionmc.compat.voxy;

import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Entry point of the optional Voxy bridge.
 *
 * <p>Voxy is a client-side LOD renderer: it keeps its LODs in a store that lives in the game client,
 * and it fills that store from the chunks the client receives. A server cannot send Voxy anything a
 * vanilla server would not send. So this bridge only does work when Voxy runs in the same JVM as the
 * Minecraft server: single player, the host of a LAN world, or a dedicated server that runs a
 * server-side Voxy add-on which gives Voxy a store there. In those cases TTD writes far LODs
 * straight from the terrain model into that store, around each player, without generating chunks.</p>
 *
 * <p>This class never touches a Voxy type, so TTD loads and runs with Voxy absent. Only when
 * {@code voxy.enabled=true} and the {@code voxy} mod is loaded does it call {@link VoxyHooks}, which
 * is the only entry into the classes that link against Voxy. With the bridge off nothing is
 * registered and no LOD thread is ever created.</p>
 */
public final class VoxyBridge {
    private static final Logger LOG = LoggerFactory.getLogger("TTD-Voxy");
    static final String VOXY_MOD_ID = "voxy";

    private enum State { OFF_CONFIG, NOT_INSTALLED, FAILED, ACTIVE }

    private static volatile State state = State.OFF_CONFIG;
    private static volatile String failure = "";

    private VoxyBridge() {
    }

    /** Called once from the mod initializer. */
    public static void init() {
        if (!TerrainDiffusionConfig.voxyEnabled()) {
            state = State.OFF_CONFIG;
            LOG.info("Voxy bridge off (voxy.enabled=false): no hooks, no LOD threads");
            return;
        }
        if (!FabricLoader.getInstance().isModLoaded(VOXY_MOD_ID)) {
            state = State.NOT_INSTALLED;
            LOG.info("Voxy not installed; bridge idle");
            return;
        }
        try {
            VoxyHooks.register();
            state = State.ACTIVE;
            LOG.info("Voxy bridge on: TTD terrain fills Voxy LODs out to {} chunks on up to {} background thread(s)"
                            + " whenever Voxy runs in this game (single player or LAN host)",
                    TerrainDiffusionConfig.voxyRadiusChunks(), TerrainDiffusionConfig.voxyThreads());
        } catch (Throwable t) {
            // An incompatible Voxy version must never take the mod down with it.
            state = State.FAILED;
            failure = t.toString();
            LOG.warn("Voxy bridge could not hook into Voxy ({}); Voxy will only show chunks you have loaded", t.toString());
        }
    }

    /** One line for {@code /td-status}. */
    public static String status() {
        return switch (state) {
            case OFF_CONFIG -> "voxy=off";
            case NOT_INSTALLED -> "voxy=not installed";
            case FAILED -> "voxy=failed (" + failure + ")";
            case ACTIVE -> "voxy=on [" + VoxyHooks.status() + "]";
        };
    }
}
