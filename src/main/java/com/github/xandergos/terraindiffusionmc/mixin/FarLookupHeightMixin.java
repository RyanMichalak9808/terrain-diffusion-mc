package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.world.ScaledAltitude;
import com.github.xandergos.terraindiffusionmc.world.TerrainColumns;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSource;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import org.apache.commons.lang3.mutable.MutableObject;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.OptionalInt;
import java.util.function.Predicate;

/**
 * Inside a structure search a surface-height probe is answered from the terrain heightmap instead
 * of evaluating the whole density column (2000+ blocks tall, with caves). The density function's
 * zero crossing is the surface, so the heightmap gives the same answer minus carving, which no
 * structure placement depends on. Ported from Terrain Diffusion Plus (MIT).
 */
@Mixin(NoiseBasedChunkGenerator.class)
public abstract class FarLookupHeightMixin {
    @Inject(method = "iterateNoiseColumn", at = @At("HEAD"), cancellable = true)
    private void terrainDiffusion$farLookupHeight(LevelHeightAccessor heightAccessor, RandomState randomState,
                                                   int x, int z, MutableObject<NoiseColumn> column,
                                                   Predicate<BlockState> stopPredicate,
                                                   CallbackInfoReturnable<OptionalInt> cir) {
        if (column != null || stopPredicate == null || !LocalTerrainProvider.inFarLookup()) return;
        ChunkGenerator self = (ChunkGenerator) (Object) this;
        if (!(self.getBiomeSource() instanceof TerrainDiffusionBiomeSource)) return;

        int surface = TerrainColumns.surfaceY(x, z);
        boolean stopsAtWater = stopPredicate.test(Blocks.WATER.defaultBlockState());
        int result = stopsAtWater ? Math.max(surface, ScaledAltitude.SEA_LEVEL + 1) : surface;
        result = Math.max(heightAccessor.getMinY(), Math.min(heightAccessor.getMaxY(), result));
        cir.setReturnValue(OptionalInt.of(result));
    }
}
