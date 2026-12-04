package com.github.xandergos.terraindiffusionmc;

import com.github.xandergos.terraindiffusionmc.explorer.ExplorerServer;
import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.pipeline.ModelAssetManager;
import com.github.xandergos.terraindiffusionmc.pipeline.PipelineModels;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSource;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionDensityFunction;
import com.github.xandergos.terraindiffusionmc.world.TerrainSurfaceLevelFunction;
import com.github.xandergos.terraindiffusionmc.world.NoiseCavesFlagDensityFunction;
import com.github.xandergos.terraindiffusionmc.world.ScaledCarvers;
import com.github.xandergos.terraindiffusionmc.world.WorldScaleManager;
import com.github.xandergos.terraindiffusionmc.underlands.CaveEntrances;
import com.github.xandergos.terraindiffusionmc.underlands.Turbine;
import com.github.xandergos.terraindiffusionmc.underlands.UnderlandsDensityFunction;
import com.github.xandergos.terraindiffusionmc.underlands.UnderlandsExclusionFunction;
import com.github.xandergos.terraindiffusionmc.underlands.UnderlandsLayout;
import com.github.xandergos.terraindiffusionmc.underlands.UnderlandsMaterialRule;
import com.mojang.brigadier.context.CommandContext;
import com.github.xandergos.terraindiffusionmc.platform.PlatformMods;
import com.github.xandergos.terraindiffusionmc.platform.PlatformPaths;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.Registry;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Component;
import java.net.URI;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.Level;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static net.minecraft.commands.Commands.literal;

public class TerrainDiffusionMc implements ModInitializer {
    public static final String MOD_ID = "terrain-diffusion-mc";
    private static final Logger LOG = LoggerFactory.getLogger(TerrainDiffusionMc.class);

