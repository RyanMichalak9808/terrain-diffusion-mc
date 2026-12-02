package com.github.xandergos.terraindiffusionmc.config;

import com.github.xandergos.terraindiffusionmc.TerrainDiffusionMc;
import net.minecraft.commands.Commands;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Server-side entry point for changing settings from the settings screen, the {@code /td-config}
 * chat menu and presets: validates against {@link SettingsCatalog}, writes the config file, re-reads
 * it and re-applies what can change in a running game (the same path as {@code /td-reload}).
 */
public final class ConfigService {
    private static final Logger LOG = LoggerFactory.getLogger(ConfigService.class);

    public record Result(List<String> changed, List<String> restart, List<String> newChunks, List<String> errors) {
        public boolean ok() {
            return errors.isEmpty();
        }

        /** One line for chat and the settings screen. */
        public String summary() {
            StringBuilder sb = new StringBuilder();
            if (changed.isEmpty() && errors.isEmpty()) return "No changes.";
            if (!changed.isEmpty()) sb.append("Saved ").append(changed.size()).append(changed.size() == 1 ? " setting." : " settings.");
            if (!restart.isEmpty() && !changed.isEmpty()) {
                List<String> names = labels(restart);
                sb.append(" Restart to apply: ").append(names.size() <= 2 ? String.join(", ", names)
                        : names.get(0) + " and " + (names.size() - 1) + " more").append('.');
            }
            if (!newChunks.isEmpty()) sb.append(" New chunks only: ").append(newChunks.size()).append('.');
            if (!errors.isEmpty()) sb.append(sb.isEmpty() ? "" : " ").append("Not saved: ").append(String.join("; ", errors)).append('.');
            return sb.toString().trim();
        }

        private static List<String> labels(List<String> keys) {
            List<String> out = new ArrayList<>();
            for (String k : keys) {
                SettingsCatalog.Setting s = SettingsCatalog.get(k);
                out.add(s != null ? s.label() : k);
            }
            return out;
        }
    }

    private ConfigService() {
    }

    /**
     * Who may change settings: operators (permission level 2+, like /td-reload), and the owner of a
     * single-player world even with cheats off.
     */
    public static boolean canEdit(MinecraftServer server, ServerPlayer player) {
        if (player == null) return true;
        if (server != null && server.isSingleplayerOwner(player.nameAndId())) return true;
        return Commands.LEVEL_GAMEMASTERS.check(player.permissions());
    }

    /** Saved values (what the config file says) for every catalog setting. */
    public static Map<String, String> savedValues() {
        Map<String, String> out = new LinkedHashMap<>();
        for (SettingsCatalog.Setting s : SettingsCatalog.all()) {
            String v = TerrainDiffusionConfig.savedValue(s.key());
            if (v != null) out.put(s.key(), v);
        }
        out.put(ConfigPresets.ACTIVE_KEY, activePreset());
        return out;
    }

    /**
     * On a fresh install (no config file before this launch), applies the preset that fits this
     * machine: Server: Live or Server: No GPU on a dedicated server, Gameplay in single player.
     * Runs during mod initialization, so restart-only values (device, offload) apply right away.
     */
    public static void applyFirstBootPreset(boolean dedicatedServer) {
        if (!TerrainDiffusionConfig.createdThisBoot()) {
            LOG.info("TTD settings: active preset {} ({}, {} build). Change with the TTD Settings button or /td-config preset <name>.",
                    activePreset(), dedicatedServer ? "dedicated server" : "client", TerrainDiffusionConfig.buildVariant());
            return;
        }
        ConfigPresets.Preset preset = ConfigPresets.detect(dedicatedServer, TerrainDiffusionConfig.buildVariant());
        Map<String, String> values = new LinkedHashMap<>(ConfigPresets.resolve(preset));
        values.put(ConfigPresets.ACTIVE_KEY, preset.id());
        try {
            TerrainDiffusionConfig.saveUserValues(values);
            TerrainDiffusionConfig.adoptRestartSettingsNow();
            LOG.info("TTD settings: new config, applied the {} preset ({}, {} build).", preset.title(),
                    dedicatedServer ? "dedicated server" : "client", TerrainDiffusionConfig.buildVariant());
        } catch (Exception e) {
            LOG.warn("Could not apply the first-boot preset {}: {}", preset.id(), e.toString());
        }
    }

