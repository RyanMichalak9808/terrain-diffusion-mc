/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Ported from Terrain Diffusion Horizons by LMaxRouterCN
 * (https://github.com/LMaxRouterCN/terrain-diffusion-horizons), file
 * src/main/java/com/lmaxrouter/terraindiffusionhorizons/dh/DhCompat.java.
 * Modified for Turbocharged Terrain Diffusion: Fabric 26.3 / Java 25, Distant Horizons 3.3.4,
 * terrain-only (the structure and feature lanes were not ported).
 */
package com.github.xandergos.terraindiffusionmc.compat.dh;

import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSource;
import com.seibel.distanthorizons.api.DhApi;
import com.seibel.distanthorizons.api.interfaces.world.IDhApiLevelWrapper;
import com.seibel.distanthorizons.api.methods.events.DhApiEventRegister;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiLevelLoadEvent;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiLevelUnloadEvent;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiEventParam;
import com.seibel.distanthorizons.api.objects.DhApiResult;
import net.minecraft.server.level.ServerLevel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The only bridge class that links against the Distant Horizons API: listens for DH level loads and
 * registers {@link TtdLodGenerator} as the world generator override for a Terrain Diffusion overworld.
 */
final class DhHooks {
    private static final Logger LOG = LoggerFactory.getLogger("TTD-DistantHorizons");
    private static volatile TtdLodGenerator current;

    private DhHooks() {
    }

    static void register() {
        DhApiEventRegister.on(DhApiLevelLoadEvent.class, new DhApiLevelLoadEvent() {
            @Override
            public void onLevelLoad(DhApiEventParam<DhApiLevelLoadEvent.EventParam> param) {
                try {
                    onLevel(param.value.levelWrapper);
                } catch (Throwable t) {
                    LOG.warn("Could not attach TTD terrain to a DH level: {}", t.toString());
                }
            }
        });
        DhApiEventRegister.on(DhApiLevelUnloadEvent.class, new DhApiLevelUnloadEvent() {
            @Override
            public void onLevelUnload(DhApiEventParam<DhApiLevelUnloadEvent.EventParam> param) {
                if ("minecraft:overworld".equals(param.value.levelWrapper.getDimensionName())) current = null;
            }
        });
        LOG.info("Listening for Distant Horizons level loads (DH {})", DhApi.getModVersion());
    }

    private static void onLevel(IDhApiLevelWrapper levelWrapper) {
        String dim = levelWrapper.getDimensionName();
        // The terrain model only describes the overworld.
        if (!"minecraft:overworld".equals(dim)) return;
        Object mc = levelWrapper.getWrappedMcObject();
        if (!(mc instanceof ServerLevel level)) {
            // A client-side level wrapper: the integrated or remote server owns generation.
            LOG.debug("[{}] not a server level ({}), DH keeps its own generator here", dim, mc);
            return;
        }
        if (!(level.getChunkSource().getGenerator().getBiomeSource() instanceof TerrainDiffusionBiomeSource)) {
            LOG.info("[{}] not a Terrain Diffusion world, DH keeps its own generator", dim);
            return;
        }
        TtdLodGenerator generator = new TtdLodGenerator(levelWrapper, level.getSeed());
        DhApiResult<Void> result = DhApi.worldGenOverrides.registerWorldGeneratorOverride(levelWrapper, generator);
        if (result.success) {
            current = generator;
            LOG.info("[{}] TTD terrain now feeds Distant Horizons LODs (seed {})", dim, level.getSeed());
        } else {
            LOG.warn("[{}] DH refused the TTD LOD generator: {}", dim, result.message);
        }
    }

    static String generatorStatus() {
        TtdLodGenerator g = current;
        return g == null ? "no TTD level attached" : "attached to overworld";
    }
}
