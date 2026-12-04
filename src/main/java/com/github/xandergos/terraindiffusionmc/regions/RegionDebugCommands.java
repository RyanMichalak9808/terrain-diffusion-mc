package com.github.xandergos.terraindiffusionmc.regions;

import com.github.xandergos.terraindiffusionmc.biome.TerrainBiomeRegistry;
import com.github.xandergos.terraindiffusionmc.biome.TerrainBiomeSettlement;
import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import com.github.xandergos.terraindiffusionmc.infinitetensor.FloatTensor;
import com.github.xandergos.terraindiffusionmc.pipeline.BiomeClassifier;
import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.pipeline.WorldPipelineModelConfig;
import com.github.xandergos.terraindiffusionmc.world.WorldScaleManager;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * {@code /td-regions <x> <z> <radius> <stride> [current|legacy]}: classifies a large square of the
 * world from the coarse map (no chunk generation, no diffusion tiles) and writes a biome map PNG
 * plus patch statistics to {@code ttd-regions/}. {@code legacy} turns off scale-relative biome
 * noise and provinces for the run, for before/after comparisons. Operator only.
 *
 * <p>The coarse map has no sub-kilometre relief, so slope-driven biomes (bare slopes, some peaks)
 * are under-represented; patch sizes and how often biomes change are what this is for.</p>
 */