    /** Values the running game uses (differ from saved only for restart-only settings). */
    public static Map<String, String> runningValues() {
        Map<String, String> out = new LinkedHashMap<>();
        for (SettingsCatalog.Setting s : SettingsCatalog.all()) {
            String v = TerrainDiffusionConfig.runningValue(s.key());
            if (v != null) out.put(s.key(), v);
        }
        return out;
    }

    /** Applies a preset (with its per-machine adjustments) and records it as the active preset. */
    public static synchronized Result applyPreset(MinecraftServer server, ConfigPresets.Preset preset, String who) {
        return apply(server, ConfigPresets.resolve(preset), who, preset.id());
    }

    /** The preset applied last, "custom" after a hand edit, or "none". */
    public static String activePreset() {
        String v = TerrainDiffusionConfig.savedValue(ConfigPresets.ACTIVE_KEY);
        return v == null || v.isBlank() ? "none" : v;
    }

    /** Validates, saves and applies {@code requested} (key to raw value). Must run on the server thread. */
    public static synchronized Result apply(MinecraftServer server, Map<String, String> requested, String who) {
        return apply(server, requested, who, null);
    }

    private static Result apply(MinecraftServer server, Map<String, String> requested, String who, String presetId) {
        Map<String, String> toWrite = new LinkedHashMap<>();
        List<String> changed = new ArrayList<>();
        List<String> restart = new ArrayList<>();
        List<String> newChunks = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        for (var e : requested.entrySet()) {
            SettingsCatalog.Setting s = SettingsCatalog.get(e.getKey());
            if (s == null) {
                errors.add("unknown setting " + e.getKey());
                continue;
            }
            String v = s.normalize(e.getValue());
            if (v == null) {
                errors.add(s.label() + " must be " + s.rangeText());
                continue;
            }
            String saved = s.normalize(TerrainDiffusionConfig.savedValue(s.key()));
            if (v.equals(saved)) continue;
            toWrite.put(s.key(), v);
            changed.add(s.key());
            if (s.applies() == SettingsCatalog.Applies.RESTART) restart.add(s.key());
            if (s.applies() == SettingsCatalog.Applies.NEW_CHUNKS) newChunks.add(s.key());
        }
        if (presetId != null && errors.isEmpty()) {
            toWrite.put(ConfigPresets.ACTIVE_KEY, presetId);
        } else if (!toWrite.isEmpty() && !"none".equals(activePreset())) {
            toWrite.put(ConfigPresets.ACTIVE_KEY, "custom");
        }
        if (!toWrite.isEmpty()) {
            try {
                TerrainDiffusionConfig.saveUserValues(toWrite);
                LOG.info("Settings changed by {}: {}", who, toWrite);
                if (server != null) TerrainDiffusionMc.applyReloadedConfig(server);
            } catch (Exception ex) {
                LOG.error("Saving settings failed", ex);
                errors.add("could not write the config file: " + ex.getMessage());
                changed.clear();
                restart.clear();
                newChunks.clear();
            }
        }
        // Restart-only settings that were saved earlier and are still waiting for a restart.
        restart.clear();
        for (String key : SettingsCatalog.restartKeys()) {
            if (pendingRestart(key)) restart.add(key);
        }
        return new Result(changed, restart, newChunks, errors);
    }

    /** Whether a restart-only setting's saved value differs from the one the game is running with. */
    public static boolean pendingRestart(String key) {
        SettingsCatalog.Setting s = SettingsCatalog.get(key);
        if (s == null) return false;
        String saved = s.normalize(TerrainDiffusionConfig.savedValue(key));
        String running = s.normalize(TerrainDiffusionConfig.runningValue(key));
        return saved != null && !saved.equals(running);
    }

    /** Every setting back to the bundled default. */
    public static Map<String, String> defaults() {
        Map<String, String> out = new LinkedHashMap<>();
        for (SettingsCatalog.Setting s : SettingsCatalog.all()) {
            String d = TerrainDiffusionConfig.defaultValue(s.key());
            if (d != null) out.put(s.key(), d);
        }
        return out;
    }
}
