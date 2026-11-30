package com.github.xandergos.terraindiffusionmc.underlands;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * A tiny straight-line program of element-wise FP32 / int64 operations.
 *
 * <p>The underlands field is written once against this builder. The same op list is then either
 * evaluated in Java ({@link JavaKernelEvaluator}, the CPU fallback) or written out as an ONNX graph
 * ({@link OnnxGraphWriter}) that ONNX Runtime runs on the CUDA execution provider. Because both
 * back ends execute exactly the same IEEE-754 single precision operations in exactly the same
 * order (no reductions, no fused multiply-add, no transcendental functions, no division), they
 * produce bit-identical results. There are no trained weights: every constant is a plain number in
 * the program and every seed-dependent value (permutation table, gradients, octave offsets) is a
 * runtime input.</p>
 *
 * <p>Values are 1-D. A value is either a scalar (broadcast) or a vector whose length is a whole
 * multiple of the batch size N ({@code lanes} = how many N-blocks it spans), or a fixed-length
 * table input.</p>
 */
public final class KernelProgram {

    public enum Type { F32, I64, BOOL }

    public enum Op {
        INPUT, TABLE, CONST,
        ADD, SUB, MUL, MIN, MAX, ABS, FLOOR,
        LESS, WHERE,
        CAST_I64, GATHER,
        CONCAT, SLICE
    }

    /** One SSA value. {@code lanes == 0} means scalar; {@code tableLength > 0} means a fixed table. */
    public static final class Node {
        public final int id;
        public final Op op;
        public final Type type;
        public final int lanes;
        public final int tableLength;
        public final int[] args;
        public final float constF;
        public final long constI;
        public final String name;
        /** SLICE: first lane taken from the argument. */
        public final int sliceLane;

        Node(int id, Op op, Type type, int lanes, int tableLength, int[] args, float constF, long constI, String name, int sliceLane) {
            this.id = id;
            this.op = op;
            this.type = type;
            this.lanes = lanes;
            this.tableLength = tableLength;
            this.args = args;
            this.constF = constF;
            this.constI = constI;
            this.name = name;
            this.sliceLane = sliceLane;
        }

        public boolean isScalar() {
            return lanes == 0 && tableLength == 0;
        }
    }

    /** Handle returned by the builder. */
    public record V(int id) {
    }

    private final List<Node> nodes = new ArrayList<>();
    private final List<Integer> inputs = new ArrayList<>();
    private final List<Integer> outputs = new ArrayList<>();
    private final List<String> outputNames = new ArrayList<>();

    public List<Node> nodes() {
        return Collections.unmodifiableList(nodes);
    }

    public Node node(V v) {
        return nodes.get(v.id());
    }

    public Node node(int id) {
        return nodes.get(id);
    }

    public List<Integer> inputIds() {
        return Collections.unmodifiableList(inputs);
    }

    public List<Integer> outputIds() {
        return Collections.unmodifiableList(outputs);
    }

    public List<String> outputNames() {
        return Collections.unmodifiableList(outputNames);
    }

    private V add(Op op, Type type, int lanes, int tableLength, int[] args, float cf, long ci, String name, int sliceLane) {
        Node n = new Node(nodes.size(), op, type, lanes, tableLength, args, cf, ci, name, sliceLane);
        nodes.add(n);
        return new V(n.id);
    }

    // ---- inputs and constants ------------------------------------------------------------

    /** A per-point float input of one lane (length N). */
    public V input(String name) {
        V v = add(Op.INPUT, Type.F32, 1, 0, new int[0], 0, 0, name, 0);
        inputs.add(v.id());
        return v;
    }

    /** A fixed-length lookup table input. */
    public V table(String name, Type type, int length) {
        V v = add(Op.TABLE, type, 0, length, new int[0], 0, 0, name, 0);
        inputs.add(v.id());
        return v;
    }

    public V c(float value) {
        return add(Op.CONST, Type.F32, 0, 0, new int[0], value, 0, null, 0);
    }

    public V ci(long value) {
        return add(Op.CONST, Type.I64, 0, 0, new int[0], 0, value, null, 0);
    }

    public void output(String name, V v) {
        Node n = node(v);
        if (n.lanes != 1 || n.type != Type.F32) throw new IllegalArgumentException("outputs must be single-lane float vectors");
        outputs.add(v.id());
        outputNames.add(name);
    }

    // ---- element-wise ops ----------------------------------------------------------------

    private int lanesOf(V a, V b) {
        Node na = node(a), nb = node(b);
        if (na.tableLength > 0 || nb.tableLength > 0) throw new IllegalArgumentException("tables are only valid in gather");
        if (na.lanes != 0 && nb.lanes != 0 && na.lanes != nb.lanes) {
            throw new IllegalArgumentException("lane mismatch " + na.lanes + " vs " + nb.lanes);
        }
        return Math.max(na.lanes, nb.lanes);
    }

