package com.github.xandergos.terraindiffusionmc.client;

import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import com.github.xandergos.terraindiffusionmc.world.BiomeCompression;
import com.github.xandergos.terraindiffusionmc.world.WorldScaleManager;
import com.github.xandergos.terraindiffusionmc.world.WorldScaleSelectionState;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.WorldDimensions;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The Create World > World > Customize screen for Terrain Diffusion worlds: world scale, biome
 * compression on/off and the scrunch factor. The choice is handed to the integrated server through
 * {@link WorldScaleSelectionState} and stored in the world, so it never changes after creation.
 * Dedicated servers get the same settings from {@code level-type} and the
 * {@code worldgen.compress_biomes} / {@code worldgen.biome_scrunch} config keys.
 */
public final class WorldScaleSettingsScreen extends Screen {
    private static final String MOD_ID = "terrain-diffusion-mc";
    private static final int LABEL_WIDTH = 110;
    private static final int CONTROL_WIDTH = 150;
    private static final int BUTTON_WIDTH = 80;
    private static final int ROW_HEIGHT = 24;
    private static final List<Integer> SCALES = List.of(1, 2, 3, 4, 5, 6);

    private final Screen parentScreen;
    private int scale;
    private boolean compress;
    private float scrunch;
    /** True once the player moved the slider; until then it follows the recommendation for the scale. */
    private boolean scrunchTouched;
    private ScrunchSlider slider;
    private Button recommendButton;
    private StringWidget infoLine1;
    private StringWidget infoLine2;

    public WorldScaleSettingsScreen(Screen parentScreen) {
        super(Component.translatable("terrain-diffusion-mc.world_settings.title"));
        this.parentScreen = parentScreen;
        this.scale = WorldScaleSelectionState.getPendingScaleOrDefault();
        WorldScaleSelectionState.BiomeChoice pending = WorldScaleSelectionState.peekPendingBiomes();
        if (pending != null) {
            this.compress = pending.compress();
            this.scrunch = pending.scrunch();
            this.scrunchTouched = pending.scrunch() != BiomeCompression.recommendedFactor(scale);
        } else {
            this.compress = TerrainDiffusionConfig.newWorldCompressBiomes();
            double configured = TerrainDiffusionConfig.newWorldBiomeScrunch();
            this.scrunchTouched = configured >= BiomeCompression.MIN_FACTOR;
            this.scrunch = scrunchTouched ? BiomeCompression.clampFactor(configured) : BiomeCompression.recommendedFactor(scale);
        }
    }

