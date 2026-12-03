package com.github.xandergos.terraindiffusionmc.overboost;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;

/**
 * A doorway cut between two Overboost modules that meet at the same floor level (see
 * {@link Blueprint#doorways}). Added after every module piece, so in each chunk it runs after the
 * templates it cuts through. Its box is the opening itself: 3 blocks of headroom above the floor.
 * Ladders and blocks with block entities (loot chests, barrels) are left standing.
 */
public class OverboostDoorwayPiece extends StructurePiece {
    public static final int HEIGHT = 3;

    public OverboostDoorwayPiece(int minX, int minZ, int maxX, int maxZ, int walkY) {
        super(OverboostRegistry.DOORWAY_PIECE, 0, new BoundingBox(minX, walkY, minZ, maxX, walkY + HEIGHT - 1, maxZ));
        this.setOrientation(null);
    }

    public OverboostDoorwayPiece(CompoundTag tag) {
        super(OverboostRegistry.DOORWAY_PIECE, tag);
    }

    @Override
    protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {
    }

    @Override
    public void postProcess(WorldGenLevel level, StructureManager structureManager, ChunkGenerator generator,
                            RandomSource random, BoundingBox chunkBB, ChunkPos chunkPos, BlockPos referencePos) {
        BoundingBox b = this.boundingBox;
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int x = b.minX(); x <= b.maxX(); x++) {
            for (int z = b.minZ(); z <= b.maxZ(); z++) {
                for (int y = b.minY(); y <= b.maxY(); y++) {
                    p.set(x, y, z);
                    if (!chunkBB.isInside(p)) continue;
                    BlockState s = level.getBlockState(p);
                    if (s.isAir() || s.hasBlockEntity() || s.getBlock() instanceof LadderBlock) continue;
                    level.setBlock(p, Blocks.AIR.defaultBlockState(), 2);
                }
            }
        }
    }
}
