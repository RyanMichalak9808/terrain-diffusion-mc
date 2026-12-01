package com.github.xandergos.terraindiffusionmc.compat.voxy;

import me.cortex.voxy.common.config.section.SectionSerializationStorage;
import me.cortex.voxy.common.config.section.SectionStorage;
import me.cortex.voxy.common.config.storage.inmemory.MemoryStorageBackend;
import me.cortex.voxy.commonImpl.VoxyCommon;
import me.cortex.voxy.commonImpl.VoxyInstance;
import me.cortex.voxy.commonImpl.WorldIdentifier;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Test hook only: with {@code -Dttd.voxy.devInstance=true} on a dedicated server (where Voxy itself
 * never creates an instance) this starts an in-memory Voxy instance, so the bridge can be exercised
 * headless and checked with {@code /td-voxy render}. Nothing is saved. Off by default and never
 * active in single player, where Voxy's own client instance is used.
 */
final class VoxyDevInstance extends VoxyInstance {
    private static final Logger LOG = LoggerFactory.getLogger("TTD-Voxy");
    private static boolean installed;

    private VoxyDevInstance() {
        super();
        this.setNumThreads(2);
    }

    @Override
    protected SectionStorage createStorage(WorldIdentifier identifier) {
        return new SectionSerializationStorage(new MemoryStorageBackend());
    }

    static void maybeInstall() {
        if (!Boolean.getBoolean("ttd.voxy.devInstance")) return;
        if (VoxyCommon.isAvailable()) {
            LOG.info("ttd.voxy.devInstance ignored: Voxy already has an instance factory here");
            return;
        }
        VoxyCommon.setInstanceFactory(VoxyDevInstance::new);
        installed = true;
        LOG.warn("Test-only in-memory Voxy instance enabled (ttd.voxy.devInstance=true)");
    }

    private static me.cortex.voxy.common.world.WorldEngine pinned;

    static void onServerStarted(MinecraftServer server) {
        if (!installed || VoxyCommon.getInstance() != null) return;
        VoxyCommon.createInstance();
        // Stand in for Voxy's renderer, which keeps its world open while a player is in it: pin the
        // overworld store so Voxy's idle cleaner does not close it between LOD batches.
        WorldIdentifier id = WorldIdentifier.of(server.overworld());
        if (id != null && VoxyCommon.getInstance() != null) pinned = VoxyCommon.getInstance().getOrCreate(id, true);
    }

    static boolean isInstalled() {
        return installed;
    }

    static void stopDevInstance() {
        if (!installed) return;
        if (pinned != null) {
            pinned.releaseRef();
            pinned = null;
        }
        VoxyCommon.shutdownInstance();
    }
}
