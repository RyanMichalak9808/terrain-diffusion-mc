package com.github.xandergos.terraindiffusionmc.overboost;

import com.github.xandergos.terraindiffusionmc.TerrainDiffusionMc;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.levelgen.structure.StructureType;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceType;

/** Registers the Overboost structure type, module piece and foundation processor. */
public final class OverboostRegistry {
    public static StructureType<OverboostStructure> STRUCTURE_TYPE;
    public static StructurePieceType MODULE_PIECE;
    public static StructurePieceType DOORWAY_PIECE;

    private OverboostRegistry() {
    }

    public static void register() {
        STRUCTURE_TYPE = Registry.register(BuiltInRegistries.STRUCTURE_TYPE, id("overboost"), () -> OverboostStructure.CODEC);
        MODULE_PIECE = Registry.register(BuiltInRegistries.STRUCTURE_PIECE, id("overboost_module"),
                (StructurePieceType.StructureTemplateType) OverboostModulePiece::new);
        DOORWAY_PIECE = Registry.register(BuiltInRegistries.STRUCTURE_PIECE, id("overboost_doorway"),
                (StructurePieceType.ContextlessType) OverboostDoorwayPiece::new);
        Registry.register(BuiltInRegistries.STRUCTURE_PROCESSOR, id("foundation"), FoundationProcessor.CODEC);
    }

    static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath(TerrainDiffusionMc.MOD_ID, path);
    }
}
