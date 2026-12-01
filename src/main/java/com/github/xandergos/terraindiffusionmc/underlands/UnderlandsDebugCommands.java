package com.github.xandergos.terraindiffusionmc.underlands;

import com.github.xandergos.terraindiffusionmc.world.TerrainColumns;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.material.MapColor;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.Map;
import java.util.TreeMap;

/**
 * Operator-only debug commands for checking the underground without a client:
 * <ul>
 *   <li>{@code /td-slice <x|z> <at> <from> <to>}: renders a vertical cross-section of generated
 *   terrain to {@code ttd-slices/} as a PNG (ores and lights highlighted).</li>
 *   <li>{@code /td-entrances <x> <z> <radius> [render]}: lists surface cave entrances nearby and,
 *   with {@code render}, writes a section along each one's heading and a top-down hole map.</li>
 *   <li>{@code /td-scan <centerX> <centerZ> <radiusChunks>}: counts caves, ores, host rock, lights
 *   and lava, and checks that ocean floors have a solid roof and the floor buffer is intact.</li>
 * </ul>
 */
public final class UnderlandsDebugCommands {
    private UnderlandsDebugCommands() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("td-slice").requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .then(Commands.argument("axis", StringArgumentType.word())
                        .then(Commands.argument("at", IntegerArgumentType.integer())
                                .then(Commands.argument("from", IntegerArgumentType.integer())
                                        .then(Commands.argument("to", IntegerArgumentType.integer())
                                                .executes(UnderlandsDebugCommands::slice))))));
        dispatcher.register(Commands.literal("td-peak").requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .then(Commands.argument("x", IntegerArgumentType.integer())
                        .then(Commands.argument("z", IntegerArgumentType.integer())
                                .then(Commands.argument("radius", IntegerArgumentType.integer(64, 16384))
                                        .executes(UnderlandsDebugCommands::peak)))));
        dispatcher.register(Commands.literal("td-entrances").requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .then(Commands.argument("x", IntegerArgumentType.integer())
                        .then(Commands.argument("z", IntegerArgumentType.integer())
                                .then(Commands.argument("radius", IntegerArgumentType.integer(16, 4096))
                                        .executes(ctx -> entrances(ctx, false))
                                        .then(Commands.literal("render").executes(ctx -> entrances(ctx, true)))))));
        dispatcher.register(Commands.literal("td-scan").requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .then(Commands.argument("x", IntegerArgumentType.integer())
                        .then(Commands.argument("z", IntegerArgumentType.integer())
                                .then(Commands.argument("radius", IntegerArgumentType.integer(0, 16))
                                        .executes(UnderlandsDebugCommands::scan)))));
    }

    private static int slice(CommandContext<CommandSourceStack> ctx) {
        ServerLevel level = ctx.getSource().getServer().overworld();
        boolean alongX = "x".equals(StringArgumentType.getString(ctx, "axis"));
        int at = IntegerArgumentType.getInteger(ctx, "at");
        int from = IntegerArgumentType.getInteger(ctx, "from");
        int to = IntegerArgumentType.getInteger(ctx, "to");
        if (to <= from || to - from > 2048) {
            ctx.getSource().sendFailure(Component.literal("range must be 1..2048 blocks"));
            return 0;
        }
        int minY = level.getMinY();
        int maxSurface = minY;
        for (int t = from; t < to; t += 4) {
            maxSurface = Math.max(maxSurface, alongX ? TerrainColumns.surfaceY(t, at) : TerrainColumns.surfaceY(at, t));
        }
        int maxY = Math.min(level.getMaxY(), maxSurface + 24);
        int w = to - from, h = maxY - minY + 1;
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int t = from; t < to; t++) {
            int x = alongX ? t : at, z = alongX ? at : t;
            ChunkAccess chunk = level.getChunk(x >> 4, z >> 4, ChunkStatus.FULL, true);
            int surface = TerrainColumns.surfaceY(x, z);
            for (int y = minY; y <= maxY; y++) {
                BlockState s = chunk.getBlockState(pos.set(x, y, z));
                img.setRGB(t - from, maxY - y, color(s, y, surface, level, pos));
            }
        }
        try {
            File dir = new File(ctx.getSource().getServer().getServerDirectory().toAbsolutePath().toFile(), "ttd-slices");
            dir.mkdirs();
            String name = String.format("scale%d_%s%d_%d_%d.png", UnderlandsLayout.current().scale(), alongX ? "z" : "x", at, from, to);
            File out = new File(dir, name);
            ImageIO.write(img, "png", out);
            ctx.getSource().sendSuccess(() -> Component.literal("Wrote " + out.getAbsolutePath() + " (" + w + "x" + h + ")"), false);
        } catch (Exception e) {
            ctx.getSource().sendFailure(Component.literal("slice failed: " + e));
            return 0;
        }
        return 1;
    }

    /**
     * Lists the surface entrances near a point. With {@code render}, also writes two PNGs per
     * entrance (up to 6): a vertical section along its heading, and a top-down map where open
     * holes are shaded by how far down they stay open.
     */
    private static int entrances(CommandContext<CommandSourceStack> ctx, boolean render) {
        CaveEntrances e = CaveEntrances.current();
        if (e == null) {
            ctx.getSource().sendFailure(Component.literal("cave entrances are off (caves.entrances=0) or no world is loaded"));
            return 0;
        }
        int x = IntegerArgumentType.getInteger(ctx, "x"), z = IntegerArgumentType.getInteger(ctx, "z");
        int r = IntegerArgumentType.getInteger(ctx, "radius");
        java.util.List<CaveEntrances.Site> sites = new java.util.ArrayList<>();
        for (int cz = Math.floorDiv(z - r, CaveEntrances.CELL); cz <= Math.floorDiv(z + r, CaveEntrances.CELL); cz++) {
            for (int cx = Math.floorDiv(x - r, CaveEntrances.CELL); cx <= Math.floorDiv(x + r, CaveEntrances.CELL); cx++) {
                CaveEntrances.Site s = e.site(cx, cz);
                if (s != null && Math.abs(s.mouthX - x) <= r && Math.abs(s.mouthZ - z) <= r) sites.add(s);
            }
        }
        sites.sort(java.util.Comparator.comparingDouble(s -> Math.hypot(s.mouthX - x, s.mouthZ - z)));
        StringBuilder sb = new StringBuilder("td-entrances: " + sites.size() + " within " + r + " blocks");
        for (CaveEntrances.Site s : sites) sb.append('\n').append(s.describe());
        String text = sb.toString();
        ctx.getSource().sendSuccess(() -> Component.literal(text), false);
        if (!render) return sites.size();
        ServerLevel level = ctx.getSource().getServer().overworld();
        File dir = new File(ctx.getSource().getServer().getServerDirectory().toAbsolutePath().toFile(), "ttd-slices");
        dir.mkdirs();
        int scale = UnderlandsLayout.current().scale();
        for (int i = 0; i < Math.min(6, sites.size()); i++) {
            CaveEntrances.Site s = sites.get(i);
            String base = String.format("entrance_scale%d_%s_%d_%d", scale, s.kind.name().toLowerCase(),
                    Math.round(s.mouthX), Math.round(s.mouthZ));
            try {
                ImageIO.write(entranceSection(level, s), "png", new File(dir, base + "_section.png"));
                ImageIO.write(entranceTopDown(level, s), "png", new File(dir, base + "_top.png"));
                ctx.getSource().sendSuccess(() -> Component.literal("Wrote " + base + "_{section,top}.png"), false);
            } catch (Exception ex) {
                ctx.getSource().sendFailure(Component.literal("render failed: " + ex));
                return 0;
            }
        }
        return sites.size();
    }

    /** Vertical section through the mouth along the entrance's heading, 2 px per block. */
    private static BufferedImage entranceSection(ServerLevel level, CaveEntrances.Site s) {
        int back = s.kind == CaveEntrances.Kind.RAVINE ? Math.round(s.halfLength()) + 24 : 40;
        int[][] cols = s.sectionColumns(back, s.kind == CaveEntrances.Kind.RAVINE ? 24 : 40);
        int top = (int) s.anchorY + 40, bottom = (int) (s.anchorY - s.depth) - 30;
        for (int[] c : cols) top = Math.max(top, TerrainColumns.surfaceY(c[0], c[1]) + 8);
        top = Math.min(top, level.getMaxY());
        int w = cols.length, h = top - bottom;
        BufferedImage img = new BufferedImage(w * 2, h * 2, BufferedImage.TYPE_INT_RGB);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int t = 0; t < w; t++) {
            int x = cols[t][0], z = cols[t][1];
            ChunkAccess chunk = level.getChunk(x >> 4, z >> 4, ChunkStatus.FULL, true);
            int surface = TerrainColumns.surfaceY(x, z);
            for (int y = bottom; y < top; y++) {
                int rgb = color(chunk.getBlockState(pos.set(x, y, z)), y, surface, level, pos);
                int py = (top - 1 - y) * 2, px = t * 2;
                img.setRGB(px, py, rgb);
                img.setRGB(px + 1, py, rgb);
                img.setRGB(px, py + 1, rgb);
                img.setRGB(px + 1, py + 1, rgb);
            }
        }
        return img;
    }

    /** Top-down map around the mouth, 3 px per block: terrain shaded by height, holes by open depth. */
    private static BufferedImage entranceTopDown(ServerLevel level, CaveEntrances.Site s) {
        int half = (int) Math.max(48, s.depth * 1.3f + 24);
        int size = half * 2;
        BufferedImage img = new BufferedImage(size * 3, size * 3, BufferedImage.TYPE_INT_RGB);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int x0 = Math.round(s.mouthX) - half, z0 = Math.round(s.mouthZ) - half;
        for (int dz = 0; dz < size; dz++) {
            for (int dx = 0; dx < size; dx++) {
                int x = x0 + dx, z = z0 + dz;
                ChunkAccess chunk = level.getChunk(x >> 4, z >> 4, ChunkStatus.FULL, true);
                int surface = TerrainColumns.surfaceY(x, z);
                int open = 0;
                for (int y = surface; y > surface - 160; y--) {
                    BlockState b = chunk.getBlockState(pos.set(x, y, z));
                    if (!b.isAir() && !b.is(Blocks.CAVE_AIR) && !b.is(Blocks.WATER)) break;
                    open++;
                }
                int rgb;
                if (open > 3) {
                    int v = Math.max(0, 200 - open * 3);
                    rgb = (v / 3 << 16) | (v / 3 << 8) | v;
                } else {
                    int v = 90 + Math.floorMod(surface * 3, 120);
                    rgb = (v / 2 << 16) | (v << 8) | (v / 2);
                }
                for (int a = 0; a < 3; a++) for (int b2 = 0; b2 < 3; b2++) img.setRGB(dx * 3 + a, dz * 3 + b2, rgb);
            }
        }
        return img;
    }

    private static int color(BlockState s, int y, int surface, ServerLevel level, BlockPos pos) {
        if (s.isAir()) return y > surface ? 0x9CC4FF : 0x101014;
        if (s.is(Blocks.LAVA) || s.is(Blocks.MAGMA_BLOCK)) return 0xFF6A00;
        if (s.is(Blocks.WATER)) return 0x2050E0;
        if (s.is(Blocks.SHROOMLIGHT) || s.is(Blocks.GLOWSTONE) || s.is(Blocks.OCHRE_FROGLIGHT)
                || s.is(Blocks.VERDANT_FROGLIGHT) || s.is(Blocks.SEA_LANTERN) || s.is(Blocks.GLOW_LICHEN)) return 0xFFFF60;
        if (s.is(Blocks.BEDROCK)) return 0x000000;
        String path = BuiltInRegistries.BLOCK.getKey(s.getBlock()).getPath();
        if (path.endsWith("_ore") || path.startsWith("raw_")) {
            if (path.contains("diamond")) return 0x00FFFF;
            if (path.contains("gold")) return 0xFFD700;
            if (path.contains("iron")) return 0xE0A070;
            if (path.contains("copper")) return 0xFF7F50;
            if (path.contains("redstone")) return 0xFF0000;
            if (path.contains("lapis")) return 0x2040FF;
            if (path.contains("emerald")) return 0x00E040;
            if (path.contains("coal")) return 0x303030;
            return 0xFF00FF;
        }
        if (s.is(Blocks.CALCITE)) return 0xFFB0E0;
        if (s.is(Blocks.TUFF)) return 0x6A8A6A;
        if (s.is(Blocks.SMOOTH_BASALT)) return 0x404050;
        if (path.contains("deepslate_brick") || path.contains("deepslate_tile") || path.contains("blackstone")) return 0x8040A0;
        MapColor mc = s.getMapColor(level, pos);
        return mc == null ? 0x707070 : mc.col;
    }

    /** Finds the highest terrain near a point from the coarse map (no chunks are generated). */
    private static int peak(CommandContext<CommandSourceStack> ctx) {
        int x0 = IntegerArgumentType.getInteger(ctx, "x"), z0 = IntegerArgumentType.getInteger(ctx, "z");
        int r = IntegerArgumentType.getInteger(ctx, "radius");
        int bestX = x0, bestZ = z0, best = Integer.MIN_VALUE;
        com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider.beginFarLookup();
        try {
            int step = Math.max(16, r / 48);
            for (int x = x0 - r; x <= x0 + r; x += step) {
                for (int z = z0 - r; z <= z0 + r; z += step) {
                    int y = TerrainColumns.surfaceY(x, z);
                    if (y > best) { best = y; bestX = x; bestZ = z; }
                }
            }
        } finally {
            com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider.endFarLookup();
        }
        String text = "td-peak: highest coarse surface y=" + best + " at " + bestX + " " + bestZ;
        ctx.getSource().sendSuccess(() -> Component.literal(text), false);
        return 1;
    }

    private static int scan(CommandContext<CommandSourceStack> ctx) {
        ServerLevel level = ctx.getSource().getServer().overworld();
        int cx = IntegerArgumentType.getInteger(ctx, "x") >> 4;
        int cz = IntegerArgumentType.getInteger(ctx, "z") >> 4;
        int r = IntegerArgumentType.getInteger(ctx, "radius");
        UnderlandsLayout layout = UnderlandsLayout.current();
        Map<String, Long> counts = new TreeMap<>();
        long underground = 0, air = 0, underlandsAir = 0, underlandsTotal = 0;
        int oceanColumns = 0, oceanRoofBreaches = 0, floorBreaches = 0, columns = 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        long t0 = System.nanoTime();
        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                ChunkAccess chunk = level.getChunk(cx + dx, cz + dz, ChunkStatus.FULL, true);
                for (int lx = 0; lx < 16; lx++) {
                    for (int lz = 0; lz < 16; lz++) {
                        int x = ((cx + dx) << 4) + lx, z = ((cz + dz) << 4) + lz;
                        int surface = TerrainColumns.surfaceY(x, z);
                        columns++;
                        boolean ocean = surface < layout.seaLevel();
                        if (ocean) {
                            oceanColumns++;
                            for (int y = surface - 1; y > surface - layout.roofOcean() + 2; y--) {
                                if (level.getBlockState(pos.set(x, y, z)).isAir()) {
                                    oceanRoofBreaches++;
                                    break;
                                }
                            }
                        }
                        for (int y = layout.minY(); y < layout.minY() + UnderlandsLayout.FLOOR_BUFFER - 2; y++) {
                            if (chunk.getBlockState(pos.set(x, y, z)).isAir()) {
                                floorBreaches++;
                                break;
                            }
                        }
                        for (int y = layout.minY(); y < surface - 6; y++) {
                            BlockState s = chunk.getBlockState(pos.set(x, y, z));
                            underground++;
                            boolean inUnderlands = y >= layout.floorY() && y <= layout.topY();
                            if (inUnderlands) underlandsTotal++;
                            if (s.isAir()) {
                                air++;
                                if (inUnderlands) underlandsAir++;
                                continue;
                            }
                            String path = BuiltInRegistries.BLOCK.getKey(s.getBlock()).getPath();
                            if (path.endsWith("_ore") || path.startsWith("raw_") || path.equals("calcite") || path.equals("tuff")
                                    || path.equals("smooth_basalt") || path.equals("lava") || path.equals("magma_block")
                                    || path.equals("shroomlight") || path.equals("glowstone") || path.endsWith("froglight")
                                    || path.equals("glow_lichen") || path.equals("moss_block") || path.equals("water")
                                    || path.equals("deepslate_tiles") || path.equals("chest") || path.equals("sculk")) {
                                counts.merge(path, 1L, Long::sum);
                            }
                        }
                    }
                }
            }
        }
        long ms = (System.nanoTime() - t0) / 1_000_000;
        StringBuilder sb = new StringBuilder();
        sb.append(String.format("td-scan scale %d, %d columns: underground air %.1f%%, underlands air %.1f%% (y %d..%d)%n",
                layout.scale(), columns, 100.0 * air / Math.max(1, underground), 100.0 * underlandsAir / Math.max(1, underlandsTotal),
                layout.floorY(), layout.topY()));
        sb.append(String.format("ocean columns %d, roof breaches %d; floor-buffer breaches %d; %d ms%n",
                oceanColumns, oceanRoofBreaches, floorBreaches, ms));
        counts.forEach((k, v) -> sb.append(k).append('=').append(v).append(' '));
        String text = sb.toString();
        ctx.getSource().sendSuccess(() -> Component.literal(text), false);
        return 1;
    }
}
