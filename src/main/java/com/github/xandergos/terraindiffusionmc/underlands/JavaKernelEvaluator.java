package com.github.xandergos.terraindiffusionmc.underlands;

import com.github.xandergos.terraindiffusionmc.underlands.KernelProgram.Node;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Runs a {@link KernelProgram} in plain Java, one whole-array operation at a time.
 *
 * <p>This is the CPU fallback of the underlands field. Every op is evaluated with Java's IEEE-754
 * single precision arithmetic (Java never contracts {@code a*b+c} into a fused multiply-add on its
 * own), in the same order the ONNX graph uses, so the result matches ONNX Runtime bit for bit.</p>
 *
 * <p>An evaluator instance keeps a pool of scratch arrays and is not thread safe; use one per thread.</p>
 */
public final class JavaKernelEvaluator {
    private final KernelProgram program;
    private final List<Node> nodes;
    private final int[] lastUse;
    /**
     * Scratch arrays by kind and power-of-two capacity. Before 3.8.2 the pool was keyed by the exact
     * length and never trimmed, so every distinct point count a worker thread ever saw kept its own
     * set of arrays for the life of the thread (about 550 MB of float[]/long[] after a 256-chunk
     * pregen). Rounding up bounds the number of keys, and {@link #MAX_POOLED_BYTES} bounds the total;
     * past it, released arrays are simply left to the young-generation GC.
     */
    private final Map<Long, ArrayDeque<Object>> pool = new HashMap<>();
    private long pooledBytes;
    static final long MAX_POOLED_BYTES = 8L << 20;
    private static final int MIN_CAPACITY = 64;

    public JavaKernelEvaluator(KernelProgram program) {
        this.program = program;
        this.nodes = program.nodes();
        this.lastUse = new int[nodes.size()];
        for (Node n : nodes) {
            for (int a : n.args) lastUse[a] = Math.max(lastUse[a], n.id);
        }
        for (int out : program.outputIds()) lastUse[out] = Integer.MAX_VALUE;
    }

    /**
     * Evaluates the program for {@code n} points.
     *
     * @param pointInputs per-point inputs by name, each at least {@code n} long
     * @param tables      table inputs by name (float[] or long[])
     * @param outputs     destination arrays by output name, each at least {@code n} long
     */
    public void run(int n, Map<String, float[]> pointInputs, Map<String, Object> tables, Map<String, float[]> outputs) {
        Object[] slot = new Object[nodes.size()];
        float[] scalarF = new float[nodes.size()];
        long[] scalarI = new long[nodes.size()];
        try {
            for (Node node : nodes) {
                evaluate(node, n, slot, scalarF, scalarI, pointInputs, tables);
                for (int a : node.args) {
                    if (lastUse[a] == node.id) release(nodes.get(a), slot, a);
                }
            }
            List<Integer> outIds = program.outputIds();
            List<String> outNames = program.outputNames();
            for (int i = 0; i < outIds.size(); i++) {
                float[] src = (float[]) slot[outIds.get(i)];
                System.arraycopy(src, 0, outputs.get(outNames.get(i)), 0, n);
            }
        } finally {
            for (int i = 0; i < slot.length; i++) {
                if (slot[i] != null) release(nodes.get(i), slot, i);
            }
        }
    }

    private void release(Node node, Object[] slot, int id) {
        Object arr = slot[id];
        slot[id] = null;
        if (arr == null || node.op == KernelProgram.Op.INPUT || node.op == KernelProgram.Op.TABLE) return;
        long bytes = bytes(arr);
        if (pooledBytes + bytes > MAX_POOLED_BYTES) return;
        int cap = arr instanceof float[] f ? f.length : arr instanceof long[] l ? l.length : ((boolean[]) arr).length;
        if (cap != capacity(cap)) return; // not one of ours (never pooled before 3.8.2 either: inputs/tables are skipped above)
        pool.computeIfAbsent(key(arr, cap), k -> new ArrayDeque<>()).push(arr);
        pooledBytes += bytes;
    }

    private static long bytes(Object arr) {
        if (arr instanceof float[] f) return 16L + 4L * f.length;
        if (arr instanceof long[] l) return 16L + 8L * l.length;
        return 16L + ((boolean[]) arr).length;
    }

    /** Power-of-two capacity for a requested length, at least {@link #MIN_CAPACITY}. */
    static int capacity(int len) {
        return len <= MIN_CAPACITY ? MIN_CAPACITY : Integer.highestOneBit(len - 1) << 1;
    }

