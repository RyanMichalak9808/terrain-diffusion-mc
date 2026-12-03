package com.github.xandergos.terraindiffusionmc.underlands;

import com.github.xandergos.terraindiffusionmc.twinscroll.OnnxBuilder;

import static com.github.xandergos.terraindiffusionmc.twinscroll.OnnxBuilder.attrInt;
import static com.github.xandergos.terraindiffusionmc.twinscroll.OnnxBuilder.attrInts;

/**
 * The {@code turbine_v3.onnx} graph: per-block terrain substance for a batch of chunk columns,
 * written for {@link TurbineV3Kernel}'s Java twin op for op (FP32 math, uint8/int16 outputs).
 *
 * <p>Inputs (B fixed per session, C = 2S+1 cell corners and H = 16S block rows dynamic):</p>
 * <ul>
 *   <li>{@code corners} float (B, C, 5, 5): the cave channel at the 4x8x4 cell corners [y][z][x],
 *   from the Turbine v3 cave field plus the surface entrances;</li>
 *   <li>{@code surface} float (B, 16, 16): terrain surface Y per column [z][x];</li>
 *   <li>{@code block_y} float (1, H, 1, 1): the absolute Y of each block row;</li>
 *   <li>{@code sea}, {@code lava} float (1): sea level and lava level.</li>
 * </ul>
 * <p>Outputs: {@code block_ids} uint8 (B, S, 4096) in Minecraft's section order
 * ((y &lt;&lt; 4 | z) &lt;&lt; 4 | x) with 0 air, 1 stone, 2 water, 3 lava; {@code section_uniform} int16 (B, S),
 * the id when the whole section is one block, else -1; {@code section_non_empty} int16 (B, S);
 * {@code heightmaps} int16 (B, 2, 256): WORLD_SURFACE_WG then OCEAN_FLOOR_WG as top Y + 1, or
 * {@value TurbineV3Kernel#NO_HEIGHT} when the column has no such block.</p>
 *
 * <p>Ops used: Gather, Add, Sub, Mul, Neg, Min, Max, Slice, Unsqueeze, Reshape, Greater, Less, And,
 * Not, Equal, Where, Cast, Concat, ReduceMax, ReduceMin, ReduceSum. All run on the ONNX Runtime 1.18 CUDA
 * execution provider. There is no Div and no MatMul, so every value is the same IEEE single
 * precision result as the Java twin.</p>
 */
public final class TurbineV3Graph {
    public static final String MODEL_NAME = "turbine_v3";
    public static final String MODEL_FILE = MODEL_NAME + ".onnx";

    public static final String IN_CORNERS = "corners", IN_SURFACE = "surface", IN_BLOCK_Y = "block_y", IN_SEA = "sea", IN_LAVA = "lava";
    public static final String OUT_IDS = "block_ids", OUT_UNIFORM = "section_uniform", OUT_NON_EMPTY = "section_non_empty", OUT_HEIGHTMAPS = "heightmaps";

    private TurbineV3Graph() {
    }

