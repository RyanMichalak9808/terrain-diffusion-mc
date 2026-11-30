package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.underlands.UnderlandsDecorator;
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

/** After the biome features of a Terrain Diffusion chunk: motherlode lichen and Abyssal Vaults. */
@Mixin(ChunkGenerator.class)
public abstract class UnderlandsDecorationMixin {
    @Shadow
    public abstract BiomeSource getBiomeSource();

    @Inject(method = "applyBiomeDecoration", at = @At("RETURN"))
    private void terrainDiffusion$decorateUnderlands(WorldGenLevel level, ChunkAccess chunk, StructureManager structureManager, CallbackInfo ci) {
        if (getBiomeSource() instanceof TerrainDiffusionBiomeSource) UnderlandsDecorator.decorate(level, chunk);
    }
}
