package com.github.xandergos.terraindiffusionmc.config;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;

import java.util.Map;

import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

/**
 * {@code /td-config}: the settings menu in chat, for vanilla clients, the server console and
 * anyone without the client mod. Click a category to list its settings, click a value to change it.
 * Operators only (and the single-player world owner).
 *
 * <pre>
 * /td-config                       categories and presets
 * /td-config show &lt;category&gt;       settings in a category, clickable
 * /td-config set &lt;key&gt; &lt;value&gt;     change one setting
 * /td-config reset &lt;key&gt;|all       back to the default
 * /td-config preset &lt;name|auto&gt;      pregen, gameplay, showcase (single player),
 *                                  server-live, server-pregen, server-cpu (dedicated), auto = detect
 * </pre>
 */
public final class ConfigCommand {

    private ConfigCommand() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(literal("td-config")
                .requires(ConfigCommand::allowed)
                .executes(ConfigCommand::overview)
                .then(literal("show")
                        .then(argument("category", StringArgumentType.word())
                                .suggests((c, b) -> SharedSuggestionProvider.suggest(
                                        SettingsCatalog.CATEGORIES.stream().map(SettingsCatalog.Category::id), b))
                                .executes(c -> show(c, StringArgumentType.getString(c, "category")))))
                .then(literal("set")
                        .then(argument("key", StringArgumentType.string())
                                .suggests((c, b) -> SharedSuggestionProvider.suggest(
                                        SettingsCatalog.all().stream().map(SettingsCatalog.Setting::key).map(ConfigCommand::quoteIfNeeded), b))
                                .then(argument("value", StringArgumentType.greedyString())
                                        .suggests((c, b) -> {
                                            SettingsCatalog.Setting s = SettingsCatalog.get(StringArgumentType.getString(c, "key"));
                                            if (s == null) return b.buildFuture();
                                            if (s.type() == SettingsCatalog.Type.BOOL) return SharedSuggestionProvider.suggest(new String[]{"true", "false"}, b);
                                            if (s.type() == SettingsCatalog.Type.CHOICE) return SharedSuggestionProvider.suggest(s.choices(), b);
                                            String d = TerrainDiffusionConfig.defaultValue(s.key());
                                            return d == null ? b.buildFuture() : SharedSuggestionProvider.suggest(new String[]{d}, b);
                                        })
                                        .executes(c -> set(c, StringArgumentType.getString(c, "key"), StringArgumentType.getString(c, "value"))))))
                .then(literal("reset")
                        .then(literal("all").executes(c -> apply(c, ConfigService.defaults(), "Every setting reset to its default.")))
                        .then(argument("key", StringArgumentType.string())
                                .suggests((c, b) -> SharedSuggestionProvider.suggest(
                                        SettingsCatalog.all().stream().map(SettingsCatalog.Setting::key).map(ConfigCommand::quoteIfNeeded), b))
                                .executes(c -> {
                                    String key = StringArgumentType.getString(c, "key");
                                    String d = TerrainDiffusionConfig.defaultValue(key);
                                    if (SettingsCatalog.get(key) == null || d == null) {
                                        c.getSource().sendFailure(Component.literal("Unknown setting " + key));
                                        return 0;
                                    }
                                    return apply(c, Map.of(key, d), null);
                                })))
                .then(literal("preset")
                        .then(argument("name", StringArgumentType.word())
                                .suggests((c, b) -> SharedSuggestionProvider.suggest(java.util.stream.Stream.concat(
                                        java.util.stream.Stream.of("auto"), ConfigPresets.ALL.stream().map(ConfigPresets.Preset::id)), b))
                                .executes(c -> {
                                    String name = StringArgumentType.getString(c, "name");
                                    ConfigPresets.Preset p = name.equalsIgnoreCase("auto")
                                            ? ConfigPresets.detect(c.getSource().getServer().isDedicatedServer(), TerrainDiffusionConfig.buildVariant())
                                            : ConfigPresets.byId(name);
                                    if (p == null) {
                                        c.getSource().sendFailure(Component.literal("Presets: auto, " + String.join(", ",
                                                ConfigPresets.ALL.stream().map(ConfigPresets.Preset::id).toList())));
                                        return 0;
                                    }
                                    CommandSourceStack src = c.getSource();
                                    ConfigService.Result r = ConfigService.applyPreset(src.getServer(), p, src.getTextName());
                                    if (!r.ok()) {
                                        src.sendFailure(Component.literal(r.summary()));
                                        return 0;
                                    }
                                    src.sendSuccess(() -> Component.literal("Preset " + p.title() + " applied. " + r.summary()).withStyle(ChatFormatting.GREEN), true);
                                    return 1;
                                }))));
    }

    /** Operators (level 2, as for /td-reload), the console, and the single-player world owner. */
    private static boolean allowed(CommandSourceStack src) {
        if (Commands.LEVEL_GAMEMASTERS.check(src.permissions())) return true;
        return src.getPlayer() != null && src.getServer() != null
                && src.getServer().isSingleplayerOwner(src.getPlayer().nameAndId());
    }

    private static int overview(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack src = ctx.getSource();
        src.sendSuccess(() -> Component.literal("Terrain Diffusion settings").withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD)
                .append(Component.literal("  (click a category)").withStyle(ChatFormatting.GRAY).withStyle(s -> s.withBold(false))), false);
        for (SettingsCatalog.Category c : SettingsCatalog.CATEGORIES) {
            MutableComponent line = Component.literal(" > ").withStyle(ChatFormatting.DARK_GRAY)
                    .append(button(c.title(), "/td-config show " + c.id(), true, "Show " + SettingsCatalog.in(c).size() + " settings", ChatFormatting.AQUA));
            src.sendSuccess(() -> line, false);
        }
        boolean dedicated = src.getServer() != null && src.getServer().isDedicatedServer();
        String active = ConfigPresets.displayName(ConfigService.activePreset());
        src.sendSuccess(() -> Component.literal("Active preset: " + active)
                .withStyle(ChatFormatting.GRAY), false);
        MutableComponent presets = Component.literal(dedicated ? "Server presets: " : "Presets: ").withStyle(ChatFormatting.YELLOW);
        for (ConfigPresets.Preset p : ConfigPresets.forEnvironment(dedicated)) {
            presets.append(button("[" + p.title() + "]", "/td-config preset " + p.id(), false, p.summary() + "\n\nClick, then press Enter to apply.", ChatFormatting.GREEN)).append(" ");
        }
        presets.append(button("[Defaults]", "/td-config reset all", false, "Every setting back to the default.\n\nClick, then press Enter.", ChatFormatting.RED));
        src.sendSuccess(() -> presets, false);
        String pending = pendingRestartText();
        if (!pending.isEmpty()) src.sendSuccess(() -> Component.literal(pending).withStyle(ChatFormatting.GOLD), false);
        return 1;
    }

    private static int show(CommandContext<CommandSourceStack> ctx, String categoryId) {
        SettingsCatalog.Category cat = SettingsCatalog.category(categoryId);
        CommandSourceStack src = ctx.getSource();
        if (cat == null) {
            src.sendFailure(Component.literal("Unknown category " + categoryId));
            return 0;
        }
        src.sendSuccess(() -> Component.literal(cat.title()).withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD)
                .append(Component.literal("  ").append(button("[back]", "/td-config", true, "All categories", ChatFormatting.GRAY))), false);
        for (SettingsCatalog.Setting s : SettingsCatalog.in(cat)) {
            String saved = TerrainDiffusionConfig.savedValue(s.key());
            boolean isDefault = saved != null && saved.equals(TerrainDiffusionConfig.defaultValue(s.key()));
            MutableComponent line = Component.literal(s.label() + ": ").withStyle(style -> style
                    .withColor(ChatFormatting.WHITE)
                    .withHoverEvent(new HoverEvent.ShowText(Component.literal(s.key() + "\n" + s.help()
                            + "\nRange: " + s.rangeText() + "\nDefault: " + TerrainDiffusionConfig.defaultValue(s.key())
                            + "\nWhen: " + s.applies().label))));
            switch (s.type()) {
                case BOOL -> {
                    boolean on = Boolean.parseBoolean(saved);
                    line.append(button(on ? "ON" : "OFF", "/td-config set " + s.key() + " " + !on, true,
                            "Click to turn " + (on ? "off" : "on"), on ? ChatFormatting.GREEN : ChatFormatting.RED));
                }
                case CHOICE -> {
                    for (String choice : s.choices()) {
                        boolean sel = choice.equalsIgnoreCase(saved);
                        line.append(button(sel ? "[" + choice + "]" : choice, "/td-config set " + s.key() + " " + choice, true,
                                sel ? "Current value" : "Click to choose " + choice, sel ? ChatFormatting.GREEN : ChatFormatting.GRAY)).append(" ");
                    }
                }
                default -> line.append(button(saved, "/td-config set " + s.key() + " ", false,
                        "Click, type a value (" + s.rangeText() + "), press Enter", ChatFormatting.AQUA));
            }
            if (!isDefault) line.append(Component.literal(" *").withStyle(ChatFormatting.YELLOW));
            if (s.applies() == SettingsCatalog.Applies.RESTART) {
                line.append(Component.literal(ConfigService.pendingRestart(s.key()) ? " (restart pending)" : " (restart)").withStyle(ChatFormatting.DARK_GRAY));
            }
            src.sendSuccess(() -> line, false);
        }
        return 1;
    }

    private static int set(CommandContext<CommandSourceStack> ctx, String key, String value) {
        return apply(ctx, Map.of(key, value), null);
    }

    private static int apply(CommandContext<CommandSourceStack> ctx, Map<String, String> values, String headline) {
        CommandSourceStack src = ctx.getSource();
        ConfigService.Result r = ConfigService.apply(src.getServer(), values, src.getTextName());
        if (!r.ok() && r.changed().isEmpty()) {
            src.sendFailure(Component.literal(r.summary()));
            return 0;
        }
        String text = (headline != null ? headline + " " : "") + r.summary();
        src.sendSuccess(() -> Component.literal(text).withStyle(ChatFormatting.GREEN), true);
        // Re-show the category so the chat menu stays clickable after a change.
        if (values.size() == 1) {
            SettingsCatalog.Setting s = SettingsCatalog.get(values.keySet().iterator().next());
            if (s != null && src.isPlayer()) show(ctx, s.category().id());
        }
        return r.changed().isEmpty() ? 0 : 1;
    }

    private static String pendingRestartText() {
        StringBuilder sb = new StringBuilder();
        for (String key : SettingsCatalog.restartKeys()) {
            if (ConfigService.pendingRestart(key)) {
                if (!sb.isEmpty()) sb.append(", ");
                sb.append(SettingsCatalog.get(key).label());
            }
        }
        return sb.isEmpty() ? "" : "Waiting for a restart: " + sb;
    }

    private static MutableComponent button(String text, String command, boolean run, String hover, ChatFormatting color) {
        return Component.literal(text).withStyle(style -> style
                .withColor(color)
                .withUnderlined(run)
                .withClickEvent(run ? new ClickEvent.RunCommand(command) : new ClickEvent.SuggestCommand(command))
                .withHoverEvent(new HoverEvent.ShowText(Component.literal(hover))));
    }

    private static String quoteIfNeeded(String key) {
        return StringArgumentType.escapeIfRequired(key);
    }
}
