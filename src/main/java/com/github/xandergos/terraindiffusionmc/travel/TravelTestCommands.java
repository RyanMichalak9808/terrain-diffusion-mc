package com.github.xandergos.terraindiffusionmc.travel;

import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.vehicle.minecart.Minecart;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.PoweredRailBlock;
import net.minecraft.world.level.block.RailBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Operator-only self-tests for the travel boosts on a server with no client, using Fabric's fake
 * player (a real {@code ServerPlayer} with no connection):
 * <ul>
 *   <li>{@code /td-traveltest path <x> <z>}: lays a dirt path and a grass block high in the air and
 *   reports the fake player's movement speed attribute standing on each.</li>
 *   <li>{@code /td-traveltest rail <x> <z> <maxSpeed>}: builds a 260-block straight track with a
 *   powered start, a 90-degree curve and a 40-block leg, rides it, and logs per-tick speed, the top
 *   speed and where the cart ended. maxSpeed is blocks/second (8 = vanilla).</li>
 * </ul>
 */
public final class TravelTestCommands {
    private static final Logger LOG = LoggerFactory.getLogger("TTD travel test");
    private static final int STRAIGHT = 260;
    private static final int LEG = 40;

    private TravelTestCommands() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("td-traveltest").requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .then(Commands.literal("path")
                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                        .executes(TravelTestCommands::path))))
                .then(Commands.literal("rail")
                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                        .then(Commands.argument("maxSpeed", IntegerArgumentType.integer(1, 40))
                                                .executes(TravelTestCommands::rail))))));
    }

    private static int skyY(ServerLevel level) {
        return Math.min(level.getMaxY() - 8, 2040);
    }

    private static int path(CommandContext<CommandSourceStack> ctx) {
        ServerLevel level = ctx.getSource().getServer().overworld();
        int x = IntegerArgumentType.getInteger(ctx, "x"), z = IntegerArgumentType.getInteger(ctx, "z");
        int y = skyY(level);
        level.getChunk(x >> 4, z >> 4, ChunkStatus.FULL, true);
        level.setBlockAndUpdate(new BlockPos(x, y, z), Blocks.DIRT_PATH.defaultBlockState());
        level.setBlockAndUpdate(new BlockPos(x + 3, y, z), Blocks.GRASS_BLOCK.defaultBlockState());
        FakePlayer player = FakePlayer.get(level);
        double boost = TerrainDiffusionConfig.dirtPathSpeedBoost();

        player.setPos(x + 0.5, y + 0.9375, z + 0.5);
        player.setOnGround(true);
        TravelBoosts.apply(player, boost);
        double onPath = player.getAttributeValue(Attributes.MOVEMENT_SPEED);
        player.setPos(x + 3.5, y + 1.0, z + 0.5);
        player.setOnGround(true);
        TravelBoosts.apply(player, boost);
        double onGrass = player.getAttributeValue(Attributes.MOVEMENT_SPEED);
        player.setPos(x + 0.5, y + 0.9375, z + 0.5);
        player.setOnGround(true);
        TravelBoosts.apply(player, boost);
        double backOnPath = player.getAttributeValue(Attributes.MOVEMENT_SPEED);
        TravelBoosts.apply(player, 0.0);

        String text = String.format(Locale.ROOT,
                "td-traveltest path: movement_speed on dirt_path %.4f, on grass %.4f, back on path %.4f (boost %.0f%%)",
                onPath, onGrass, backOnPath, boost * 100);
        LOG.info(text);
        ctx.getSource().sendSuccess(() -> Component.literal(text), false);
        return 1;
    }

    private static int rail(CommandContext<CommandSourceStack> ctx) {
        ServerLevel level = ctx.getSource().getServer().overworld();
        int x = IntegerArgumentType.getInteger(ctx, "x"), z = IntegerArgumentType.getInteger(ctx, "z");
        int maxSpeed = IntegerArgumentType.getInteger(ctx, "maxSpeed");
        int y = skyY(level);
        for (int cx = (x >> 4) - 1; cx <= ((x + STRAIGHT) >> 4) + 1; cx++) {
            for (int cz = ((z - LEG) >> 4) - 1; cz <= (z >> 4) + 1; cz++) {
                level.getChunk(cx, cz, ChunkStatus.FULL, true);
                level.setChunkForced(cx, cz, true);
            }
        }
        int flags = 2 | 16; // send to clients, skip neighbour shape updates: shapes are set explicitly
        BlockState ew = Blocks.RAIL.defaultBlockState().setValue(RailBlock.SHAPE, RailShape.EAST_WEST);
        BlockState ns = Blocks.RAIL.defaultBlockState().setValue(RailBlock.SHAPE, RailShape.NORTH_SOUTH);
        BlockState powered = Blocks.POWERED_RAIL.defaultBlockState()
                .setValue(PoweredRailBlock.SHAPE, RailShape.EAST_WEST).setValue(PoweredRailBlock.POWERED, true);
        for (int i = 0; i <= STRAIGHT; i++) {
            boolean boost = i < 48 || (i % 40 == 0 && i < STRAIGHT - 20);
            level.setBlock(new BlockPos(x + i, y - 1, z), boost ? Blocks.REDSTONE_BLOCK.defaultBlockState() : Blocks.STONE.defaultBlockState(), flags);
            level.setBlock(new BlockPos(x + i, y, z), i == STRAIGHT
                    ? Blocks.RAIL.defaultBlockState().setValue(RailBlock.SHAPE, RailShape.NORTH_WEST)
                    : boost ? powered : ew, flags);
        }
        for (int j = 1; j <= LEG; j++) {
            level.setBlock(new BlockPos(x + STRAIGHT, y - 1, z - j), Blocks.STONE.defaultBlockState(), flags);
            level.setBlock(new BlockPos(x + STRAIGHT, y, z - j), ns, flags);
        }
        level.setBlock(new BlockPos(x + STRAIGHT, y, z - LEG - 1), Blocks.STONE.defaultBlockState(), flags);
        level.setBlock(new BlockPos(x - 1, y, z), Blocks.STONE.defaultBlockState(), flags);

        String previous = TerrainDiffusionConfig.setRuntimeOverride("travel.minecart_max_speed", Integer.toString(maxSpeed));
        Minecart cart = net.minecraft.world.entity.EntityTypes.MINECART.create(level, EntitySpawnReason.COMMAND);
        cart.setPos(x + 0.5, y + 0.0625, z + 0.5);
        level.addFreshEntity(cart);
        FakePlayer rider = FakePlayer.get(level);
        rider.setPos(x + 0.5, y + 0.5, z + 0.5);
        boolean mounted = rider.startRiding(cart, true, false);
        String previousAny = null;
        if (!mounted) {
            // A fake player is not in the world's entity list and vanilla refuses to seat it, so the
            // test seats a pig and tells the boost to accept any passenger for this run only.
            LOG.info("fake player could not ride; using a pig stand-in for this test");
            net.minecraft.world.entity.Entity pig = net.minecraft.world.entity.EntityTypes.PIG.create(level, EntitySpawnReason.COMMAND);
            pig.setPos(x + 0.5, y + 0.5, z + 0.5);
            level.addFreshEntity(pig);
            pig.startRiding(cart, true, false);
            previousAny = TerrainDiffusionConfig.setRuntimeOverride("travel.debug_any_passenger", "true");
        }
        final String restoreAny = previousAny;
        final boolean usedStandIn = !mounted;
        cart.setDeltaMovement(0.2, 0, 0);

        List<Double> speeds = new ArrayList<>();
        int[] tick = {0};
        Vec3[] last = {cart.position()};
        boolean[] done = {false};
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (done[0]) return;
            tick[0]++;
            Vec3 now = cart.position();
            speeds.add(now.subtract(last[0]).horizontalDistance() * 20.0);
            if (tick[0] == 100) {
                LOG.info("tick 100: cart at {} motion {} passenger {} limit {} block {}", cart.position(), cart.getDeltaMovement(),
                        cart.getFirstPassenger(), TravelBoosts.minecartMaxSpeed(cart, level, 0.4),
                        level.getBlockState(cart.blockPosition()));
            }
            last[0] = now;
            if (tick[0] >= 600 || cart.isRemoved()) {
                if (cart.isRemoved()) LOG.warn("cart removed: {}", cart.getRemovalReason());
                done[0] = true;
                TerrainDiffusionConfig.setRuntimeOverride("travel.minecart_max_speed", previous);
                if (usedStandIn) TerrainDiffusionConfig.setRuntimeOverride("travel.debug_any_passenger", restoreAny);
                double top = speeds.stream().mapToDouble(d -> d).max().orElse(0);
                int straightTicks = 0;
                for (double s : speeds) if (s > 0.1) straightTicks++;
                boolean onRail = net.minecraft.world.level.block.BaseRailBlock.isRail(level, cart.blockPosition())
                        || net.minecraft.world.level.block.BaseRailBlock.isRail(level, cart.blockPosition().below());
                boolean reachedLeg = cart.getX() >= x + STRAIGHT && cart.getX() < x + STRAIGHT + 1 && cart.getZ() < z - 1;
                StringBuilder trace = new StringBuilder();
                for (int i = 0; i < speeds.size(); i += 10) trace.append(String.format(Locale.ROOT, "%.1f ", speeds.get(i)));
                String text = String.format(Locale.ROOT,
                        "td-traveltest rail max %d b/s: top speed %.1f b/s, moving for %d ticks, ended at (%.1f, %.1f, %.1f), "
                                + "%s, %s. Speed every 10 ticks: %s",
                        maxSpeed, top, straightTicks, cart.getX(), cart.getY(), cart.getZ(),
                        onRail ? "on the rails" : "OFF THE RAILS",
                        reachedLeg ? "took the curve onto the north leg" : "did NOT reach the north leg", trace);
                LOG.info(text);
                rider.stopRiding();
                cart.ejectPassengers();
                cart.discard();
            }
        });
        ctx.getSource().sendSuccess(() -> Component.literal("td-traveltest rail started; result in the log in 30 s"), false);
        return 1;
    }
}
