package com.github.xandergos.terraindiffusionmc.underlands;

/**
 * Vertical layout of the underground for one world scale.
 *
 * <p>Every scale gets a deeper world: {@code min_y = -64 - 80 * (scale - 1)}, so scale 1 keeps the
 * vanilla floor of -64 and scale 6 reaches -464. The underlands (the giant cavern band) sit on a
 * solid floor buffer above {@code min_y} and take about 62% of the depth between the floor and sea
 * level, so their caverns are about 80 blocks tall at scale 1, 230 at scale 4 and 330 at scale 6,
 * with domes up to 25% taller.</p>
 */
public record UnderlandsLayout(int scale, int minY, int seaLevel, int floorY, int topY,
                               int upperDepth, int roofOcean, int roofLand) {

    public static final int SEA_LEVEL = 63;
    /** Solid rock kept above {@code min_y} under the underlands (bedrock occupies the lowest 5). */
    public static final int FLOOR_BUFFER = 12;

    /** The {@code min_y} the shipped dimension types use for a scale. */
    public static int minYForScale(int scale) {
        int s = Math.max(1, Math.min(6, scale));
        return -64 - 80 * (s - 1);
    }

    public static UnderlandsLayout of(int scale, int minY) {
        int s = Math.max(1, Math.min(6, scale));
        int floor = minY + FLOOR_BUFFER;
        int depth = SEA_LEVEL - floor;
        int height = Math.round(depth * 0.62f);
        int upper = 16 + 4 * s;
        return new UnderlandsLayout(s, minY, SEA_LEVEL, floor, floor + height, upper, 14, 4);
    }

    public int underlandsHeight() {
        return topY - floorY;
    }

    /** Depth range (below the surface) of the mid tier, used to grow tunnels with depth. */
    public int midSpan() {
        return Math.max(32, seaLevel - topY);
    }

    private static volatile UnderlandsLayout current = of(2, minYForScale(2));

    public static UnderlandsLayout current() {
        return current;
    }

    public static void setCurrent(UnderlandsLayout layout) {
        current = layout;
    }
}
