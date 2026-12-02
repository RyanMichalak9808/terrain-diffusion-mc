package com.github.xandergos.terraindiffusionmc.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import net.minecraft.world.level.levelgen.densityfunction.DensitySamplerSet;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.material.MaterialRuleContext;
import net.minecraft.world.level.levelgen.material.MaterialSystem;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.util.Set;
import java.util.function.Function;

/** Package-private parts of the material rule context, for Turbine v3's fused material pass. */
@Mixin(MaterialRuleContext.class)
public interface MaterialRuleContextAccessor {
    @Invoker("<init>")
    static MaterialRuleContext ttd$create(MaterialSystem system, RandomState randomState, DensityVolume expectedVolume,
                                          DensitySamplerSet densitySamplers, Function<BlockPos, Holder<Biome>> biomeGetter,
                                          WorldGenerationContext context, @Nullable Set<Holder<Biome>> possibleBiomes) {
        throw new AssertionError();
    }

    @Invoker("updateXZ")
    void ttd$updateXZ(int blockX, int blockZ, int surfaceGradientX, int surfaceGradientZ);

    @Invoker("updateY")
    void ttd$updateY(int stoneDepthAbove, int stoneDepthBelow, int waterHeight, int blockY);
}
