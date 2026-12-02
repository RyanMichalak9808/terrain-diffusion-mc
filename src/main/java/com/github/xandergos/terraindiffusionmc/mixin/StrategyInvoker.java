package com.github.xandergos.terraindiffusionmc.mixin;

import net.minecraft.world.level.chunk.Configuration;
import net.minecraft.world.level.chunk.Strategy;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** The palette configuration vanilla picks for a palette of a given size (see {@link PalettedContainerInvoker}). */
@Mixin(Strategy.class)
public interface StrategyInvoker {
    @Invoker("getConfigurationForPaletteSize")
    Configuration ttd$configurationForPaletteSize(int size);
}
