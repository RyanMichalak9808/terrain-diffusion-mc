package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSource;
import com.mojang.datafixers.util.Pair;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.Structure;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A structure search ({@code /locate structure}, a cartographer's explorer map, an eye of ender,
 * a dolphin's treasure hint) probes chunk after chunk over terrain nobody has generated. Inside
 * the search the terrain provider answers from the coarse map instead of building tiles.
 * Ported from Terrain Diffusion Plus (derekvawdrey/terrain-diffusion-plus, MIT).
 */
@Mixin(ChunkGenerator.class)
public abstract class ChunkGeneratorMixin {
    @Shadow
    public abstract BiomeSource getBiomeSource();

    @Inject(method = "findNearestMapStructure", at = @At("HEAD"))
    private void terrainDiffusion$beginFarLookup(ServerLevel level, HolderSet<Structure> structures, BlockPos pos,
                                                  int radius, boolean createReference,
                                                  CallbackInfoReturnable<Pair<BlockPos, Holder<Structure>>> cir) {
        if (getBiomeSource() instanceof TerrainDiffusionBiomeSource) LocalTerrainProvider.beginFarLookup();
    }

    @Inject(method = "findNearestMapStructure", at = @At("RETURN"))
    private void terrainDiffusion$endFarLookup(ServerLevel level, HolderSet<Structure> structures, BlockPos pos,
                                                int radius, boolean createReference,
                                                CallbackInfoReturnable<Pair<BlockPos, Holder<Structure>>> cir) {
        if (getBiomeSource() instanceof TerrainDiffusionBiomeSource) LocalTerrainProvider.endFarLookup();
    }
}
