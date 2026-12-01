package com.github.xandergos.terraindiffusionmc.overboost;

import com.github.xandergos.terraindiffusionmc.TerrainDiffusionMc;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.TemplateStructurePiece;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockIgnoreProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;

import java.util.List;

/**
 * One Overboost module: an 8x8 template placed with its rotation, its bottom layer carried down to
 * rock by {@link FoundationProcessor}.
 */
public class OverboostModulePiece extends TemplateStructurePiece {
    private final String theme;

    public OverboostModulePiece(StructureTemplateManager manager, OverboostTheme theme, String module,
                                BlockPos cellMin, int rot) {
        super(OverboostRegistry.MODULE_PIECE, 0, manager, location(theme, module), location(theme, module).toString(),
                settings(theme.id, rotation(rot)), position(manager, location(theme, module), cellMin, rotation(rot)));
        this.theme = theme.id;
    }

    public OverboostModulePiece(StructureTemplateManager manager, CompoundTag tag) {
        super(OverboostRegistry.MODULE_PIECE, tag, manager,
                id -> settings(tag.getStringOr("Theme", "cliffside_fortress"),
                        tag.read("Rot", Rotation.LEGACY_CODEC).orElse(Rotation.NONE)));
        this.theme = tag.getStringOr("Theme", "cliffside_fortress");
    }

    static Identifier location(OverboostTheme theme, String module) {
        return Identifier.fromNamespaceAndPath(TerrainDiffusionMc.MOD_ID, theme.templatePrefix() + module);
    }

    static Rotation rotation(int rot) {
        return switch (rot & 3) {
            case 1 -> Rotation.CLOCKWISE_90;
            case 2 -> Rotation.CLOCKWISE_180;
            case 3 -> Rotation.COUNTERCLOCKWISE_90;
            default -> Rotation.NONE;
        };
    }

    /** Where the template origin goes so that its rotated footprint lands exactly on the cell. */
    static BlockPos position(StructureTemplateManager manager, Identifier id, BlockPos cellMin, Rotation rotation) {
        StructurePlaceSettings s = new StructurePlaceSettings().setRotation(rotation).setRotationPivot(BlockPos.ZERO);
        BoundingBox box = manager.getOrCreate(id).getBoundingBox(s, BlockPos.ZERO);
        return cellMin.offset(-box.minX(), 0, -box.minZ());
    }

    static StructurePlaceSettings settings(String theme, Rotation rotation) {
        return new StructurePlaceSettings()
                .setRotation(rotation)
                .setRotationPivot(BlockPos.ZERO)
                .addProcessor(BlockIgnoreProcessor.STRUCTURE_BLOCK)
                .addProcessor(new FoundationProcessor(foundationBlocks(theme), 192));
    }

    /** The bottom-layer blocks each theme's templates mark as foundation (see tools/overboost/build_modules.py). */
    static List<Block> foundationBlocks(String theme) {
        String[] ids = switch (theme) {
            case "mountain_temple" -> new String[]{"minecraft:stone_bricks", "minecraft:quartz_pillar"};
            case "valley_bridge" -> new String[]{"minecraft:stone_bricks"};
            case "underlands_ruin" -> new String[]{"minecraft:deepslate_tiles", "minecraft:polished_basalt"};
            default -> new String[]{"minecraft:cobbled_deepslate", "minecraft:spruce_log"};
        };
        return java.util.Arrays.stream(ids).map(i -> BuiltInRegistries.BLOCK.getValue(Identifier.parse(i))).toList();
    }

    @Override
    protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {
        super.addAdditionalSaveData(context, tag);
        tag.store("Rot", Rotation.LEGACY_CODEC, this.placeSettings.getRotation());
        tag.putString("Theme", theme);
    }

    @Override
    protected void handleDataMarker(String markerId, BlockPos position, ServerLevelAccessor level, RandomSource random, BoundingBox chunkBB) {
    }
}
