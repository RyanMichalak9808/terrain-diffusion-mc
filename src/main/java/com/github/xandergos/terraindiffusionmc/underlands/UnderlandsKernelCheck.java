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
            UnderlandsBackend.evaluateJava(seed, n, x, y, z, s, out);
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
                UnderlandsBackend.evaluateJava(seed, m, java.util.Arrays.copyOfRange(x, a, a + m), java.util.Arrays.copyOfRange(y, a, a + m),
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

    public static void main(String[] args) throws Exception {
        int batch = 32768;
        System.out.println("Underlands kernel: " + UnderlandsBackend.PROGRAM.nodes().size() + " nodes, "
                + UnderlandsProgram.CHANNEL_COUNT + " noise channels");
        if (args.length > 0) {
            Path out = Path.of(args[0]);
            Files.createDirectories(out.toAbsolutePath().getParent());
            Files.write(out, OnnxGraphWriter.write(UnderlandsBackend.PROGRAM, batch));
            System.out.println("Wrote graph to " + out.toAbsolutePath());
        }
        if (args.length > 2 && args[1].equals("preview")) {
            preview(Path.of(args[2]));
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
                try (UnderlandsBackend.OnnxRunner runner = new UnderlandsBackend.OnnxRunner(seed, batch, 0, false)) {
                    float[][] p = UnderlandsBackend.probe(layout, batch, worldSeed * 31 + scale);
                    long t0 = System.nanoTime();
                    float[][] onnx = runner.runBatch(p[0], p[1], p[2], p[3]);
                    long t1 = System.nanoTime();
                    float[][] java = new float[UnderlandsProgram.OUTPUTS.length][batch];
                    UnderlandsBackend.evaluateJava(seed, batch, p[0], p[1], p[2], p[3], java);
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
        System.out.println(allOk ? "RESULT: ONNX graph and Java fallback are bit-identical" : "RESULT: MISMATCH");
        if (!allOk) System.exit(1);
    }
}
