package com.github.xandergos.terraindiffusionmc.compat.voxy;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import me.cortex.voxy.common.world.WorldEngine;
import me.cortex.voxy.common.world.WorldSection;
import me.cortex.voxy.common.world.other.Mapper;
import me.cortex.voxy.commonImpl.WorldIdentifier;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;

import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

/**
 * {@code /td-voxy status | replan | render <x> <z> <radius>}: what the bridge has written, and a top-down
 * picture of what Voxy holds around a point, read back from Voxy's own store (ttd-dumps/).
 */
final class VoxyDebugCommands {
    private VoxyDebugCommands() {
    }

    static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(literal("td-voxy")
                .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .then(literal("status").executes(ctx -> {
                    ctx.getSource().sendSuccess(() -> Component.literal("Voxy bridge: " + VoxyBridge.status()), false);
                    return 1;
                }))
                .then(literal("replan").executes(ctx -> {
                    VoxyLodFeeder f = VoxyHooks.feeder();
                    if (f != null) f.replan();
                    ctx.getSource().sendSuccess(() -> Component.literal(
                            "Voxy bridge: plan cleared; columns already in Voxy will be skipped"), false);
                    return 1;
                }))
                .then(literal("render")
                        .then(argument("x", IntegerArgumentType.integer())
                                .then(argument("z", IntegerArgumentType.integer())
                                        .then(argument("radius", IntegerArgumentType.integer(16, 4096))
                                                .executes(VoxyDebugCommands::render))))));
    }

    private static int render(CommandContext<CommandSourceStack> ctx) {
        int cx = IntegerArgumentType.getInteger(ctx, "x");
        int cz = IntegerArgumentType.getInteger(ctx, "z");
        int radius = IntegerArgumentType.getInteger(ctx, "radius");
        ServerLevel level = ctx.getSource().getServer().overworld();
        if (!VoxyLodFeeder.voxyRunning()) {
            ctx.getSource().sendFailure(Component.literal("No Voxy instance in this game"));
            return 0;
        }
        WorldEngine engine = WorldIdentifier.ofEngine(level);
        if (engine == null) {
            ctx.getSource().sendFailure(Component.literal("Voxy has no store for the overworld"));
            return 0;
        }
        Mapper mapper = engine.getMapper();
        int size = radius * 2;
        int x0 = cx - radius, z0 = cz - radius;
        int[] topY = new int[size * size];
        int[] rgb = new int[size * size];
        java.util.Arrays.fill(topY, Integer.MIN_VALUE);
        int minSec = level.getMinY() >> 5, maxSec = level.getMaxY() >> 5;
        int filled = 0;
        for (int sz = z0 >> 5; sz <= (z0 + size - 1) >> 5; sz++) {
            for (int sx = x0 >> 5; sx <= (x0 + size - 1) >> 5; sx++) {
                for (int sy = maxSec; sy >= minSec; sy--) {
                    WorldSection s = engine.acquireIfExists(0, sx, sy, sz);
                    if (s == null) continue;
                    try {
                        long[] data = s._unsafeGetRawDataArray();
                        for (int lz = 0; lz < 32; lz++) {
                            int pz = (sz << 5) + lz - z0;
                            if (pz < 0 || pz >= size) continue;
                            for (int lx = 0; lx < 32; lx++) {
                                int px = (sx << 5) + lx - x0;
                                if (px < 0 || px >= size) continue;
                                int i = pz * size + px;
                                if (topY[i] != Integer.MIN_VALUE) continue;
                                for (int ly = 31; ly >= 0; ly--) {
                                    long v = data[WorldSection.getIndex(lx, ly, lz)];
                                    if (Mapper.isAir(v)) continue;
                                    BlockState state = mapper.getBlockStateFromBlockId(Mapper.getBlockId(v));
                                    topY[i] = (sy << 5) + ly;
                                    rgb[i] = state == null ? 0xff00ff
                                            : state.getMapColor(level, BlockPos.ZERO).col;
                                    filled++;
                                    break;
                                }
                            }
                        }
                    } finally {
                        s.release();
                    }
                }
            }
        }
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        for (int z = 0; z < size; z++) {
            for (int x = 0; x < size; x++) {
                int i = z * size + x;
                if (topY[i] == Integer.MIN_VALUE) {
                    img.setRGB(x, z, 0x000000);
                    continue;
                }
                // Hill shading from the west neighbour so relief shows.
                int west = x > 0 && topY[i - 1] != Integer.MIN_VALUE ? topY[i - 1] : topY[i];
                double shade = Math.max(0.55, Math.min(1.3, 1.0 + (topY[i] - west) * 0.08));
                int c = rgb[i];
                int r = (int) Math.min(255, ((c >> 16) & 255) * shade);
                int g = (int) Math.min(255, ((c >> 8) & 255) * shade);
                int b = (int) Math.min(255, (c & 255) * shade);
                img.setRGB(x, z, (r << 16) | (g << 8) | b);
            }
        }
        // Mark the centre so the picture can be lined up with the world.
        for (int d = -3; d <= 3; d++) {
            if (radius + d >= 0 && radius + d < size) {
                img.setRGB(radius + d, radius, 0xff0000);
                img.setRGB(radius, radius + d, 0xff0000);
            }
        }
        try {
            File dir = new File("ttd-dumps");
            dir.mkdirs();
            File out = new File(dir, "voxy_" + cx + "_" + cz + "_r" + radius + ".png");
            ImageIO.write(img, "png", out);
            int pct = (int) (100L * filled / ((long) size * size));
            ctx.getSource().sendSuccess(() -> Component.literal("Voxy render: " + pct + "% of columns hold blocks, wrote "
                    + out.getPath()), false);
            return 1;
        } catch (Exception e) {
            ctx.getSource().sendFailure(Component.literal("Render failed: " + e));
            return 0;
        }
    }
}
