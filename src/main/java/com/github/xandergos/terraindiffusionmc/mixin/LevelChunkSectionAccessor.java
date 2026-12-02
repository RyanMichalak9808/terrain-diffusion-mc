package com.github.xandergos.terraindiffusionmc.mixin;

import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Lets Turbine v2 swap in a section's block container built directly from GPU output. */
@Mixin(LevelChunkSection.class)
public interface LevelChunkSectionAccessor {
    @Mutable
    @Accessor("states")
    void ttd$setStates(PalettedContainer<BlockState> states);
}
