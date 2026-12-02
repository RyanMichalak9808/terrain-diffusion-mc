package com.github.xandergos.terraindiffusionmc.network;

import com.github.xandergos.terraindiffusionmc.config.ConfigService;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Packets between the in-game settings screen and the server. Only clients with TTD installed ever
 * send or receive them; vanilla clients connect as before and can use {@code /td-config} instead.
 * In single player the same packets go to the built-in server, so there is one code path.
 */
public final class ConfigSync {
    private static final int MAX_ENTRIES = 512;

    /** Client asks for the current settings. */
    public record Request() implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(net.minecraft.resources.Identifier.fromNamespaceAndPath("terrain-diffusion-mc", "config_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Request> CODEC = StreamCodec.unit(new Request());

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Client asks the server to save these values (key to raw value). */
    public record Update(Map<String, String> values) implements CustomPacketPayload {
        public static final Type<Update> TYPE = new Type<>(net.minecraft.resources.Identifier.fromNamespaceAndPath("terrain-diffusion-mc", "config_update"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Update> CODEC = CustomPacketPayload.codec(
                (p, buf) -> writeMap(buf, p.values()), buf -> new Update(readMap(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Client asks the server to apply a preset by id (the server resolves it for its own heap). */
    public record ApplyPreset(String id) implements CustomPacketPayload {
        public static final Type<ApplyPreset> TYPE = new Type<>(net.minecraft.resources.Identifier.fromNamespaceAndPath("terrain-diffusion-mc", "config_preset"));
        public static final StreamCodec<RegistryFriendlyByteBuf, ApplyPreset> CODEC = CustomPacketPayload.codec(
                (p, buf) -> buf.writeUtf(p.id(), 64), buf -> new ApplyPreset(buf.readUtf(64)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Server's answer: the saved and running values, whether this player may edit, and a status line. */
    public record Snapshot(boolean canEdit, boolean dedicated, String message, Map<String, String> saved,
                           Map<String, String> running) implements CustomPacketPayload {
        public static final Type<Snapshot> TYPE = new Type<>(net.minecraft.resources.Identifier.fromNamespaceAndPath("terrain-diffusion-mc", "config_snapshot"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Snapshot> CODEC = CustomPacketPayload.codec(
                (p, buf) -> {
                    buf.writeBoolean(p.canEdit());
                    buf.writeBoolean(p.dedicated());
                    buf.writeUtf(p.message(), 4096);
                    writeMap(buf, p.saved());
                    writeMap(buf, p.running());
                },
                buf -> new Snapshot(buf.readBoolean(), buf.readBoolean(), buf.readUtf(4096), readMap(buf), readMap(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    private ConfigSync() {
    }

    /** Registers the packet types (both sides) and the server's handlers. Called from the common initializer. */
    public static void register() {
        PayloadTypeRegistry.serverboundPlay().register(Request.TYPE, Request.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(Update.TYPE, Update.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(ApplyPreset.TYPE, ApplyPreset.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(Snapshot.TYPE, Snapshot.CODEC);

        ServerPlayNetworking.registerGlobalReceiver(Request.TYPE, (payload, ctx) ->
                send(ctx.server(), ctx.player(), ""));
        ServerPlayNetworking.registerGlobalReceiver(Update.TYPE, (payload, ctx) -> {
            MinecraftServer server = ctx.server();
            ServerPlayer player = ctx.player();
            if (!ConfigService.canEdit(server, player)) {
                send(server, player, "Only operators can change Terrain Diffusion settings on this server.");
                return;
            }
            ConfigService.Result result = ConfigService.apply(server, payload.values(), player.getScoreboardName());
            send(server, player, result.summary());
        });
        ServerPlayNetworking.registerGlobalReceiver(ApplyPreset.TYPE, (payload, ctx) -> {
            MinecraftServer server = ctx.server();
            ServerPlayer player = ctx.player();
            if (!ConfigService.canEdit(server, player)) {
                send(server, player, "Only operators can change Terrain Diffusion settings on this server.");
                return;
            }
            com.github.xandergos.terraindiffusionmc.config.ConfigPresets.Preset preset =
                    com.github.xandergos.terraindiffusionmc.config.ConfigPresets.byId(payload.id());
            if (preset == null) {
                send(server, player, "Not saved: unknown preset " + payload.id());
                return;
            }
            ConfigService.Result result = ConfigService.applyPreset(server, preset, player.getScoreboardName());
            send(server, player, (result.ok() ? preset.title() + " preset applied. " : "") + result.summary());
        });
    }

    private static void send(MinecraftServer server, ServerPlayer player, String message) {
        if (!ServerPlayNetworking.canSend(player, Snapshot.TYPE)) return;
        ServerPlayNetworking.send(player, new Snapshot(ConfigService.canEdit(server, player),
                server.isDedicatedServer(), message, ConfigService.savedValues(), ConfigService.runningValues()));
    }

    private static void writeMap(RegistryFriendlyByteBuf buf, Map<String, String> map) {
        buf.writeVarInt(map.size());
        for (var e : map.entrySet()) {
            buf.writeUtf(e.getKey(), 256);
            buf.writeUtf(e.getValue(), 1024);
        }
    }

    private static Map<String, String> readMap(RegistryFriendlyByteBuf buf) {
        int n = buf.readVarInt();
        if (n < 0 || n > MAX_ENTRIES) throw new IllegalArgumentException("too many settings: " + n);
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) map.put(buf.readUtf(256), buf.readUtf(1024));
        return map;
    }
}
