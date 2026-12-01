/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Ported from Terrain Diffusion Horizons by LMaxRouterCN
 * (https://github.com/LMaxRouterCN/terrain-diffusion-horizons), file
 * src/main/java/com/lmaxrouter/terraindiffusionhorizons/dh/TdSurfaceBlockMap.java.
 * Modified for Turbocharged Terrain Diffusion: comments translated, river-bed fields dropped
 * (TTD has no river water mask), unknown biomes fall back to grass.
 */
package com.github.xandergos.terraindiffusionmc.compat.dh;

import java.util.HashMap;
import java.util.Map;

/**
 * Biome key to LOD surface style: the dominant surface block of a dry column, the top block of an
 * underwater column, and whether the water freezes over.
 *
 * <p>This is the LOD-visible part of the vanilla overworld surface rules: one block per biome.
 * Noise patches smaller than a LOD cell (coarse dirt, granite blobs, badlands bands) are left out on
 * purpose. Snowy biomes use snow_block as a stand-in for grass with a snow layer.</p>
 */
public final class LodSurfaceMap {
    public static final String DEFAULT_SURFACE = "minecraft:grass_block";
    public static final String DEFAULT_UNDERWATER = "minecraft:dirt";

    public record Style(String surface, String underwater, boolean iceCover) {
    }

    private static final Map<String, Style> TABLE = new HashMap<>(96);

    private static void def(String key, String surface, String underwater, boolean ice) {
        TABLE.put(key, new Style(surface, underwater, ice));
    }

    static {
        // Grassy biomes: grass on top, dirt underwater.
        for (String k : new String[]{"plains", "sunflower_plains", "forest", "birch_forest", "old_growth_birch_forest",
                "flower_forest", "dark_forest", "taiga", "cherry_grove", "pale_garden", "meadow", "jungle",
                "sparse_jungle", "bamboo_jungle", "savanna", "savanna_plateau", "windswept_hills",
                "windswept_forest", "windswept_savanna", "swamp"}) {
            def("minecraft:" + k, "minecraft:grass_block", "minecraft:dirt", false);
        }
        // Old growth taigas: podzol, which nearby chunks get from features.
        def("minecraft:old_growth_pine_taiga", "minecraft:podzol", "minecraft:dirt", false);
        def("minecraft:old_growth_spruce_taiga", "minecraft:podzol", "minecraft:dirt", false);
        // Snow covered: grass under a snow layer up close; snow_block keeps them white from afar.
        for (String k : new String[]{"snowy_plains", "snowy_taiga", "ice_spikes", "grove", "snowy_slopes", "jagged_peaks"}) {
            def("minecraft:" + k, "minecraft:snow_block", "minecraft:dirt", false);
        }
        def("minecraft:snowy_beach", "minecraft:snow_block", "minecraft:sand", false);
        def("minecraft:frozen_peaks", "minecraft:packed_ice", "minecraft:dirt", false);
        // Sand.
        def("minecraft:desert", "minecraft:sand", "minecraft:sand", false);
        def("minecraft:beach", "minecraft:sand", "minecraft:sand", false);
        // Badlands: mostly orange terracotta.
        for (String k : new String[]{"badlands", "eroded_badlands", "wooded_badlands"}) {
            def("minecraft:" + k, "minecraft:orange_terracotta", "minecraft:orange_terracotta", false);
        }
        def("minecraft:mushroom_fields", "minecraft:mycelium", "minecraft:dirt", false);
        def("minecraft:mangrove_swamp", "minecraft:mud", "minecraft:mud", false);
        def("minecraft:windswept_gravelly_hills", "minecraft:gravel", "minecraft:dirt", false);
        def("minecraft:stony_peaks", "minecraft:stone", "minecraft:stone", false);
        def("minecraft:stony_shore", "minecraft:stone", "minecraft:stone", false);
        // Oceans: sand in warm water, gravel in cold and deep water, ice on frozen oceans.
        for (String k : new String[]{"ocean", "deep_ocean", "cold_ocean", "deep_cold_ocean"}) {
            def("minecraft:" + k, "minecraft:gravel", "minecraft:gravel", false);
        }
        for (String k : new String[]{"lukewarm_ocean", "deep_lukewarm_ocean", "warm_ocean"}) {
            def("minecraft:" + k, "minecraft:sand", "minecraft:sand", false);
        }
        def("minecraft:frozen_ocean", "minecraft:gravel", "minecraft:gravel", true);
        def("minecraft:deep_frozen_ocean", "minecraft:gravel", "minecraft:gravel", true);
        // Rivers: grassy banks, sand bed.
        def("minecraft:river", "minecraft:grass_block", "minecraft:sand", false);
        def("minecraft:frozen_river", "minecraft:snow_block", "minecraft:sand", true);
        // Cave biomes are never a surface biome in a tile; stone keeps them sane if one appears.
        for (String k : new String[]{"deep_dark", "dripstone_caves", "lush_caves"}) {
            def("minecraft:" + k, "minecraft:stone", "minecraft:dirt", false);
        }
    }

    public static Style style(String biomeKey) {
        Style s = biomeKey == null ? null : TABLE.get(biomeKey);
        return s != null ? s : new Style(DEFAULT_SURFACE, DEFAULT_UNDERWATER, false);
    }

    private LodSurfaceMap() {
    }
}
