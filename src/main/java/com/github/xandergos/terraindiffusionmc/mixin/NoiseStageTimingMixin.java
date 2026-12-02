package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.telemetry.WorldgenTelemetry;
import com.github.xandergos.terraindiffusionmc.telemetry.WorldgenTelemetry.Stage;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSource;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Times the three parts of 26.3's terrain step for Terrain Diffusion chunks: the noise fill
 * (density, caves, aquifers), the material pass (surface blocks, deepslate, ore motherlodes, cave
 * lighting) and the carvers. Measurement only.
 */
@Mixin(NoiseBasedChunkGenerator.class)
public abstract class NoiseStageTimingMixin {

    private boolean terrainDiffusion$ours() {
        return ((ChunkGenerator) (Object) this).getBiomeSource() instanceof TerrainDiffusionBiomeSource;
    }

    @Inject(method = "doFill", at = @At("HEAD"))
    private void terrainDiffusion$fillStart(NoiseChunk noiseChunk, ChunkAccess chunk, CallbackInfo ci) {
        if (terrainDiffusion$ours()) WorldgenTelemetry.begin(Stage.NOISE);
    }

    @Inject(method = "doFill", at = @At("RETURN"))
    private void terrainDiffusion$fillEnd(NoiseChunk noiseChunk, ChunkAccess chunk, CallbackInfo ci) {
        if (terrainDiffusion$ours()) WorldgenTelemetry.end(Stage.NOISE, chunk.getPos());
    }

    @Inject(method = "buildSurface", at = @At("HEAD"))
    private void terrainDiffusion$surfaceStart(CallbackInfo ci) {
        if (terrainDiffusion$ours()) WorldgenTelemetry.begin(Stage.MATERIALS);
    }

    @Inject(method = "buildSurface", at = @At("RETURN"))
    private void terrainDiffusion$surfaceEnd(CallbackInfo ci) {
        if (terrainDiffusion$ours()) WorldgenTelemetry.end(Stage.MATERIALS, null);
    }

    @Inject(method = "generateCarvers", at = @At("HEAD"))
    private void terrainDiffusion$carversStart(CallbackInfo ci) {
        if (terrainDiffusion$ours()) WorldgenTelemetry.begin(Stage.CARVERS);
    }

    @Inject(method = "generateCarvers", at = @At("RETURN"))
    private void terrainDiffusion$carversEnd(CallbackInfo ci) {
        if (terrainDiffusion$ours()) WorldgenTelemetry.end(Stage.CARVERS, null);
    }
}
