package com.github.xandergos.terraindiffusionmc.underlands;

import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import com.github.xandergos.terraindiffusionmc.world.TerrainColumns;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.material.MaterialRuleContext;
import net.minecraft.world.level.levelgen.material.MaterialRules;
import net.minecraft.world.level.levelgen.material.rule.MaterialRule;
import net.minecraft.world.level.levelgen.material.rule.RuleEvaluator;
import org.jspecify.annotations.Nullable;

/**
 * {@code terrain-diffusion-mc:underlands}: the underground material rule. Runs on every solid block
 * at least 6 blocks below the surface and places
 * <ul>
 *   <li><b>ore motherlodes</b>: rare 40-80 block deposits from the GPU-evaluated lode channel,
 *   with the ore chosen by depth and by the terrain above (diamonds concentrate under big mountain
 *   ranges, coal and emerald inside mountains, iron and copper higher up), each framed by a
 *   high-contrast host rock (calcite, tuff, smooth basalt, granite);</li>
 *   <li><b>natural lighting</b> on cave ceilings (shroomlight, froglights, glowstone), lava falls
 *   from underlands ceilings, lava rivers along the lowest underlands floors, magma, moss in lush
 *   grottos, and ice in caverns inside cold mountains.</li>
 * </ul>
 * Returns null everywhere else, so the rest of the material rule (deepslate, surface) applies.
 */
