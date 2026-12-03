package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.underlands.TurbineV3Materials;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.BlockColumn;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import net.minecraft.world.level.levelgen.material.MaterialSystem;
import net.minecraft.world.level.levelgen.material.rule.MaterialRule;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Set;

/**
 * Turbine v3: for chunks Turbine v3 filled, the material pass (bedrock, ores, deepslate, surface
 * blocks) runs on the block array Turbine already produced instead of reading and writing the chunk
 * block by block ({@link TurbineV3Materials}). The rules themselves are vanilla's, unchanged.
 */
@Mixin(MaterialSystem.class)
public abstract class MaterialSystemMixin implements TurbineV3Materials.Extensions {
    @Shadow
    private void erodedBadlandsExtension(BlockColumn column, int blockX, int blockZ, int height, LevelHeightAccessor protoChunk) {
    }

    @Shadow
    private void frozenOceanExtension(int minSurfaceLevel, Biome surfaceBiome, BlockColumn column, BlockPos.MutableBlockPos blockPos,
                                      int blockX, int blockZ, int height) {
    }

    @Override
    public void ttd$erodedBadlands(BlockColumn column, int blockX, int blockZ, int height, LevelHeightAccessor protoChunk) {
        erodedBadlandsExtension(column, blockX, blockZ, height, protoChunk);
    }

    @Override
    public void ttd$frozenOcean(int minSurfaceLevel, Biome surfaceBiome, BlockColumn column, BlockPos.MutableBlockPos blockPos,
                                int blockX, int blockZ, int height) {
        frozenOceanExtension(minSurfaceLevel, surfaceBiome, column, blockPos, blockX, blockZ, height);
    }

    @Inject(method = "buildSurface", at = @At("HEAD"), cancellable = true)
    private void terrainDiffusion$fusedMaterials(RandomState randomState, BiomeManager biomeManager, WorldGenerationContext generationContext,
                                                 ChunkAccess protoChunk, NoiseChunk noiseChunk, MaterialRule ruleSource,
                                                 @Nullable Set<Holder<Biome>> possibleBiomes, CallbackInfo ci) {
        if (TurbineV3Materials.build((MaterialSystem) (Object) this, randomState, biomeManager, generationContext, protoChunk,
                noiseChunk, ruleSource, possibleBiomes)) {
            ci.cancel();
        }
    }

    @Inject(method = "buildSurface", at = @At("TAIL"))
    private void terrainDiffusion$verifyFusedMaterials(RandomState randomState, BiomeManager biomeManager, WorldGenerationContext generationContext,
                                                       ChunkAccess protoChunk, NoiseChunk noiseChunk, MaterialRule ruleSource,
                                                       @Nullable Set<Holder<Biome>> possibleBiomes, CallbackInfo ci) {
        TurbineV3Materials.verifyAfterVanilla(protoChunk);
    }
}
