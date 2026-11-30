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
 * {@code terrain-diffusion-mc:surface_level}: the generated surface Y of each column (no Y dependence).
 * Used as the noise router's {@code chunk_surface_level}, which aquifers, surface rules and
 * structure height checks read.
 */
public final class TerrainSurfaceLevelFunction implements DensityFunction {
    public static final TerrainSurfaceLevelFunction INSTANCE = new TerrainSurfaceLevelFunction();
    public static final MapCodec<TerrainSurfaceLevelFunction> CODEC = MapCodec.unit(INSTANCE);

    private TerrainSurfaceLevelFunction() {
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
        return Interval.of(TerrainColumns.MIN_SURFACE_Y, TerrainColumns.MAX_SURFACE_Y);
    }

    @Override
    @Axes
    public int domainAxes() {
        return AXIS_X | AXIS_Z;
    }

    @Override
    public MapCodec<? extends DensityFunction> codec() {
        return CODEC;
    }

    private enum Sampler implements DensitySampler {
        INSTANCE;

        @Override
        public float sampleValue(SamplerContext context, int blockX, int blockY, int blockZ) {
            return TerrainColumns.surfaceY(blockX, blockZ);
        }

        @Override
        public void sampleVolume(SamplerContext context, DensityBuffer output, DensityVolume volume) {
            TerrainColumns.Cursor cursor = new TerrainColumns.Cursor();
            for (int z = 0; z < volume.sizeZ(); z++) {
                int blockZ = volume.blockZ(z);
                for (int x = 0; x < volume.sizeX(); x++) {
                    float surface = cursor.surfaceY(volume.blockX(x), blockZ);
                    for (int y = 0; y < volume.sizeY(); y++) {
                        output.set(volume.indexUnchecked(x, y, z), surface);
                    }
                }
            }
        }
    }
}
