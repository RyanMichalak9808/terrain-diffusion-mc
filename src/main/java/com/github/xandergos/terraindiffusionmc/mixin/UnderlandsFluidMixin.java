package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.underlands.UnderlandsExclusionFunction;
import com.github.xandergos.terraindiffusionmc.underlands.UnderlandsLayout;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Vanilla turns every open space below y=-54 into lava (the global lava level, which in a vanilla
 * world is the bottom 10 blocks). Terrain Diffusion worlds reach down to y=-464, so the lava level
 * follows the world floor instead: 10 blocks above {@code min_y}, inside the solid floor buffer.
 * Only applies to noise settings that use the underlands aquifer exclusion.
 */
@Mixin(NoiseBasedChunkGenerator.class)
public abstract class UnderlandsFluidMixin {
    @Inject(method = "createFluidPicker", at = @At("RETURN"), cancellable = true)
    private static void terrainDiffusion$lavaAtWorldFloor(NoiseGeneratorSettings settings, CallbackInfoReturnable<Aquifer.FluidPicker> cir) {
        boolean ours = settings.aquifers().map(c -> c.exclusion() instanceof UnderlandsExclusionFunction).orElse(false);
        if (!ours) return;
        Aquifer.FluidStatus sea = new Aquifer.FluidStatus(settings.seaLevel(), settings.defaultFluid());
        cir.setReturnValue((x, y, z) -> {
            int lavaLevel = UnderlandsLayout.current().minY() + 10;
            return y < lavaLevel ? new Aquifer.FluidStatus(lavaLevel, Blocks.LAVA.defaultBlockState()) : sea;
        });
    }
}
