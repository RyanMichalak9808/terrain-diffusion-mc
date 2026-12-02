package com.github.xandergos.terraindiffusionmc.overboost.vault;

import com.github.xandergos.terraindiffusionmc.underlands.UnderlandsLayout;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.material.MapColor;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Operator tools for Abyssal Vaults: {@code /td-vault plan <seed>} prints the layout the assembler
 * grows on a fully open floor, {@code /td-vault build <x> <y> <z> <seed>} builds one at a spot (for
 * testing, without the open-floor check), and {@code /td-vault dump <x> <y> <z> <name>} writes a
 * voxel dump around a vault centre to {@code <game dir>/ttd-dumps/} for tools/overboost/render.py.
 */
public final class VaultCommands {
    private VaultCommands() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("td-vault").requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .then(Commands.literal("plan")
                        .then(Commands.argument("seed", LongArgumentType.longArg()).executes(VaultCommands::plan)))
                .then(Commands.literal("build")
                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("y", IntegerArgumentType.integer())
                                        .then(Commands.argument("z", IntegerArgumentType.integer())
                                                .then(Commands.argument("seed", LongArgumentType.longArg()).executes(VaultCommands::build))))))
                .then(Commands.literal("dump")
                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("y", IntegerArgumentType.integer())
                                        .then(Commands.argument("z", IntegerArgumentType.integer())
                                                .then(Commands.argument("name", StringArgumentType.word()).executes(VaultCommands::dump)))))));
    }

    private static void say(CommandContext<CommandSourceStack> ctx, String s) {
        ctx.getSource().sendSuccess(() -> Component.literal(s), false);
    }

    static int[] allOpen() {
        int[] open = new int[VaultPlanner.G * VaultPlanner.G];
        Arrays.fill(open, 14);
        return open;
    }

    private static int plan(CommandContext<CommandSourceStack> ctx) {
        long seed = LongArgumentType.getLong(ctx, "seed");
        VaultPlanner.Plan p = VaultPlanner.plan(seed, allOpen(), (c, s) -> true, (int) Math.floorMod(seed, 3));
        if (p == null) {
            say(ctx, "no plan");
            return 0;
        }
        say(ctx, p.palette.id() + " gate style " + p.gateStyle + "\n" + p.sketch());
        return 1;
    }

    private static int build(CommandContext<CommandSourceStack> ctx) {
        ServerLevel level = ctx.getSource().getServer().overworld();
        int x = IntegerArgumentType.getInteger(ctx, "x"), y = IntegerArgumentType.getInteger(ctx, "y"), z = IntegerArgumentType.getInteger(ctx, "z");
        long seed = LongArgumentType.getLong(ctx, "seed");
        VaultPlanner.Plan p = VaultPlanner.plan(seed, allOpen(), (c, s) -> true, (int) Math.floorMod(seed, 3));
        if (p == null) {
            say(ctx, "no plan");
            return 0;
        }
        for (int cx = (x - 24) >> 4; cx <= (x + 24) >> 4; cx++)
            for (int cz = (z - 24) >> 4; cz <= (z + 24) >> 4; cz++) level.getChunk(cx, cz, ChunkStatus.FULL, true);
        VaultBuilder.build(level, UnderlandsLayout.current(), RandomSource.create(seed), p, x, z, y);
        say(ctx, new VaultBuilder.Result(x, y, z, p).describe() + "\n" + p.sketch());
        return 1;
    }

    private static int dump(CommandContext<CommandSourceStack> ctx) {
        ServerLevel level = ctx.getSource().getServer().overworld();
        int x = IntegerArgumentType.getInteger(ctx, "x"), y = IntegerArgumentType.getInteger(ctx, "y"), z = IntegerArgumentType.getInteger(ctx, "z");
        int x0 = x - 26, z0 = z - 26, w = 53, d = 53, y0 = y - 8, hgt = 26;
        for (int cx = x0 >> 4; cx <= (x0 + w - 1) >> 4; cx++)
            for (int cz = z0 >> 4; cz <= (z0 + d - 1) >> 4; cz++) level.getChunk(cx, cz, ChunkStatus.FULL, true);
        Map<BlockState, Integer> palette = new HashMap<>();
        List<BlockState> order = new ArrayList<>();
        short[] ids = new short[w * d * hgt];
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int j = 0; j < hgt; j++) {
            for (int k = 0; k < d; k++) {
                for (int i = 0; i < w; i++) {
                    BlockState s = level.getBlockState(pos.set(x0 + i, y0 + j, z0 + k));
                    Integer id = palette.get(s);
                    if (id == null) {
                        id = order.size();
                        palette.put(s, id);
                        order.add(s);
                    }
                    ids[(j * d + k) * w + i] = (short) (int) id;
                }
            }
        }
        File dir = new File(ctx.getSource().getServer().getServerDirectory().toAbsolutePath().toFile(), "ttd-dumps");
        dir.mkdirs();
        String name = StringArgumentType.getString(ctx, "name");
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(new File(dir, name + ".vox"))))) {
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
                MapColor mc = s.getMapColor(level, BlockPos.ZERO);
                out.writeInt(s.isAir() ? -1 : mc == MapColor.NONE ? 0x202020 : mc.col);
            }
            for (short v : ids) out.writeShort(v);
        } catch (IOException e) {
            ctx.getSource().sendFailure(Component.literal("write failed: " + e));
            return 0;
        }
        say(ctx, "dumped " + w + "x" + hgt + "x" + d + " to ttd-dumps/" + name + ".vox");
        return 1;
    }
}
