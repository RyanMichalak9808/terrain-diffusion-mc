package com.github.xandergos.terraindiffusionmc.underlands;

import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.RandomizableContainer;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.storage.loot.BuiltInLootTables;

/**
 * Post-decoration pass for Terrain Diffusion chunks: glow lichen on the host rock of exposed ore
 * motherlodes, and the Abyssal Vaults.
 */
public final class UnderlandsDecorator {
    private static final int LICHEN_ATTEMPTS = 192;
    /** About one chunk in this many that has an underlands floor gets a vault. */
    private static final int VAULT_RARITY = 56;

    private UnderlandsDecorator() {
    }

    public static void decorate(WorldGenLevel level, ChunkAccess chunk) {
        UnderlandsSeed seed = UnderlandsBackend.seed();
        if (seed == null) return;
        UnderlandsLayout layout = seed.layout;
        int cx = chunk.getPos().getMinBlockX();
        int cz = chunk.getPos().getMinBlockZ();
        RandomSource random = RandomSource.create(UnderlandsSeed.mix(seed.seed ^ (cx * 341873128712L) ^ (cz * 132897987541L)));
        if (TerrainDiffusionConfig.motherlodesEnabled()) lichen(level, chunk, layout, random, cx, cz);
        if (TerrainDiffusionConfig.abyssalVaultsEnabled() && random.nextInt(VAULT_RARITY) == 0) {
            AbyssalVault.tryPlace(level, layout, random, cx + 8, cz + 8);
        }
    }

    private static boolean isHostRock(BlockState s) {
        return s.is(Blocks.CALCITE) || s.is(Blocks.TUFF) || s.is(Blocks.SMOOTH_BASALT) || s.is(Blocks.GRANITE);
    }

