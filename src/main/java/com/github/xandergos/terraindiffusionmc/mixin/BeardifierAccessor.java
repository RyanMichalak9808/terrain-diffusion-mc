package com.github.xandergos.terraindiffusionmc.mixin;

import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.structure.pools.JigsawJunction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

/** Whether a chunk's beardifier (terrain adaptation around structures) has anything to do. */
@Mixin(Beardifier.class)
public interface BeardifierAccessor {
    @Accessor("pieces")
    List<Beardifier.Rigid> ttd$pieces();

    @Accessor("junctions")
    List<JigsawJunction> ttd$junctions();
}
