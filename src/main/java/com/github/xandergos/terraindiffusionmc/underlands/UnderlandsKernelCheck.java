package com.github.xandergos.terraindiffusionmc.underlands;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Stand-alone check (no Minecraft needed): runs the generated ONNX graph on the ONNX Runtime CPU
 * execution provider and the Java fallback over the same probe points for every world scale,
 * requires bit-identical output, and prints timings. Run with {@code ./gradlew underlandsKernelCheck -PuseCpu=true}.
 *
 * <p>Optional argument: a path to also write the graph to, for inspection in Netron.</p>
 */
public final class UnderlandsKernelCheck {
    /** Distribution of the lode channel and cave air fraction per tier (for tuning thresholds). */
    static void stats() {
        int n = 200000;
        for (int scale : new int[]{2, 4, 6}) {
            UnderlandsLayout layout = UnderlandsLayout.of(scale, UnderlandsLayout.minYForScale(scale));
            UnderlandsSeed seed = new UnderlandsSeed(12345L, layout, true);
            java.util.SplittableRandom r = new java.util.SplittableRandom(7);
            float[] x = new float[n], y = new float[n], z = new float[n], s = new float[n];
            for (int i = 0; i < n; i++) {
                x[i] = r.nextInt(UnderlandsProgram.WRAP);
                z[i] = r.nextInt(UnderlandsProgram.WRAP);
                s[i] = 70;
                y[i] = r.nextInt(layout.minY(), 60);
            }
            float[][] out = new float[4][n];
            Turbine.evaluateJava(seed, n, x, y, z, s, out);
            float[] lode = out[1].clone();
            java.util.Arrays.sort(lode);
            int ul = 0, ulAir = 0, mid = 0, midAir = 0;
            for (int i = 0; i < n; i++) {
                boolean inU = y[i] >= layout.floorY() && y[i] <= layout.topY();
                if (inU) { ul++; if (out[0][i] < 0) ulAir++; } else if (y[i] > layout.topY()) { mid++; if (out[0][i] < 0) midAir++; }
            }
            System.out.printf("scale %d: lode p50 %.3f p90 %.3f p95 %.3f p97 %.3f p98 %.3f p99 %.3f | underlands air %.1f%% mid air %.1f%%%n",
                    scale, lode[n / 2], lode[(int) (n * 0.9)], lode[(int) (n * 0.95)], lode[(int) (n * 0.97)], lode[(int) (n * 0.98)], lode[(int) (n * 0.99)],
                    100.0 * ulAir / ul, 100.0 * midAir / mid);
        }
    }

