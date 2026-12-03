package com.github.xandergos.terraindiffusionmc.overboost;

import com.github.xandergos.terraindiffusionmc.twinscroll.TwinScroll;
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
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.MapColor;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.BufferedOutputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Operator tools for Overboost: {@code /td-overboost status | find | site | trail | render | dump}.
 * The render and dump outputs land in {@code <game dir>/ttd-dumps/}.
 */
public final class OverboostCommands {
    private OverboostCommands() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("td-overboost").requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .then(Commands.literal("status").executes(OverboostCommands::status))
                .then(Commands.literal("find")
                        .then(Commands.argument("theme", StringArgumentType.word())
                                .then(Commands.argument("x", IntegerArgumentType.integer())
                                        .then(Commands.argument("z", IntegerArgumentType.integer())
                                                .then(Commands.argument("radius", IntegerArgumentType.integer(64, 65536))
                                                        .executes(OverboostCommands::find))))))
                .then(Commands.literal("site")
                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                        .executes(OverboostCommands::site))))
                .then(Commands.literal("trail")
                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                        .then(Commands.argument("name", StringArgumentType.word())
                                                .executes(OverboostCommands::trail)))))
                .then(Commands.literal("render")
                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                        .then(Commands.argument("name", StringArgumentType.word())
                                                .executes(OverboostCommands::render)))))
                .then(Commands.literal("dump")
                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                        .then(Commands.argument("name", StringArgumentType.word())
                                                .executes(OverboostCommands::dump))))));
    }

    static File outDir(CommandContext<CommandSourceStack> ctx) {
        File dir = new File(ctx.getSource().getServer().getServerDirectory().toAbsolutePath().toFile(), "ttd-dumps");
        dir.mkdirs();
        return dir;
    }

    static void say(CommandContext<CommandSourceStack> ctx, String s) {
        ctx.getSource().sendSuccess(() -> Component.literal(s), false);
    }

    static OverboostStructure.ColumnProbe probe(ServerLevel level) {
        return new OverboostStructure.ColumnProbe(level.getChunkSource().getGenerator(), level, level.getChunkSource().randomState());
    }

    static OverboostPlanner.Plan planNear(ServerLevel level, int x, int z) {
        List<ChunkPos> sites = OverboostSites.sitesNear(x, z, OverboostSites.spacing() * 16);
        ChunkPos best = null;
        double bd = Double.MAX_VALUE;
        for (ChunkPos s : sites) {
            double d = Math.hypot(s.getMiddleBlockX() - x, s.getMiddleBlockZ() - z);
            if (d < bd) {
                bd = d;
                best = s;
            }
        }
        if (best == null) return null;
        return OverboostPlanner.plan(level.getSeed(), best.x(), best.z(), probe(level));
    }

    static String describe(OverboostPlanner.Plan p) {
        if (p.theme() == null) return "site " + p.siteChunkX() + "," + p.siteChunkZ() + ": nothing (" + p.reason() + ")";
        Map<String, Integer> counts = new java.util.TreeMap<>();
        for (Blueprint.Module m : p.modules()) counts.merge(m.name(), 1, Integer::sum);
        return String.format(Locale.ROOT, "site %d,%d: %s at %d %d %d, %d modules %s, gate %d %d %d facing %s; %s%s",
                p.siteChunkX(), p.siteChunkZ(), p.theme().id, p.centerX(), p.anchorY(), p.centerZ(), p.modules().size(), counts,
                p.gateX(), p.gateY(), p.gateZ(), "NESW".charAt(p.gateRot()), p.reason(),
                p.repairs().isEmpty() ? "" : "; repairs " + p.repairs());
    }

    private static int status(CommandContext<CommandSourceStack> ctx) {
        say(ctx, "Overboost: " + TwinScroll.Channel.OVERBOOST.modelFile + " " + Overboost.status() + " {" + Overboost.stats() + "}, sites every "
                + OverboostSites.spacing() + " chunks, active=" + OverboostSites.active());
        return 1;
    }

    private static int find(CommandContext<CommandSourceStack> ctx) {
        ServerLevel level = ctx.getSource().getServer().overworld();
        String theme = StringArgumentType.getString(ctx, "theme");
        int x = IntegerArgumentType.getInteger(ctx, "x"), z = IntegerArgumentType.getInteger(ctx, "z");
        int radius = IntegerArgumentType.getInteger(ctx, "radius");
        List<ChunkPos> sites = OverboostSites.sitesNear(x, z, radius);
        sites.sort((a, b) -> Double.compare(Math.hypot(a.getMiddleBlockX() - x, a.getMiddleBlockZ() - z),
                Math.hypot(b.getMiddleBlockX() - x, b.getMiddleBlockZ() - z)));
        int shown = 0;
        Map<String, Integer> tally = new HashMap<>();
        for (ChunkPos s : sites) {
            boolean under = OverboostPlanner.underlandsSite(level.getSeed(), s.x(), s.z());
            if (!theme.equals("any") && !theme.equals("all") && under != theme.equals("underlands_ruin")) {
                tally.merge(under ? "underlands (skipped)" : "surface (skipped)", 1, Integer::sum);
                continue;
            }
            OverboostPlanner.Plan p = OverboostPlanner.plan(level.getSeed(), s.x(), s.z(), probe(level));
            String id = p.theme() == null ? "none: " + p.reason().replaceAll("[ (].*", "") : p.theme().id;
            tally.merge(id, 1, Integer::sum);
            boolean all = theme.equals("all"); // every site, built or not, with its reason
            if ((all || (theme.equals("any") ? p.theme() != null : id.equals(theme))) && shown < (all ? 64 : 12)) {
                say(ctx, describe(p));
                shown++;
            }
        }
        say(ctx, sites.size() + " sites within " + radius + ": " + tally);
        return shown;
    }

    private static int site(CommandContext<CommandSourceStack> ctx) {
        ServerLevel level = ctx.getSource().getServer().overworld();
        OverboostPlanner.Plan p = planNear(level, IntegerArgumentType.getInteger(ctx, "x"), IntegerArgumentType.getInteger(ctx, "z"));
        say(ctx, p == null ? "no Overboost sites (structure set missing?)" : describe(p));
        return 1;
    }

    /** Plans the trail for the nearest site and writes the plan, the A* route and a height grid as JSON. */
    private static int trail(CommandContext<CommandSourceStack> ctx) {
        ServerLevel level = ctx.getSource().getServer().overworld();
        OverboostPlanner.Plan p = planNear(level, IntegerArgumentType.getInteger(ctx, "x"), IntegerArgumentType.getInteger(ctx, "z"));
        if (p == null || p.theme() == null) {
            say(ctx, p == null ? "no site" : describe(p));
            return 0;
        }
        Trail t = Trails.get(p);
        String name = StringArgumentType.getString(ctx, "name");
        try {
            writeTrailJson(new File(outDir(ctx), name + ".trail.json"), p, t);
        } catch (IOException e) {
            ctx.getSource().sendFailure(Component.literal("write failed: " + e));
            return 0;
        }
        if (t == null) {
            say(ctx, describe(p) + "; no trail");
            return 0;
        }
        say(ctx, String.format(Locale.ROOT, "%s; trail %d blocks, drop %.0f, %d hairpins, %d A* nodes, %d expanded, %d chunks, head at %d %d %d (%s)",
                describe(p), t.length(), t.drop(), t.hairpins, t.route.nodes().size(), t.route.expanded(), t.chunks(),
                t.route.headX(), t.route.headY(), t.route.headZ(), t.route.note()));
        return 1;
    }

    static void writeTrailJson(File f, OverboostPlanner.Plan p, Trail t) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"theme\":\"").append(p.theme().id).append("\",\"origin\":[").append(p.originX()).append(',').append(p.originZ())
                .append("],\"anchorY\":").append(p.anchorY()).append(",\"gate\":[").append(p.gateX()).append(',').append(p.gateY())
                .append(',').append(p.gateZ()).append(',').append(p.gateRot()).append("],\"modules\":[");
        for (int i = 0; i < p.modules().size(); i++) {
            Blueprint.Module m = p.modules().get(i);
            if (i > 0) sb.append(',');
            sb.append('[').append(m.cellX()).append(',').append(m.cellZ()).append(',').append(m.kind()).append(',').append(m.rot())
                    .append(',').append(m.level()).append(']');
        }
        sb.append(']');
        if (t != null) {
            sb.append(",\"route\":[");
            for (int i = 0; i < t.route.nodes().size(); i++) {
                if (i > 0) sb.append(',');
                sb.append('[').append(t.route.nodes().get(i)[0]).append(',').append(t.route.nodes().get(i)[1]).append(']');
            }
            sb.append("],\"head\":[").append(t.route.headX()).append(',').append(t.route.headY()).append(',').append(t.route.headZ()).append("],\"trail\":[");
            for (int i = 0; i < t.length(); i++) {
                if (i > 0) sb.append(',');
                sb.append(String.format(Locale.ROOT, "[%.2f,%.2f,%.2f,%d]", t.x[i], t.z[i], t.y[i], t.flags[i]));
            }
            sb.append(']');
            // Ground heights every 4 blocks over the trail's box, for plotting.
            float minX = Float.MAX_VALUE, minZ = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
            for (int i = 0; i < t.length(); i++) {
                minX = Math.min(minX, t.x[i]);
                maxX = Math.max(maxX, t.x[i]);
                minZ = Math.min(minZ, t.z[i]);
                maxZ = Math.max(maxZ, t.z[i]);
            }
            int gx0 = (int) Math.min(minX, p.originX()) - 48, gz0 = (int) Math.min(minZ, p.originZ()) - 48;
            int gx1 = (int) Math.max(maxX, p.originX() + 128) + 48, gz1 = (int) Math.max(maxZ, p.originZ() + 128) + 48;
            OverboostPlanner.Ground g = OverboostPlanner.terrainGround();
            int step = 4;
            int w = (gx1 - gx0) / step + 1, h = (gz1 - gz0) / step + 1;
            sb.append(",\"grid\":{\"x0\":").append(gx0).append(",\"z0\":").append(gz0).append(",\"step\":").append(step)
                    .append(",\"w\":").append(w).append(",\"h\":").append(h).append(",\"y\":[");
            for (int i = 0; i < h; i++) {
                for (int j = 0; j < w; j++) {
                    if (i > 0 || j > 0) sb.append(',');
                    sb.append(g.at(gx0 + j * step, gz0 + i * step));
                }
            }
            sb.append("]}");
        }
        sb.append('}');
        try (FileWriter w = new FileWriter(f)) {
            w.write(sb.toString());
        }
    }

    /**
     * Generates the structure's chunks and every chunk its trail touches, then draws a top-down map:
     * generated chunks in block colours with hillshade, everything else as a grey heightmap.
     */
    private static int render(CommandContext<CommandSourceStack> ctx) {
        ServerLevel level = ctx.getSource().getServer().overworld();
        OverboostPlanner.Plan p = planNear(level, IntegerArgumentType.getInteger(ctx, "x"), IntegerArgumentType.getInteger(ctx, "z"));
        if (p == null || p.theme() == null) {
            say(ctx, p == null ? "no site" : describe(p));
            return 0;
        }
        Trail t = p.theme().surface ? Trails.get(p) : null;
        Set<Long> chunks = new HashSet<>();
        int x0 = p.originX() - 16, z0 = p.originZ() - 16, x1 = p.originX() + 144, z1 = p.originZ() + 144;
        for (int cx = x0 >> 4; cx <= x1 >> 4; cx++) for (int cz = z0 >> 4; cz <= z1 >> 4; cz++) chunks.add(ChunkPos.pack(cx, cz));
        if (t != null) {
            for (int i = 0; i < t.length(); i++) {
                int bx = (int) Math.floor(t.x[i]), bz = (int) Math.floor(t.z[i]);
                for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) chunks.add(ChunkPos.pack((bx >> 4) + dx, (bz >> 4) + dz));
                x0 = Math.min(x0, bx - 24);
                z0 = Math.min(z0, bz - 24);
                x1 = Math.max(x1, bx + 24);
                z1 = Math.max(z1, bz + 24);
            }
        }
        long t0 = System.currentTimeMillis();
        for (long k : chunks) level.getChunk(ChunkPos.getX(k), ChunkPos.getZ(k), ChunkStatus.FULL, true);
        int w = x1 - x0, h = z1 - z0;
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        OverboostPlanner.Ground g = OverboostPlanner.terrainGround();
        int[] tops = new int[w * h];
        int[] rgb = new int[w * h];
        for (int z = 0; z < h; z++) {
            for (int x = 0; x < w; x++) {
                int bx = x0 + x, bz = z0 + z;
                long key = ChunkPos.pack(bx >> 4, bz >> 4);
                if (chunks.contains(key)) {
                    ChunkAccess c = level.getChunk(bx >> 4, bz >> 4, ChunkStatus.FULL, true);
                    int top = c.getHeight(Heightmap.Types.WORLD_SURFACE, bx & 15, bz & 15);
                    BlockState s = c.getBlockState(new BlockPos(bx, top, bz));
                    tops[z * w + x] = top;
                    rgb[z * w + x] = colour(s, level, bx, top, bz);
                } else {
                    int y = g.at(bx, bz);
                    tops[z * w + x] = y;
                    int v = Math.max(40, Math.min(200, 90 + (y - 63) / 2));
                    rgb[z * w + x] = 0x1000000 | (v << 16) | (v << 8) | v; // marker bit: heightmap only
                }
            }
        }
        for (int z = 0; z < h; z++) {
            for (int x = 0; x < w; x++) {
                int c = rgb[z * w + x];
                int north = z > 0 ? tops[(z - 1) * w + x] : tops[z * w + x];
                int west = x > 0 ? tops[z * w + x - 1] : tops[z * w + x];
                int d = (tops[z * w + x] - north) + (tops[z * w + x] - west);
                float shade = Math.max(0.55f, Math.min(1.35f, 1f + d * 0.06f));
                int r = Math.min(255, (int) (((c >> 16) & 255) * shade));
                int gg = Math.min(255, (int) (((c >> 8) & 255) * shade));
                int b = Math.min(255, (int) ((c & 255) * shade));
                img.setRGB(x, z, (r << 16) | (gg << 8) | b);
            }
        }
        String name = StringArgumentType.getString(ctx, "name");
        try {
            ImageIO.write(img, "png", new File(outDir(ctx), name + ".png"));
            writeTrailJson(new File(outDir(ctx), name + ".trail.json"), p, t);
        } catch (IOException e) {
            ctx.getSource().sendFailure(Component.literal("write failed: " + e));
            return 0;
        }
        say(ctx, describe(p) + "; rendered " + w + "x" + h + " from " + chunks.size() + " chunks in "
                + (System.currentTimeMillis() - t0) / 1000 + " s; origin " + x0 + "," + z0);
        return 1;
    }

    static int colour(BlockState s, ServerLevel level, int x, int y, int z) {
        String id = BuiltInRegistries.BLOCK.getKey(s.getBlock()).getPath();
        if (id.equals("dirt_path")) return 0xC8A050;
        if (id.contains("slab") && id.contains("cobble")) return 0xD0D0D0;
        MapColor mc = s.getMapColor(level, new BlockPos(x, y, z));
        return mc == MapColor.NONE ? 0x202020 : mc.col;
    }

    /** Voxel dump of the structure's box (generated to FULL) for the offline isometric renderer. */
    private static int dump(CommandContext<CommandSourceStack> ctx) {
        ServerLevel level = ctx.getSource().getServer().overworld();
        OverboostPlanner.Plan p = planNear(level, IntegerArgumentType.getInteger(ctx, "x"), IntegerArgumentType.getInteger(ctx, "z"));
        if (p == null || p.theme() == null) {
            say(ctx, p == null ? "no site" : describe(p));
            return 0;
        }
        int x0 = p.originX() - 16, z0 = p.originZ() - 16, w = 160, d = 160;
        int lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE;
        for (Blueprint.Module m : p.modules()) {
            lo = Math.min(lo, p.floorY(m));
            hi = Math.max(hi, p.floorY(m) + 22);
        }
        lo -= 40;
        int y0 = Math.max(level.getMinY(), lo), y1 = Math.min(level.getMaxY(), hi);
        int hgt = y1 - y0 + 1;
        for (int cx = x0 >> 4; cx <= (x0 + w - 1) >> 4; cx++)
            for (int cz = z0 >> 4; cz <= (z0 + d - 1) >> 4; cz++) level.getChunk(cx, cz, ChunkStatus.FULL, true);
        Map<BlockState, Integer> palette = new HashMap<>();
        List<BlockState> order = new ArrayList<>();
        short[] ids = new short[w * d * hgt];
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int y = 0; y < hgt; y++) {
            for (int z = 0; z < d; z++) {
                for (int x = 0; x < w; x++) {
                    pos.set(x0 + x, y0 + y, z0 + z);
                    BlockState s = level.getBlockState(pos);
                    Integer id = palette.get(s);
                    if (id == null) {
                        id = order.size();
                        palette.put(s, id);
                        order.add(s);
                    }
                    ids[(y * d + z) * w + x] = (short) (int) id;
                }
            }
        }
        String name = StringArgumentType.getString(ctx, "name");
        File f = new File(outDir(ctx), name + ".vox");
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(f)))) {
            out.writeInt(0x54544456);
            out.writeInt(w);
            out.writeInt(hgt);
            out.writeInt(d);
            out.writeInt(x0);
            out.writeInt(y0);
            out.writeInt(z0);
            out.writeInt(order.size());
            for (BlockState s : order) {
                out.writeUTF(BuiltInRegistries.BLOCK.getKey(s.getBlock()).toString());
                out.writeInt(s.isAir() ? -1 : colour(s, level, x0, y0, z0));
            }
            for (short v : ids) out.writeShort(v);
            writeTrailJson(new File(outDir(ctx), name + ".trail.json"), p, p.theme().surface ? Trails.get(p) : null);
        } catch (IOException e) {
            ctx.getSource().sendFailure(Component.literal("write failed: " + e));
            return 0;
        }
        say(ctx, describe(p) + "; dumped " + w + "x" + hgt + "x" + d + " from y " + y0);
        return 1;
    }
}
