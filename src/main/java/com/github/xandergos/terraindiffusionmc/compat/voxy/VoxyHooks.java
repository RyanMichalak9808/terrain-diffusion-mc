package com.github.xandergos.terraindiffusionmc.compat.voxy;

import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSource;
import me.cortex.voxy.commonImpl.VoxyCommon;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

/**
 * Links the bridge to Voxy and to the server tick. Once a second it checks whether a Voxy instance is
 * running in this JVM (Voxy creates one when the local player joins a world) and, if so, hands the
 * overworld players' positions to {@link VoxyLodFeeder}, which queues LOD columns around them.
 */
final class VoxyHooks {
    private static final Logger LOG = LoggerFactory.getLogger("TTD-Voxy");
    private static final int TICK_INTERVAL = 20;

    private static volatile VoxyLodFeeder feeder;
    private static volatile boolean voxySeen;
    private static int tick;

    private VoxyHooks() {
    }

    static void register() {
        // Touch a Voxy class now, so a missing or renamed Voxy API fails here (and is reported) rather
        // than on the first server tick.
        LOG.info("Hooking Voxy {} (available={})", VoxyCommon.MOD_VERSION, VoxyCommon.isAvailable());
        VoxyDevInstance.maybeInstall();
        ServerTickEvents.END_SERVER_TICK.register(VoxyHooks::onTick);
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            VoxyLodFeeder f = feeder;
            feeder = null;
            if (f != null) f.close();
            VoxyDevInstance.stopDevInstance();
        });
        ServerLifecycleEvents.SERVER_STARTED.register(VoxyDevInstance::onServerStarted);
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                VoxyDebugCommands.register(dispatcher));
    }

    private static void onTick(MinecraftServer server) {
        if (++tick % TICK_INTERVAL != 0) return;
        ServerLevel overworld = server.overworld();
        if (overworld == null) return;
        if (!VoxyLodFeeder.voxyRunning()) {
            // The local player left (Voxy shut its instance down); keep the plan, drop queued work.
            VoxyLodFeeder f = feeder;
            if (f != null) f.pause();
            return;
        }
        if (!voxySeen) {
            voxySeen = true;
            LOG.info("Voxy instance found in this game; TTD terrain will fill its LODs");
        }
        VoxyLodFeeder f = feeder;
        if (f == null || f.level() != overworld) {
            if (!(overworld.getChunkSource().getGenerator().getBiomeSource() instanceof TerrainDiffusionBiomeSource)) {
                return;
            }
            if (f != null) f.close();
            f = new VoxyLodFeeder(overworld);
            feeder = f;
            LOG.info("Voxy LOD feeder attached to the overworld (seed {})", overworld.getSeed());
        }
        List<ServerPlayer> players = overworld.players();
        List<long[]> centers = new ArrayList<>(players.size());
        for (ServerPlayer p : players) {
            if (p.isSpectator() && p.getCamera() != p) continue;
            centers.add(new long[]{p.getBlockX(), p.getBlockZ()});
        }
        if (centers.isEmpty() && VoxyDevInstance.isInstalled()) {
            // Headless test server: fill around spawn as if a player stood there.
            var spawn = overworld.getLevelData().getRespawnData().pos();
            centers.add(new long[]{spawn.getX(), spawn.getZ()});
        }
        f.tick(centers, server.getPlayerList().getViewDistance());
    }

    static String status() {
        VoxyLodFeeder f = feeder;
        if (!VoxyLodFeeder.voxyRunning()) {
            return "no Voxy instance in this game (normal on a dedicated server)"
                    + (f == null ? "" : "; " + f.stats());
        }
        return f == null ? "Voxy running, no TTD overworld yet" : f.stats();
    }

    /** The active feeder, for the debug command. */
    static VoxyLodFeeder feeder() {
        return feeder;
    }
}