    /**
     * Ore motherlode estimate (no Minecraft needed): runs the lode rule over a 16x16-chunk area per
     * scale with a flat lowland surface (mountain 0) and under a big range (mountain 1), and prints
     * ore blocks per chunk and the most ore in any 3x3-chunk patch (one deposit's worth), for the
     * pre-3.8.5 tuning and the current one. Columns are sampled every 2 blocks and scaled by 4.
     */
    static void ores() {
        for (int scale : new int[]{2, 4, 6}) {
            UnderlandsLayout layout = UnderlandsLayout.of(scale, UnderlandsLayout.minYForScale(scale));
            UnderlandsSeed seed = new UnderlandsSeed(12345L, layout, true);
            for (float mtn : new float[]{0f, 1f}) {
                float surf = mtn == 0 ? layout.seaLevel() + 20 : layout.seaLevel() + 150f * scale;
                int top = Math.min((int) surf - 8, layout.seaLevel() + 150 * scale);
                int ny = top - layout.minY();
                int chunks = 16, step = 2, per = 16 / step;
                int cols = chunks * per;
                // counts[tuning][kind][chunkX][chunkZ] (ore + raw*9 as ore-equivalent)
                double[][][][] counts = new double[2][LodeRules.Kind.values().length][chunks][chunks];
                LodeRules.Tuning[] tunings = {LodeRules.LEGACY, LodeRules.DEFAULT};
                LodeRules.Kind[] k = new LodeRules.Kind[1];
                int baseX = 40000 + scale * 9000, baseZ = 52000;
                for (int cx = 0; cx < cols; cx++) {
                    float[] x = new float[ny], y = new float[ny], z = new float[ny], s = new float[ny];
                    for (int cz = 0; cz < cols; cz++) {
                        int bx = baseX + cx * step, bz = baseZ + cz * step;
                        for (int i = 0; i < ny; i++) { x[i] = bx; z[i] = bz; y[i] = layout.minY() + i; s[i] = surf; }
                        float[][] out = new float[4][ny];
                        Turbine.evaluateJava(seed, ny, x, y, z, s, out);
                        for (int i = 0; i < ny; i++) {
                            if (out[0][i] < 0) continue; // cave air
                            int yy = layout.minY() + i;
                            float depthFrac = (yy - (float) layout.minY()) / (layout.seaLevel() - layout.minY());
                            float r = LodeRules.hash01(seed.seed ^ 0x10DEL, bx, yy, bz);
                            for (int t = 0; t < 2; t++) {
                                LodeRules.Part p = LodeRules.decide(tunings[t], seed.seed, bx, yy, bz, out[1][i], out[2][i], mtn, depthFrac, r, k);
                                if (p == LodeRules.Part.ORE || p == LodeRules.Part.RAW) {
                                    counts[t][k[0].ordinal()][cx / per][cz / per] += (p == LodeRules.Part.RAW && k[0].ordinal() >= 1 && k[0].ordinal() <= 3 ? 9 : 1) * step * step;
                                }
                            }
                        }
                    }
                }
                System.out.printf("scale %d, %s:%n", scale, mtn == 0 ? "lowland (mountain 0)" : "under a big range (mountain 1)");
                for (LodeRules.Kind kind : LodeRules.Kind.values()) {
                    StringBuilder sb = new StringBuilder(String.format("  %-9s", kind));
                    for (int t = 0; t < 2; t++) {
                        double[][] c = counts[t][kind.ordinal()];
                        double total = 0, best = 0;
                        for (int a = 0; a < chunks; a++) for (int b = 0; b < chunks; b++) total += c[a][b];
                        for (int a = 0; a + 3 <= chunks; a++) for (int b = 0; b + 3 <= chunks; b++) {
                            double w = 0;
                            for (int da = 0; da < 3; da++) for (int db = 0; db < 3; db++) w += c[a + da][b + db];
                            best = Math.max(best, w);
                        }
                        sb.append(String.format(" | %s %6.1f/chunk, best 3x3 %6.0f", t == 0 ? "old" : "new", total / (chunks * chunks), best));
                    }
                    System.out.println(sb);
                }
            }
        }
    }

    /** Synthetic surface: ocean, plains, hills and one tall mountain along X (no terrain model needed). */
    static float previewSurface(int x) {
        double s = 72 + 12 * Math.sin(x / 90.0) + 8 * Math.sin(x / 23.0);
        if (x < 400) s = 30 + 10 * Math.sin(x / 50.0);
        else if (x < 480) s = 30 + (s - 30) * (x - 400) / 80.0;
        double m = Math.max(0, 1 - Math.abs(x - 1900) / 650.0);
        s += 620 * Math.pow(m, 1.6) + 60 * m * Math.sin(x / 37.0);
        return (float) Math.floor(s);
    }

    /**
     * Writes one vertical slice per scale (2, 4, 6) along X at a fixed Z over a synthetic surface,
     * one pixel per block: sky, water, stone (grey), cave air (black), underlands band air (dark blue).
     */
    static void preview(Path dir) throws Exception {
        Files.createDirectories(dir);
        int width = 2800, top = 720;
        for (int scale : new int[]{2, 4, 6}) {
            UnderlandsLayout layout = UnderlandsLayout.of(scale, UnderlandsLayout.minYForScale(scale));
            UnderlandsSeed seed = new UnderlandsSeed(12345L, layout, true);
            int height = top - layout.minY();
            int n = width * height;
            float[] x = new float[n], y = new float[n], z = new float[n], s = new float[n];
            int i = 0;
            for (int px = 0; px < width; px++) {
                float surf = previewSurface(px);
                for (int py = 0; py < height; py++, i++) {
                    x[i] = px + 20000;
                    z[i] = 31000;
                    y[i] = top - py;
                    s[i] = surf;
                }
            }
            float[][] out = new float[4][n];
            int chunk = 65536;
            for (int a = 0; a < n; a += chunk) {
                int m = Math.min(chunk, n - a);
                float[][] part = new float[4][m];
                Turbine.evaluateJava(seed, m, java.util.Arrays.copyOfRange(x, a, a + m), java.util.Arrays.copyOfRange(y, a, a + m),
                        java.util.Arrays.copyOfRange(z, a, a + m), java.util.Arrays.copyOfRange(s, a, a + m), part);
                for (int o = 0; o < 4; o++) System.arraycopy(part[o], 0, out[o], a, m);
            }
            java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(width, height, java.awt.image.BufferedImage.TYPE_INT_RGB);
            i = 0;
            int air = 0, rock = 0;
            for (int px = 0; px < width; px++) {
                float surf = previewSurface(px);
                for (int py = 0; py < height; py++, i++) {
                    int by = top - py;
                    int rgb;
                    if (by > surf) rgb = by <= layout.seaLevel() ? 0x3060C0 : 0xA8CCEE;
                    else if (by < layout.minY() + 5) rgb = 0x202020;
                    else if (out[0][i] < 0) {
                        rgb = by <= layout.topY() ? 0x101838 : 0x0A0A0A;
                        air++;
                    } else {
                        int shade = 0x80 + (by & 1) * 4;
                        rgb = (shade << 16) | (shade << 8) | shade;
                        if (out[1][i] > 0.48f && by < surf - 8) rgb = 0xB08040;
                        rock++;
                    }
                    img.setRGB(px, py, rgb);
                }
            }
            Path file = dir.resolve("preview_scale_" + scale + ".png");
            javax.imageio.ImageIO.write(img, "png", file.toFile());
            System.out.printf("scale %d: %s (underground air %.1f%%)%n", scale, file, 100.0 * air / (air + rock));
        }
    }

