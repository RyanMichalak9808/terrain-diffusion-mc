package com.github.xandergos.terraindiffusionmc.underlands;

import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import com.github.xandergos.terraindiffusionmc.telemetry.WorldgenTelemetry;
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
        UnderlandsSeed seed = Turbine.seed();
        if (seed == null) return;
        WorldgenTelemetry.begin(WorldgenTelemetry.Stage.UNDERLANDS_DECOR);
        try {
            decorate(level, chunk, seed);
        } finally {
            WorldgenTelemetry.end(WorldgenTelemetry.Stage.UNDERLANDS_DECOR, chunk.getPos());
        }
    }

    private static void decorate(WorldGenLevel level, ChunkAccess chunk, UnderlandsSeed seed) {
        UnderlandsLayout layout = seed.layout;
        int cx = chunk.getPos().getMinBlockX();
        int cz = chunk.getPos().getMinBlockZ();
        RandomSource random = RandomSource.create(UnderlandsSeed.mix(seed.seed ^ (cx * 341873128712L) ^ (cz * 132897987541L)));
        if (TerrainDiffusionConfig.motherlodesEnabled()) lichen(level, chunk, layout, random, cx, cz);
        if (TerrainDiffusionConfig.abyssalVaultsEnabled() && rollVault(random)) {
            boolean placed = AbyssalVault.tryPlace(level, layout, random, cx + 8, cz + 8);
            WorldgenTelemetry.vault(placed, cx, cz);
        }
    }

    /**
     * Whether this chunk tries for a vault. {@code underlands.abyssal_vault_rate} scales the base
     * chance of 1 in {@value #VAULT_RARITY}; at exactly 1.0 the roll is the same as before 3.5.5, so
     * existing worlds keep their vault spots in new chunks.
     */
    static boolean rollVault(RandomSource random) {
        double rate = TerrainDiffusionConfig.abyssalVaultRate();
        if (rate <= 0) return false;
        if (rate == 1.0) return random.nextInt(VAULT_RARITY) == 0;
        return random.nextDouble() < rate / VAULT_RARITY;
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
     * Abyssal Vault: a sunken deepslate hall with two side wings and a treasury, built only where
     * an underlands cavern floor is flat and open across the whole footprint (3.5.4: before that it
     * checked one column, so vaults could hang over drops on 24-block stubs or sit inside the rock).
     * Foundations run down to the ground and the entrance gets a cleared doorstep.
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

        /** Most the ground may fall away under the footprint (pillars fill it). */
        static final int MAX_DROP = 10;
        /** Most the ground may rise into the footprint (the rooms clear it). */
        static final int MAX_BUMP = 2;
        /** Hall height above the floor; the wings and treasury are 5. */
        static final int HALL_HEIGHT = 8, WING_HEIGHT = 5;

        static boolean tryPlace(WorldGenLevel level, UnderlandsLayout layout, RandomSource random, int x, int z) {
            // Every floor under the centre column is a candidate, highest first: the first one where
            // the whole footprint is open cavern (not a ledge or a pocket in the rock) wins.
            // A few nearby centres are tried; all keep the footprint inside the 3x3 chunks that
            // decoration may write to.
            for (int[] o : new int[][]{{0, 0}, {4, -4}, {-4, 4}, {-4, -4}}) {
                int cx = x + o[0], cz = z + o[1];
                for (int floor : floorsUnder(level, layout, cx, cz)) {
                    if (fits(level, layout, cx, cz, floor)) {
                        build(level, layout, random, cx, cz, floor);
                        return true;
                    }
                }
            }
            return false;
        }

        static boolean inside(int dx, int dz) {
            return (Math.abs(dx) <= 6 && Math.abs(dz) <= 6)
                    || (Math.abs(dx) >= 7 && Math.abs(dx) <= 13 && Math.abs(dz) <= 3)
                    || (Math.abs(dx) <= 3 && dz <= -7 && dz >= -13);
        }

        private static int heightAt(int dx, int dz) {
            return Math.abs(dx) <= 6 && Math.abs(dz) <= 6 ? HALL_HEIGHT : WING_HEIGHT;
        }

        /**
         * Whether the vault fits at {@code floor}: across the footprint (and the doorstep south of
         * the entrance) the ground is within {@link #MAX_DROP} below and {@link #MAX_BUMP} above the
         * floor, and the rooms' volume is open air, so the vault neither hangs over a drop nor ends up
         * buried in the cavern wall.
         */
        static boolean fits(WorldGenLevel level, UnderlandsLayout layout, int x, int z, int floor) {
            if (floor - MAX_DROP <= layout.minY() + 5) return false;
            BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
            int samples = 0, blocked = 0;
            for (int dx = -13; dx <= 13; dx += 2) {
                for (int dz = -13; dz <= 10; dz += 2) {
                    boolean doorstep = dz > 6 && Math.abs(dx) <= 2;
                    if (!inside(dx, dz) && !doorstep) continue;
                    samples++;
                    int top = doorstep ? WING_HEIGHT - 1 : heightAt(dx, dz);
                    // The room volume must be open: solid only in the lowest MAX_BUMP blocks.
                    for (int y = floor + MAX_BUMP + 1; y <= floor + top; y++) {
                        if (!open(level.getBlockState(p.set(x + dx, y, z + dz)))) {
                            blocked++;
                            break;
                        }
                    }
                    // Ground close below.
                    boolean ground = false;
                    for (int y = floor + MAX_BUMP; y >= floor - MAX_DROP; y--) {
                        if (!open(level.getBlockState(p.set(x + dx, y, z + dz)))) {
                            ground = true;
                            break;
                        }
                    }
                    if (!ground) return false;
                }
            }
            // A stalagmite or two may poke into a room; walls of rock may not.
            return blocked * 20 <= samples;
        }

        private static boolean open(BlockState s) {
            return s.isAir() || s.canBeReplaced();
        }

        private static void build(WorldGenLevel level, UnderlandsLayout layout, RandomSource random, int x, int z, int floor) {
            // Hall 13x13, wings 7x7 east and west, treasury 7x5 north, entrance south.
            room(level, x - 6, floor, z - 6, x + 6, floor + HALL_HEIGHT, z + 6);
            room(level, x - 13, floor, z - 3, x - 7, floor + WING_HEIGHT, z + 3);
            room(level, x + 7, floor, z - 3, x + 13, floor + WING_HEIGHT, z + 3);
            room(level, x - 3, floor, z - 13, x + 3, floor + WING_HEIGHT, z - 7);
            // Doorways (3 wide, 4 tall) through the shared walls, entrance in the south wall.
            clear(level, x - 7, floor + 1, z - 1, x - 6, floor + 4, z + 1);
            clear(level, x + 6, floor + 1, z - 1, x + 7, floor + 4, z + 1);
            clear(level, x - 1, floor + 1, z - 7, x + 1, floor + 4, z - 6);
            clear(level, x - 1, floor + 1, z + 6, x + 1, floor + 4, z + 6);
            // Doorstep: a paved, cleared approach so the entrance is never sealed by rock.
            clear(level, x - 2, floor + 1, z + 7, x + 2, floor + 4, z + 9);
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = 7; dz <= 9; dz++) set(level, x + dx, floor, z + dz, dz == 7 ? POLISHED : TILES);
            }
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
            // Foundations: every column under the floor and the doorstep is filled all the way down
            // to the cavern floor, so nothing is left hanging.
            BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
            for (int dx = -13; dx <= 13; dx++) {
                for (int dz = -13; dz <= 9; dz++) {
                    boolean doorstep = dz >= 7 && Math.abs(dx) <= 2;
                    if (!inside(dx, dz) && !doorstep) continue;
                    for (int y = floor - 1; y > layout.minY() + 5; y--) {
                        BlockState s = level.getBlockState(p.set(x + dx, y, z + dz));
                        if (!open(s) && s.getFluidState().isEmpty()) break;
                        level.setBlock(p, (dx + dz) % 4 == 0 ? BLACKSTONE : BRICKS, 2);
                    }
                }
            }
        }

        /** Underlands floors under (x, z) with at least 12 blocks of air above, highest first. */
        static int[] floorsUnder(WorldGenLevel level, UnderlandsLayout layout, int x, int z) {
            BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
            int[] found = new int[8];
            int n = 0;
            int air = 0;
            for (int y = layout.topY(); y > layout.floorY() && n < found.length; y--) {
                BlockState s = level.getBlockState(p.set(x, y, z));
                if (s.isAir()) {
                    air++;
                } else {
                    if (air >= 12 && s.getFluidState().isEmpty()) found[n++] = y;
                    air = 0;
                }
            }
            return java.util.Arrays.copyOf(found, n);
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
