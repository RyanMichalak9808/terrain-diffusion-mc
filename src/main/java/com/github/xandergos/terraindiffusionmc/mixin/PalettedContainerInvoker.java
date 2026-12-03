package com.github.xandergos.terraindiffusionmc.mixin;

import net.minecraft.util.BitStorage;
import net.minecraft.world.level.chunk.Configuration;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Lets Turbine v3 build a section's block container around storage it already packed, instead of
 * going through {@code PalettedContainer.unpack}, which copies the packed longs twice more.
 */
@Mixin(PalettedContainer.class)
public interface PalettedContainerInvoker {
    @Invoker("<init>")
    @SuppressWarnings("rawtypes")
    static PalettedContainer ttd$create(Strategy strategy, Configuration configuration, BitStorage storage, Palette palette) {
        throw new AssertionError();
    }
}