    private static long key(Object arr, int cap) {
        int kind = arr instanceof float[] ? 0 : arr instanceof long[] ? 1 : 2;
        return ((long) cap << 2) | kind;
    }

    private Object take(int cap, int kind) {
        ArrayDeque<Object> q = pool.get(((long) cap << 2) | kind);
        if (q == null || q.isEmpty()) return null;
        Object a = q.pop();
        pooledBytes -= bytes(a);
        return a;
    }

    /** Bytes currently held in the pool (tests). */
    long pooledBytes() {
        return pooledBytes;
    }

    private float[] floats(int len) {
        int cap = capacity(len);
        Object a = take(cap, 0);
        return a != null ? (float[]) a : new float[cap];
    }

    private long[] longs(int len) {
        int cap = capacity(len);
        Object a = take(cap, 1);
        return a != null ? (long[]) a : new long[cap];
    }

    private boolean[] bools(int len) {
        int cap = capacity(len);
        Object a = take(cap, 2);
        return a != null ? (boolean[]) a : new boolean[cap];
    }

    private void evaluate(Node node, int n, Object[] slot, float[] sf, long[] si,
                          Map<String, float[]> pointInputs, Map<String, Object> tables) {
        int len = node.lanes * n;
        switch (node.op) {
            case INPUT -> slot[node.id] = pointInputs.get(node.name);
            case TABLE -> slot[node.id] = tables.get(node.name);
            case CONST -> {
                sf[node.id] = node.constF;
                si[node.id] = node.constI;
            }
            case ADD, SUB, MUL, MIN, MAX -> binary(node, len, slot, sf, si);
            case ABS, FLOOR -> {
                Node a = nodes.get(node.args[0]);
                if (a.isScalar()) {
                    float v = sf[a.id];
                    sf[node.id] = node.op == KernelProgram.Op.ABS ? Math.abs(v) : (float) Math.floor(v);
                } else {
                    float[] x = (float[]) slot[a.id];
                    float[] out = floats(len);
                    if (node.op == KernelProgram.Op.ABS) {
                        for (int i = 0; i < len; i++) out[i] = Math.abs(x[i]);
                    } else {
                        for (int i = 0; i < len; i++) out[i] = (float) Math.floor(x[i]);
                    }
                    slot[node.id] = out;
                }
            }
            case LESS -> {
                Node a = nodes.get(node.args[0]), b = nodes.get(node.args[1]);
                boolean[] out = bools(len);
                for (int i = 0; i < len; i++) out[i] = fget(a, slot, sf, i) < fget(b, slot, sf, i);
                slot[node.id] = out;
            }
            case WHERE -> {
                Node c = nodes.get(node.args[0]), a = nodes.get(node.args[1]), b = nodes.get(node.args[2]);
                boolean[] cond = (boolean[]) slot[c.id];
                if (node.type == KernelProgram.Type.F32) {
                    float[] out = floats(len);
                    for (int i = 0; i < len; i++) out[i] = cond[i] ? fget(a, slot, sf, i) : fget(b, slot, sf, i);
                    slot[node.id] = out;
                } else {
                    long[] out = longs(len);
                    for (int i = 0; i < len; i++) out[i] = cond[i] ? iget(a, slot, si, i) : iget(b, slot, si, i);
                    slot[node.id] = out;
                }
            }
            case CAST_I64 -> {
                Node a = nodes.get(node.args[0]);
                if (a.isScalar()) {
                    si[node.id] = (long) sf[a.id];
                } else {
                    float[] x = (float[]) slot[a.id];
                    long[] out = longs(len);
                    for (int i = 0; i < len; i++) out[i] = (long) x[i];
                    slot[node.id] = out;
                }
            }
            case GATHER -> {
                Node t = nodes.get(node.args[0]), idx = nodes.get(node.args[1]);
                Object table = slot[t.id];
                if (idx.isScalar()) {
                    int k = (int) si[idx.id];
                    if (table instanceof float[] ft) sf[node.id] = ft[k];
                    else si[node.id] = ((long[]) table)[k];
                } else {
                    long[] ix = (long[]) slot[idx.id];
                    if (table instanceof float[] ft) {
                        float[] out = floats(len);
                        for (int i = 0; i < len; i++) out[i] = ft[(int) ix[i]];
                        slot[node.id] = out;
                    } else {
                        long[] lt = (long[]) table;
                        long[] out = longs(len);
                        for (int i = 0; i < len; i++) out[i] = lt[(int) ix[i]];
                        slot[node.id] = out;
                    }
                }
            }
            case CONCAT -> {
                if (node.type == KernelProgram.Type.F32) {
                    float[] out = floats(len);
                    for (int p = 0; p < node.args.length; p++) System.arraycopy((float[]) slot[node.args[p]], 0, out, p * n, n);
                    slot[node.id] = out;
                } else {
                    long[] out = longs(len);
                    for (int p = 0; p < node.args.length; p++) System.arraycopy((long[]) slot[node.args[p]], 0, out, p * n, n);
                    slot[node.id] = out;
                }
            }
            case SLICE -> {
                Object src = slot[node.args[0]];
                if (src instanceof float[] f) {
                    float[] out = floats(n);
                    System.arraycopy(f, node.sliceLane * n, out, 0, n);
                    slot[node.id] = out;
                } else {
                    long[] out = longs(n);
                    System.arraycopy((long[]) src, node.sliceLane * n, out, 0, n);
                    slot[node.id] = out;
                }
            }
        }
    }