    private V binary(Op op, V a, V b) {
        Node na = node(a), nb = node(b);
        if (na.type != nb.type) throw new IllegalArgumentException(op + " type mismatch");
        if ((op == Op.MIN || op == Op.MAX || op == Op.ABS) && na.type != Type.F32) throw new IllegalArgumentException(op + " is float only");
        return add(op, na.type, lanesOf(a, b), 0, new int[]{a.id(), b.id()}, 0, 0, null, 0);
    }

    public V add(V a, V b) { return binary(Op.ADD, a, b); }
    public V sub(V a, V b) { return binary(Op.SUB, a, b); }
    public V mul(V a, V b) { return binary(Op.MUL, a, b); }
    public V min(V a, V b) { return binary(Op.MIN, a, b); }
    public V max(V a, V b) { return binary(Op.MAX, a, b); }

    public V add(V a, float b) { return add(a, c(b)); }
    public V sub(V a, float b) { return sub(a, c(b)); }
    public V sub(float a, V b) { return sub(c(a), b); }
    public V mul(V a, float b) { return mul(a, c(b)); }
    public V min(V a, float b) { return min(a, c(b)); }
    public V max(V a, float b) { return max(a, c(b)); }

    public V abs(V a) {
        Node na = node(a);
        return add(Op.ABS, Type.F32, na.lanes, 0, new int[]{a.id()}, 0, 0, null, 0);
    }

    public V floor(V a) {
        Node na = node(a);
        return add(Op.FLOOR, Type.F32, na.lanes, 0, new int[]{a.id()}, 0, 0, null, 0);
    }

    public V less(V a, V b) {
        Node na = node(a);
        if (na.type != Type.F32 || node(b).type != Type.F32) throw new IllegalArgumentException("less is float only");
        return add(Op.LESS, Type.BOOL, lanesOf(a, b), 0, new int[]{a.id(), b.id()}, 0, 0, null, 0);
    }

    public V where(V cond, V a, V b) {
        int lanes = Math.max(node(cond).lanes, lanesOf(a, b));
        if (node(a).type != node(b).type) throw new IllegalArgumentException("where type mismatch");
        return add(Op.WHERE, node(a).type, lanes, 0, new int[]{cond.id(), a.id(), b.id()}, 0, 0, null, 0);
    }

    /** Float to int64, truncating toward zero. Only ever applied to values that are already whole. */
    public V castI64(V a) {
        Node na = node(a);
        return add(Op.CAST_I64, Type.I64, na.lanes, 0, new int[]{a.id()}, 0, 0, null, 0);
    }

    public V gather(V table, V index) {
        Node nt = node(table);
        if (nt.tableLength == 0) throw new IllegalArgumentException("gather needs a table");
        if (node(index).type != Type.I64) throw new IllegalArgumentException("gather index must be int64");
        return add(Op.GATHER, nt.type, node(index).lanes, 0, new int[]{table.id(), index.id()}, 0, 0, null, 0);
    }

    /** Joins vectors end to end; every part must be a single-lane vector. */
    public V concat(List<V> parts) {
        int[] ids = new int[parts.size()];
        Type type = null;
        for (int i = 0; i < ids.length; i++) {
            Node n = node(parts.get(i));
            if (n.lanes != 1) throw new IllegalArgumentException("concat parts must be single-lane vectors");
            if (type != null && type != n.type) throw new IllegalArgumentException("concat type mismatch");
            type = n.type;
            ids[i] = n.id;
        }
        return add(Op.CONCAT, type, ids.length, 0, ids, 0, 0, null, 0);
    }

    /** Takes lane {@code lane} (one N-block) out of a multi-lane vector. */
    public V slice(V v, int lane) {
        Node n = node(v);
        if (lane < 0 || lane >= n.lanes) throw new IllegalArgumentException("bad lane");
        return add(Op.SLICE, n.type, 1, 0, new int[]{v.id()}, 0, 0, null, lane);
    }

    // ---- helpers built from the primitives ------------------------------------------------

    public V clamp(V v, float lo, float hi) {
        return min(max(v, lo), hi);
    }

    public V clamp01(V v) {
        return clamp(v, 0f, 1f);
    }

    /** a + t * (b - a), always in that order. */
    public V lerp(V t, V a, V b) {
        return add(a, mul(t, sub(b, a)));
    }

    /** Rounds onto a grid of 1/{@code steps} (floor(v*steps + 0.5) / steps); steps must be a power of two. */
    public V snap(V v, float steps) {
        return mul(floor(add(mul(v, steps), 0.5f)), 1f / steps);
    }
}
