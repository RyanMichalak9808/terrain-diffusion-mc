package com.github.xandergos.terraindiffusionmc.underlands;

import com.github.xandergos.terraindiffusionmc.mixin.LevelChunkSectionAccessor;
import com.github.xandergos.terraindiffusionmc.mixin.PalettedContainerInvoker;
import com.github.xandergos.terraindiffusionmc.mixin.StrategyInvoker;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.Configuration;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.LongStream;

/**
 * Writes a {@link TurbineV2Kernel.Column} into a proto chunk without {@code setBlockState}:
 * <ul>
 *   <li>all-air sections are left alone (new sections are already air);</li>
 *   <li>uniform sections get a single-value palette container (no per-block work);</li>
 *   <li>mixed sections get their palette storage packed directly from the uint8 ids (at most four
 *   block states, so 4 bits per block, 16 per long, Minecraft's own layout);</li>
 *   <li>block counts are recomputed from the palette, and the two worldgen heightmaps are set from
 *   the kernel's per-column tops.</li>
 * </ul>
 * Sections are swapped in under the same acquire/release discipline vanilla's fill uses.
 */
public final class ChunkColumnWriter {
    private static final Strategy<BlockState> STRATEGY = Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY);
    private static final BlockState[] STATES = {
            Blocks.AIR.defaultBlockState(), Blocks.STONE.defaultBlockState(),
            Blocks.WATER.defaultBlockState(), Blocks.LAVA.defaultBlockState()};

    private ChunkColumnWriter() {
    }

    public record Stats(int uniform, int mixed, int skipped) {
    }

    public static Stats write(ChunkAccess chunk, TurbineV2Kernel.Column col, int minY) {
        int uniform = 0, mixed = 0, skipped = 0;
        byte[] ids = col.ids;
        for (int s = 0; s < col.sections; s++) {
            int u = col.uniform[s];
            LevelChunkSection section = chunk.getSection(chunk.getSectionIndex(minY + s * 16));
            if (u == TurbineV2Kernel.AIR) {
                skipped++;
                continue;
            }
            PalettedContainer<BlockState> states;
            if (!section.hasOnlyAir()) {
                // Not a fresh section (should not happen at this stage): write block by block.
                PalettedContainer<BlockState> c = section.getStates();
                int base = s << 12;
                for (int i = 0; i < 4096; i++) {
                    c.getAndSetUnchecked(i & 15, i >> 8, (i >> 4) & 15, STATES[ids[base + i]]);
                }
                section.recalcBlockCounts();
                mixed++;
                continue;
            }
            if (u > 0) {
                states = new PalettedContainer<>(STATES[u], STRATEGY);
                uniform++;
            } else {
                states = pack(ids, s << 12);
                mixed++;
            }
            PalettedContainer<BlockState> old = section.getStates();
            old.release();
            ((LevelChunkSectionAccessor) section).ttd$setStates(states);
            states.acquire();
            section.recalcBlockCounts();
        }

        Heightmap worldSurface = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG);
        Heightmap oceanFloor = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.OCEAN_FLOOR_WG);
        short[] hm = col.heightmaps;
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int ws = hm[z * 16 + x], of = hm[256 + z * 16 + x];
                if (ws > TurbineV2Kernel.NO_HEIGHT) worldSurface.update(x, ws - 1, z, STATES[idAt(ids, ws - 1 - minY, x, z)]);
                if (of > TurbineV2Kernel.NO_HEIGHT) oceanFloor.update(x, of - 1, z, STATES[TurbineV2Kernel.STONE]);
            }
        }
        return new Stats(uniform, mixed, skipped);
    }

    private static int idAt(byte[] ids, int row, int x, int z) {
        return ids[((row >> 4) << 12) | ((row & 15) << 8) | (z << 4) | x];
    }

    /** Packs one mixed section (ids 0..3) into a 4-bit linear palette container. */
    private static PalettedContainer<BlockState> pack(byte[] ids, int base) {
        int present = 0;
        for (int i = 0; i < 4096; i++) present |= 1 << ids[base + i];
        int[] index = new int[4];
        List<BlockState> palette = new ArrayList<>(4);
        for (int id = 0; id < 4; id++) {
            if ((present & (1 << id)) != 0) {
                index[id] = palette.size();
                palette.add(STATES[id]);
            }
        }
        // 2 to 4 distinct block states: Minecraft's block-state strategy stores those as a 4-bit linear palette.
        int bits = 4;
        int perLong = 64 / bits;
        int longs = (4096 + perLong - 1) / perLong;
        // A fresh array that becomes the section's storage: no thread-local scratch, no stream, no copies.
        long[] data = new long[longs];
        for (int i = 0; i < 4096; i++) {
            int cell = i / perLong;
            data[cell] |= (long) index[ids[base + i]] << ((i - cell * perLong) * bits);
        }
        return container(palette, data, bits);
    }

    /**
     * A block-state container over {@code data}, packed with {@code bits} per entry in palette order.
     * Takes ownership of {@code data} (it becomes the container's storage, so pass a fresh array).
     * Same result as {@code PalettedContainer.unpack}, minus the two copies of the longs that path
     * makes (stream to array, array to storage), which were a few percent of all worldgen allocation.
     */
    @SuppressWarnings("unchecked")
    public static PalettedContainer<BlockState> container(List<BlockState> palette, long[] data, int bits) {
        Configuration config = ((StrategyInvoker) STRATEGY).ttd$configurationForPaletteSize(palette.size());
        if (config.bitsInMemory() == bits && !config.alwaysRepack()) {
            Palette<BlockState> p = config.createPalette(STRATEGY, palette);
            return PalettedContainerInvoker.ttd$create(STRATEGY, config, new SimpleBitStorage(bits, 4096, data), p);
        }
        PalettedContainerRO.PackedData<BlockState> packed = new PalettedContainerRO.PackedData<>(
                palette, Optional.of(LongStream.of(data)), bits);
        return PalettedContainer.unpack(STRATEGY, packed).getOrThrow();
    }
}
