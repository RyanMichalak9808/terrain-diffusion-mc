package com.github.xandergos.terraindiffusionmc.world;

import com.mojang.serialization.MapCodec;
import net.minecraft.util.Interval;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.DfRewriteRule;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;

/**
 * {@code terrain-diffusion-mc:terrain_diffusion}: terrain density from the generated heightmap,
 * {@code surfaceY - y}, positive (solid) below the surface and negative (air) above it.
 *
 * <p>Minecraft 26.3 compiles density functions into {@link DensitySampler}s that fill whole volumes.
 * The volume path computes each column's surface once and writes the Y run directly.
 */
public final class TerrainDiffusionDensityFunction implements DensityFunction {
    public static final TerrainDiffusionDensityFunction INSTANCE = new TerrainDiffusionDensityFunction();
    public static final MapCodec<TerrainDiffusionDensityFunction> CODEC = MapCodec.unit(INSTANCE);

    private TerrainDiffusionDensityFunction() {
    }

    @Override
    public DensitySampler compileSampler(CompileContext context) {
        return Sampler.INSTANCE;
    }

    @Override
    public DensityFunction rewriteChildren(DfRewriteRule rule) {
        return this;
    }

    @Override
    public Interval range() {
        return Interval.of(TerrainColumns.minRelativeDensity(), TerrainColumns.maxRelativeDensity());
    }

    @Override
    @Axes
    public int domainAxes() {
        return ALL_AXES;
    }

    @Override
    public MapCodec<? extends DensityFunction> codec() {
        return CODEC;
    }

    private enum Sampler implements DensitySampler {
        INSTANCE;

        @Override
        public float sampleValue(SamplerContext context, int blockX, int blockY, int blockZ) {
            return TerrainColumns.surfaceY(blockX, blockZ) - blockY;
        }

        @Override
        public void sampleVolume(SamplerContext context, DensityBuffer output, DensityVolume volume) {
            TerrainColumns.Cursor cursor = new TerrainColumns.Cursor();
            for (int z = 0; z < volume.sizeZ(); z++) {
                int blockZ = volume.blockZ(z);
                for (int x = 0; x < volume.sizeX(); x++) {
                    int surface = cursor.surfaceY(volume.blockX(x), blockZ);
                    for (int y = 0; y < volume.sizeY(); y++) {
                        output.set(volume.indexUnchecked(x, y, z), surface - volume.blockY(y));
                    }
                }
            }
        }
    }
}
