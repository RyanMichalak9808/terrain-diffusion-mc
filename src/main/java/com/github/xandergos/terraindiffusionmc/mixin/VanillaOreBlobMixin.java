package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.underlands.VanillaOreBlobs;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.feature.AbstractOreFeature;
import net.minecraft.world.level.levelgen.feature.OreFeature;
import net.minecraft.world.level.levelgen.feature.ScatteredOreFeature;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * In Terrain Diffusion worlds the ore motherlodes replace most of vanilla's small ore blobs
 * ({@code ores.vanilla_blobs}). Blobs of plain rock (granite, dirt, gravel, tuff...) are untouched.
 */
@Mixin({OreFeature.class, ScatteredOreFeature.class})
public abstract class VanillaOreBlobMixin {
    @Inject(method = "place", at = @At("HEAD"), cancellable = true)
    private void terrainDiffusion$thinVanillaOres(WorldGenLevel level, ChunkGenerator chunkGenerator, RandomSource random,
                                                  BlockPos origin, CallbackInfoReturnable<Boolean> cir) {
        if (VanillaOreBlobs.skip((AbstractOreFeature) (Object) this, chunkGenerator, random)) cir.setReturnValue(false);
    }
}
