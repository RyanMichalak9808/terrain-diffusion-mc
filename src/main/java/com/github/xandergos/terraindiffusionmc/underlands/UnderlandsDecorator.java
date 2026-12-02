package com.github.xandergos.terraindiffusionmc.underlands;

import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import com.github.xandergos.terraindiffusionmc.overboost.vault.VaultBuilder;
import com.github.xandergos.terraindiffusionmc.telemetry.WorldgenTelemetry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;

/**
 * Post-decoration pass for Terrain Diffusion chunks: glow lichen on the host rock of exposed ore
 * motherlodes, and the Abyssal Vaults.
 */
public final class UnderlandsDecorator {
    private static final int LICHEN_ATTEMPTS = 192;
    /** About one chunk in this many that has an underlands floor gets a vault. */
    private static final int VAULT_RARITY = 56;
    /** Vaults may only start in chunks whose x and z are multiples of this. */
    private static final int VAULT_SPACING = 3;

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
        if (TerrainDiffusionConfig.abyssalVaultsEnabled() && rollVault(random, chunk.getPos().x(), chunk.getPos().z())) {
            // Overboost's vault assembler grows a modular vault over whatever open floor is here.
            VaultBuilder.Result built = VaultBuilder.tryPlace(level, layout, random.nextLong(), cx + 8, cz + 8);
            WorldgenTelemetry.vault(built, cx, cz);
        }
    }

    /**
     * Whether this chunk tries for a vault. A vault (up to 46 blocks across with its doorstep) can
     * only start in every third chunk along x and z, so two vaults never overlap even at high
     * rates; those chunks roll {@value #VAULT_SPACING}x{@value #VAULT_SPACING} times the base chance
     * of 1 in {@value #VAULT_RARITY}, scaled by {@code underlands.abyssal_vault_rate}, so the overall
     * number of vaults is the same as before 3.6.1.
     */
    static boolean rollVault(RandomSource random, int chunkX, int chunkZ) {
        double rate = TerrainDiffusionConfig.abyssalVaultRate();
        if (rate <= 0) return false;
        if (Math.floorMod(chunkX, VAULT_SPACING) != 0 || Math.floorMod(chunkZ, VAULT_SPACING) != 0) return false;
        return random.nextDouble() < rate * VAULT_SPACING * VAULT_SPACING / VAULT_RARITY;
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
}
