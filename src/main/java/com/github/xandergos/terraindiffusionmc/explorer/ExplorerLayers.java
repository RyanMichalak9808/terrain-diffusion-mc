package com.github.xandergos.terraindiffusionmc.explorer;

import com.github.xandergos.terraindiffusionmc.biome.TerrainBiomeRegistry;
import com.github.xandergos.terraindiffusionmc.biome.TerrainBiomeSettlement;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Map layers of the terrain explorer: the biome layer (colours from biome_catalog.json) and the
 * three heatmaps (elevation, temperature, humidity). Heatmaps use fixed value ranges so a colour
 * means the same thing everywhere on the map, whichever part of the world is in view.
 */
final class ExplorerLayers {

    private ExplorerLayers() {}

    enum Layer {
        BIOME("biome"), ELEVATION("elevation"), TEMPERATURE("temperature"), HUMIDITY("humidity");

        final String id;

        Layer(String id) { this.id = id; }

        static Layer parse(String s, Layer def) {
            if (s == null) return def;
            for (Layer l : values()) if (l.id.equalsIgnoreCase(s)) return l;
            return def;
        }
    }

    // ── Fixed heatmap ranges ────────────────────────────────────────────────

    static final float ELEV_MIN_M = -6000f, ELEV_MAX_M = 6000f;
    static final float TEMP_MIN_C = -25f, TEMP_MAX_C = 35f;
    static final float PRECIP_MIN_MM = 0f, PRECIP_MAX_MM = 3000f;

    // Colour stops: {position 0..1, rgb}. Elevation splits at sea level (t = 0.5).
    private static final float[][] ELEV_STOPS = {
            {0.00f, 0x08, 0x1d, 0x58},
            {0.30f, 0x1d, 0x4e, 0x9e},
            {0.46f, 0x41, 0x8f, 0xd6},
            {0.4999f, 0x8f, 0xcd, 0xf2},
            {0.50f, 0x3f, 0x9b, 0x3a},
            {0.54f, 0x8b, 0xc3, 0x4a},
            {0.62f, 0xe9, 0xd5, 0x6b},
            {0.72f, 0xc0, 0x80, 0x3a},
            {0.84f, 0x8a, 0x5a, 0x44},
            {0.92f, 0xa8, 0xa8, 0xa8},
            {1.00f, 0xff, 0xff, 0xff},
    };
    private static final float[][] TEMP_STOPS = {
            {0.00f, 0x31, 0x36, 0x95},
            {0.20f, 0x45, 0x75, 0xb4},
            {0.35f, 0x91, 0xbf, 0xdb},
            {0.4167f, 0xe0, 0xf3, 0xf8},
            {0.55f, 0xff, 0xff, 0xbf},
            {0.70f, 0xfe, 0xe0, 0x90},
            {0.80f, 0xfd, 0xae, 0x61},
            {0.90f, 0xf4, 0x6d, 0x43},
            {1.00f, 0xa5, 0x00, 0x26},
    };
    private static final float[][] HUMID_STOPS = {
            {0.00f, 0x8c, 0x51, 0x0a},
            {0.08f, 0xbf, 0x81, 0x2d},
            {0.17f, 0xdf, 0xc2, 0x7d},
            {0.27f, 0xf6, 0xe8, 0xc3},
            {0.40f, 0xc7, 0xea, 0xe5},
            {0.55f, 0x80, 0xcd, 0xc1},
            {0.70f, 0x35, 0x97, 0x8f},
            {0.85f, 0x01, 0x66, 0x5e},
            {1.00f, 0x00, 0x3c, 0x30},
    };

    /** Colour for a heatmap value as packed 0xRRGGBB. */
    static int heatColor(Layer layer, float value) {
        switch (layer) {
            case ELEVATION: {
                // Land and sea use separate halves so the coastline is always a hard colour change.
                float t = value < 0
                        ? 0.5f * (1f - Math.min(1f, value / ELEV_MIN_M))
                        : 0.5f + 0.5f * Math.min(1f, value / ELEV_MAX_M);
                if (value < 0) t = Math.min(t, 0.4999f);
                return sample(ELEV_STOPS, t);
            }
            case TEMPERATURE:
                return sample(TEMP_STOPS, (value - TEMP_MIN_C) / (TEMP_MAX_C - TEMP_MIN_C));
            case HUMIDITY:
                return sample(HUMID_STOPS, (value - PRECIP_MIN_MM) / (PRECIP_MAX_MM - PRECIP_MIN_MM));
            default:
                return 0;
        }
    }

