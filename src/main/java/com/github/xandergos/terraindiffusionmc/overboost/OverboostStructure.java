package com.github.xandergos.terraindiffusionmc.overboost;

import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureType;

import java.util.Optional;

/**
 * {@code terrain-diffusion-mc:overboost}: one Overboost theme. All four themes share one structure
 * set, so each site is asked once per theme; {@link OverboostPlanner} decides the site's single
 * theme from the terrain and only the matching structure answers.
 */
public class OverboostStructure extends Structure {
    public static final MapCodec<OverboostStructure> CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
            settingsCodec(i),
            Codec.STRING.fieldOf("theme").forGetter(s -> s.theme.id)
    ).apply(i, (settings, theme) -> new OverboostStructure(settings, OverboostTheme.byId(theme))));

    final OverboostTheme theme;

    public OverboostStructure(StructureSettings settings, OverboostTheme theme) {
        super(settings);
        this.theme = theme;
    }

    @Override
    public StructureType<?> type() {
        return OverboostRegistry.STRUCTURE_TYPE;
    }

    /** The planner already chose the site from the terrain; vanilla's biome check would only disagree. */
    @Override
    public Optional<GenerationStub> findValidGenerationPoint(GenerationContext context) {
        return findGenerationPoint(context);
    }

    @Override
    protected Optional<GenerationStub> findGenerationPoint(GenerationContext context) {
        if (!TerrainDiffusionConfig.overboostEnabled()) return Optional.empty();
        int cx = context.chunkPos().x(), cz = context.chunkPos().z();
        if ((theme == OverboostTheme.UNDERLANDS_RUIN) != OverboostPlanner.underlandsSite(context.seed(), cx, cz)) {
            return Optional.empty();
        }
        OverboostPlanner.Plan plan = OverboostPlanner.plan(context.seed(), cx, cz,
                new ColumnProbe(context.chunkGenerator(), context.heightAccessor(), context.randomState()));
        if (plan.theme() != theme || plan.modules().isEmpty()) return Optional.empty();
        BlockPos start = new BlockPos(plan.centerX(), plan.anchorY(), plan.centerZ());
        return Optional.of(new GenerationStub(start, builder -> {
            for (Blueprint.Module m : plan.modules()) {
                builder.addPiece(new OverboostModulePiece(context.structureTemplateManager(), theme, m.name(),
                        new BlockPos(plan.cellMinX(m), plan.floorY(m), plan.cellMinZ(m)), m.rot()));
            }
            // Doorways go last so each chunk cuts them after placing the templates they pass through.
            for (Blueprint.Doorway d : Blueprint.doorways(plan.modules())) {
                int walkY = plan.anchorY() + Overboost.TIER * d.level() + 1;
                builder.addPiece(new OverboostDoorwayPiece(plan.originX() + d.minX(), plan.originZ() + d.minZ(),
                        plan.originX() + d.maxX(), plan.originZ() + d.maxZ(), walkY));
            }
        }));
    }

    /** Cavern floors from the chunk generator's own noise column (the real density, caves included). */
    record ColumnProbe(ChunkGenerator generator, LevelHeightAccessor heights, RandomState random)
            implements OverboostPlanner.CavernProbe {
        static final int MIN_HEADROOM = 14;

        @Override
        public int tallestFloor(int x, int z, int minY, int maxY) {
            NoiseColumn col = generator.getBaseColumn(x, z, heights, random);
            int bestFloor = Integer.MIN_VALUE, bestRun = 0, run = 0;
            for (int y = Math.max(minY, heights.getMinY() + 1); y <= Math.min(maxY, heights.getMaxY()); y++) {
                if (open(col.getBlock(y))) {
                    run++;
                } else {
                    run = 0;
                }
                if (run == 1 && !open(col.getBlock(y - 1))) {
                    // Measure the full air run above this floor.
                    int top = y;
                    while (top + 1 <= heights.getMaxY() && open(col.getBlock(top + 1))) top++;
                    int h = top - y + 1;
                    if (h >= MIN_HEADROOM && h > bestRun) {
                        bestRun = h;
                        bestFloor = y - 1;
                    }
                }
            }
            return bestFloor;
        }

        @Override
        public int floorNear(int x, int z, int nearY, int range) {
            NoiseColumn col = generator.getBaseColumn(x, z, heights, random);
            for (int d = 0; d <= range; d++) {
                for (int y : new int[]{nearY + d, nearY - d}) {
                    if (y - 1 <= heights.getMinY() || y + 3 > heights.getMaxY()) continue;
                    if (!open(col.getBlock(y - 1)) && open(col.getBlock(y)) && open(col.getBlock(y + 1)) && open(col.getBlock(y + 2))) {
                        return y - 1;
                    }
                }
            }
            return Integer.MIN_VALUE;
        }

        static boolean open(BlockState s) {
            return s.isAir();
        }
    }
}
