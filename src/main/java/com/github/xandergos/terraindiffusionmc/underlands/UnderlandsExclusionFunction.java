package com.github.xandergos.terraindiffusionmc.underlands;

import com.mojang.serialization.MapCodec;
import net.minecraft.util.Interval;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.DfRewriteRule;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;

/**
 * {@code terrain-diffusion-mc:underlands_exclusion}: the aquifer exclusion. Positive (no aquifer
 * flooding) from the bottom of the world up to 24 blocks above the underlands ceiling, otherwise
 * vanilla's constant -0.225.
 *
 * <p>Without it, the aquifer would fill parts of a 300-block cavern with stacked 40-block cells of
 * water and lava held up by floating barrier walls, and everything below y=-54 that floods would be
 * lava. The underlands get their lava from the rivers and falls of the material rule instead.</p>
 */
public final class UnderlandsExclusionFunction implements DensityFunction {
    public static final UnderlandsExclusionFunction INSTANCE = new UnderlandsExclusionFunction();
    public static final MapCodec<UnderlandsExclusionFunction> CODEC = MapCodec.unit(INSTANCE);

    private static final float VANILLA = -0.225f;

    private UnderlandsExclusionFunction() {
    }

    static float value(int blockY) {
        return blockY < UnderlandsLayout.current().topY() + 24 ? 1.0f : VANILLA;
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
        return Interval.of(VANILLA, 1.0f);
    }

    @Override
    @Axes
    public int domainAxes() {
        return AXIS_Y;
    }

    @Override
    public MapCodec<? extends DensityFunction> codec() {
        return CODEC;
    }

    private enum Sampler implements DensitySampler {
        INSTANCE;

        @Override
        public float sampleValue(SamplerContext context, int blockX, int blockY, int blockZ) {
            return value(blockY);
        }

        @Override
        public void sampleVolume(SamplerContext context, DensityBuffer output, DensityVolume volume) {
            for (int z = 0; z < volume.sizeZ(); z++) {
                for (int x = 0; x < volume.sizeX(); x++) {
                    for (int y = 0; y < volume.sizeY(); y++) {
                        output.set(volume.indexUnchecked(x, y, z), value(volume.blockY(y)));
                    }
                }
            }
        }
    }
}