    @Override
    protected void init() {
        int cx = this.width / 2;
        int left = cx - (LABEL_WIDTH + CONTROL_WIDTH + 8) / 2;
        int x = left + LABEL_WIDTH + 8;
        int y = Math.max(40, this.height / 2 - 70);

        addCentered(this.title.copy().withStyle(ChatFormatting.WHITE), cx, 20);

        addLabel("World Scale", left, y);
        CycleButton<Integer> scaleButton = CycleButton.builder(this::scaleText, scale)
                .withValues(SCALES)
                .displayOnlyValue()
                .create(x, y, CONTROL_WIDTH, 20, Component.literal("World Scale"), (b, v) -> onScaleChanged(v));
        scaleButton.setTooltip(Tooltip.create(Component.literal(
                "Blocks per terrain pixel. Higher = bigger, taller terrain (mountains up to ~"
                        + "590 blocks at scale 2). Scale 2 is the default.")));
        addRenderableWidget(scaleButton);
        y += ROW_HEIGHT;

        addLabel("Compress Biomes", left, y);
        CycleButton<Boolean> compressButton = CycleButton.onOffBuilder(compress)
                .displayOnlyValue()
                .create(x, y, CONTROL_WIDTH, 20, Component.literal("Compress Biomes"), (b, v) -> {
                    compress = v;
                    refresh();
                });
        compressButton.setTooltip(Tooltip.create(Component.literal(
                "Shrinks biome patches so you meet more biomes without exploring huge areas. "
                        + "Only the climate and biome layout are scrunched: mountains, heights and slopes "
                        + "stay exactly as the world scale makes them.")));
        addRenderableWidget(compressButton);
        y += ROW_HEIGHT;

        addLabel("Scrunch Factor", left, y);
        slider = new ScrunchSlider(x, y, CONTROL_WIDTH - 24, 20);
        slider.setTooltip(Tooltip.create(Component.literal(
                "How many times smaller biomes get (1-6). 3 means each biome is about a third as wide, "
                        + "so roughly 9x as many biomes fit in the same area. Above the recommendation biomes "
                        + "turn patchy and stop lining up with the land under them.")));
        addRenderableWidget(slider);
        recommendButton = Button.builder(Component.literal("R"), b -> {
                    scrunchTouched = false;
                    scrunch = BiomeCompression.recommendedFactor(scale);
                    slider.sync();
                    refresh();
                })
                .bounds(x + CONTROL_WIDTH - 20, y, 20, 20)
                .tooltip(Tooltip.create(Component.literal("Use the recommended factor for this world scale.")))
                .build();
        addRenderableWidget(recommendButton);
        y += ROW_HEIGHT + 4;

        infoLine1 = new StringWidget(0, y, this.width, 9, Component.empty(), this.font);
        infoLine2 = new StringWidget(0, y + 12, this.width, 9, Component.empty(), this.font);
        addRenderableWidget(infoLine1);
        addRenderableWidget(infoLine2);
        y += 34;

        this.addRenderableWidget(Button.builder(Component.translatable("gui.done"), b -> onDonePressed())
                .bounds(cx - BUTTON_WIDTH - 5, y, BUTTON_WIDTH, 20)
                .build());
        this.addRenderableWidget(Button.builder(Component.translatable("gui.cancel"), b -> onClose())
                .bounds(cx + 5, y, BUTTON_WIDTH, 20)
                .build());
        refresh();
    }

    private Component scaleText(Integer value) {
        return Component.literal(value == WorldScaleManager.DEFAULT_SCALE ? value + " (default)" : value.toString());
    }

    private void onScaleChanged(int value) {
        scale = value;
        if (!scrunchTouched) {
            scrunch = BiomeCompression.recommendedFactor(scale);
            slider.sync();
        }
        refresh();
    }

    /** Updates the slider state and the two explanation lines. */
    private void refresh() {
        slider.active = compress;
        recommendButton.active = compress;
        slider.sync();
        float recommended = BiomeCompression.recommendedFactor(scale);
        Component line1;
        Component line2;
        if (!compress) {
            line1 = Component.literal("Biomes at natural size for scale " + scale + ".").withStyle(ChatFormatting.GRAY);
            line2 = Component.literal("Turn on Compress Biomes to fit more biomes in a small area.").withStyle(ChatFormatting.DARK_GRAY);
        } else {
            int area = Math.round(scrunch * scrunch);
            line1 = Component.literal("Biomes " + BiomeCompression.format(scrunch) + "x narrower, about "
                    + area + "x as many per area. Mountains unchanged.").withStyle(ChatFormatting.GRAY);
            if (scrunch > recommended + 1.0f) {
                line2 = Component.literal("Above the recommended " + BiomeCompression.format(recommended)
                        + ": expect patchy biomes that ignore the terrain.").withStyle(ChatFormatting.GOLD);
            } else {
                line2 = Component.literal("Recommended for scale " + scale + ": " + BiomeCompression.format(recommended)
                        + "x").withStyle(ChatFormatting.DARK_GRAY);
            }
        }
        setCentered(infoLine1, line1);
        setCentered(infoLine2, line2);
    }

    private void setCentered(StringWidget widget, Component text) {
        int w = this.font.width(text);
        widget.setMessage(text);
        widget.setX(this.width / 2 - w / 2);
        widget.setWidth(w);
    }

