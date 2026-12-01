/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Ported from Terrain Diffusion Horizons by LMaxRouterCN
 * (https://github.com/LMaxRouterCN/terrain-diffusion-horizons), files
 * src/main/java/com/lmaxrouter/terraindiffusionhorizons/dh/TdDhWorldGenerator.java and
 * src/main/java/com/lmaxrouter/terraindiffusionhorizons/dh/TdLodTranslator.java.
 * Modified for Turbocharged Terrain Diffusion: Fabric 26.3 / Java 25 and Distant Horizons 3.3.4;
 * reads TTD's LocalTerrainProvider tiles (heightmap + biome indexes) instead of the fork-only river
 * data; runs on TTD's own capped LOD pool; terrain, sea and surface only (no structure, feature or
 * flower lanes).
 */
package com.github.xandergos.terraindiffusionmc.compat.dh;

import com.github.xandergos.terraindiffusionmc.biome.TerrainBiomeRegistry;
import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider.HeightmapData;
import com.github.xandergos.terraindiffusionmc.world.HeightConverter;
import com.github.xandergos.terraindiffusionmc.world.TerrainColumns;
import com.seibel.distanthorizons.api.DhApi;
import com.seibel.distanthorizons.api.enums.worldGeneration.EDhApiDistantGeneratorMode;
import com.seibel.distanthorizons.api.enums.worldGeneration.EDhApiWorldGenerationStep;
import com.seibel.distanthorizons.api.enums.worldGeneration.EDhApiWorldGeneratorReturnType;
import com.seibel.distanthorizons.api.interfaces.block.IDhApiBiomeWrapper;
import com.seibel.distanthorizons.api.interfaces.block.IDhApiBlockStateWrapper;
import com.seibel.distanthorizons.api.interfaces.override.worldGenerator.IDhApiWorldGenerator;
import com.seibel.distanthorizons.api.interfaces.world.IDhApiLevelWrapper;
import com.seibel.distanthorizons.api.objects.data.DhApiTerrainDataPoint;
import com.seibel.distanthorizons.api.objects.data.IDhApiFullDataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Builds Distant Horizons LOD data sources straight from the terrain model, skipping real chunk
 * generation: per column a stone body, a biome surface layer, sea water up to sea level (ice on
 * frozen water) and air above.
 *
 * <p>Only DH API detail level 0 is served (64 by 64 columns, one block each); DH downsamples coarser
 * levels itself. Each data source lies inside one terrain tile, so it reuses the tile the chunk
 * generator caches, and only one tile is fetched per data source. Tiles are requested at background
 * priority, so chunk generation near players always goes first in the inference queue.</p>
 *
 * <p>DH stores Y relative to the bottom of the world, so every Y here is {@code absoluteY - minY}.</p>
 */
final class TtdLodGenerator implements IDhApiWorldGenerator {
    private static final Logger LOG = LoggerFactory.getLogger("TTD-DistantHorizons");
    /** Same sea surface as the chunk generator's aquifers: water fills up to y=63. */
    private static final int SEA_TOP_ABS = 64;
    /** Blocks of biome surface material over the stone body (cliff faces below show stone). */
    private static final int SURFACE_DEPTH = 4;

    private final IDhApiLevelWrapper level;
    private final long expectedSeed;
    private final AtomicBoolean firstCallLogged = new AtomicBoolean();
    private final AtomicBoolean seedWarned = new AtomicBoolean();
    private final ConcurrentHashMap<String, IDhApiBlockStateWrapper> blocks = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, IDhApiBiomeWrapper> biomes = new ConcurrentHashMap<>();
    private volatile boolean closed;

    TtdLodGenerator(IDhApiLevelWrapper level, long worldSeed) {
        this.level = level;
        this.expectedSeed = worldSeed;
    }

    @Override
    public byte getSmallestDataDetailLevel() {
        return 0;
    }

    @Override
    public byte getLargestDataDetailLevel() {
        return 0;
    }

    /** A data source generator: without this DH would call generateChunks instead. */
    @Override
    public EDhApiWorldGeneratorReturnType getReturnType() {
        return EDhApiWorldGeneratorReturnType.API_DATA_SOURCES;
    }

    @Override
    public boolean runApiValidation() {
        return false;
    }

    /**
     * Runs on TTD's capped LOD pool, not on DH's pool, so {@code distant_horizons.threads} bounds how
     * much terrain inference DH can ask for at once.
     */
    @Override
    public CompletableFuture<Void> generateLod(int chunkPosMinX, int chunkPosMinZ, int posX, int posZ, byte detailLevel,
                                              IDhApiFullDataSource dataSource, EDhApiDistantGeneratorMode mode,
                                              ExecutorService dhPool, Consumer<IDhApiFullDataSource> resultConsumer) {
        if (closed) return CompletableFuture.completedFuture(null);
        return CompletableFuture.runAsync(() -> {
            long t0 = System.nanoTime();
            try {
                if (generate(posX, posZ, detailLevel, dataSource, mode)) {
                    resultConsumer.accept(dataSource);
                    LodExecutor.done.incrementAndGet();
                    LodExecutor.nanos.addAndGet(System.nanoTime() - t0);
                } else {
                    LodExecutor.skipped.incrementAndGet();
                }
            } catch (RuntimeException e) {
                LodExecutor.failed.incrementAndGet();
                throw e;
            }
        }, LodExecutor.get());
    }

