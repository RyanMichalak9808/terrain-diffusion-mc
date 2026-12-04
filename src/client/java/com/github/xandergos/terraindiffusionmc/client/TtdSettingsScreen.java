package com.github.xandergos.terraindiffusionmc.client;

import com.github.xandergos.terraindiffusionmc.config.ConfigPresets;
import com.github.xandergos.terraindiffusionmc.config.SettingsCatalog;
import com.github.xandergos.terraindiffusionmc.network.ConfigSync;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The TTD settings screen opened from the Escape menu. It shows every setting in
 * {@link SettingsCatalog}, a page at a time per category, plus the quick presets. Values come from
 * and go to the server over {@link ConfigSync} (in single player that is the built-in server), so
 * the same screen edits a single-player world or, for operators, a dedicated server.
 */
public final class TtdSettingsScreen extends Screen {
    private static final int ROW_HEIGHT = 22;
    private static final int CONTROL_WIDTH = 150;
    private static final int LABEL_WIDTH = 190;

    private final Screen parent;
    /** One page = up to rowsPerPage settings of one category. */
    private record Page(SettingsCatalog.Category category, List<SettingsCatalog.Setting> settings, int index, int count) {
    }

    private Map<String, String> saved = Map.of();
    private Map<String, String> running = Map.of();
    private final Map<String, String> edits = new LinkedHashMap<>();
    private boolean loaded;
    private boolean canEdit;
    private boolean dedicated;
    private Component status = Component.empty();
    private int pageIndex;
    private List<Page> pages = List.of();
    private boolean confirmDefaults;
    private StringWidget statusWidget;
    private Button saveButton;
    private Button undoButton;
    private final Map<String, StringWidget> labelWidgets = new LinkedHashMap<>();

