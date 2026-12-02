package com.github.xandergos.terraindiffusionmc.underlands;

/**
 * Java twin of {@link TurbineV2Graph}: the per-block terrain substance of one chunk column, with
 * the same FP32 operations in the same order, so the GPU and CPU paths give identical blocks.
 *
 * <p>Inputs are the cave channel at the cell corners ({@code [cy][z][x]}, 5x5 per corner row), the
 * surface per column ({@code [z][x]}), the bottom block Y and the section count. Outputs go to a
 * reusable {@link Column}.</p>
 */
public final class TurbineV2Kernel {
    public static final int AIR = 0, STONE = 1, WATER = 2, LAVA = 3;
    /** Heightmap value of a column with no matching block. */
    public static final float NO_HEIGHT = -30000f;

    private TurbineV2Kernel() {
    }

    /** Output of one chunk column, reused per thread. */
    public static final class Column {
        public int sections;
        public byte[] ids = new byte[0];
        public short[] uniform = new short[0];
        public short[] nonEmpty = new short[0];
        /** [0..255] WORLD_SURFACE_WG, [256..511] OCEAN_FLOOR_WG, index z * 16 + x. */
        public final short[] heightmaps = new short[512];

        public void ensure(int sections) {
            this.sections = sections;
            if (uniform.length < sections) {
                ids = new byte[sections * 4096];
                uniform = new short[sections];
                nonEmpty = new short[sections];
            }
        }
    }

    // Scratch, per thread.
    private static final ThreadLocal<float[][]> SCRATCH = ThreadLocal.withInitial(() -> new float[2][0]);

    /**
     * @param corners cave values at corners, (2S+1) x 5 x 5, index (cy * 5 + z) * 5 + x
     * @param surface surface Y per column, index z * 16 + x
     */
    public static void run(float[] corners, int[] surface, int minY, int sections, float sea, float lava, Column out) {
        out.ensure(sections);
        int cornerRows = 2 * sections + 1;
        float[][] scratch = SCRATCH.get();
        if (scratch[0].length < cornerRows * 16 * 5) {
            scratch[0] = new float[cornerRows * 16 * 5];
            scratch[1] = new float[cornerRows * 256];
        }
        float[] vz = scratch[0];   // [cy][z(16)][x(5)]
        float[] vx = scratch[1];   // [cy][z(16)][x(16)]
        for (int cy = 0; cy < cornerRows; cy++) {
            for (int z = 0; z < 16; z++) {
                int z0 = z >> 2;
                float az = (z & 3) * 0.25f;
                for (int xc = 0; xc < 5; xc++) {
                    float c0 = corners[(cy * 5 + z0) * 5 + xc];
                    float c1 = corners[(cy * 5 + z0 + 1) * 5 + xc];
                    vz[(cy * 16 + z) * 5 + xc] = c0 + az * (c1 - c0);
                }
            }
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    int x0 = x >> 2;
                    float ax = (x & 3) * 0.25f;
                    float g0 = vz[(cy * 16 + z) * 5 + x0];
                    float g1 = vz[(cy * 16 + z) * 5 + x0 + 1];
                    vx[(cy * 16 + z) * 16 + x] = g0 + ax * (g1 - g0);
                }
            }
        }

        byte[] ids = out.ids;
        short[] hm = out.heightmaps;
        java.util.Arrays.fill(hm, (short) NO_HEIGHT);
        int rows = sections * 16;
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int col = z * 16 + x;
                float s = surface[col];
                int column = (z << 4) | x;
                float ws = NO_HEIGHT, of = NO_HEIGHT;
                for (int r = 0; r < rows; r++) {
                    int cell = r >> 3;
                    float lower = vx[cell * 256 + col];
                    float upper = vx[(cell + 1) * 256 + col];
                    float step = (upper - lower) * 0.125f;
                    float cave = lower + step * (float) (r & 7);
                    float by = (float) (minY + r);
                    float t = ((s - by) - 0.5f) * 0.0625f;
                    t = Math.max(Math.min(t, 1f), -1f);
                    float f = t + (Math.min(t, cave) + (-t));
                    int id;
                    if (f > 0f) id = STONE;
                    else if (by < lava) id = LAVA;
                    else if (by < sea && !(by < s)) id = WATER;
                    else id = AIR;
                    ids[((r >> 4) << 12) | ((r & 15) << 8) | column] = (byte) id;
                    if (id != AIR) ws = by + 1f;
                    if (id == STONE) of = by + 1f;
                }
                hm[col] = (short) ws;
                hm[256 + col] = (short) of;
            }
        }
        for (int sct = 0; sct < sections; sct++) {
            int base = sct << 12;
            int first = ids[base], count = 0;
            boolean uniform = true;
            for (int i = 0; i < 4096; i++) {
                int v = ids[base + i];
                if (v != first) uniform = false;
                if (v != AIR) count++;
            }
            out.uniform[sct] = (short) (uniform ? first : -1);
            out.nonEmpty[sct] = (short) count;
        }
    }
}