    /** Fills the data source. False when the request is skipped (nothing is handed back to DH). */
    private boolean generate(int posX, int posZ, byte detailLevel, IDhApiFullDataSource ds, EDhApiDistantGeneratorMode mode) {
        int cols = ds.getWidthInDataColumns();
        if (firstCallLogged.compareAndSet(false, true)) {
            LOG.info("First LOD request: pos=({},{}) detail={} cols={} mode={}", posX, posZ, detailLevel, cols, mode);
        }
        if (detailLevel != 0 || mode == EDhApiDistantGeneratorMode.PRE_EXISTING_ONLY || closed) return false;
        // While the pipeline is switching seeds, wrong terrain is worse than none.
        if (LocalTerrainProvider.getSeed() != expectedSeed) {
            if (seedWarned.compareAndSet(false, true)) {
                LOG.warn("Terrain pipeline seed {} is not this world's seed {}; skipping LODs until it is",
                        LocalTerrainProvider.getSeed(), expectedSeed);
            }
            return false;
        }

        // Data source position unit = its side in blocks (64 at detail 0); columns are one block wide.
        int side = cols;
        int originX = posX * side;
        int originZ = posZ * side;

        int minY = level.getMinHeight();
        int maxRel = level.getMaxHeight() - minY;
        int seaTop = clamp(SEA_TOP_ABS - minY, 0, maxRel);
        int surfaceCap = TerrainColumns.MAX_SURFACE_Y;

        IDhApiBlockStateWrapper stone = block("minecraft:stone");
        IDhApiBlockStateWrapper water = block("minecraft:water");
        IDhApiBlockStateWrapper ice = block("minecraft:ice");
        IDhApiBlockStateWrapper air = DhApi.Delayed.wrapperFactory.getAirBlockStateWrapper();
        TerrainBiomeRegistry registry = TerrainBiomeRegistry.instance();

        int tileSize = TerrainDiffusionConfig.tileSize();
        int shift = Integer.numberOfTrailingZeros(tileSize);
        HeightmapData tile = null;
        int tileX = Integer.MIN_VALUE, tileZ = Integer.MIN_VALUE;
        List<DhApiTerrainDataPoint> points = new ArrayList<>(6);

        for (int z = 0; z < cols; z++) {
            int bz = originZ + z;
            for (int x = 0; x < cols; x++) {
                int bx = originX + x;
                int tx = (bx >> shift) << shift, tz = (bz >> shift) << shift;
                if (tile == null || tx != tileX || tz != tileZ) {
                    final int fx = tx, fz = tz;
                    // Background priority: a tile for a real chunk always runs before this one.
                    tile = LocalTerrainProvider.lowPriority(() ->
                            LocalTerrainProvider.getInstance().fetchHeightmap(fz, fx, fz + tileSize, fx + tileSize));
                    tileX = tx;
                    tileZ = tz;
                }
                int lx = bx - tileX, lz = bz - tileZ;
                int surfaceAbs = Math.min(HeightConverter.convertToMinecraftHeight(tile.heightmap[lz][lx]), surfaceCap);
                int solidTop = clamp(surfaceAbs - minY, 1, maxRel);
                String key = registry.keyForIndex(tile.biomeIds[lz][lx]);
                LodSurfaceMap.Style style = LodSurfaceMap.style(key);
                IDhApiBiomeWrapper biome = biome(key);
                boolean wet = solidTop < seaTop;
                IDhApiBlockStateWrapper top = block(wet ? style.underwater() : style.surface());
                if (top == null) top = stone;

                points.clear();
                int skin = Math.max(0, solidTop - SURFACE_DEPTH);
                if (skin > 0) points.add(point(0, skin, stone, biome));
                points.add(point(skin, solidTop, top, biome));
                int cover = solidTop;
                if (wet) {
                    if (style.iceCover() && seaTop - 1 > solidTop) {
                        points.add(point(solidTop, seaTop - 1, water, biome));
                        points.add(point(seaTop - 1, seaTop, ice, biome));
                    } else {
                        points.add(point(solidTop, seaTop, style.iceCover() ? ice : water, biome));
                    }
                    cover = seaTop;
                }
                if (cover < maxRel) points.add(point(cover, maxRel, air, biome));
                ds.setApiDataPointColumn(x, z, EDhApiWorldGenerationStep.SURFACE, points);
            }
        }
        return true;
    }

    private static DhApiTerrainDataPoint point(int bottom, int top, IDhApiBlockStateWrapper state, IDhApiBiomeWrapper biome) {
        return DhApiTerrainDataPoint.create((byte) 0, 0, 15, bottom, top, state, biome);
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : Math.min(v, hi);
    }

    private IDhApiBlockStateWrapper block(String id) {
        IDhApiBlockStateWrapper w = blocks.get(id);
        if (w != null) return w;
        try {
            w = DhApi.Delayed.wrapperFactory.getDefaultBlockStateWrapper(id, level);
        } catch (Exception e) {
            LOG.warn("No DH block wrapper for {}: {}", id, e.toString());
            return id.equals("minecraft:stone") ? null : block("minecraft:stone");
        }
        blocks.put(id, w);
        return w;
    }

    private IDhApiBiomeWrapper biome(String key) {
        String id = key != null ? key : "minecraft:plains";
        IDhApiBiomeWrapper w = biomes.get(id);
        if (w != null) return w;
        try {
            w = DhApi.Delayed.wrapperFactory.getBiomeWrapper(id, level);
        } catch (Exception e) {
            if (id.equals("minecraft:plains")) throw new IllegalStateException("DH has no plains biome wrapper", e);
            w = biome("minecraft:plains");
        }
        biomes.put(id, w);
        return w;
    }

    @Override
    public void preGeneratorTaskStart() {
    }

    /** DH has no unregister call; it closes the override when the level unloads. */
    @Override
    public void close() {
        closed = true;
        blocks.clear();
        biomes.clear();
    }
}