    public TtdSettingsScreen(Screen parent) {
        super(Component.literal("Terrain Diffusion Settings"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        labelWidgets.clear();
        statusWidget = null;
        saveButton = null;
        undoButton = null;
        if (!loaded) {
            requestSnapshot();
            addRenderableWidget(centered(Component.literal("Loading settings...").withStyle(ChatFormatting.GRAY), this.height / 2 - 10));
            addRenderableWidget(Button.builder(Component.translatable("gui.done"), b -> onClose())
                    .bounds(this.width / 2 - 50, this.height - 28, 100, 20).build());
            return;
        }
        int cx = this.width / 2;
        addRenderableWidget(centered(this.title.copy().withStyle(ChatFormatting.BOLD), 6));

        pages = buildPages(Math.max(1, (this.height - 46 - 84) / ROW_HEIGHT));
        pageIndex = Math.max(0, Math.min(pageIndex, pages.size() - 1));
        Page page = pages.get(pageIndex);

        // Category picker with page arrows on either side.
        addRenderableWidget(Button.builder(Component.literal("<"), b -> turn(-1)).bounds(cx - 140, 20, 20, 20).build());
        CycleButton<SettingsCatalog.Category> cat = CycleButton
                .builder((SettingsCatalog.Category c) -> Component.literal(c.title()), page.category())
                .withValues(SettingsCatalog.CATEGORIES)
                .displayOnlyValue()
                .create(cx - 116, 20, 232, 20, Component.literal("Category"), (b, c) -> jumpTo(c));
        cat.setTooltip(Tooltip.create(Component.literal("Click to switch category. Arrows page through every setting.")));
        addRenderableWidget(cat);
        addRenderableWidget(Button.builder(Component.literal(">"), b -> turn(1)).bounds(cx + 120, 20, 20, 20).build());
        if (page.count() > 1) {
            addRenderableWidget(new StringWidget(cx + 144, 26, 60, 9,
                    Component.literal((page.index() + 1) + "/" + page.count()).withStyle(ChatFormatting.GRAY), this.font));
        }

        int left = cx - (LABEL_WIDTH + CONTROL_WIDTH + 10) / 2;
        int y = 46;
        for (SettingsCatalog.Setting s : page.settings()) {
            addRow(s, left, y);
            y += ROW_HEIGHT;
        }

        // Status line, presets, save/close.
        statusWidget = new StringWidget(8, this.height - 76, this.width - 16, 9, status, this.font);
        statusWidget.setMaxWidth(this.width - 16, StringWidget.TextOverflow.SCROLLING);
        addRenderableWidget(statusWidget);
        centerStatus();

        int presetWidth = 84;
        List<ConfigPresets.Preset> presets = ConfigPresets.forEnvironment(dedicated);
        int presetCount = presets.size() + 1;
        int px = cx - (presetCount * presetWidth + (presetCount - 1) * 4) / 2;
        for (ConfigPresets.Preset p : presets) {
            String shortTitle = p.title().startsWith("Server: ") ? p.title().substring(8) : p.title();
            Button b = Button.builder(Component.literal(shortTitle).withStyle(p.id().equals(activePresetId()) ? ChatFormatting.GREEN : ChatFormatting.RESET), btn -> applyPreset(p))
                    .bounds(px, this.height - 62, presetWidth, 20)
                    .tooltip(Tooltip.create(Component.literal(p.title() + " preset").withStyle(ChatFormatting.YELLOW)
                            .append(Component.literal("\n" + p.summary() + "\n\nApplies " + p.values().size() + " settings right away"
                                    + (p.id().equals(activePresetId()) ? " (active now)." : ".")).withStyle(ChatFormatting.WHITE))))
                    .build();
            b.active = canEdit;
            addRenderableWidget(b);
            px += presetWidth + 4;
        }
        Button defaults = Button.builder(Component.literal(confirmDefaults ? "Sure? Click" : "Defaults").withStyle(confirmDefaults ? ChatFormatting.RED : ChatFormatting.RESET),
                        btn -> resetDefaults())
                .bounds(px, this.height - 62, presetWidth, 20)
                .tooltip(Tooltip.create(Component.literal("Every setting back to the TTD default.")))
                .build();
        defaults.active = canEdit;
        addRenderableWidget(defaults);

        Button save = saveButton = Button.builder(Component.literal(edits.isEmpty() ? "Save" : "Save (" + edits.size() + ")"), b -> save())
                .bounds(cx - 154, this.height - 34, 100, 20)
                .tooltip(Tooltip.create(Component.literal("Write the changes to terrain-diffusion-mc.properties and apply them.")))
                .build();
        save.active = canEdit && !edits.isEmpty();
        addRenderableWidget(save);
        Button undo = undoButton = Button.builder(Component.literal("Undo changes"), b -> {
                    edits.clear();
                    status = Component.literal("Unsaved changes discarded.").withStyle(ChatFormatting.GRAY);
                    rebuildWidgets();
                })
                .bounds(cx - 50, this.height - 34, 100, 20).build();
        undo.active = !edits.isEmpty();
        addRenderableWidget(undo);
        addRenderableWidget(Button.builder(Component.translatable("gui.done"), b -> onClose())
                .bounds(cx + 54, this.height - 34, 100, 20).build());

        String where = dedicated ? "Server settings" : "Single-player settings";
        String presetText = "Preset: " + ConfigPresets.displayName(activePresetId());
        addRenderableWidget(new StringWidget(4, this.height - 11, this.width - 8, 9,
                Component.literal(where + (canEdit ? "" : " (view only: operators can change them)") + "  |  " + presetText).withStyle(ChatFormatting.DARK_GRAY), this.font));
    }

    private Component labelFor(SettingsCatalog.Setting s) {
        String savedValue = saved.getOrDefault(s.key(), "");
        boolean edited = edits.containsKey(s.key());
        boolean pendingRestart = isPendingRestart(s);
        MutableComponent label = Component.literal(s.label()).withStyle(edited ? ChatFormatting.YELLOW : ChatFormatting.WHITE);
        if (s.applies() == SettingsCatalog.Applies.RESTART) {
            label.append(Component.literal(" (restart)").withStyle(pendingRestart ? ChatFormatting.GOLD : ChatFormatting.DARK_GRAY));
        } else if (s.applies() == SettingsCatalog.Applies.NEW_CHUNKS) {
            label.append(Component.literal(" (new chunks)").withStyle(ChatFormatting.DARK_GRAY));
        } else if (s.applies() == SettingsCatalog.Applies.NEW_WORLDS) {
            label.append(Component.literal(" (new worlds)").withStyle(ChatFormatting.DARK_GRAY));
        }
        return label;
    }

    private boolean isPendingRestart(SettingsCatalog.Setting s) {
        String savedValue = saved.getOrDefault(s.key(), "");
        return s.applies() == SettingsCatalog.Applies.RESTART
                && !normalized(s, savedValue).equals(normalized(s, running.getOrDefault(s.key(), savedValue)));
    }

    private void addRow(SettingsCatalog.Setting s, int left, int y) {
        String savedValue = saved.getOrDefault(s.key(), "");
        String value = edits.getOrDefault(s.key(), savedValue);
        StringWidget labelWidget = new StringWidget(left, y + 6, LABEL_WIDTH, 9, labelFor(s), this.font);
        labelWidget.setMaxWidth(LABEL_WIDTH, StringWidget.TextOverflow.SCROLLING);
        labelWidgets.put(s.key(), labelWidget);
        addRenderableWidget(labelWidget);

        Tooltip tip = Tooltip.create(Component.literal(s.label()).withStyle(ChatFormatting.YELLOW)
                .append(Component.literal("\n" + s.help()).withStyle(ChatFormatting.WHITE))
                .append(Component.literal("\nRange: " + s.rangeText() + "\nDefault: " + defaultOf(s)
                        + "\nTakes effect: " + s.applies().label
                        + (isPendingRestart(s) ? "\nRunning now: " + running.get(s.key()) + " (saved value applies after a restart)" : "")
                        + "\nKey: " + s.key()).withStyle(ChatFormatting.GRAY)));
        int x = left + LABEL_WIDTH + 10;
        AbstractWidget control = switch (s.type()) {
            case BOOL -> CycleButton.onOffBuilder(Boolean.parseBoolean(value))
                    .displayOnlyValue()
                    .create(x, y, CONTROL_WIDTH, 20, Component.literal(s.label()), (b, v) -> edit(s, Boolean.toString(v)));
            case CHOICE -> {
                String current = s.normalize(value);
                if (current == null) current = s.choices().get(0);
                yield CycleButton.builder((String c) -> Component.literal(c), current)
                        .withValues(s.choices())
                        .displayOnlyValue()
                        .create(x, y, CONTROL_WIDTH, 20, Component.literal(s.label()), (b, v) -> edit(s, v));
            }
            default -> {
                EditBox box = new EditBox(this.font, x + 1, y + 1, CONTROL_WIDTH - 2, 18, Component.literal(s.label()));
                box.setMaxLength(16);
                box.setValue(value);
                box.setTextColor(s.normalize(value) == null ? 0xFFFF5555 : EditBox.DEFAULT_TEXT_COLOR);
                box.setResponder(text -> {
                    boolean valid = s.normalize(text) != null;
                    box.setTextColor(valid ? EditBox.DEFAULT_TEXT_COLOR : 0xFFFF5555);
                    if (valid) editQuiet(s, text);
                    else setStatus(Component.literal(s.label() + " must be " + s.rangeText()).withStyle(ChatFormatting.RED));
                });
                box.setEditable(canEdit);
                yield box;
            }
        };
        control.setTooltip(tip);
        if (!canEdit && !(control instanceof EditBox)) control.active = false;
        addRenderableWidget(control);
    }

    private String activePresetId() {
        return saved.getOrDefault(ConfigPresets.ACTIVE_KEY, "none");
    }

    private String defaultOf(SettingsCatalog.Setting s) {
        String d = com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig.defaultValue(s.key());
        return d == null ? "?" : d;
    }

    private static String normalized(SettingsCatalog.Setting s, String v) {
        String n = s.normalize(v);
        return n == null ? String.valueOf(v) : n;
    }

    private void edit(SettingsCatalog.Setting s, String value) {
        editQuiet(s, value);
        rebuildWidgets();
    }

    /** Records an edit without rebuilding (text fields keep focus while typing). */
    private void editQuiet(SettingsCatalog.Setting s, String value) {
        String n = s.normalize(value);
        if (n == null) return;
        if (n.equals(normalized(s, saved.getOrDefault(s.key(), "")))) edits.remove(s.key());
        else edits.put(s.key(), n);
        setStatus(edits.isEmpty() ? Component.empty()
                : Component.literal(edits.size() + " unsaved change" + (edits.size() == 1 ? "" : "s") + ". Press Save to apply.").withStyle(ChatFormatting.YELLOW));
        // Refresh what depends on the edits without rebuilding (keeps focus in a text field).
        StringWidget label = labelWidgets.get(s.key());
        if (label != null) label.setMessage(labelFor(s));
        if (saveButton != null) {
            saveButton.setMessage(Component.literal(edits.isEmpty() ? "Save" : "Save (" + edits.size() + ")"));
            saveButton.active = canEdit && !edits.isEmpty();
        }
        if (undoButton != null) undoButton.active = !edits.isEmpty();
    }

    private void setStatus(Component text) {
        status = text;
        if (statusWidget != null) {
            statusWidget.setMessage(text);
            centerStatus();
        }
    }

    private void centerStatus() {
        int w = Math.min(this.font.width(status), this.width - 16);
        statusWidget.setX(this.width / 2 - w / 2);
        statusWidget.setWidth(Math.max(1, w));
    }

    private List<Page> buildPages(int rowsPerPage) {
        List<Page> out = new ArrayList<>();
        for (SettingsCatalog.Category c : SettingsCatalog.CATEGORIES) {
            List<SettingsCatalog.Setting> all = SettingsCatalog.in(c);
            int count = Math.max(1, (all.size() + rowsPerPage - 1) / rowsPerPage);
            for (int i = 0; i < count; i++) {
                out.add(new Page(c, all.subList(i * rowsPerPage, Math.min(all.size(), (i + 1) * rowsPerPage)), i, count));
            }
        }
        return out;
    }

    private void turn(int delta) {
        if (pages.isEmpty()) return;
        pageIndex = Math.floorMod(pageIndex + delta, pages.size());
        rebuildWidgets();
    }

    private void jumpTo(SettingsCatalog.Category c) {
        for (int i = 0; i < pages.size(); i++) {
            if (pages.get(i).category().equals(c)) {
                pageIndex = i;
                break;
            }
        }
        rebuildWidgets();
    }

    private void save() {
        if (edits.isEmpty()) return;
        send(new LinkedHashMap<>(edits), "Saving...");
    }

    private void applyPreset(ConfigPresets.Preset preset) {
        if (!ClientPlayNetworking.canSend(ConfigSync.ApplyPreset.TYPE)) {
            status = Component.literal("This server does not run Terrain Diffusion.").withStyle(ChatFormatting.RED);
            rebuildWidgets();
            return;
        }
        // Unsaved edits are dropped: the preset replaces those settings anyway.
        edits.clear();
        ClientPlayNetworking.send(new ConfigSync.ApplyPreset(preset.id()));
        status = Component.literal("Applying " + preset.title() + " preset...").withStyle(ChatFormatting.GRAY);
        rebuildWidgets();
    }

    private void resetDefaults() {
        if (!confirmDefaults) {
            confirmDefaults = true;
            status = Component.literal("Click Defaults again to reset every setting.").withStyle(ChatFormatting.RED);
            rebuildWidgets();
            return;
        }
        confirmDefaults = false;
        Map<String, String> values = new LinkedHashMap<>();
        for (SettingsCatalog.Setting s : SettingsCatalog.all()) {
            String d = com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig.defaultValue(s.key());
            if (d != null) values.put(s.key(), d);
        }
        send(values, "Resetting to defaults...");
    }

    private void send(Map<String, String> values, String pendingText) {
        if (!ClientPlayNetworking.canSend(ConfigSync.Update.TYPE)) {
            status = Component.literal("This server does not run Terrain Diffusion.").withStyle(ChatFormatting.RED);
            rebuildWidgets();
            return;
        }
        ClientPlayNetworking.send(new ConfigSync.Update(values));
        status = Component.literal(pendingText).withStyle(ChatFormatting.GRAY);
        rebuildWidgets();
    }

    private void requestSnapshot() {
        if (ClientPlayNetworking.canSend(ConfigSync.Request.TYPE)) {
            ClientPlayNetworking.send(new ConfigSync.Request());
        }
    }

    /** Called on the client thread when the server sends the settings (on open and after each save). */
    public void onSnapshot(ConfigSync.Snapshot snapshot) {
        boolean first = !loaded;
        this.saved = snapshot.saved();
        this.running = snapshot.running();
        this.canEdit = snapshot.canEdit();
        this.dedicated = snapshot.dedicated();
        this.loaded = true;
        if (!first || !snapshot.message().isEmpty()) {
            // A save came back: drop the edits the server now has, keep anything still different.
            edits.entrySet().removeIf(e -> {
                SettingsCatalog.Setting s = SettingsCatalog.get(e.getKey());
                return s == null || e.getValue().equals(normalized(s, saved.getOrDefault(e.getKey(), "")));
            });
        }
        if (!snapshot.message().isEmpty()) {
            boolean bad = snapshot.message().startsWith("Not saved") || snapshot.message().startsWith("Only operators");
            status = Component.literal(snapshot.message()).withStyle(bad ? ChatFormatting.RED : ChatFormatting.GREEN);
        } else if (first && !canEdit) {
            status = Component.literal("View only: you need operator permission to change server settings.").withStyle(ChatFormatting.GOLD);
        }
        rebuildWidgets();
    }

    private StringWidget centered(Component text, int y) {
        int w = this.font.width(text);
        return new StringWidget(this.width / 2 - w / 2, y, w, 9, text, this.font);
    }

    @Override
    public void onClose() {
        this.minecraft.setScreenAndShow(parent);
    }
}