    /** Synthetic rolling hills with a ridge, in 2-D, for the entrance preview. */
    static int hills(int x, int z, int scale) {
        double s = 90 + 14 * scale * (Math.sin(x / 70.0) * Math.cos(z / 90.0)) + 6 * Math.sin((x + z) / 31.0)
                + 30 * scale * Math.max(0, Math.sin(x / 400.0 + z / 650.0));
        return (int) Math.floor(s);
    }

    /**
     * Writes, per scale (2, 4, 6), a vertical section along the heading of the first sloped tunnel,
     * sinkhole and ravine mouth found over synthetic hills, with the full cave field (Turbine plus
     * entrances), and a top-down map of where the surface is open. 2 px per block.
     */
    static void entrancesPreview(Path dir) throws Exception {
        Files.createDirectories(dir);
        for (int scale : new int[]{2, 4, 6}) {
            UnderlandsLayout layout = UnderlandsLayout.of(scale, UnderlandsLayout.minYForScale(scale));
            UnderlandsSeed seed = new UnderlandsSeed(12345L, layout, true);
            final int sc = scale;
            CaveEntrances ent = new CaveEntrances(seed, 1.0, (x, z) -> hills(x, z, sc));
            java.util.Map<CaveEntrances.Kind, CaveEntrances.Site> pick = new java.util.EnumMap<>(CaveEntrances.Kind.class);
            int cells = 0, withSite = 0;
            for (int cz = 0; cz < 40 && pick.size() < 3; cz++) {
                for (int cx = 0; cx < 40; cx++) {
                    cells++;
                    CaveEntrances.Site site = ent.site(cx, cz);
                    if (site == null) continue;
                    withSite++;
                    pick.putIfAbsent(site.kind, site);
                }
            }
            System.out.printf("scale %d: %d of %d cells have an entrance%n", scale, withSite, cells);
            for (CaveEntrances.Site site : pick.values()) {
                System.out.println("  " + site.describe());
                section(dir, layout, seed, ent, site, sc);
                topDown(dir, layout, seed, ent, site, sc);
            }
        }
    }

    private static float[] field(UnderlandsSeed seed, CaveEntrances ent, int n, int[] bx, float[] y, int[] bz, float[] s) {
        float[] fx = new float[n], fz = new float[n];
        for (int i = 0; i < n; i++) {
            fx[i] = Math.floorMod(bx[i], UnderlandsProgram.WRAP);
            fz[i] = Math.floorMod(bz[i], UnderlandsProgram.WRAP);
        }
        float[][] out = new float[4][n];
        Turbine.evaluateJava(seed, n, fx, y, fz, s, out);
        ent.carve(n, bx, y, bz, s, out[0], null);
        return out[0];
    }

