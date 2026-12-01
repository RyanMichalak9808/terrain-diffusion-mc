package com.github.xandergos.terraindiffusionmc.overboost;

import com.github.xandergos.terraindiffusionmc.TerrainDiffusionMc;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

/** Where Overboost sites can be: the random-spread grid of the {@code terrain-diffusion-mc:overboost} structure set. */
public final class OverboostSites {
    private static final Logger LOG = LoggerFactory.getLogger(OverboostSites.class);
    public static final Identifier SET_ID = Identifier.fromNamespaceAndPath(TerrainDiffusionMc.MOD_ID, "overboost");
    private static volatile RandomSpreadStructurePlacement placement;
    private static volatile boolean structuresOn = true;
    private static volatile long seed;

    private OverboostSites() {
    }

    public static void bind(ServerLevel level) {
        seed = level.getSeed();
        structuresOn = level.getServer().getWorldGenSettings().options().generateStructures();
        StructureSet set = level.registryAccess().lookupOrThrow(Registries.STRUCTURE_SET).getValue(SET_ID);
        if (set != null && set.placement() instanceof RandomSpreadStructurePlacement p) {
            placement = p;
            LOG.info("Overboost sites: every {} chunks (separation {}), structures {}", p.spacing(), p.separation(), structuresOn ? "on" : "off");
        } else {
            placement = null;
            LOG.info("Overboost structure set missing or not random_spread; trails off");
        }
        OverboostPlanner.clearCache();
        Trails.clear();
    }

    public static boolean active() {
        return placement != null && structuresOn;
    }

    public static int spacing() {
        return placement == null ? 0 : placement.spacing();
    }

    /** Site chunks whose centre lies within {@code reach} blocks of the block (x, z). */
    public static List<ChunkPos> sitesNear(int x, int z, int reach) {
        List<ChunkPos> out = new ArrayList<>();
        RandomSpreadStructurePlacement p = placement;
        if (p == null) return out;
        int sp = p.spacing();
        int rc = (reach >> 4) + 2;
        int cx = x >> 4, cz = z >> 4;
        for (int rx = Math.floorDiv(cx - rc, sp); rx <= Math.floorDiv(cx + rc, sp); rx++) {
            for (int rz = Math.floorDiv(cz - rc, sp); rz <= Math.floorDiv(cz + rc, sp); rz++) {
                ChunkPos site = p.getPotentialStructureChunk(seed, rx * sp, rz * sp);
                double d = Math.hypot(site.getMiddleBlockX() - x, site.getMiddleBlockZ() - z);
                if (d <= reach) out.add(site);
            }
        }
        return out;
    }
}