    public static byte[] build(int batch) {
        OnnxBuilder g = new OnnxBuilder();
        g.input(IN_CORNERS, OnnxBuilder.FLOAT, batch, "C", 5, 5);
        g.input(IN_SURFACE, OnnxBuilder.FLOAT, batch, 16, 16);
        g.input(IN_BLOCK_Y, OnnxBuilder.FLOAT, 1, "H", 1, 1);
        g.input(IN_SEA, OnnxBuilder.FLOAT, 1);
        g.input(IN_LAVA, OnnxBuilder.FLOAT, 1);

        long[] i0 = new long[16], i1 = new long[16];
        float[] frac = new float[16];
        for (int i = 0; i < 16; i++) {
            i0[i] = i >> 2;
            i1[i] = (i >> 2) + 1;
            frac[i] = (i & 3) * 0.25f;
        }
        String idx0 = g.constI64(i0, 16), idx1 = g.constI64(i1, 16);
        String az = g.constF(frac, 1, 1, 16, 1), ax = g.constF(frac, 1, 1, 1, 16);

        // Z, then X: v = a + f * (b - a), the same order Java uses.
        String cz0 = g.op("Gather", new String[]{IN_CORNERS, idx0}, attrInt("axis", 2));
        String cz1 = g.op("Gather", new String[]{IN_CORNERS, idx1}, attrInt("axis", 2));
        String vz = g.op("Add", cz0, g.op("Mul", az, g.op("Sub", cz1, cz0)));
        String gx0 = g.op("Gather", new String[]{vz, idx0}, attrInt("axis", 3));
        String gx1 = g.op("Gather", new String[]{vz, idx1}, attrInt("axis", 3));
        String vx = g.op("Add", gx0, g.op("Mul", ax, g.op("Sub", gx1, gx0)));   // (B, C, 16, 16)

        // Y: 8 block rows per cell, value = lower + step * row with step = (upper - lower) * 0.125.
        String axis1 = g.constI64(new long[]{1}, 1);
        String lower = g.op("Slice", vx, g.constI64(new long[]{0}, 1), g.constI64(new long[]{-1}, 1), axis1);
        String upper = g.op("Slice", vx, g.constI64(new long[]{1}, 1), g.constI64(new long[]{Long.MAX_VALUE}, 1), axis1);
        String step = g.op("Mul", g.op("Sub", upper, lower), g.constF(0.125f));
        String axis2 = g.constI64(new long[]{2}, 1);
        String rows = g.constF(new float[]{0, 1, 2, 3, 4, 5, 6, 7}, 1, 1, 8, 1, 1);
        String v5 = g.op("Add", g.op("Unsqueeze", lower, axis2), g.op("Mul", g.op("Unsqueeze", step, axis2), rows));
        String cave = g.op("Reshape", v5, g.constI64(new long[]{batch, -1, 16, 16}, 4)); // (B, H, 16, 16)

        // Terrain density: clamp(((surface - y) - 0.5) * 1/16, -1, 1), as TerrainDiffusionDensityFunction.
        String surf = g.op("Unsqueeze", IN_SURFACE, axis1);                                  // (B, 1, 16, 16)
        String d = g.op("Sub", g.op("Sub", surf, IN_BLOCK_Y), g.constF(0.5f));
        String t = g.op("Max", g.op("Min", g.op("Mul", d, g.constF(0.0625f)), g.constF(1f)), g.constF(-1f));
        // final_density = t + (min(t, cave) + (-t)), exactly the vanilla sum with an empty beardifier.
        String f = g.op("Add", t, g.op("Add", g.op("Min", t, cave), g.op("Neg", t)));

        String solid = g.op("Greater", f, g.constF(0f));
        String lavaRow = g.op("Less", IN_BLOCK_Y, IN_LAVA);
        // Water: open water above the terrain surface and below sea level. Caves stay dry (oceans
        // have a solid roof over the underlands, and vanilla's aquifer lakes are not reproduced).
        String water = g.op("And", g.op("Less", IN_BLOCK_Y, IN_SEA), g.op("Not", g.op("Less", IN_BLOCK_Y, surf)));
        String ids = g.op("Where", solid, g.constI32(TurbineV3Kernel.STONE),
                g.op("Where", lavaRow, g.constI32(TurbineV3Kernel.LAVA),
                        g.op("Where", water, g.constI32(TurbineV3Kernel.WATER), g.constI32(TurbineV3Kernel.AIR))));   // int32 (B, H, 16, 16)

        // Heightmaps: highest non-air (WORLD_SURFACE_WG) and highest stone (OCEAN_FLOOR_WG), as Y + 1.
        String hy = g.op("Add", IN_BLOCK_Y, g.constF(1f));
        String none = g.constF(TurbineV3Kernel.NO_HEIGHT);
        String nonAir = g.op("Greater", ids, g.constI32(0));
        String ws = g.op("ReduceMax", new String[]{g.op("Where", nonAir, hy, none)}, attrInts("axes", 1), attrInt("keepdims", 1));
        String of = g.op("ReduceMax", new String[]{g.op("Where", solid, hy, none)}, attrInts("axes", 1), attrInt("keepdims", 1));
        String hm = g.op("Reshape", g.op("Concat", new String[]{ws, of}, attrInt("axis", 1)), g.constI64(new long[]{batch, 2, 256}, 3));
        g.opNamed("Cast", OUT_HEIGHTMAPS, new String[]{hm}, attrInt("to", OnnxBuilder.INT16));

        // Sections: (B, S, 4096) in YZX order, plus per-section uniform id and non-air count.
        String sec = g.op("Reshape", ids, g.constI64(new long[]{batch, -1, 4096}, 3));
        g.opNamed("Cast", OUT_IDS, new String[]{sec}, attrInt("to", OnnxBuilder.UINT8));
        String mn = g.op("ReduceMin", new String[]{sec}, attrInts("axes", 2), attrInt("keepdims", 0));
        String mx = g.op("ReduceMax", new String[]{sec}, attrInts("axes", 2), attrInt("keepdims", 0));
        String uni = g.op("Where", g.op("Equal", mn, mx), mn, g.constI32(-1));
        g.opNamed("Cast", OUT_UNIFORM, new String[]{uni}, attrInt("to", OnnxBuilder.INT16));
        String filled = g.op("Cast", new String[]{g.op("Greater", sec, g.constI32(0))}, attrInt("to", OnnxBuilder.INT32));
        String count = g.op("ReduceSum", new String[]{filled, g.constI64(new long[]{2}, 1)}, attrInt("keepdims", 0));
        g.opNamed("Cast", OUT_NON_EMPTY, new String[]{count}, attrInt("to", OnnxBuilder.INT16));

        g.output(OUT_IDS, OnnxBuilder.UINT8, batch, "S", 4096);
        g.output(OUT_UNIFORM, OnnxBuilder.INT16, batch, "S");
        g.output(OUT_NON_EMPTY, OnnxBuilder.INT16, batch, "S");
        g.output(OUT_HEIGHTMAPS, OnnxBuilder.INT16, batch, 2, 256);
        return g.build("ttd_" + MODEL_NAME);
    }
}