    private static void section(Path dir, UnderlandsLayout layout, UnderlandsSeed seed, CaveEntrances ent,
                                CaveEntrances.Site site, int scale) throws Exception {
        int back = site.kind == CaveEntrances.Kind.RAVINE ? Math.round(site.halfLength()) + 24 : 40;
        int[][] cols = site.sectionColumns(back, site.kind == CaveEntrances.Kind.RAVINE ? 24 : 40);
        int top = (int) site.anchorY + 40, bottom = (int) (site.anchorY - site.depth) - 40;
        for (int[] c : cols) top = Math.max(top, hills(c[0], c[1], scale) + 8);
        int w = cols.length, h = top - bottom, n = w * h;
        int[] bx = new int[n], bz = new int[n];
        float[] y = new float[n], s = new float[n];
        for (int t = 0, i = 0; t < w; t++) {
            int x = cols[t][0], z = cols[t][1];
            for (int yy = 0; yy < h; yy++, i++) {
                bx[i] = x;
                bz[i] = z;
                y[i] = top - 1 - yy;
                s[i] = hills(x, z, scale);
            }
        }
        float[] cave = field(seed, ent, n, bx, y, bz, s);
        java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(w * 2, h * 2, java.awt.image.BufferedImage.TYPE_INT_RGB);
        for (int t = 0, i = 0; t < w; t++) {
            for (int yy = 0; yy < h; yy++, i++) {
                int rgb;
                if (y[i] > s[i]) rgb = 0xA8CCEE;
                else if (cave[i] < 0) rgb = 0x0A0A0A;
                else if (y[i] > s[i] - 4) rgb = 0x5C8A3A;
                else {
                    int shade = 0x80 + ((int) y[i] & 1) * 4;
                    rgb = (shade << 16) | (shade << 8) | shade;
                }
                for (int a = 0; a < 2; a++) for (int b = 0; b < 2; b++) img.setRGB(t * 2 + a, yy * 2 + b, rgb);
            }
        }
        Path file = dir.resolve(String.format("entrance_scale%d_%s_section.png", scale, site.kind.name().toLowerCase()));
        javax.imageio.ImageIO.write(img, "png", file.toFile());
        System.out.println("  wrote " + file);
    }

    private static void topDown(Path dir, UnderlandsLayout layout, UnderlandsSeed seed, CaveEntrances ent,
                                CaveEntrances.Site site, int scale) throws Exception {
        int half = (int) Math.max(48, site.depth * 1.3f + 24), size = half * 2, depthMax = 120;
        int x0 = Math.round(site.mouthX) - half, z0 = Math.round(site.mouthZ) - half;
        java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(size * 3, size * 3, java.awt.image.BufferedImage.TYPE_INT_RGB);
        int n = size * depthMax;
        int[] bx = new int[n], bz = new int[n];
        float[] y = new float[n], s = new float[n];
        for (int dz = 0; dz < size; dz++) {
            for (int dx = 0, i = 0; dx < size; dx++) {
                int x = x0 + dx, z = z0 + dz, surf = hills(x, z, scale);
                for (int d = 0; d < depthMax; d++, i++) {
                    bx[i] = x;
                    bz[i] = z;
                    y[i] = surf - d;
                    s[i] = surf;
                }
            }
            float[] cave = field(seed, ent, n, bx, y, bz, s);
            for (int dx = 0; dx < size; dx++) {
                int open = 0;
                while (open < depthMax && cave[dx * depthMax + open] < 0) open++;
                int surf = (int) s[dx * depthMax];
                int rgb;
                if (open > 3) {
                    int v = Math.max(0, 200 - open * 2);
                    rgb = (v / 3 << 16) | (v / 3 << 8) | v;
                } else {
                    int v = 90 + Math.floorMod(surf * 3, 120);
                    rgb = (v / 2 << 16) | (v << 8) | (v / 2);
                }
                for (int a = 0; a < 3; a++) for (int b = 0; b < 3; b++) img.setRGB(dx * 3 + a, dz * 3 + b, rgb);
            }
        }
        Path file = dir.resolve(String.format("entrance_scale%d_%s_top.png", scale, site.kind.name().toLowerCase()));
        javax.imageio.ImageIO.write(img, "png", file.toFile());
    }

