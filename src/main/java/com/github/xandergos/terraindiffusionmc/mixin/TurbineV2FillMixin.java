package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.underlands.TurbineV2;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSource;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Turbine v2: Terrain Diffusion chunks skip vanilla's per-block noise fill and get their terrain
 * written directly ({@link TurbineV2#fill}). Chunks next to terrain-adapting structures (a non-empty
 * beardifier) or blended with old chunks keep the vanilla fill, since those adjust the density.
 * The material pass (surface blocks, deepslate, ores, bedrock) and everything after it are vanilla.
 */
@Mixin(NoiseBasedChunkGenerator.class)
public abstract class TurbineV2FillMixin {
    @Unique
    private static final ThreadLocal<Boolean> TTD_ELIGIBLE = ThreadLocal.withInitial(() -> Boolean.FALSE);

    @Inject(method = "createNoiseChunk", at = @At("HEAD"))
    private void terrainDiffusion$checkEligible(ChunkAccess chunk, StructureManager structureManager, Blender blender,
                                                RandomState randomState, NoiseSettings noiseSettings,
                                                CallbackInfoReturnable<NoiseChunk> cir) {
        boolean ok = false;
        if (TurbineV2.enabled() && ((ChunkGenerator) (Object) this).getBiomeSource() instanceof TerrainDiffusionBiomeSource) {
            if (blender.isEmpty()) {
                Beardifier beard = Beardifier.forStructuresInChunk(structureManager, chunk.getPos());
                BeardifierAccessor a = (BeardifierAccessor) beard;
                ok = beard == Beardifier.EMPTY || (a.ttd$pieces().isEmpty() && a.ttd$junctions().isEmpty());
            }
            if (!ok) TurbineV2.countVanillaFallback();
        }
        TTD_ELIGIBLE.set(ok);
    }

    @Inject(method = "doFill", at = @At("HEAD"), cancellable = true)
    private void terrainDiffusion$turbineV2Fill(NoiseChunk noiseChunk, ChunkAccess chunk, CallbackInfo ci) {
        if (!TTD_ELIGIBLE.get()) return;
        TTD_ELIGIBLE.set(Boolean.FALSE);
        TurbineV2.fill(chunk, noiseChunk.volume());
        ci.cancel();
    }
}