public record UnderlandsMaterialRule(DensityFunction lode, DensityFunction kind, DensityFunction river) implements MaterialRule {
    public static final MapCodec<UnderlandsMaterialRule> CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
            DensityFunction.CODEC.fieldOf("lode").forGetter(UnderlandsMaterialRule::lode),
            DensityFunction.CODEC.fieldOf("lode_kind").forGetter(UnderlandsMaterialRule::kind),
            DensityFunction.CODEC.fieldOf("river").forGetter(UnderlandsMaterialRule::river)
    ).apply(i, UnderlandsMaterialRule::new));

    @Override
    public MapCodec<? extends MaterialRule> codec() {
        return CODEC;
    }

    @Override
    public RuleEvaluator compile(MaterialRuleContext context) {
        UnderlandsSeed seed = Turbine.seed();
        if (seed == null) return (x, y, z) -> null;
        return new Evaluator(this, context, seed);
    }

    /** Ore kinds and their blocks. */
    enum Lode {
        COAL(Blocks.COAL_ORE, Blocks.DEEPSLATE_COAL_ORE, null, Blocks.TUFF, Blocks.TUFF),
        IRON(Blocks.IRON_ORE, Blocks.DEEPSLATE_IRON_ORE, Blocks.RAW_IRON_BLOCK, Blocks.TUFF, Blocks.SMOOTH_BASALT),
        COPPER(Blocks.COPPER_ORE, Blocks.DEEPSLATE_COPPER_ORE, Blocks.RAW_COPPER_BLOCK, Blocks.GRANITE, Blocks.CALCITE),
        GOLD(Blocks.GOLD_ORE, Blocks.DEEPSLATE_GOLD_ORE, Blocks.RAW_GOLD_BLOCK, Blocks.CALCITE, Blocks.SMOOTH_BASALT),
        LAPIS(Blocks.LAPIS_ORE, Blocks.DEEPSLATE_LAPIS_ORE, null, Blocks.CALCITE, Blocks.CALCITE),
        REDSTONE(Blocks.REDSTONE_ORE, Blocks.DEEPSLATE_REDSTONE_ORE, null, Blocks.SMOOTH_BASALT, Blocks.TUFF),
        DIAMOND(Blocks.DIAMOND_ORE, Blocks.DEEPSLATE_DIAMOND_ORE, null, Blocks.TUFF, Blocks.SMOOTH_BASALT),
        EMERALD(Blocks.EMERALD_ORE, Blocks.DEEPSLATE_EMERALD_ORE, null, Blocks.CALCITE, Blocks.CALCITE);

        final BlockState ore, deepOre, raw, filler, rim;

        Lode(net.minecraft.world.level.block.Block ore, net.minecraft.world.level.block.Block deepOre,
             net.minecraft.world.level.block.@Nullable Block raw,
             net.minecraft.world.level.block.Block filler, net.minecraft.world.level.block.Block rim) {
            this.ore = ore.defaultBlockState();
            this.deepOre = deepOre.defaultBlockState();
            this.raw = raw == null ? null : raw.defaultBlockState();
            this.filler = filler.defaultBlockState();
            this.rim = rim.defaultBlockState();
        }
    }

    static final float RIVER_WIDTH = 0.05f;
    private static final Lode[] LODES = Lode.values();

    /** Deterministic per-block random in [0, 1). */
    static float hash01(long seed, int x, int y, int z) {
        return LodeRules.hash01(seed, x, y, z);
    }

    private static final BlockState LAVA = Blocks.LAVA.defaultBlockState();
    private static final BlockState MAGMA = Blocks.MAGMA_BLOCK.defaultBlockState();
    private static final BlockState SHROOMLIGHT = Blocks.SHROOMLIGHT.defaultBlockState();
    private static final BlockState GLOWSTONE = Blocks.GLOWSTONE.defaultBlockState();
    private static final BlockState VERDANT = Blocks.VERDANT_FROGLIGHT.defaultBlockState();
    private static final BlockState OCHRE = Blocks.OCHRE_FROGLIGHT.defaultBlockState();
    private static final BlockState MOSS = Blocks.MOSS_BLOCK.defaultBlockState();
    private static final BlockState PACKED_ICE = Blocks.PACKED_ICE.defaultBlockState();
    private static final BlockState BLUE_ICE = Blocks.BLUE_ICE.defaultBlockState();
    private static final BlockState SNOW_BLOCK = Blocks.SNOW_BLOCK.defaultBlockState();
    private static final BlockState BASALT = Blocks.SMOOTH_BASALT.defaultBlockState();

    private static final class Evaluator implements RuleEvaluator {
        private final UnderlandsMaterialRule rule;
        private final MaterialRuleContext ctx;
        private final UnderlandsLayout layout;
        private final long seed;
        private final boolean lodes = TerrainDiffusionConfig.motherlodesEnabled();
        private final TerrainColumns.Cursor cursor = new TerrainColumns.Cursor();
        private MaterialRules.DensityGetter lode, kind, river;
        private int lastX = Integer.MIN_VALUE, lastZ = Integer.MIN_VALUE, surface;
        private float mountain = Float.NaN;
        private final LodeRules.Kind[] kindOut = new LodeRules.Kind[1];

        Evaluator(UnderlandsMaterialRule rule, MaterialRuleContext ctx, UnderlandsSeed seed) {
            this.rule = rule;
            this.ctx = ctx;
            this.layout = seed.layout;
            this.seed = seed.seed;
        }

        private float lode() {
            if (lode == null) lode = ctx.getDensitiesInChunk(rule.lode(), true);
            return lode.get();
        }

        private float kind() {
            if (kind == null) kind = ctx.getDensitiesInChunk(rule.kind(), true);
            return kind.get();
        }

        private float river() {
            if (river == null) river = ctx.getDensitiesInChunk(rule.river(), true);
            return river.get();
        }

        /** 0..1: how high the terrain within ~48 blocks stands, relative to this world scale. */
        private float mountain(int x, int z) {
            if (Float.isNaN(mountain)) {
                int sum = 0;
                for (int dx = -48; dx <= 48; dx += 48) {
                    for (int dz = -48; dz <= 48; dz += 48) sum += cursor.surfaceY(x + dx, z + dz);
                }
                float mean = sum / 9f;
                mountain = Math.max(0f, Math.min(1f, (mean - layout.seaLevel()) / (150f * layout.scale())));
            }
            return mountain;
        }

        @Override
        public @Nullable BlockState tryApply(int x, int y, int z) {
            if (x != lastX || z != lastZ) {
                lastX = x;
                lastZ = z;
                surface = cursor.surfaceY(x, z);
                mountain = Float.NaN;
            }
            int depth = surface - y;
            if (depth < 6) return null;
            boolean deep = y < 0 || (y < 8 && hash01(seed ^ 0xD5L, x, y, z) * 8f < 8 - y);

            boolean ceiling = ctx.stoneDepthBelow() == 1;
            boolean floor = ctx.stoneDepthAbove() == 1;
            if (ceiling || floor) {
                BlockState face = face(x, y, z, ceiling, floor);
                if (face != null) return face;
            }
            if (!lodes || depth < 8) return null;
            float l = lode();
            LodeRules.Tuning t = LodeRules.DEFAULT;
            float mtn = l > LodeRules.earliest(t) ? mountain(x, z) : 0f;
            float depthFrac = (y - (float) layout.minY()) / (layout.seaLevel() - layout.minY());
            if (l <= LodeRules.threshold(t, depthFrac, mtn) - t.rimWidth()) return null;
            float r = hash01(seed ^ 0x10DEL, x, y, z);
            LodeRules.Part part = LodeRules.decide(t, seed, x, y, z, l, kind(), mtn, depthFrac, r, kindOut);
            if (part == LodeRules.Part.NONE) return null;
            Lode type = LODES[kindOut[0].ordinal()];
            return switch (part) {
                case RIM -> type.rim;
                case FILLER -> type.filler;
                case RAW -> type.raw != null ? type.raw : (deep ? type.deepOre : type.ore);
                default -> deep ? type.deepOre : type.ore;
            };
        }

        private @Nullable BlockState face(int x, int y, int z, boolean ceiling, boolean floor) {
            boolean underlands = y >= layout.floorY() && y <= layout.topY() + 40;
            float h = hash01(seed ^ 0xFACEL, x, y, z);
            boolean aboveSea = y > layout.seaLevel();
            if (ceiling) {
                float chance = underlands ? 0.03f : 0.004f;
                if (aboveSea && h < 0.6f && isCold()) return h < 0.08f ? BLUE_ICE : PACKED_ICE;
                if (h < chance) {
                    Holder<Biome> biome = ctx.getBiome();
                    if (biome.is(Biomes.DEEP_DARK)) return null;
                    if (biome.is(Biomes.LUSH_CAVES)) return h < chance * 0.5f ? VERDANT : OCHRE;
                    if (biome.is(Biomes.DRIPSTONE_CAVES)) return GLOWSTONE;
                    return underlands ? SHROOMLIGHT : GLOWSTONE;
                }
                if (underlands && h > 0.9994f && !ctx.getBiome().is(Biomes.DEEP_DARK)) return LAVA;
                return null;
            }
            if (floor) {
                if (aboveSea && isCold()) return h < 0.1f ? BLUE_ICE : SNOW_BLOCK;
                if (underlands) {
                    float riverBand = layout.floorY() + layout.underlandsHeight() * 0.3f;
                    if (y < riverBand && Math.abs(river()) < RIVER_WIDTH) return LAVA;
                    if (y < riverBand && Math.abs(river()) < RIVER_WIDTH * 1.6f) return h < 0.5f ? MAGMA : BASALT;
                    Holder<Biome> biome = ctx.getBiome();
                    if (biome.is(Biomes.LUSH_CAVES)) return h < 0.85f ? MOSS : null;
                    if (h < 0.015f) return MAGMA;
                }
            }
            return null;
        }

        private boolean isCold() {
            return ctx.getBiome().value().getBaseTemperature() < 0.15f;
        }
    }
}
