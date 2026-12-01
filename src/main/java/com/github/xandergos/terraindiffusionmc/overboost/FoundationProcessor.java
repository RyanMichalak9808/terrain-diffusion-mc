package com.github.xandergos.terraindiffusionmc.overboost;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * {@code terrain-diffusion-mc:foundation}: extends a template's bottom layer down to solid ground.
 *
 * <p>Every block on the template's lowest layer ({@code y == 0} in template space) whose block is in
 * {@code blocks} becomes the top of a column of the same block that runs down through air, water,
 * lava, snow, plants and leaves until it reaches real ground, at most {@code max_depth} blocks. So a
 * module sitting over a Scale 3-6 cliff edge or a bridge pier over a gorge stands on masonry instead
 * of floating. The extra blocks stay in the column of the block that made them, so the processor is
 * chunk-safe like any other. Usable from data packs:</p>
 *
 * <pre>{"processor_type": "terrain-diffusion-mc:foundation",
 *  "blocks": ["minecraft:stone_bricks"], "max_depth": 160}</pre>
 */
public record FoundationProcessor(List<Block> blocks, int maxDepth) implements StructureProcessor {
    public static final MapCodec<FoundationProcessor> CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
            BuiltInRegistries.BLOCK.byNameCodec().listOf().fieldOf("blocks").forGetter(FoundationProcessor::blocks),
            Codec.intRange(1, 2048).optionalFieldOf("max_depth", 160).forGetter(FoundationProcessor::maxDepth)
    ).apply(i, FoundationProcessor::new));

    @Override
    public MapCodec<? extends StructureProcessor> codec() {
        return CODEC;
    }

    @Override
    public StructureTemplate.StructureBlockInfo processBlock(LevelReader level, BlockPos targetPosition, BlockPos referencePos,
                                                             BlockPos templateRelativePos,
                                                             StructureTemplate.StructureBlockInfo processedBlockInfo,
                                                             StructurePlaceSettings settings) {
        return processedBlockInfo;
    }

    @Override
    public List<StructureTemplate.StructureBlockInfo> finalizeProcessing(ServerLevelAccessor level, BlockPos position, BlockPos referencePos,
                                                                       List<StructureTemplate.StructureBlockInfo> original,
                                                                       List<StructureTemplate.StructureBlockInfo> processed,
                                                                       StructurePlaceSettings settings) {
        Set<Block> wanted = new HashSet<>(blocks);
        List<StructureTemplate.StructureBlockInfo> extra = new ArrayList<>();
        for (int i = 0; i < processed.size() && i < original.size(); i++) {
            if (original.get(i).pos().getY() != 0) continue;
            StructureTemplate.StructureBlockInfo info = processed.get(i);
            if (!wanted.contains(info.state().getBlock())) continue;
            extendDown(level, info.pos(), info.state(), maxDepth, extra);
        }
        if (extra.isEmpty()) return processed;
        List<StructureTemplate.StructureBlockInfo> all = new ArrayList<>(processed.size() + extra.size());
        all.addAll(processed);
        all.addAll(extra);
        return all;
    }

    /** Adds blocks below {@code top} down to ground, at most {@code maxDepth}. */
    public static void extendDown(LevelReader level, BlockPos top, BlockState state, int maxDepth,
                                  List<StructureTemplate.StructureBlockInfo> out) {
        BlockPos.MutableBlockPos p = top.mutable();
        int minY = level.getMinY();
        for (int d = 1; d <= maxDepth; d++) {
            p.move(0, -1, 0);
            if (p.getY() <= minY) break;
            if (isGround(level.getBlockState(p))) break;
            out.add(new StructureTemplate.StructureBlockInfo(p.immutable(), state, null));
        }
    }

    /** Real ground: solid, not a plant, leaf, log, snow layer or fluid. */
    public static boolean isGround(BlockState s) {
        if (s.isAir() || !s.getFluidState().isEmpty() || s.canBeReplaced()) return false;
        if (s.is(BlockTags.LEAVES) || s.is(BlockTags.LOGS) || s.is(BlockTags.FLOWERS) || s.is(BlockTags.SAPLINGS)) return false;
        return s.isSolid();
    }
}
