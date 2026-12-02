package com.github.xandergos.terraindiffusionmc.telemetry;

import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * VRAM and GPU load for the inference card, read from {@code nvidia-smi} (installed with every NVIDIA
 * driver on Windows and Linux). It runs as a separate short process on a daemon thread, so nothing
 * native is loaded into the game and no CUDA or ONNX Runtime code is touched. Card-wide numbers:
 * the game, shaders and Distant Horizons share the same VRAM, which is what matters for headroom.
 *
 * <p>Off on CPU builds and when {@code telemetry.gpu_query=false}. If {@code nvidia-smi} is missing
 * (AMD or Intel cards on DirectML) it is tried once and then left alone.</p>
 */
public final class GpuMonitor {
    private static final Logger LOG = LoggerFactory.getLogger("TTD-Telemetry");
    private static final long MIN_REFRESH_NANOS = 5_000_000_000L;

    private static final AtomicBoolean running = new AtomicBoolean();
    private static volatile boolean unavailable;
    private static volatile String latest;
    private static volatile long latestAt;
    private static volatile String command;

    private GpuMonitor() {
    }

    private static boolean wanted() {
        return !unavailable && InferenceTelemetry.enabled() && TerrainDiffusionConfig.telemetryGpuQuery()
                && !"cpu".equals(TerrainDiffusionConfig.inferenceDevice());
    }

    /** Last sample as text ("GeForce GTX 1070 Ti: VRAM 5120/8192 MiB used (3072 free), load 87%, ..."), or null. */
    public static String latestLine() {
        return latest;
    }

    /** Starts a background sample unless one ran in the last few seconds. */
    public static void requestRefresh() {
        if (!wanted()) return;
        if (System.nanoTime() - latestAt < MIN_REFRESH_NANOS && latest != null) return;
        if (!running.compareAndSet(false, true)) return;
        Thread t = new Thread(() -> {
            try {
                String line = query();
                if (line != null) {
                    latest = line;
                    latestAt = System.nanoTime();
                }
            } finally {
                running.set(false);
            }
        }, "TTD-gpu-monitor");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    /** Logs one GPU line right after the models are loaded (on the loading thread). */
    public static void logStartup(String provider) {
        if (!wanted()) return;
        String line = query();
        if (line != null) {
            latest = line;
            latestAt = System.nanoTime();
            LOG.info("GPU after model load ({}): {}", provider, line);
        }
    }

    private static String query() {
        int device = TerrainDiffusionConfig.twinScrollDeviceId();
        String[] candidates = command != null ? new String[]{command} : new String[]{
                "nvidia-smi",
                "C:\\Windows\\System32\\nvidia-smi.exe",
                "C:\\Program Files\\NVIDIA Corporation\\NVSMI\\nvidia-smi.exe"};
        for (String exe : candidates) {
            if (exe.contains("\\") && !new File(exe).isFile()) continue;
            try {
                Process p = new ProcessBuilder(List.of(exe, "-i", Integer.toString(device),
                        "--query-gpu=name,memory.used,memory.total,memory.free,utilization.gpu,utilization.memory,temperature.gpu,power.draw",
                        "--format=csv,noheader,nounits"))
                        .redirectErrorStream(true).start();
                String out;
                try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                    out = r.readLine();
                }
                if (!p.waitFor(3, TimeUnit.SECONDS)) {
                    p.destroyForcibly();
                    continue;
                }
                if (p.exitValue() != 0 || out == null) continue;
                String line = format(out);
                if (line == null) continue;
                command = exe;
                return line;
            } catch (Exception ignored) {
                // try the next location
            }
        }
        unavailable = true;
        LOG.info("GPU metrics unavailable (nvidia-smi not found or failed); inference timing is still logged");
        return null;
    }

    static String format(String csv) {
        String[] f = csv.split(",");
        if (f.length < 5) return null;
        try {
            String name = f[0].trim();
            long used = Long.parseLong(f[1].trim());
            long total = Long.parseLong(f[2].trim());
            long free = Long.parseLong(f[3].trim());
            StringBuilder sb = new StringBuilder(name).append(": VRAM ").append(used).append('/').append(total)
                    .append(" MiB used (").append(free).append(" free), load ").append(f[4].trim()).append('%');
            if (f.length > 5 && isNumber(f[5])) sb.append(", memory bus ").append(f[5].trim()).append('%');
            if (f.length > 6 && isNumber(f[6])) sb.append(", ").append(f[6].trim()).append(" C");
            if (f.length > 7 && isNumber(f[7])) sb.append(", ").append(String.format(Locale.ROOT, "%.0f", Double.parseDouble(f[7].trim()))).append(" W");
            return sb.toString();
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static boolean isNumber(String s) {
        try {
            Double.parseDouble(s.trim());
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }
}