    private static float fget(Node v, Object[] slot, float[] sf, int i) {
        return v.isScalar() ? sf[v.id] : ((float[]) slot[v.id])[i];
    }

    private static long iget(Node v, Object[] slot, long[] si, int i) {
        return v.isScalar() ? si[v.id] : ((long[]) slot[v.id])[i];
    }

    private void binary(Node node, int len, Object[] slot, float[] sf, long[] si) {
        Node a = nodes.get(node.args[0]), b = nodes.get(node.args[1]);
        KernelProgram.Op op = node.op;
        if (node.type == KernelProgram.Type.F32) {
            if (a.isScalar() && b.isScalar()) {
                sf[node.id] = applyF(op, sf[a.id], sf[b.id]);
                return;
            }
            float[] out = floats(len);
            if (!a.isScalar() && !b.isScalar()) {
                float[] x = (float[]) slot[a.id], y = (float[]) slot[b.id];
                switch (op) {
                    case ADD -> { for (int i = 0; i < len; i++) out[i] = x[i] + y[i]; }
                    case SUB -> { for (int i = 0; i < len; i++) out[i] = x[i] - y[i]; }
                    case MUL -> { for (int i = 0; i < len; i++) out[i] = x[i] * y[i]; }
                    case MIN -> { for (int i = 0; i < len; i++) out[i] = Math.min(x[i], y[i]); }
                    default -> { for (int i = 0; i < len; i++) out[i] = Math.max(x[i], y[i]); }
                }
            } else if (b.isScalar()) {
                float[] x = (float[]) slot[a.id];
                float y = sf[b.id];
                switch (op) {
                    case ADD -> { for (int i = 0; i < len; i++) out[i] = x[i] + y; }
                    case SUB -> { for (int i = 0; i < len; i++) out[i] = x[i] - y; }
                    case MUL -> { for (int i = 0; i < len; i++) out[i] = x[i] * y; }
                    case MIN -> { for (int i = 0; i < len; i++) out[i] = Math.min(x[i], y); }
                    default -> { for (int i = 0; i < len; i++) out[i] = Math.max(x[i], y); }
                }
            } else {
                float x = sf[a.id];
                float[] y = (float[]) slot[b.id];
                switch (op) {
                    case ADD -> { for (int i = 0; i < len; i++) out[i] = x + y[i]; }
                    case SUB -> { for (int i = 0; i < len; i++) out[i] = x - y[i]; }
                    case MUL -> { for (int i = 0; i < len; i++) out[i] = x * y[i]; }
                    case MIN -> { for (int i = 0; i < len; i++) out[i] = Math.min(x, y[i]); }
                    default -> { for (int i = 0; i < len; i++) out[i] = Math.max(x, y[i]); }
                }
            }
            slot[node.id] = out;
        } else {
            if (a.isScalar() && b.isScalar()) {
                si[node.id] = applyI(op, si[a.id], si[b.id]);
                return;
            }
            long[] out = longs(len);
            for (int i = 0; i < len; i++) out[i] = applyI(op, iget(a, slot, si, i), iget(b, slot, si, i));
            slot[node.id] = out;
        }
    }

    private static float applyF(KernelProgram.Op op, float x, float y) {
        return switch (op) {
            case ADD -> x + y;
            case SUB -> x - y;
            case MUL -> x * y;
            case MIN -> Math.min(x, y);
            default -> Math.max(x, y);
        };
    }

    private static long applyI(KernelProgram.Op op, long x, long y) {
        return switch (op) {
            case ADD -> x + y;
            case SUB -> x - y;
            case MUL -> x * y;
            default -> throw new IllegalStateException(op + " on int64");
        };
    }
}
