package com.github.xandergos.terraindiffusionmc.client;

import com.github.xandergos.terraindiffusionmc.network.ConfigSync;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.network.chat.Component;

import java.util.List;

public class TerrainDiffusionMcClient implements ClientModInitializer {

    @Override
    public void onInitializeClient() {
        ClientPlayNetworking.registerGlobalReceiver(ConfigSync.Snapshot.TYPE, (payload, ctx) -> {
            if (ctx.client().gui.screen() instanceof TtdSettingsScreen screen) screen.onSnapshot(payload);
        });
        ScreenEvents.AFTER_INIT.register((client, screen, width, height) -> {
            if (!(screen instanceof PauseScreen pause) || !pause.showsPauseMenu()) return;
            // Only when the world or server runs TTD (it registered the settings packets).
            if (!ClientPlayNetworking.canSend(ConfigSync.Request.TYPE)) return;
            addPauseButton(client, screen, width, height);
        });
    }

    /** Puts a "TTD Settings" button under the Escape menu's buttons (top-left corner if there is no room). */
    private static void addPauseButton(net.minecraft.client.Minecraft client, net.minecraft.client.gui.screens.Screen screen, int width, int height) {
        List<AbstractWidget> widgets = Screens.getWidgets(screen);
        int bottom = 0;
        int left = width / 2 - 102;
        int buttonWidth = 204;
        for (AbstractWidget w : widgets) {
            if (w instanceof Button && w.getBottom() > bottom && w.getWidth() >= 98) {
                bottom = w.getBottom();
            }
        }
        int x = left;
        int y = bottom + 4;
        int w = buttonWidth;
        if (bottom == 0 || y + 20 > height - 4) {
            x = 4;
            y = 4;
            w = 98;
        }
        Button button = Button.builder(Component.literal("TTD Settings"), b -> client.setScreenAndShow(new TtdSettingsScreen(screen)))
                .bounds(x, y, w, 20)
                .tooltip(Tooltip.create(Component.literal("Terrain Diffusion settings and quick presets")))
                .build();
        widgets.add(button);
    }
}
