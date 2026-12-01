package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.overboost.TrailStamper;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSource;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Overboost switchback trails: paved before a Terrain Diffusion chunk's features, tidied after them. */
@Mixin(ChunkGenerator.class)
public abstract class OverboostTrailMixin {
    @Shadow
    public abstract BiomeSource getBiomeSource();

    /**
     * Plans the trails that can reach this chunk while it is still at the structure-starts step,
     * where blocking on terrain tiles is normal, so the feature step never waits on a plan.
     */
    @Inject(method = "createStructures", at = @At("HEAD"))
    private void terrainDiffusion$warmTrails(net.minecraft.core.RegistryAccess registryAccess,
                                             net.minecraft.world.level.chunk.ChunkGeneratorStructureState state,
                                             StructureManager structureManager, ChunkAccess chunk,
                                             net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager templates,
                                             net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension,
                                             CallbackInfo ci) {
        if (getBiomeSource() instanceof TerrainDiffusionBiomeSource) TrailStamper.warm(state.getLevelSeed(), chunk.getPos());
    }

    @Inject(method = "applyBiomeDecoration", at = @At("HEAD"))
    private void terrainDiffusion$paveTrails(WorldGenLevel level, ChunkAccess chunk, StructureManager structureManager, CallbackInfo ci) {
        if (getBiomeSource() instanceof TerrainDiffusionBiomeSource) TrailStamper.stamp(level, chunk, false);
    }

    @Inject(method = "applyBiomeDecoration", at = @At("RETURN"))
    private void terrainDiffusion$tidyTrails(WorldGenLevel level, ChunkAccess chunk, StructureManager structureManager, CallbackInfo ci) {
        if (getBiomeSource() instanceof TerrainDiffusionBiomeSource) TrailStamper.stamp(level, chunk, true);
    }
}