    private static int sample(float[][] stops, float t) {
        if (Float.isNaN(t)) t = 0f;
        t = Math.max(0f, Math.min(1f, t));
        for (int k = 1; k < stops.length; k++) {
            if (t <= stops[k][0]) {
                float[] a = stops[k - 1], b = stops[k];
                float f = b[0] > a[0] ? (t - a[0]) / (b[0] - a[0]) : 1f;
                int r = Math.round(a[1] + (b[1] - a[1]) * f);
                int g = Math.round(a[2] + (b[2] - a[2]) * f);
                int bl = Math.round(a[3] + (b[3] - a[3]) * f);
                return (r << 16) | (g << 8) | bl;
            }
        }
        float[] last = stops[stops.length - 1];
        return ((int) last[1] << 16) | ((int) last[2] << 8) | (int) last[3];
    }

    // ── Biomes ──────────────────────────────────────────────────────────────

    static int biomeColor(short index) {
        return TerrainBiomeRegistry.instance().colorForIndex(index) & 0xFFFFFF;
    }

    /** "minecraft:old_growth_pine_taiga" → "Old Growth Pine Taiga". */
    static String biomeName(String key) {
        if (key == null || key.isEmpty()) return "Unknown";
        String path = key.contains(":") ? key.substring(key.indexOf(':') + 1) : key;
        StringBuilder sb = new StringBuilder();
        for (String word : path.split("[_/]")) {
            if (word.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
        }
        return sb.toString();
    }

    /** Every active biome the classifier can return: index, key, plain name and colour. */
    static List<Map<String, Object>> biomeList() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (TerrainBiomeSettlement s : TerrainBiomeRegistry.instance().all()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("index", (int) s.index());
            m.put("key", s.key());
            m.put("name", biomeName(s.key()));
            m.put("kind", s.kind());
            m.put("color", hex(s.color() & 0xFFFFFF));
            out.add(m);
        }
        return out;
    }

    // ── Legends ─────────────────────────────────────────────────────────────

    /**
     * Gradient legends for the three heatmaps: colour stops plus labelled ticks. Elevation ticks
     * are labelled with the Minecraft Y they produce at the current world scale.
     */
    static Map<String, Object> heatLegends() {
        Map<String, Object> out = new LinkedHashMap<>();

        List<Map<String, Object>> elevTicks = new ArrayList<>();
        for (float m : new float[]{-4000, -1000, 0, 1000, 2000, 3000, 4500, 6000}) {
            float t = m < 0 ? 0.5f * (1f - m / ELEV_MIN_M) : 0.5f + 0.5f * m / ELEV_MAX_M;
            String label;
            if (m == 0) {
                label = "Sea level (Y " + ExplorerWorld.seaLevel() + ")";
            } else if (m < 0) {
                label = "Sea floor Y " + ExplorerWorld.surfaceY(m) + " (" + fmtInt(-m) + " m deep)";
            } else {
                label = "Y " + ExplorerWorld.surfaceY(m) + " (" + fmtInt(m) + " m)";
            }
            elevTicks.add(tick(t, label));
        }
        out.put("elevation", legend("Height of the ground", ELEVATION_GRADIENT(), elevTicks));

        List<Map<String, Object>> tempTicks = new ArrayList<>();
        for (Object[] p : new Object[][]{{-20f, "-20 °C  freezing"}, {-5f, "-5 °C  snowy"}, {5f, "5 °C  cold"},
                {15f, "15 °C  mild"}, {25f, "25 °C  warm"}, {35f, "35 °C  scorching"}}) {
            float v = (Float) p[0];
            tempTicks.add(tick((v - TEMP_MIN_C) / (TEMP_MAX_C - TEMP_MIN_C), (String) p[1]));
        }
        out.put("temperature", legend("Average temperature", gradient(Layer.TEMPERATURE, TEMP_MIN_C, TEMP_MAX_C), tempTicks));

        List<Map<String, Object>> humTicks = new ArrayList<>();
        for (Object[] p : new Object[][]{{0f, "0 mm  desert"}, {500f, "500 mm  dry"}, {1000f, "1,000 mm  moist"},
                {2000f, "2,000 mm  wet"}, {3000f, "3,000+ mm  rainforest"}}) {
            float v = (Float) p[0];
            humTicks.add(tick((v - PRECIP_MIN_MM) / (PRECIP_MAX_MM - PRECIP_MIN_MM), (String) p[1]));
        }
        out.put("humidity", legend("Yearly rain and snow", gradient(Layer.HUMIDITY, PRECIP_MIN_MM, PRECIP_MAX_MM), humTicks));
        return out;
    }

