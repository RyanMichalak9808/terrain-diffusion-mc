package com.github.xandergos.terraindiffusionmc.compat.voxy;

import com.github.xandergos.terraindiffusionmc.biome.TerrainBiomeRegistry;
import com.github.xandergos.terraindiffusionmc.compat.dh.LodSurfaceMap;
import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider.HeightmapData;
import com.github.xandergos.terraindiffusionmc.world.HeightConverter;
import com.github.xandergos.terraindiffusionmc.world.TerrainColumns;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import me.cortex.voxy.common.world.WorldEngine;
import me.cortex.voxy.common.world.WorldSection;
import me.cortex.voxy.common.world.other.Mapper;
import me.cortex.voxy.common.world.service.VoxelIngestService;
import me.cortex.voxy.commonImpl.VoxyCommon;
import me.cortex.voxy.commonImpl.VoxyInstance;
import me.cortex.voxy.commonImpl.WorldIdentifier;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Writes LODs built from the terrain model into Voxy's store around each player.
 *
 * <p>The unit of work is one Voxy level-0 column: 32 by 32 blocks (2 by 2 chunks), the footprint
 * of one Voxy section. Columns are visited ring by ring outward from each player, starting just past
 * the server view distance (closer chunks reach Voxy as real chunks anyway) and ending at
 * {@code voxy.radius}. Each column becomes ordinary 16x16x16 chunk sections (stone body, a biome
 * surface layer, sea water and ice, the same model as the Distant Horizons bridge) that are handed
 * to Voxy's own ingest service, so Voxy builds its coarser levels and saves them as usual.</p>
 *
 * <p>Real data always wins: before writing a chunk the feeder looks at what Voxy already holds there,
 * and if any block is present (a chunk the player has seen, or an LOD from an earlier session) the
 * chunk is left alone. Chunks loaded later replace the LOD, because Voxy ingests them over it.</p>
 */
final class VoxyLodFeeder {
    private static final Logger LOG = LoggerFactory.getLogger("TTD-Voxy");
    /** Same sea surface as the chunk generator's aquifers: water fills up to y=63. */
    private static final int SEA_TOP_ABS = 64;
    /** Blocks of biome surface material over the stone body. */
    private static final int SURFACE_DEPTH = 4;
    /** Extra stone under the lowest surface of a column, so cliff faces and shores have no gaps. */
    private static final int BAND_MARGIN = 8;
    /** Back off when Voxy's own ingest queue holds this many sections. */
    private static final int VOXY_QUEUE_LIMIT = 1024;
    private static final int MAX_SUBMIT_PER_TICK = 48;
    /** A player who moved this many columns (32 blocks each) starts a new ring walk. */
    private static final int RECENTER_COLUMNS = 4;
    /** Sky light 15 everywhere, so LODs are lit like open terrain (Voxy treats missing light as dark). */
    private static final DataLayer FULL_SKY = new DataLayer(15);

    private final ServerLevel level;
    private final long seed;
    private final int minY;
    private final int maxY;
    private final int threads = TerrainDiffusionConfig.voxyThreads();
    private final int outerRing = Math.max(1, TerrainDiffusionConfig.voxyRadiusChunks() / 2);
    private final PalettedContainerFactory containers;
    private final Holder<Biome> plains;
    private final ConcurrentHashMap<String, Holder<Biome>> biomes = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, BlockState> blocks = new ConcurrentHashMap<>();

    /** Columns queued, built or skipped this session. Only the server thread adds; workers may remove. */
    private final LongOpenHashSet planned = new LongOpenHashSet();
    private final List<Cursor> cursors = new ArrayList<>();
    private final AtomicInteger inFlight = new AtomicInteger();
    private volatile ThreadPoolExecutor pool;
    private volatile boolean closed;

    final AtomicLong columnsDone = new AtomicLong();
    final AtomicLong chunksWritten = new AtomicLong();
    final AtomicLong chunksExisting = new AtomicLong();
    final AtomicLong sectionsWritten = new AtomicLong();
    final AtomicLong failed = new AtomicLong();
    final AtomicLong nanos = new AtomicLong();
    private static final int MAX_CONSECUTIVE_FAILURES = 32;
    private final AtomicInteger consecutiveFailures = new AtomicInteger();
    private volatile String stoppedReason;
    private volatile int lastRing;
    private volatile boolean seedWarned;

