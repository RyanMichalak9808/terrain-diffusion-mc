package com.github.xandergos.terraindiffusionmc.travel;

import com.github.xandergos.terraindiffusionmc.TerrainDiffusionMc;
import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.phys.Vec3;

/**
 * Server-side travel boosts that need nothing on the client.
 *
 * <ul>
 *   <li><b>Dirt paths:</b> a transient movement-speed attribute modifier while a player (or the
 *       mount they ride) stands on {@code minecraft:dirt_path} (or a bottom cobblestone slab, as trails use on half steps). Attribute modifiers are synced to
 *       every client by vanilla's attribute packet, and the client's own movement code applies
 *       them, so an unmodded client moves at the boosted speed with no rubber-banding.</li>
 *   <li><b>Fast rails:</b> {@link #minecartMaxSpeed} raises the old (non-experimental) minecart
 *       physics' per-tick move limit on long straight, level track. The server is authoritative
 *       for minecart motion and clients only interpolate the positions it sends, so this too
 *       works with a vanilla client.</li>
 * </ul>
 */
public final class TravelBoosts {
    private static final Identifier DIRT_PATH_SPEED =
            Identifier.fromNamespaceAndPath(TerrainDiffusionMc.MOD_ID, "dirt_path_speed");

    /** Vanilla's per-tick minecart move limit on land (0.4 blocks per tick = 8 blocks per second). */
    public static final double VANILLA_MAX_SPEED = 0.4;

    /** Straight track the cart must see ahead before it may run faster than vanilla. */
    private static final int LOOKAHEAD_BLOCKS = 4;

    private TravelBoosts() {
    }

    public static void register() {
        ServerTickEvents.END_SERVER_TICK.register(TravelBoosts::tickDirtPaths);
    }

    // ---------------------------------------------------------------------------------------
    // Dirt paths
    // ---------------------------------------------------------------------------------------

    private static void tickDirtPaths(MinecraftServer server) {
        double boost = TerrainDiffusionConfig.dirtPathSpeedBoost();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            Entity vehicle = player.getControlledVehicle();
            if (vehicle instanceof LivingEntity mount) {
                // Riding: the mount walks on the path, so the mount gets the boost.
                apply(mount, boost);
                apply(player, 0.0);
            } else {
                apply(player, boost);
            }
        }
    }

    /** Adds or removes the path modifier. Airborne entities keep their state so jumps don't flicker. */
    static void apply(LivingEntity entity, double boost) {
        AttributeInstance speed = entity.getAttribute(Attributes.MOVEMENT_SPEED);
        if (speed == null) return;
        boolean has = speed.hasModifier(DIRT_PATH_SPEED);
        boolean want;
        if (boost <= 0.0 || entity.isPassenger() && !(entity instanceof Player) && entity.getControllingPassenger() == null) {
            want = false;
        } else if (entity.onGround()) {
            want = isOnDirtPath(entity);
        } else {
            want = has && !entity.isInWater() && entity.fallDistance < 3.0;
        }
        if (entity instanceof Player p && (p.isSpectator() || p.getAbilities().flying)) want = false;

        if (want && !has) {
            speed.addTransientModifier(new AttributeModifier(DIRT_PATH_SPEED, boost,
                    AttributeModifier.Operation.ADD_MULTIPLIED_BASE));
        } else if (!want && has) {
            speed.removeModifier(DIRT_PATH_SPEED);
        } else if (want) {
            AttributeModifier current = speed.getModifier(DIRT_PATH_SPEED);
            if (current != null && current.amount() != boost) {
                speed.addOrUpdateTransientModifier(new AttributeModifier(DIRT_PATH_SPEED, boost,
                        AttributeModifier.Operation.ADD_MULTIPLIED_BASE));
            }
        }
    }

    private static boolean isOnDirtPath(Entity entity) {
        // Dirt path is 15/16 of a block tall, so the block "on" is the path itself; checking the
        // block at the feet as well covers snow layers or carpets some builders put on paths.
        if (isPathSurface(entity.getBlockStateOn())) return true;
        BlockPos feet = BlockPos.containing(entity.getX(), entity.getY() - 0.2, entity.getZ());
        return isPathSurface(entity.level().getBlockState(feet));
    }

    /**
     * Blocks that count as path: dirt path, and the bottom cobblestone slabs the Overboost trails
     * lay on half-block steps, so climbing a trail doesn't drop the boost on every other block.
     */
    static boolean isPathSurface(BlockState state) {
        return state.is(Blocks.DIRT_PATH)
                || state.is(Blocks.COBBLESTONE_SLAB) && state.getValue(SlabBlock.TYPE) == SlabType.BOTTOM;
    }

    // ---------------------------------------------------------------------------------------
    // Minecarts
    // ---------------------------------------------------------------------------------------

    /**
     * The per-tick move limit for a cart under the old minecart physics. Returns vanilla's limit
     * unless a player rides the cart on straight, level track that continues straight for
     * {@value #LOOKAHEAD_BLOCKS} blocks ahead -- so carts drop to vanilla speed before curves,
     * slopes and track ends, which the old physics can't take faster without derailing.
     */
    public static double minecartMaxSpeed(AbstractMinecart cart, ServerLevel level, double vanilla) {
        double configured = TerrainDiffusionConfig.minecartMaxSpeed() / 20.0;
        if (configured <= vanilla || vanilla < VANILLA_MAX_SPEED) return vanilla; // off, or in water
        if (!(cart.getFirstPassenger() instanceof Player)
                && !(cart.isVehicle() && TerrainDiffusionConfig.debugAnyPassenger())) return vanilla;

        BlockPos pos = cart.blockPosition();
        BlockState state = level.getBlockState(pos);
        if (!BaseRailBlock.isRail(state)) {
            pos = pos.below();
            state = level.getBlockState(pos);
            if (!BaseRailBlock.isRail(state)) return vanilla;
        }
        RailShape shape = shapeOf(state);
        if (shape != RailShape.NORTH_SOUTH && shape != RailShape.EAST_WEST) return vanilla;

        Vec3 motion = cart.getDeltaMovement();
        Direction ahead;
        if (shape == RailShape.EAST_WEST) {
            if (Math.abs(motion.x) < 1.0e-4) return vanilla;
            ahead = motion.x > 0 ? Direction.EAST : Direction.WEST;
        } else {
            if (Math.abs(motion.z) < 1.0e-4) return vanilla;
            ahead = motion.z > 0 ? Direction.SOUTH : Direction.NORTH;
        }

        BlockPos.MutableBlockPos probe = pos.mutable();
        for (int i = 0; i < LOOKAHEAD_BLOCKS; i++) {
            probe.move(ahead);
            BlockState next = level.getBlockState(probe);
            if (!BaseRailBlock.isRail(next) || shapeOf(next) != shape) return vanilla;
        }
        return configured;
    }

    private static RailShape shapeOf(BlockState state) {
        return state.getValue(((BaseRailBlock) state.getBlock()).getShapeProperty());
    }
}