    @Override
    public void onInitialize() {
        LOG.info("Initializing terrain-diffusion-mc");
        // Fresh install: start from the preset that fits this machine (server GPU/CPU or single player).
        com.github.xandergos.terraindiffusionmc.config.ConfigService.applyFirstBootPreset(
                FabricLoader.getInstance().getEnvironmentType() == net.fabricmc.api.EnvType.SERVER);
        // The biome catalog drops entries whose mod is absent and reads overrides from the config dir.
        PlatformMods.configure(() -> FabricLoader.getInstance().getAllMods().stream()
                .map(mod -> mod.getMetadata().getId())
                .toList());
        PlatformPaths.configure(FabricLoader.getInstance().getConfigDir(), FabricLoader.getInstance().getGameDir());
        Registry.register(BuiltInRegistries.BIOME_SOURCE, Identifier.fromNamespaceAndPath(MOD_ID, "terrain_diffusion"), TerrainDiffusionBiomeSource.CODEC);
        Registry.register(BuiltInRegistries.DENSITY_FUNCTION_TYPE, Identifier.fromNamespaceAndPath(MOD_ID, "terrain_diffusion"), TerrainDiffusionDensityFunction.CODEC);
        Registry.register(BuiltInRegistries.DENSITY_FUNCTION_TYPE, Identifier.fromNamespaceAndPath(MOD_ID, "surface_level"), TerrainSurfaceLevelFunction.CODEC);
        Registry.register(BuiltInRegistries.DENSITY_FUNCTION_TYPE, Identifier.fromNamespaceAndPath(MOD_ID, "noise_caves_enabled"), NoiseCavesFlagDensityFunction.CODEC);
        Registry.register(BuiltInRegistries.DENSITY_FUNCTION_TYPE, Identifier.fromNamespaceAndPath(MOD_ID, "underlands"), UnderlandsDensityFunction.CODEC);
        Registry.register(BuiltInRegistries.DENSITY_FUNCTION_TYPE, Identifier.fromNamespaceAndPath(MOD_ID, "underlands_exclusion"), UnderlandsExclusionFunction.CODEC);
        Registry.register(BuiltInRegistries.MATERIAL_RULE_TYPE, Identifier.fromNamespaceAndPath(MOD_ID, "underlands"), UnderlandsMaterialRule.CODEC);
        com.github.xandergos.terraindiffusionmc.overboost.OverboostRegistry.register();

        ModelAssetManager.ensureAssetsReady();
        PipelineModels.load();
        com.github.xandergos.terraindiffusionmc.compat.dh.DistantHorizonsBridge.init();
        com.github.xandergos.terraindiffusionmc.compat.voxy.VoxyBridge.init();

        com.github.xandergos.terraindiffusionmc.travel.TravelBoosts.register();
        com.github.xandergos.terraindiffusionmc.network.ConfigSync.register();
        ServerLifecycleEvents.SERVER_STARTING.register(server -> LocalTerrainProvider.clearCache());

        ServerLevelEvents.LOAD.register((server, world) -> {
            // equals, not ==: on 26.3 the loaded level's key is not the same instance as
            // Level.OVERWORLD, so a reference check never matched and every world kept seed 0.
            if (world.dimension().equals(Level.OVERWORLD)) {
                WorldScaleManager.initializeForWorld(world);
                LOG.info("World scale {}, {}", WorldScaleManager.getCurrentScale(),
                        com.github.xandergos.terraindiffusionmc.world.BiomeCompression.describe());
                LocalTerrainProvider.init(world.getSeed());
                ScaledCarvers.bindWorld(world);
                configureUnderlands(world);
                com.github.xandergos.terraindiffusionmc.overboost.OverboostSites.bind(world);
            }
        });

        ServerLifecycleEvents.SERVER_STOPPING.register(server -> ExplorerServer.stop());

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
        {
                dispatcher.register(literal("td-explore").executes(TerrainDiffusionMc::executeExplore));
                dispatcher.register(literal("td-status").executes(TerrainDiffusionMc::executeStatus));
                dispatcher.register(literal("td-reload")
                        .requires(net.minecraft.commands.Commands.hasPermission(net.minecraft.commands.Commands.LEVEL_GAMEMASTERS))
                        .executes(TerrainDiffusionMc::executeReload));
                com.github.xandergos.terraindiffusionmc.underlands.UnderlandsDebugCommands.register(dispatcher);
                com.github.xandergos.terraindiffusionmc.regions.RegionDebugCommands.register(dispatcher);
                com.github.xandergos.terraindiffusionmc.travel.TravelTestCommands.register(dispatcher);
                com.github.xandergos.terraindiffusionmc.overboost.OverboostCommands.register(dispatcher);
                com.github.xandergos.terraindiffusionmc.config.ConfigCommand.register(dispatcher);
                com.github.xandergos.terraindiffusionmc.overboost.vault.VaultCommands.register(dispatcher);
        });
    }

    /** Binds the underlands field (caves and ore motherlodes) to the loaded overworld. */
    private static void configureUnderlands(net.minecraft.server.level.ServerLevel world) {
        int scale = WorldScaleManager.getCurrentScale();
        UnderlandsLayout layout = UnderlandsLayout.of(scale, world.getMinY());
        UnderlandsLayout.setCurrent(layout);
        LOG.info("Underlands layout for scale {}: min_y {}, caverns y {}..{} ({} tall)",
                scale, layout.minY(), layout.floorY(), layout.topY(), layout.underlandsHeight());
        Turbine.configure(world.getSeed(), layout,
                com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig.carversReachSummits(),
                new Turbine.Settings(
                        com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig.turbineBackend(),
                        com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig.inferenceDevice(),
                        com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig.turbineGpuBatch(),
                        com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig.turbineBatchWindowMicros(),
                        com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig.turbineGpuMinPoints()));
        com.github.xandergos.terraindiffusionmc.twinscroll.VramBudgetManager.logBudget();
        com.github.xandergos.terraindiffusionmc.underlands.TurbineV3.configure(layout);
        double entrances = com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig.caveEntrances();
        CaveEntrances.configure(entrances > 0 && com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig.noiseCavesEnabled()
                ? new CaveEntrances(Turbine.seed(), entrances,
                        com.github.xandergos.terraindiffusionmc.world.TerrainColumns::surfaceY)
                : null);
        LOG.info("Cave entrances: {}", entrances > 0 ? "x" + entrances : "off");
    }

    /**
     * Re-applies settings after the config was re-read (by /td-reload, /td-config or the settings
     * screen): rebuilds the Turbine v3 cave field and block sessions and cave entrances for the loaded world.
     */
    public static void applyReloadedConfig(net.minecraft.server.MinecraftServer server) {
        if (Turbine.seed() != null && server != null && server.overworld() != null) {
            configureUnderlands(server.overworld());
        }
    }

    /**
     * {@code /td-reload}: re-reads terrain-diffusion-mc.properties and rebuilds the Turbine v3 cave field and block
     * sessions (closing their tensors and buffers first), so VRAM caps, the GPU gate, backends and
     * batch sizes change without a restart. The diffusion models keep their sessions (their loader is
     * the guarded cuDNN 8.9.7 setup); world-shape settings apply to new worlds.
     */
    private static int executeReload(CommandContext<CommandSourceStack> ctx) {
        try {
            com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig.reload();
            applyReloadedConfig(ctx.getSource().getServer());
            LOG.info("/td-reload: config re-read; {}", com.github.xandergos.terraindiffusionmc.twinscroll.TwinScroll.status());
            ctx.getSource().sendSuccess(() -> Component.literal("Terrain Diffusion config reloaded: Turbine "
                    + Turbine.status() + ", Turbine v3 " + com.github.xandergos.terraindiffusionmc.underlands.TurbineV3.status()), true);
        } catch (Exception e) {
            LOG.error("/td-reload failed", e);
            ctx.getSource().sendFailure(Component.literal("Reload failed: " + e.getMessage()));
        }
        return 1;
    }

    /** Prints which inference backend is active so GPU setups can be checked in game or from the console. */
    private static int executeStatus(CommandContext<CommandSourceStack> ctx) {
        String provider = com.github.xandergos.terraindiffusionmc.pipeline.OnnxModel.getResolvedInferenceProvider();
        String text = "Terrain Diffusion: inference=" + provider
                + ", java=" + System.getProperty("java.version")
                + ", surface cap Y=" + com.github.xandergos.terraindiffusionmc.world.TerrainColumns.MAX_SURFACE_Y
                + ", scale=" + WorldScaleManager.getCurrentScale()
                + ", " + com.github.xandergos.terraindiffusionmc.world.BiomeCompression.describe()
                + ", spawn=" + ctx.getSource().getServer().overworld().getLevelData().getRespawnData().pos().toShortString()
                + ", " + com.github.xandergos.terraindiffusionmc.twinscroll.TwinScroll.status()
                + ", " + com.github.xandergos.terraindiffusionmc.compat.dh.DistantHorizonsBridge.status()
                + ", " + com.github.xandergos.terraindiffusionmc.compat.voxy.VoxyBridge.status();
        ctx.getSource().sendSuccess(() -> Component.literal(text), false);
        return 1;
    }

    private static int executeExplore(CommandContext<CommandSourceStack> ctx) {
        try {
            int port = ExplorerServer.startIfNotRunning(ctx.getSource().getServer());
            String url = "http://localhost:" + port;
            MutableComponent link = Component.literal(url)
                    .withStyle(s -> s.withClickEvent(new ClickEvent.OpenUrl(URI.create(url)))
                                  .withUnderlined(true));
            ctx.getSource().sendSuccess(
                    () -> Component.literal("Terrain Explorer: ").append(link),
                    false);
        } catch (Exception e) {
            LOG.error("Failed to start terrain explorer", e);
            ctx.getSource().sendFailure(Component.literal("Failed to start terrain explorer: " + e.getMessage()));
        }
        return 1;
    }
}