    VoxyLodFeeder(ServerLevel level) {
        this.level = level;
        this.seed = level.getSeed();
        this.minY = level.getMinY();
        this.maxY = level.getMaxY();
        this.containers = level.palettedContainerFactory();
        this.plains = level.registryAccess().lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS);
    }

    ServerLevel level() {
        return level;
    }

    static boolean voxyRunning() {
        VoxyInstance inst = VoxyCommon.getInstance();
        return inst != null && inst.isRunning();
    }

    // ------------------------------------------------------------------ planning (server thread)

    private static final class Cursor {
        final int cx, cz;
        int ring, idx;
        boolean seen;

        Cursor(int cx, int cz, int ring) {
            this.cx = cx;
            this.cz = cz;
            this.ring = ring;
        }
    }

    /** Called about once a second on the server thread with the overworld players' block positions. */
    void tick(List<long[]> playerBlocks, int viewDistanceChunks) {
        if (closed) return;
        int innerRing = Math.max(1, (viewDistanceChunks + 2) / 2);
        if (innerRing > outerRing) return;

        for (Cursor c : cursors) c.seen = false;
        for (long[] p : playerBlocks) {
            int cx = (int) (p[0] >> 5), cz = (int) (p[1] >> 5);
            Cursor match = null;
            for (Cursor c : cursors) {
                if (Math.abs(c.cx - cx) <= RECENTER_COLUMNS && Math.abs(c.cz - cz) <= RECENTER_COLUMNS) {
                    match = c;
                    break;
                }
            }
            if (match == null) {
                match = new Cursor(cx, cz, innerRing);
                cursors.add(match);
            }
            match.seen = true;
        }
        cursors.removeIf(c -> !c.seen);
        if (cursors.isEmpty()) return;

        VoxyInstance inst = VoxyCommon.getInstance();
        if (inst == null) return;
        int budget = MAX_SUBMIT_PER_TICK;
        boolean progress = true;
        while (budget > 0 && progress) {
            progress = false;
            for (Cursor c : cursors) {
                if (budget <= 0 || inFlight.get() >= threads * 3
                        || inst.getIngestService().getTaskCount() >= VOXY_QUEUE_LIMIT) {
                    return;
                }
                long key = nextColumn(c, innerRing);
                if (key == Long.MIN_VALUE) continue;
                progress = true;
                budget--;
                submit(key);
            }
        }
    }

    /** Next unplanned column of a cursor's ring walk, or Long.MIN_VALUE when the walk is complete. */
    private long nextColumn(Cursor c, int innerRing) {
        if (c.ring < innerRing) {
            c.ring = innerRing;
            c.idx = 0;
        }
        while (c.ring <= outerRing) {
            int r = c.ring;
            int side = 2 * r;
            if (c.idx >= 4 * side) {
                c.ring++;
                c.idx = 0;
                continue;
            }
            int seg = c.idx / side, off = c.idx % side;
            c.idx++;
            int dx, dz;
            switch (seg) {
                case 0 -> { dx = -r + off; dz = -r; }
                case 1 -> { dx = r; dz = -r + off; }
                case 2 -> { dx = r - off; dz = r; }
                default -> { dx = -r; dz = r - off; }
            }
            long key = pack(c.cx + dx, c.cz + dz);
            boolean fresh;
            synchronized (planned) {
                fresh = planned.add(key);
            }
            if (fresh) {
                lastRing = r;
                return key;
            }
        }
        return Long.MIN_VALUE;
    }

    private static long pack(int x, int z) {
        return ((long) x << 32) | (z & 0xffffffffL);
    }

    private void unplan(long key) {
        synchronized (planned) {
            planned.remove(key);
        }
    }

    private final class Job implements Runnable {
        final long key;

        Job(long key) {
            this.key = key;
        }

        @Override
        public void run() {
            try {
                if (closed) {
                    unplan(key);
                    return;
                }
                long t0 = System.nanoTime();
                if (buildColumn((int) (key >> 32), (int) key)) {
                    consecutiveFailures.set(0);
                    columnsDone.incrementAndGet();
                    nanos.addAndGet(System.nanoTime() - t0);
                } else {
                    unplan(key);
                }
            } catch (Throwable t) {
                failed.incrementAndGet();
                unplan(key);
                if (failed.get() <= 5) LOG.warn("Voxy LOD column {} failed: {}", key, t.toString());
                if (consecutiveFailures.incrementAndGet() == MAX_CONSECUTIVE_FAILURES) {
                    // Something is wrong with this Voxy version or setup: stop rather than spin.
                    stoppedReason = t.toString();
                    LOG.error("Voxy LOD feeder stopped after {} failures in a row (last: {}). Voxy still shows"
                            + " chunks you load; restart the game to try again.", MAX_CONSECUTIVE_FAILURES, t.toString());
                    close();
                }
            } finally {
                inFlight.decrementAndGet();
            }
        }
    }

    private void submit(long key) {
        inFlight.incrementAndGet();
        try {
            executor().execute(new Job(key));
        } catch (RuntimeException e) {
            inFlight.decrementAndGet();
            unplan(key);
        }
    }

    private ThreadPoolExecutor executor() {
        ThreadPoolExecutor p = pool;
        if (p != null) return p;
        synchronized (this) {
            if (pool == null) {
                AtomicInteger ids = new AtomicInteger();
                ThreadPoolExecutor created = new ThreadPoolExecutor(threads, threads, 30, TimeUnit.SECONDS,
                        new LinkedBlockingQueue<>(), r -> {
                            Thread t = new Thread(r, "TTD-Voxy-LOD-" + ids.incrementAndGet());
                            t.setDaemon(true);
                            t.setPriority(Thread.NORM_PRIORITY - 2);
                            return t;
                        });
                created.allowCoreThreadTimeOut(true);
                pool = created;
            }
            return pool;
        }
    }

    /** Forget this session's plan, so every column is checked against Voxy's store again. */
    void replan() {
        synchronized (planned) {
            planned.clear();
        }
        cursors.clear();
    }

    /** Voxy went away (the local player left): drop queued work so it is planned again later. */
    void pause() {
        ThreadPoolExecutor p = pool;
        if (p != null) dropQueued(p);
        cursors.clear();
    }

    private void dropQueued(ThreadPoolExecutor p) {
        List<Runnable> dropped = new ArrayList<>();
        p.getQueue().drainTo(dropped);
        for (Runnable r : dropped) {
            inFlight.decrementAndGet();
            if (r instanceof Job j) unplan(j.key);
        }
    }

    void close() {
        closed = true;
        ThreadPoolExecutor p = pool;
        if (p != null) {
            dropQueued(p);
            p.shutdown();
        }
    }

    // ------------------------------------------------------------------ building (worker threads)

    /** Builds one 32x32 column. False when it should be retried later (nothing was written). */
    private boolean buildColumn(int colX, int colZ) {
        if (LocalTerrainProvider.getSeed() != seed) {
            if (!seedWarned) {
                seedWarned = true;
                LOG.warn("Terrain pipeline seed {} is not this world's seed {}; Voxy LODs wait until it is",
                        LocalTerrainProvider.getSeed(), seed);
            }
            return false;
        }
        if (!voxyRunning()) return false;

        // Surface heights for the column plus a one-block border (for the stone band under cliffs).
        // This is the slow part (it may wait for terrain inference), so it runs before Voxy's store
        // is touched.
        int ox = colX << 5, oz = colZ << 5;
        int[][] top = new int[34][34];
        String[][] biomeKey = new String[32][32];
        sampleSurface(ox - 1, oz - 1, top, biomeKey);

        VoxyInstance inst = VoxyCommon.getInstance();
        WorldIdentifier id = WorldIdentifier.of(level);
        if (inst == null || !inst.isRunning() || id == null) return false;
        // Hold a reference so Voxy's idle cleaner cannot close the store while this column is written.
        WorldEngine engine = inst.getOrCreate(id, true);
        if (engine == null) return false;
        try {
            return writeColumn(engine, colX, colZ, top, biomeKey);
        } finally {
            engine.releaseRef();
        }
    }

    private boolean writeColumn(WorldEngine engine, int colX, int colZ, int[][] top, String[][] biomeKey) {
        if (!engine.isLive()) return false;

        int surfaceCap = Math.min(TerrainColumns.MAX_SURFACE_Y, maxY);
        int seaTop = Math.min(SEA_TOP_ABS, maxY + 1);
        for (int qz = 0; qz < 2; qz++) {
            for (int qx = 0; qx < 2; qx++) {
                int chunkX = (colX << 1) + qx, chunkZ = (colZ << 1) + qz;
                int lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE;
                for (int z = 0; z < 18; z++) {
                    for (int x = 0; x < 18; x++) {
                        int h = top[qz * 16 + z][qx * 16 + x];
                        lo = Math.min(lo, h);
                        if (x > 0 && x < 17 && z > 0 && z < 17) hi = Math.max(hi, h);
                    }
                }
                int highest = Math.max(hi, seaTop);
                if (alreadyInVoxy(engine, colX, colZ, qx, qz, Math.min(highest, surfaceCap) - 1)) {
                    chunksExisting.incrementAndGet();
                    continue;
                }
                int bandBottom = Math.max(minY, Math.min(lo, seaTop) - SURFACE_DEPTH - BAND_MARGIN);
                int fromSection = bandBottom >> 4;
                int toSection = (Math.min(highest, maxY + 1) - 1) >> 4;
                for (int sy = fromSection; sy <= toSection; sy++) {
                    LevelChunkSection section = buildSection(qx, qz, sy, top, biomeKey, seaTop, bandBottom);
                    if (section == null) continue;
                    // Voxy is shutting down (player left): stop now so its shutdown never waits on us.
                    if (closed || !voxyRunning()) return false;
                    if (!VoxelIngestService.rawIngest(engine, section, chunkX, sy, chunkZ, null, FULL_SKY)) {
                        // Voxy refused (ingest off or shutting down): try this column again later.
                        return false;
                    }
                    sectionsWritten.incrementAndGet();
                }
                chunksWritten.incrementAndGet();
            }
        }
        return true;
    }

    /** Fills {@code top} (absolute Y of the first air/water block above ground) and the biome keys. */
    private void sampleSurface(int x0, int z0, int[][] top, String[][] biomeKey) {
        int tileSize = TerrainDiffusionConfig.tileSize();
        int shift = Integer.numberOfTrailingZeros(tileSize);
        int surfaceCap = TerrainColumns.MAX_SURFACE_Y;
        TerrainBiomeRegistry registry = TerrainBiomeRegistry.instance();
        HeightmapData tile = null;
        int tileX = Integer.MIN_VALUE, tileZ = Integer.MIN_VALUE;
        for (int z = 0; z < 34; z++) {
            int bz = z0 + z;
            for (int x = 0; x < 34; x++) {
                int bx = x0 + x;
                int tx = (bx >> shift) << shift, tz = (bz >> shift) << shift;
                if (tile == null || tx != tileX || tz != tileZ) {
                    final int fx = tx, fz = tz;
                    // Background priority: tiles for real chunks always run before this one.
                    tile = LocalTerrainProvider.lowPriority(() ->
                            LocalTerrainProvider.getInstance().fetchHeightmap(fz, fx, fz + tileSize, fx + tileSize));
                    tileX = tx;
                    tileZ = tz;
                }
                int lx = bx - tileX, lz = bz - tileZ;
                int h = Math.min(HeightConverter.convertToMinecraftHeight(tile.heightmap[lz][lx]), surfaceCap);
                top[z][x] = Math.max(minY + 1, Math.min(h, maxY + 1));
                if (x > 0 && x < 33 && z > 0 && z < 33) {
                    biomeKey[z - 1][x - 1] = registry.keyForIndex(tile.biomeIds[lz][lx]);
                }
            }
        }
    }

    /**
     * Whether Voxy already holds any block in this chunk's quarter of the level-0 section at
     * {@code probeY}: a real chunk the player has seen, or a TTD LOD from an earlier session.
     */
    private static boolean alreadyInVoxy(WorldEngine engine, int colX, int colZ, int qx, int qz, int probeY) {
        WorldSection s = engine.acquireIfExists(0, colX, probeY >> 5, colZ);
        if (s == null) return false;
        try {
            long[] data = s._unsafeGetRawDataArray();
            int x0 = qx * 16, z0 = qz * 16;
            for (int y = 0; y < 32; y++) {
                for (int z = z0; z < z0 + 16; z++) {
                    for (int x = x0; x < x0 + 16; x++) {
                        if (!Mapper.isAir(data[WorldSection.getIndex(x, y, z)])) return true;
                    }
                }
            }
            return false;
        } finally {
            s.release();
        }
    }

    /** One 16x16x16 section of chunk quarter (qx,qz) at section Y {@code sy}, or null if it is all air. */
    private LevelChunkSection buildSection(int qx, int qz, int sy, int[][] top, String[][] biomeKey,
                                           int seaTop, int bandBottom) {
        PalettedContainer<BlockState> states = containers.createForBlockStates();
        PalettedContainer<Holder<Biome>> biomeCells = containers.createForBiomes();
        BlockState stone = Blocks.STONE.defaultBlockState();
        BlockState water = Blocks.WATER.defaultBlockState();
        BlockState ice = Blocks.ICE.defaultBlockState();
        int baseY = sy << 4;
        boolean any = false;
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int solidTop = top[qz * 16 + z + 1][qx * 16 + x + 1];
                String key = biomeKey[qz * 16 + z][qx * 16 + x];
                LodSurfaceMap.Style style = LodSurfaceMap.style(key);
                boolean wet = solidTop < seaTop;
                BlockState skin = block(wet ? style.underwater() : style.surface());
                if ((x & 3) == 1 && (z & 3) == 1) {
                    Holder<Biome> b = biome(key);
                    for (int by = 0; by < 4; by++) biomeCells.getAndSetUnchecked(x >> 2, by, z >> 2, b);
                }
                for (int y = 0; y < 16; y++) {
                    int ay = baseY + y;
                    if (ay < bandBottom) continue;
                    BlockState s;
                    if (ay < solidTop - SURFACE_DEPTH) s = stone;
                    else if (ay < solidTop) s = skin;
                    else if (wet && ay < seaTop) s = (style.iceCover() && ay == seaTop - 1) ? ice : water;
                    else break;
                    states.getAndSetUnchecked(x, y, z, s);
                    any = true;
                }
            }
        }
        return any ? new LevelChunkSection(states, biomeCells) : null;
    }

    private BlockState block(String id) {
        BlockState s = blocks.get(id);
        if (s != null) return s;
        Identifier ident = Identifier.tryParse(id);
        var holder = ident == null ? null : BuiltInRegistries.BLOCK.get(ident).orElse(null);
        s = holder == null ? Blocks.STONE.defaultBlockState() : holder.value().defaultBlockState();
        blocks.put(id, s);
        return s;
    }

    private Holder<Biome> biome(String key) {
        if (key == null) return plains;
        Holder<Biome> h = biomes.get(key);
        if (h != null) return h;
        Identifier ident = Identifier.tryParse(key);
        h = ident == null ? plains : level.registryAccess().lookupOrThrow(Registries.BIOME)
                .get(ResourceKey.create(Registries.BIOME, ident)).<Holder<Biome>>map(r -> r).orElse(plains);
        biomes.put(key, h);
        return h;
    }

    String stats() {
        long n = columnsDone.get();
        String avg = n == 0 ? "-" : String.format("%.1f ms", nanos.get() / 1e6 / n);
        ThreadPoolExecutor p = pool;
        int planned;
        synchronized (this.planned) {
            planned = this.planned.size();
        }
        String head = stoppedReason == null ? "" : "STOPPED after errors (" + stoppedReason + "); ";
        return head + "lod columns " + n + " (" + chunksWritten.get() + " chunks, " + sectionsWritten.get() + " sections) written, "
                + chunksExisting.get() + " chunks already in Voxy, " + failed.get() + " failed, avg " + avg
                + "/column, ring " + lastRing + "/" + outerRing + ", " + planned + " planned"
                + (p == null ? ", pool idle" : ", " + p.getQueue().size() + " queued");
    }

    /** For tests: whether every cursor finished its walk and nothing is queued or running. */
    boolean idle() {
        return inFlight.get() == 0;
    }
}
