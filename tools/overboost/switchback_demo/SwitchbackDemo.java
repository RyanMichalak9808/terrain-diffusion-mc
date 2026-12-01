import com.github.xandergos.terraindiffusionmc.overboost.*;
import java.io.*;
import java.util.*;

public class SwitchbackDemo {
    public static void main(String[] a) throws Exception {
        // A steep conical mountain (peak y=263 at the origin, base y=70 at r=260) with a ridge spur.
        OverboostPlanner.Ground g = (x, z) -> {
            double r = Math.hypot(x, z);
            double h = 70 + 193 * Math.max(0, 1 - r / 260.0);
            h += 6 * Math.sin(x / 23.0) * Math.cos(z / 31.0);
            return (int) Math.round(h);
        };
        double[][] cases = {{0.4, 0, 0}, {0.4, 6, 4}, {0.4, 6, 12}, {0.4, 6, 24}, {0.6, 6, 12}, {1.0, 6, 12}};
        try (PrintWriter w = new PrintWriter(new FileWriter(a[0]))) {
            w.print("[");
            for (int k = 0; k < cases.length; k++) {
                double[] c = cases[k];
                SwitchbackPlanner.Settings s = new SwitchbackPlanner.Settings(150, 400, 4, c[0], c[1], c[2], 0.5);
                OverboostPlanner.Plan p = new OverboostPlanner.Plan(OverboostTheme.MOUNTAIN_TEMPLE, "demo", 0, 0, -64, -64, 263,
                        List.of(), 0, 263, -20, 0, List.of(), false);
                long t0 = System.nanoTime();
                SwitchbackPlanner.Route r = SwitchbackPlanner.route(p, g, s);
                double ms = (System.nanoTime() - t0) / 1e6;
                Trail t = SwitchbackPlanner.build(p, r, g, s);
                if (k > 0) w.print(",");
                w.printf(Locale.ROOT, "{\"grade\":%.2f,\"slope\":%.1f,\"turn\":%.1f,\"note\":\"%s\",\"ms\":%.1f,\"expanded\":%d,\"hairpins\":%d,\"len\":%d,\"pts\":[",
                        c[0], c[1], c[2], r.note(), ms, r.expanded(), t == null ? 0 : t.hairpins, t == null ? 0 : t.length());
                if (t != null) for (int i = 0; i < t.length(); i++) w.printf(Locale.ROOT, "%s[%.1f,%.1f]", i > 0 ? "," : "", t.x[i], t.z[i]);
                w.print("]}");
                System.out.printf(Locale.ROOT, "grade %.2f slope %.0f turn %.0f -> %s, %d blocks, %d hairpins, %d expanded, %.0f ms%n",
                        c[0], c[1], c[2], r.note(), t == null ? 0 : t.length(), t == null ? 0 : t.hairpins, r.expanded(), ms);
            }
            w.print("]");
        }
    }
}