public final class RegionDebugCommands {
    private RegionDebugCommands() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("td-blocks").requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .then(Commands.argument("x", IntegerArgumentType.integer())
                        .then(Commands.argument("z", IntegerArgumentType.integer())
                                .then(Commands.argument("radius", IntegerArgumentType.integer(0, 8))
                                        .then(Commands.argument("blocks", StringArgumentType.greedyString())
                                                .executes(RegionDebugCommands::countBlocks))))));
        dispatcher.register(Commands.literal("td-regions").requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .then(Commands.argument("x", IntegerArgumentType.integer())
                        .then(Commands.argument("z", IntegerArgumentType.integer())
                                .then(Commands.argument("radius", IntegerArgumentType.integer(512, 200_000))
                                        .then(Commands.argument("stride", IntegerArgumentType.integer(4, 512))
                                                .executes(ctx -> run(ctx, "current"))
                                                .then(Commands.argument("mode", StringArgumentType.word())
                                                        .executes(ctx -> run(ctx, StringArgumentType.getString(ctx, "mode")))))))));
    }

    /**
     * {@code /td-blocks <x> <z> <radiusChunks> <block...>}: generates the chunks around a point and
     * counts the named blocks in them, with the lowest and highest Y each was found at. Used to
     * check that a structure {@code /locate} reported really was built, on a server with no client.
     */
    private static int countBlocks(CommandContext<CommandSourceStack> ctx) {
        net.minecraft.server.level.ServerLevel level = ctx.getSource().getServer().overworld();
        int x = IntegerArgumentType.getInteger(ctx, "x");
        int z = IntegerArgumentType.getInteger(ctx, "z");
        int r = IntegerArgumentType.getInteger(ctx, "radius");
        String[] ids = StringArgumentType.getString(ctx, "blocks").split(",");
        java.util.Map<net.minecraft.world.level.block.Block, int[]> found = new java.util.LinkedHashMap<>();
        for (String id : ids) {
            net.minecraft.resources.Identifier key = net.minecraft.resources.Identifier.parse(id.trim());
            net.minecraft.world.level.block.Block block = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getValue(key);
            found.put(block, new int[]{0, Integer.MAX_VALUE, Integer.MIN_VALUE});
        }
        net.minecraft.core.BlockPos.MutableBlockPos pos = new net.minecraft.core.BlockPos.MutableBlockPos();
        for (int cx = (x >> 4) - r; cx <= (x >> 4) + r; cx++) {
            for (int cz = (z >> 4) - r; cz <= (z >> 4) + r; cz++) {
                net.minecraft.world.level.chunk.ChunkAccess chunk = level.getChunk(cx, cz,
                        net.minecraft.world.level.chunk.status.ChunkStatus.FULL, true);
                int top = level.getMinY();
                for (int lx = 0; lx < 16; lx++) for (int lz = 0; lz < 16; lz++) {
                    top = Math.max(top, chunk.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, lx, lz));
                }
                for (int y = level.getMinY(); y <= top; y++) {
                    for (int lx = 0; lx < 16; lx++) for (int lz = 0; lz < 16; lz++) {
                        net.minecraft.world.level.block.Block b = chunk.getBlockState(pos.set((cx << 4) + lx, y, (cz << 4) + lz)).getBlock();
                        int[] f = found.get(b);
                        if (f != null) {
                            f[0]++;
                            f[1] = Math.min(f[1], y);
                            f[2] = Math.max(f[2], y);
                        }
                    }
                }
            }
        }
        StringBuilder sb = new StringBuilder("td-blocks around (" + x + ", " + z + ") r" + r + " chunks:");
        found.forEach((b, f) -> sb.append(' ').append(net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(b).getPath())
                .append('=').append(f[0]).append(f[0] > 0 ? " (y " + f[1] + ".." + f[2] + ")" : "").append(';'));
        String text = sb.toString();
        ctx.getSource().sendSuccess(() -> Component.literal(text), false);
        return 1;
    }

    private static int run(CommandContext<CommandSourceStack> ctx, String mode) {
        int cx = IntegerArgumentType.getInteger(ctx, "x");
        int cz = IntegerArgumentType.getInteger(ctx, "z");
        int radius = IntegerArgumentType.getInteger(ctx, "radius");
        int stride = IntegerArgumentType.getInteger(ctx, "stride");
        int n = 2 * radius / stride;
        if (n > 4096) {
            ctx.getSource().sendFailure(Component.literal("radius/stride gives over 4096 pixels per side"));
            return 0;
        }
        boolean legacy = "legacy".equals(mode) || "legacyfull".equals(mode);
        String prevScale = null, prevProv = null;
        // "x3" / "x2.5" / "x1": preview biome compression at that factor (x1 = off) for this run only.
        Object[] prevCompression = null;
        if (mode.startsWith("x")) {
            float factor;
            try {
                factor = Float.parseFloat(mode.substring(1));
            } catch (NumberFormatException e) {
                ctx.getSource().sendFailure(Component.literal("mode must be current, legacy, currentfull, legacyfull or x<factor>"));
                return 0;
            }
            prevCompression = com.github.xandergos.terraindiffusionmc.world.BiomeCompression.override(factor > 1f, factor);
        }
        if (legacy) {
            prevScale = TerrainDiffusionConfig.setRuntimeOverride("worldgen.scale_aware_biomes", "false");
            prevProv = TerrainDiffusionConfig.setRuntimeOverride("worldgen.provinces", "false");
        }
        try {
            String report = analyse(ctx, cx, cz, radius, stride, n, mode);
            ctx.getSource().sendSuccess(() -> Component.literal(report), false);
            return 1;
        } catch (Exception e) {
            ctx.getSource().sendFailure(Component.literal("td-regions failed: " + e));
            return 0;
        } finally {
            if (prevCompression != null) com.github.xandergos.terraindiffusionmc.world.BiomeCompression.restore(prevCompression);
            if (legacy) {
                TerrainDiffusionConfig.setRuntimeOverride("worldgen.scale_aware_biomes", prevScale);
                TerrainDiffusionConfig.setRuntimeOverride("worldgen.provinces", prevProv);
            }
        }
    }

    private static String analyse(CommandContext<CommandSourceStack> ctx, int cx, int cz, int radius,
                                  int stride, int n, String mode) throws Exception {
        int scale = Math.max(1, WorldScaleManager.getCurrentScale());
        if (mode.endsWith("full")) {
            // Game-resolution biomes from real terrain tiles (slow on CPU), sampled every `stride` blocks.
            int tile = TerrainDiffusionConfig.tileSize();
            int x0 = cx - radius, z0 = cz - radius;
            short[] biomes = new short[n * n];
            LocalTerrainProvider provider = LocalTerrainProvider.getInstance();
            int tz0 = Math.floorDiv(z0, tile) * tile, tx0 = Math.floorDiv(x0, tile) * tile;
            for (int tz = tz0; tz < z0 + n * stride; tz += tile) {
                for (int tx = tx0; tx < x0 + n * stride; tx += tile) {
                    LocalTerrainProvider.HeightmapData data = provider.fetchHeightmap(tz, tx, tz + tile, tx + tile);
                    for (int r = 0; r < n; r++) {
                        int bz = z0 + r * stride;
                        if (bz < tz || bz >= tz + tile) continue;
                        for (int c = 0; c < n; c++) {
                            int bx = x0 + c * stride;
                            if (bx < tx || bx >= tx + tile) continue;
                            biomes[r * n + c] = data.biomeIds[bz - tz][bx - tx];
                        }
                    }
                }
            }
            return report(ctx, biomes, n, x0, z0, cx, cz, radius, stride, scale, mode);
        }
        int cellBlocks = 32 * WorldPipelineModelConfig.latentCompression() * scale;
        int x0 = cx - radius, z0 = cz - radius;
        int gridN = n + 2; // one pixel of padding for slope
        int px0 = x0 - stride, pz0 = z0 - stride;

        int ci0 = Math.floorDiv(pz0, cellBlocks) - 1;
        int cj0 = Math.floorDiv(px0, cellBlocks) - 1;
        int ci1 = Math.floorDiv(pz0 + gridN * stride, cellBlocks) + 2;
        int cj1 = Math.floorDiv(px0 + gridN * stride, cellBlocks) + 2;
        FloatTensor slice = LocalTerrainProvider.getPipelineCoarse(ci0, cj0, ci1, cj1);
        int cH = ci1 - ci0, cW = cj1 - cj0, plane = cH * cW;
        float[][] ch = new float[5][plane];
        for (int idx = 0; idx < plane; idx++) {
            float w = slice.data[6 * plane + idx];
            float inv = w > 1e-6f ? 1f / w : 0f;
            float e = slice.data[idx] * inv;
            ch[0][idx] = Math.signum(e) * e * e;
            for (int c = 0; c < 4; c++) ch[c + 1][idx] = slice.data[(2 + c) * plane + idx] * inv;
        }

        float[] elevPadded = new float[gridN * gridN];
        float[] climateFull = new float[4 * gridN * gridN];
        for (int r = 0; r < gridN; r++) {
            for (int c = 0; c < gridN; c++) {
                float gz = (pz0 + r * stride + 0.5f) / cellBlocks - 0.5f - ci0;
                float gx = (px0 + c * stride + 0.5f) / cellBlocks - 0.5f - cj0;
                int rz = (int) Math.floor(gz), rx = (int) Math.floor(gx);
                float tz = gz - rz, tx = gx - rx;
                int idx = r * gridN + c;
                elevPadded[idx] = bilerp(ch[0], cW, rz, rx, tz, tx);
                for (int k = 0; k < 4; k++) {
                    climateFull[k * gridN * gridN + idx] = bilerp(ch[k + 1], cW, rz, rx, tz, tx);
                }
            }
        }
        if (com.github.xandergos.terraindiffusionmc.world.BiomeCompression.effectiveFactor() != 1f) {
            // Compressed climate varies faster than one coarse cell: sample it at every pixel.
            float nativePerBlock = 1f / scale;
            float[][] cc = LocalTerrainProvider.getCompressedCoarseClimate(
                    (pz0 + 0.5) * nativePerBlock, (px0 + 0.5) * nativePerBlock, (double) stride * nativePerBlock,
                    gridN, gridN, elevPadded);
            for (int q = 0; q < 4; q++) System.arraycopy(cc[q], 0, climateFull, q * gridN * gridN, gridN * gridN);
        }
        float[] elev = new float[n * n];
        float[] climate = new float[4 * n * n];
        for (int r = 0; r < n; r++) {
            for (int c = 0; c < n; c++) {
                int src = (r + 1) * gridN + c + 1;
                elev[r * n + c] = elevPadded[src];
                for (int k = 0; k < 4; k++) climate[k * n * n + r * n + c] = climateFull[k * gridN * gridN + src];
            }
        }
        float pixelSizeM = WorldPipelineModelConfig.nativeResolution() / scale * stride;
        short[] biomes = BiomeClassifier.classify(elev, climate, z0, x0, elevPadded, n, n, pixelSizeM, stride);
        return report(ctx, biomes, n, x0, z0, cx, cz, radius, stride, scale, mode);
    }

    private static String report(CommandContext<CommandSourceStack> ctx, short[] biomes, int n, int x0, int z0,
                                 int cx, int cz, int radius, int stride, int scale, String mode) throws Exception {

        // ---- statistics over land (not ocean, beach or river) ----
        TerrainBiomeRegistry registry = TerrainBiomeRegistry.instance();
        boolean[] land = new boolean[n * n];
        int landCount = 0;
        for (int i = 0; i < n * n; i++) {
            TerrainBiomeSettlement s = registry.byIndex(biomes[i]);
            String kind = s == null ? "" : s.kind();
            land[i] = !("OCEAN".equals(kind) || "BEACH".equals(kind) || "RIVER".equals(kind));
            if (land[i]) landCount++;
        }
        Map<Short, Integer> area = new HashMap<>();
        int[] comp = new int[n * n];
        java.util.Arrays.fill(comp, -1);
        List<Integer> patchSizes = new ArrayList<>();
        int[] stack = new int[n * n];
        for (int i = 0; i < n * n; i++) {
            if (!land[i]) continue;
            area.merge(biomes[i], 1, Integer::sum);
            if (comp[i] >= 0) continue;
            int id = patchSizes.size(), size = 0, sp = 0;
            stack[sp++] = i;
            comp[i] = id;
            while (sp > 0) {
                int p = stack[--sp];
                size++;
                int r = p / n, c = p % n;
                int[] nb = {r > 0 ? p - n : -1, r < n - 1 ? p + n : -1, c > 0 ? p - 1 : -1, c < n - 1 ? p + 1 : -1};
                for (int q : nb) {
                    if (q >= 0 && land[q] && comp[q] < 0 && biomes[q] == biomes[i]) {
                        comp[q] = id;
                        stack[sp++] = q;
                    }
                }
            }
            patchSizes.add(size);
        }
        double pxKm2 = (double) stride * stride / 1e6;
        double weighted = 0;
        long smallArea = 0;
        double smallLimitKm2 = 1.0 * scale * scale / 4.0; // 1 km² at scale 2, scaled with the terrain
        for (int size : patchSizes) {
            weighted += (double) size * size;
            if (size * pxKm2 < smallLimitKm2) smallArea += size;
        }
        weighted = landCount == 0 ? 0 : weighted / landCount * pxKm2;
        long pairs = 0, changes = 0;
        for (int r = 0; r < n; r++) {
            for (int c = 0; c + 1 < n; c++) {
                int a = r * n + c, b = a + 1;
                if (!land[a] || !land[b]) continue;
                pairs++;
                if (biomes[a] != biomes[b]) changes++;
            }
        }
        double changesPerKm = pairs == 0 ? 0 : (double) changes / pairs * (1000.0 / stride);
        double kmPerBiome = changesPerKm == 0 ? 0 : 1.0 / changesPerKm;

        int[] provinceLand = new int[3];
        List<Map<Short, Integer>> provinceArea = List.of(new HashMap<>(), new HashMap<>(), new HashMap<>());
        for (int r = 0; r < n; r++) {
            for (int c = 0; c < n; c++) {
                int i = r * n + c;
                if (!land[i]) continue;
                int p = BiomeClassifier.provinceAtBlock(x0 + c * stride, z0 + r * stride);
                provinceLand[p]++;
                provinceArea.get(p).merge(biomes[i], 1, Integer::sum);
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.ROOT, "td-regions %s scale %d centre (%d, %d) radius %d stride %d%n",
                mode, scale, cx, cz, radius, stride));
        sb.append(String.format(Locale.ROOT, "land %.1f%%, %d biomes, %d patches, area-weighted mean patch %.1f km2, "
                        + "%.1f%% of land in patches < %.2f km2, %.2f biome changes per km (one every %.2f km)%n",
                100.0 * landCount / (n * n), area.size(), patchSizes.size(), weighted,
                landCount == 0 ? 0 : 100.0 * smallArea / landCount, smallLimitKm2, changesPerKm, kmPerBiome));
        sb.append("top biomes: ").append(top(area, landCount, registry, 10)).append('\n');
        for (int p = 0; p < 3; p++) {
            sb.append(String.format(Locale.ROOT, "  %s %.0f%%: %s%n", BiomeClassifier.PROVINCE_NAMES[p],
                    landCount == 0 ? 0 : 100.0 * provinceLand[p] / landCount, top(provinceArea.get(p), provinceLand[p], registry, 6)));
        }

        BufferedImage img = new BufferedImage(n, n, BufferedImage.TYPE_INT_RGB);
        for (int r = 0; r < n; r++) {
            for (int c = 0; c < n; c++) {
                int rgb = registry.colorForIndex(biomes[r * n + c]) & 0xFFFFFF;
                int p = BiomeClassifier.provinceAtBlock(x0 + c * stride, z0 + r * stride);
                boolean border = c + 1 < n && BiomeClassifier.provinceAtBlock(x0 + (c + 1) * stride, z0 + r * stride) != p
                        || r + 1 < n && BiomeClassifier.provinceAtBlock(x0 + c * stride, z0 + (r + 1) * stride) != p;
                img.setRGB(c, r, border ? 0x000000 : rgb);
            }
        }
        File dir = new File(ctx.getSource().getServer().getServerDirectory().toAbsolutePath().toFile(), "ttd-regions");
        dir.mkdirs();
        String base = String.format(Locale.ROOT, "scale%d_%s_%d_%d_r%d_s%d", scale, mode, cx, cz, radius, stride);
        ImageIO.write(img, "png", new File(dir, base + ".png"));
        try (PrintWriter out = new PrintWriter(Files.newBufferedWriter(new File(dir, base + ".txt").toPath(), StandardCharsets.UTF_8))) {
            out.print(sb);
        }
        sb.append("Wrote ").append(new File(dir, base + ".png").getAbsolutePath());
        return sb.toString();
    }

    private static String top(Map<Short, Integer> area, int total, TerrainBiomeRegistry registry, int limit) {
        StringBuilder sb = new StringBuilder();
        area.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).limit(limit).forEach(e -> {
            String key = registry.keyForIndex(e.getKey());
            key = key == null ? "?" : key.replace("minecraft:", "");
            sb.append(String.format(Locale.ROOT, "%s %.1f%%, ", key, total == 0 ? 0 : 100.0 * e.getValue() / total));
        });
        return sb.length() > 2 ? sb.substring(0, sb.length() - 2) : "-";
    }

    private static float bilerp(float[] f, int w, int r, int c, float tr, float tc) {
        float a = f[r * w + c], b = f[r * w + c + 1], d = f[(r + 1) * w + c], e = f[(r + 1) * w + c + 1];
        return (a * (1 - tc) + b * tc) * (1 - tr) + (d * (1 - tc) + e * tc) * tr;
    }
}