    private static void lichen(WorldGenLevel level, ChunkAccess chunk, UnderlandsLayout layout, RandomSource random, int cx, int cz) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos side = new BlockPos.MutableBlockPos();
        int minY = layout.minY() + 6;
        for (int i = 0; i < LICHEN_ATTEMPTS; i++) {
            int x = cx + random.nextInt(16);
            int z = cz + random.nextInt(16);
            int top = chunk.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.OCEAN_FLOOR_WG, x & 15, z & 15) - 8;
            if (top <= minY) continue;
            int y = minY + random.nextInt(top - minY);
            pos.set(x, y, z);
            if (!level.getBlockState(pos).isAir()) continue;
            for (Direction d : Direction.values()) {
                side.setWithOffset(pos, d);
                if (isHostRock(level.getBlockState(side))) {
                    level.setBlock(pos, Blocks.GLOW_LICHEN.defaultBlockState().setValue(MultifaceBlock.getFaceProperty(d), true), 2);
                    break;
                }
            }
        }
    }

    /**
     * Abyssal Vault, first version: a sunken deepslate hall with two side wings and a sealed
     * treasury, built on an underlands cavern floor and propped up by pillars where the floor
     * dips. Built in code from vanilla blocks; refined in a later phase.
     */
    static final class AbyssalVault {
        private static final BlockState BRICKS = Blocks.DEEPSLATE_BRICKS.defaultBlockState();
        private static final BlockState TILES = Blocks.DEEPSLATE_TILES.defaultBlockState();
        private static final BlockState POLISHED = Blocks.POLISHED_DEEPSLATE.defaultBlockState();
        private static final BlockState CHISELED = Blocks.CHISELED_DEEPSLATE.defaultBlockState();
        private static final BlockState BLACKSTONE = Blocks.POLISHED_BLACKSTONE_BRICKS.defaultBlockState();
        private static final BlockState LIGHT = Blocks.OCHRE_FROGLIGHT.defaultBlockState();
        private static final BlockState SEA_LANTERN = Blocks.SEA_LANTERN.defaultBlockState();
        private static final BlockState AIR = Blocks.AIR.defaultBlockState();

        static boolean tryPlace(WorldGenLevel level, UnderlandsLayout layout, RandomSource random, int x, int z) {
            int floor = findFloor(level, layout, x, z);
            if (floor == Integer.MIN_VALUE) return false;
            // Hall 13x13, wings 7x7 east and west, treasury 7x5 north, entrance south.
            room(level, x - 6, floor, z - 6, x + 6, floor + 8, z + 6);
            room(level, x - 13, floor, z - 3, x - 7, floor + 5, z + 3);
            room(level, x + 7, floor, z - 3, x + 13, floor + 5, z + 3);
            room(level, x - 3, floor, z - 13, x + 3, floor + 5, z - 7);
            // Doorways (3 wide, 4 tall) through the shared walls, entrance in the south wall.
            clear(level, x - 7, floor + 1, z - 1, x - 6, floor + 4, z + 1);
            clear(level, x + 6, floor + 1, z - 1, x + 7, floor + 4, z + 1);
            clear(level, x - 1, floor + 1, z - 7, x + 1, floor + 4, z - 6);
            clear(level, x - 1, floor + 1, z + 6, x + 1, floor + 4, z + 6);
            // Pillars inside the hall and lights.
            for (int[] p : new int[][]{{-3, -3}, {3, -3}, {-3, 3}, {3, 3}}) {
                for (int y = floor + 1; y <= floor + 7; y++) set(level, x + p[0], y, z + p[1], y == floor + 4 ? CHISELED : POLISHED);
                set(level, x + p[0], floor, z + p[1], SEA_LANTERN);
            }
            set(level, x, floor + 8, z, LIGHT);
            set(level, x - 10, floor + 5, z, LIGHT);
            set(level, x + 10, floor + 5, z, LIGHT);
            set(level, x, floor + 5, z - 10, LIGHT);
            // Treasury chests.
            chest(level, random, x - 2, floor + 1, z - 12);
            chest(level, random, x + 2, floor + 1, z - 12);
            // Foundations down to the cavern floor.
            for (int dx = -13; dx <= 13; dx++) {
                for (int dz = -13; dz <= 6; dz++) {
                    boolean inside = (Math.abs(dx) <= 6 && Math.abs(dz) <= 6)
                            || (Math.abs(dx) >= 7 && Math.abs(dz) <= 3)
                            || (Math.abs(dx) <= 3 && dz <= -7);
                    if (!inside) continue;
                    for (int y = floor - 1; y > floor - 24 && y > layout.minY() + 5; y--) {
                        BlockPos p = new BlockPos(x + dx, y, z + dz);
                        BlockState s = level.getBlockState(p);
                        if (!s.isAir() && s.getFluidState().isEmpty()) break;
                        level.setBlock(p, (dx + dz) % 4 == 0 ? BLACKSTONE : BRICKS, 2);
                    }
                }
            }
            return true;
        }

        /** Highest underlands floor under (x, z) with at least 12 blocks of air above it. */
        static int findFloor(WorldGenLevel level, UnderlandsLayout layout, int x, int z) {
            BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
            int air = 0;
            for (int y = layout.topY(); y > layout.floorY(); y--) {
                BlockState s = level.getBlockState(p.set(x, y, z));
                if (s.isAir()) {
                    air++;
                } else {
                    if (air >= 12 && s.getFluidState().isEmpty()) return y;
                    air = 0;
                }
            }
            return Integer.MIN_VALUE;
        }

        private static void room(WorldGenLevel level, int x0, int y0, int z0, int x1, int y1, int z1) {
            for (int x = x0; x <= x1; x++) {
                for (int z = z0; z <= z1; z++) {
                    for (int y = y0; y <= y1; y++) {
                        boolean wallX = x == x0 || x == x1, wallZ = z == z0 || z == z1;
                        BlockState s;
                        if (y == y0) s = TILES;
                        else if (y == y1) s = BRICKS;
                        else if (wallX && wallZ) s = CHISELED;
                        else if (wallX || wallZ) s = y == y0 + 1 ? POLISHED : BRICKS;
                        else s = AIR;
                        set(level, x, y, z, s);
                    }
                }
            }
        }

        private static void clear(WorldGenLevel level, int x0, int y0, int z0, int x1, int y1, int z1) {
            for (int x = x0; x <= x1; x++) for (int y = y0; y <= y1; y++) for (int z = z0; z <= z1; z++) set(level, x, y, z, AIR);
        }

        private static void chest(WorldGenLevel level, RandomSource random, int x, int y, int z) {
            BlockPos p = new BlockPos(x, y, z);
            level.setBlock(p, Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, Direction.SOUTH), 2);
            RandomizableContainer.setBlockEntityLootTable(level, random, p, BuiltInLootTables.ANCIENT_CITY);
        }

        private static void set(WorldGenLevel level, int x, int y, int z, BlockState s) {
            level.setBlock(new BlockPos(x, y, z), s, 2);
        }
    }
}