    @SuppressWarnings("checkstyle:MethodName")
    private static List<String> ELEVATION_GRADIENT() {
        List<String> stops = new ArrayList<>();
        for (int k = 0; k <= 32; k++) {
            float t = k / 32f;
            float m = t < 0.5f ? ELEV_MIN_M * (1f - t / 0.5f) - 0.01f : ELEV_MAX_M * (t - 0.5f) / 0.5f;
            stops.add(hex(heatColor(Layer.ELEVATION, m)));
        }
        return stops;
    }

    private static List<String> gradient(Layer layer, float min, float max) {
        List<String> stops = new ArrayList<>();
        for (int k = 0; k <= 32; k++) stops.add(hex(heatColor(layer, min + (max - min) * k / 32f)));
        return stops;
    }

    private static Map<String, Object> legend(String title, List<String> stops, List<Map<String, Object>> ticks) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("title", title);
        m.put("stops", stops);
        m.put("ticks", ticks);
        return m;
    }

    private static Map<String, Object> tick(float t, String label) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("t", Math.round(t * 1000f) / 1000.0);
        m.put("label", label);
        return m;
    }

    private static String fmtInt(float v) {
        return String.format(Locale.ROOT, "%,d", Math.round(v));
    }

    static String hex(int rgb) {
        return String.format(Locale.ROOT, "#%06x", rgb & 0xFFFFFF);
    }

    // ── Shading ─────────────────────────────────────────────────────────────

    /**
     * Hillshade in 0..1 (0.5 on flat ground) from a padded elevation grid ((H+2) x (W+2), metres),
     * lit from the north-west. Used to give the biome layer a sense of relief.
     */
    static float[] hillshade(float[] elevPadded, int H, int W, float pixelSizeM) {
        float[] out = new float[H * W];
        int PW = W + 2;
        double az = Math.toRadians(315), alt = Math.toRadians(45);
        double zenith = Math.PI / 2 - alt;
        for (int r = 0; r < H; r++) {
            for (int c = 0; c < W; c++) {
                float a = elevPadded[r * PW + c], b = elevPadded[r * PW + c + 1], cc = elevPadded[r * PW + c + 2];
                float d = elevPadded[(r + 1) * PW + c], f = elevPadded[(r + 1) * PW + c + 2];
                float g = elevPadded[(r + 2) * PW + c], h = elevPadded[(r + 2) * PW + c + 1], i = elevPadded[(r + 2) * PW + c + 2];
                // Land only: the sea surface is flat.
                a = Math.max(0, a); b = Math.max(0, b); cc = Math.max(0, cc); d = Math.max(0, d);
                f = Math.max(0, f); g = Math.max(0, g); h = Math.max(0, h); i = Math.max(0, i);
                double dzdx = ((cc + 2 * f + i) - (a + 2 * d + g)) / (8.0 * pixelSizeM);
                double dzdy = ((g + 2 * h + i) - (a + 2 * b + cc)) / (8.0 * pixelSizeM);
                // Exaggerate slopes a little: at 30+ m per pixel real slopes look flat.
                dzdx *= 2.0; dzdy *= 2.0;
                double slope = Math.atan(Math.sqrt(dzdx * dzdx + dzdy * dzdy));
                double aspect = Math.atan2(dzdy, -dzdx);
                double shade = Math.cos(zenith) * Math.cos(slope)
                        + Math.sin(zenith) * Math.sin(slope) * Math.cos(az - aspect);
                out[r * W + c] = (float) Math.max(0, Math.min(1, shade));
            }
        }
        return out;
    }
}
