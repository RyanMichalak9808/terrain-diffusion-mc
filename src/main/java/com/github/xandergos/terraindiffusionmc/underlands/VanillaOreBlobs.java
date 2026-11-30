package com.github.xandergos.terraindiffusionmc.underlands;

import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSource;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.feature.AbstractOreFeature;
import net.minecraft.world.level.levelgen.feature.BlockReplacement;

/** Decides which vanilla ore blobs to skip in Terrain Diffusion worlds. */
public final class VanillaOreBlobs {
    private VanillaOreBlobs() {
    }

    public static boolean skip(AbstractOreFeature feature, ChunkGenerator generator, RandomSource random) {
        if (!(generator.getBiomeSource() instanceof TerrainDiffusionBiomeSource)) return false;
        if (!TerrainDiffusionConfig.motherlodesEnabled()) return false;
        String mode = TerrainDiffusionConfig.vanillaOreBlobs();
        if ("keep".equals(mode) || !placesOre(feature)) return false;
        if ("off".equals(mode)) return true;
        // reduced: keep one in four. Uses its own draw so the kept blobs stay deterministic.
        return random.nextInt(4) != 0;
    }

    private static boolean placesOre(AbstractOreFeature feature) {
        for (BlockReplacement r : feature.targetStates()) {
            String path = BuiltInRegistries.BLOCK.getKey(r.state().getBlock()).getPath();
            if (path.endsWith("_ore") || path.equals("ancient_debris")) return true;
        }
        return false;
    }
}
