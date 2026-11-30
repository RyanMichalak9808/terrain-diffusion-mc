package com.github.xandergos.terraindiffusionmc.world;

import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import com.mojang.serialization.MapCodec;
import net.minecraft.util.Interval;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DfRewriteRule;
import net.minecraft.world.level.levelgen.densityfunction.generator.ConstantFunction;

/**
 * {@code terrain-diffusion-mc:noise_caves_enabled}: 1.0 when noise caves are on, 0.0 when they are off.
 * The shipped {@code cave_density} function tests it before evaluating the cave noises, so turning
 * caves off in the properties costs nothing per block.
 *
 * <p>Ported from Terrain Diffusion Plus (derekvawdrey/terrain-diffusion-plus, MIT) to the 26.3
 * density function API.</p>
 */
public final class NoiseCavesFlagDensityFunction implements DensityFunction {
    public static final NoiseCavesFlagDensityFunction INSTANCE = new NoiseCavesFlagDensityFunction();
    public static final MapCodec<NoiseCavesFlagDensityFunction> CODEC = MapCodec.unit(INSTANCE);

    private NoiseCavesFlagDensityFunction() {
    }

    private static float value() {
        return TerrainDiffusionConfig.noiseCavesEnabled() ? 1.0f : 0.0f;
    }

    @Override
    public DensitySampler compileSampler(CompileContext context) {
        return new ConstantFunction.Sampler(value());
    }

    @Override
    public DensityFunction rewriteChildren(DfRewriteRule rule) {
        return this;
    }

    @Override
    public Interval range() {
        return Interval.of(0.0f, 1.0f);
    }

    @Override
    @Axes
    public int domainAxes() {
        return NO_AXES;
    }

    @Override
    public MapCodec<? extends DensityFunction> codec() {
        return CODEC;
    }
}
