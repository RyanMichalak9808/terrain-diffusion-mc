package com.github.xandergos.terraindiffusionmc.overboost.vault;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.SplittableRandom;

/**
 * Material sets for vaults. The modules only ask for roles (wall, floor, pillar, light, ...), so
 * every module can be built in every palette. Deeper vaults lean toward the darker sets.
 */
public enum VaultPalette {
    ABYSSAL("deepslate_bricks", "cracked_deepslate_bricks", "deepslate_tiles", "polished_deepslate",
            "chiseled_deepslate", "polished_deepslate", "deepslate_bricks", "ochre_froglight", "sea_lantern",
            "polished_blackstone_bricks", "deepslate_brick_slab", "deepslate_brick_stairs", "soul_lantern", "cobbled_deepslate"),
    BASALT_FORGE("polished_blackstone_bricks", "cracked_polished_blackstone_bricks", "polished_blackstone", "polished_basalt",
            "gilded_blackstone", "basalt", "blackstone", "shroomlight", "magma_block",
            "blackstone", "polished_blackstone_brick_slab", "polished_blackstone_brick_stairs", "lantern", "blackstone"),
    TUFF_WATERWORKS("tuff_bricks", "tuff", "polished_tuff", "chiseled_tuff_bricks",
            "waxed_oxidized_cut_copper", "chiseled_tuff", "tuff_bricks", "verdant_froglight", "waxed_oxidized_copper_bulb",
            "tuff", "tuff_brick_slab", "tuff_brick_stairs", "lantern", "cobblestone"),
    CALCITE_GEODE("calcite", "smooth_basalt", "polished_diorite", "smooth_basalt",
            "amethyst_block", "calcite", "calcite", "pearlescent_froglight", "sea_lantern",
            "smooth_basalt", "polished_diorite_slab", "polished_diorite_stairs", "soul_lantern", "cobbled_deepslate"),
    MUD_CATACOMB("mud_bricks", "packed_mud", "packed_mud", "bone_block",
            "chiseled_stone_bricks", "mud_bricks", "mud_bricks", "ochre_froglight", "shroomlight",
            "packed_mud", "mud_brick_slab", "mud_brick_stairs", "soul_lantern", "coarse_dirt"),
    AMBER_HALLS("resin_bricks", "resin_block", "polished_granite", "chiseled_resin_bricks",
            "chiseled_resin_bricks", "polished_granite", "resin_bricks", "ochre_froglight", "shroomlight",
            "granite", "resin_brick_slab", "resin_brick_stairs", "lantern", "granite"),
    MOSSY_UNDERCROFT("stone_bricks", "mossy_stone_bricks", "cracked_stone_bricks", "chiseled_stone_bricks",
            "mossy_cobblestone", "stone_bricks", "stone_bricks", "verdant_froglight", "glowstone",
            "cobblestone", "stone_brick_slab", "stone_brick_stairs", "lantern", "cobblestone"),
    DRIPSTONE_SHRINE("polished_andesite", "andesite", "dripstone_block", "polished_andesite",
            "waxed_weathered_cut_copper", "dripstone_block", "polished_andesite", "pearlescent_froglight", "waxed_weathered_copper_bulb",
            "andesite", "polished_andesite_slab", "polished_andesite_stairs", "lantern", "gravel");

    public final BlockState wall, wallAlt, floor, pillar, accent, trim, ceiling, light, floorLight, foundation,
            slab, stairs, lantern, rubble;

    VaultPalette(String wall, String wallAlt, String floor, String pillar, String accent, String trim, String ceiling,
                 String light, String floorLight, String foundation, String slab, String stairs, String lantern, String rubble) {
        this.wall = s(wall);
        this.wallAlt = s(wallAlt);
        this.floor = s(floor);
        this.pillar = s(pillar);
        this.accent = s(accent);
        this.trim = s(trim);
        this.ceiling = s(ceiling);
        this.light = s(light);
        BlockState fl = s(floorLight);
        if (fl.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.LIT)) {
            fl = fl.setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.LIT, true);
        }
        this.floorLight = fl;
        this.foundation = s(foundation);
        this.slab = s(slab);
        this.stairs = s(stairs);
        this.lantern = s(lantern);
        this.rubble = s(rubble);
    }

    static BlockState s(String id) {
        Block b = BuiltInRegistries.BLOCK.getValue(Identifier.withDefaultNamespace(id));
        return (b == null || b == Blocks.AIR ? Blocks.STONE_BRICKS : b).defaultBlockState();
    }

    /** {@code depthBand}: 0 shallow underlands, 1 middle, 2 deep. */
    static VaultPalette pick(SplittableRandom rng, int depthBand) {
        double[] w = switch (depthBand) {
            case 2 -> new double[]{3, 3, 1, 1.5, 1.5, 0.5, 0.5, 1};
            case 1 -> new double[]{2, 1.5, 1.5, 1.5, 1.5, 1, 1, 1.5};
            default -> new double[]{1, 0.5, 2, 1, 1, 1.5, 2, 1.5};
        };
        double sum = 0;
        for (double v : w) sum += v;
        double r = rng.nextDouble() * sum;
        for (int i = 0; i < w.length; i++) {
            r -= w[i];
            if (r <= 0) return values()[i];
        }
        return ABYSSAL;
    }

    public String id() {
        return name().toLowerCase();
    }
}