    /**
     * The Java evaluator reuses power-of-two scratch arrays across calls of different sizes. Evaluates
     * ragged slices of one probe batch (so pooled arrays are longer than n and hold stale values) and
     * checks every slice against the same points evaluated in one batch.
     */
    static boolean pooledSlicesMatch() {
        UnderlandsLayout layout = UnderlandsLayout.of(3, UnderlandsLayout.minYForScale(3));
        UnderlandsSeed seed = new UnderlandsSeed(77L, layout, true);
        int total = 5000;
        float[][] p = Turbine.probe(layout, total, 99);
        float[][] whole = new float[UnderlandsProgram.OUTPUTS.length][total];
        Turbine.evaluateJava(seed, total, p[0], p[1], p[2], p[3], whole);
        int[] sizes = {1, 37, 700, 1023, 1024, 1025, 200, 3, 990};
        int bad = 0;
        for (int round = 0; round < 3; round++) {
            int a = 0;
            for (int m : sizes) {
                if (a + m > total) a = 0;
                float[][] part = new float[whole.length][m];
                Turbine.evaluateJava(seed, m, java.util.Arrays.copyOfRange(p[0], a, a + m), java.util.Arrays.copyOfRange(p[1], a, a + m),
                        java.util.Arrays.copyOfRange(p[2], a, a + m), java.util.Arrays.copyOfRange(p[3], a, a + m), part);
                for (int o = 0; o < whole.length; o++) {
                    for (int i = 0; i < m; i++) {
                        if (Float.floatToIntBits(part[o][i] + 0f) != Float.floatToIntBits(whole[o][a + i] + 0f)) bad++;
                    }
                }
                a += m;
            }
        }
        System.out.println("pooled ragged slices: " + bad + " mismatches");
        return bad == 0;
    }

    public static void main(String[] args) throws Exception {
        int batch = 32768;
        System.out.println("Underlands kernel: " + Turbine.PROGRAM.nodes().size() + " nodes, "
                + UnderlandsProgram.CHANNEL_COUNT + " noise channels");
        if (args.length > 0) {
            Path out = Path.of(args[0]);
            Files.createDirectories(out.toAbsolutePath().getParent());
            Files.write(out, OnnxGraphWriter.write(Turbine.PROGRAM, batch));  // conventionally named turbine_v3_field.onnx
            System.out.println("Wrote graph to " + out.toAbsolutePath());
        }
        if (args.length > 2 && args[1].equals("entrances")) {
            entrancesPreview(Path.of(args[2]));
            return;
        }
        if (args.length > 2 && args[1].equals("preview")) {
            preview(Path.of(args[2]));
            return;
        }
        if (args.length > 1 && args[1].equals("ores")) {
            ores();
            return;
        }
        if (args.length > 1 && args[1].equals("stats")) {
            stats();
            return;
        }
        boolean allOk = true;
        for (int scale = 1; scale <= 6; scale++) {
            UnderlandsLayout layout = UnderlandsLayout.of(scale, UnderlandsLayout.minYForScale(scale));
            for (long worldSeed : new long[]{0L, 123456789L, -42L}) {
                UnderlandsSeed seed = new UnderlandsSeed(worldSeed, layout, true);
                try (Turbine.OnnxRunner runner = new Turbine.OnnxRunner(seed, batch, 0, false)) {
                    float[][] p = Turbine.probe(layout, batch, worldSeed * 31 + scale);
                    long t0 = System.nanoTime();
                    float[][] onnx = runner.runBatch(p[0], p[1], p[2], p[3], batch);
                    long t1 = System.nanoTime();
                    float[][] java = new float[UnderlandsProgram.OUTPUTS.length][batch];
                    Turbine.evaluateJava(seed, batch, p[0], p[1], p[2], p[3], java);
                    long t2 = System.nanoTime();
                    int mismatches = 0;
                    float maxDiff = 0;
                    int air = 0;
                    for (int o = 0; o < java.length; o++) {
                        for (int i = 0; i < batch; i++) {
                            if (Float.floatToIntBits(java[o][i] + 0f) != Float.floatToIntBits(onnx[o][i] + 0f)) {
                                mismatches++;
                                maxDiff = Math.max(maxDiff, Math.abs(java[o][i] - onnx[o][i]));
                            }
                        }
                    }
                    for (int i = 0; i < batch; i++) if (java[0][i] < 0) air++;
                    System.out.printf("scale %d seed %d: min_y %d underlands %d..%d | mismatches %d (max %.3g) | air %.1f%% | onnx-cpu %.1f ms, java %.1f ms%n",
                            scale, worldSeed, layout.minY(), layout.floorY(), layout.topY(), mismatches, maxDiff,
                            100.0 * air / batch, (t1 - t0) / 1e6, (t2 - t1) / 1e6);
                    allOk &= mismatches == 0;
                }
            }
        }
        allOk &= pooledSlicesMatch();
        System.out.println(allOk ? "RESULT: ONNX graph and Java fallback are bit-identical" : "RESULT: MISMATCH");
        if (!allOk) System.exit(1);
    }
}
