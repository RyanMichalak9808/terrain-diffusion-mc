package com.github.xandergos.terraindiffusionmc.underlands;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import net.minecraft.util.Interval;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.DfRewriteRule;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;

import java.util.List;

/**
 * {@code terrain-diffusion-mc:underlands}: one output channel of the underlands field
 * ({@code cave}, {@code lode}, {@code lode_kind} or {@code river}).
 *
 * <p>Meant to be wrapped in {@code minecraft:interpolated} (cell 4x8x4) so the field is computed only
 * at cell corners, in whole-chunk volumes that go to the GPU in one batch.</p>
 */
public record UnderlandsDensityFunction(int channel) implements DensityFunction {
    private static final List<String> NAMES = List.of("cave", "lode", "lode_kind", "river");

    public static final MapCodec<UnderlandsDensityFunction> CODEC = Codec.STRING
            .comapFlatMap(name -> {
                int i = NAMES.indexOf(name);
                return i < 0 ? com.mojang.serialization.DataResult.error(() -> "unknown underlands channel " + name)
                        : com.mojang.serialization.DataResult.success(new UnderlandsDensityFunction(i));
            }, f -> NAMES.get(f.channel()))
            .fieldOf("channel");

    @Override
    public DensitySampler compileSampler(CompileContext context) {
        return new Sampler(channel);
    }

    @Override
    public DensityFunction rewriteChildren(DfRewriteRule rule) {
        return this;
    }

    @Override
    public Interval range() {
        return channel == UnderlandsFields.CAVE ? Interval.of(-1.5f, 1.5f) : Interval.of(-1.5f, 1.5f);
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

    private record Sampler(int channel) implements DensitySampler {
        @Override
        public void sampleVolume(SamplerContext context, DensityBuffer output, DensityVolume volume) {
            UnderlandsFields.fill(channel, output, volume);
        }

        @Override
        public float sampleValue(SamplerContext context, int blockX, int blockY, int blockZ) {
            DensityVolume one = new DensityVolume(1, 1, 1, blockX, blockY, blockZ);
            DensityBuffer buffer = DensityBuffer.createUnpooled(1);
            UnderlandsFields.fill(channel, buffer, one);
            return buffer.get(0);
        }
    }
}