    private void addLabel(String text, int x, int y) {
        addRenderableWidget(new StringWidget(x, y + 6, LABEL_WIDTH, 9, Component.literal(text), this.font));
    }

    private void addCentered(Component text, int centerX, int y) {
        int textWidth = this.font.width(text);
        addRenderableWidget(new StringWidget(centerX - textWidth / 2, y, textWidth, 9, text, this.font));
    }

    @Override
    public void onClose() {
        if (this.minecraft != null) {
            this.minecraft.setScreenAndShow(parentScreen);
        }
    }

    /** Stores the choice as the pending world-creation values and returns to Create World. */
    private void onDonePressed() {
        applyWorldHeightForScale(scale);
        WorldScaleSelectionState.setPendingScale(scale);
        WorldScaleSelectionState.setPendingBiomes(compress, scrunch);
        onClose();
    }

    /** Slider over 1-6 in steps of 0.5. */
    private final class ScrunchSlider extends AbstractSliderButton {
        private static final double RANGE = BiomeCompression.MAX_FACTOR - BiomeCompression.MIN_FACTOR;

        ScrunchSlider(int x, int y, int width, int height) {
            super(x, y, width, height, Component.empty(), (scrunch - BiomeCompression.MIN_FACTOR) / RANGE);
            updateMessage();
        }

        /** Moves the handle to the screen's current factor. */
        void sync() {
            this.value = (scrunch - BiomeCompression.MIN_FACTOR) / RANGE;
            updateMessage();
        }

        @Override
        protected void updateMessage() {
            String suffix = scrunch == BiomeCompression.recommendedFactor(scale) ? " (recommended)" : "";
            setMessage(Component.literal("Scrunch: " + BiomeCompression.format(scrunch) + "x" + suffix));
        }

        @Override
        protected void applyValue() {
            float next = BiomeCompression.clampFactor(BiomeCompression.MIN_FACTOR + this.value * RANGE);
            if (next != scrunch) {
                scrunch = next;
                scrunchTouched = true;
                refresh();
            }
        }
    }

    /**
     * Applies a pre-registered dimension type variant for the chosen scale.
     */
    private void applyWorldHeightForScale(int selectedScale) {
        if (!(parentScreen instanceof CreateWorldScreen createWorldScreen)) {
            return;
        }

        createWorldScreen.getUiState().updateDimensions((registryAccess, selectedDimensions) -> {
            WorldDimensions updatedDimensions =
                    updateOverworldDimensionType(registryAccess.lookupOrThrow(Registries.DIMENSION_TYPE),
                            selectedDimensions, selectedScale);
            return updatedDimensions == null ? selectedDimensions : updatedDimensions;
        });
    }

    /**
     * Replaces only the overworld dimension type entry with the scale-specific pre-registered one.
     */
    private WorldDimensions updateOverworldDimensionType(
            Registry<DimensionType> dimensionTypeRegistry,
            WorldDimensions selectedDimensions,
            int selectedScale
    ) {
        LevelStem overworldOptions = selectedDimensions.get(LevelStem.OVERWORLD).orElse(null);
        if (overworldOptions == null) {
            return null;
        }

        Identifier dimensionTypeId = Identifier.fromNamespaceAndPath(MOD_ID, "terrain_diffusion_scale_" + selectedScale);
        Holder.Reference<DimensionType> selectedDimensionTypeEntry = dimensionTypeRegistry.get(dimensionTypeId).orElse(null);
        if (selectedDimensionTypeEntry == null) {
            return null;
        }

        LevelStem updatedOverworldOptions = new LevelStem(
                selectedDimensionTypeEntry,
                overworldOptions.generator()
        );

        Map<ResourceKey<LevelStem>, LevelStem> updatedDimensionMap =
                new HashMap<>(selectedDimensions.dimensions());
        updatedDimensionMap.put(LevelStem.OVERWORLD, updatedOverworldOptions);
        return new WorldDimensions(updatedDimensionMap);
    }
}
