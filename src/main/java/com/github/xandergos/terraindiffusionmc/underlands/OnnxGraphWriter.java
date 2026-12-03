package com.github.xandergos.terraindiffusionmc.underlands;

import com.github.xandergos.terraindiffusionmc.underlands.KernelProgram.Node;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Writes a {@link KernelProgram} as an ONNX model (opset 17) with a dynamic point count N, so a
 * batch only computes the points it actually holds (the runner rounds N up to a power of two).
 *
 * <p>The graph has no trained weights. Its only initializers are scalar constants of the math
 * (0.5, 6, 15, ...) and the int64 bounds Slice needs. It uses only Add, Sub, Mul, Min, Max, Abs,
 * Floor, Less, Where, Cast, Gather, Concat, Slice and Identity, all of which the ONNX Runtime 1.18
 * CUDA execution provider implements, so the whole graph stays on the GPU.</p>
 *
 * <p>The protobuf encoding is written by hand (a few dozen lines) so that no ONNX or protobuf
 * library has to be added to the mod.</p>
 */
public final class OnnxGraphWriter {
    private static final int IR_VERSION = 8;
    private static final int OPSET = 17;

    // TensorProto.DataType
    private static final int FLOAT = 1;
    private static final int BOOL = 9;
    private static final int INT64 = 7;

    private OnnxGraphWriter() {
    }

    public static byte[] write(KernelProgram program, int batch) {
        Proto graph = new Proto();
        List<Node> nodes = program.nodes();
        // N at run time: Shape of the first input. Slice bounds of the concatenated lanes are N * lane.
        String firstInput = null;
        for (Node n : nodes) {
            if (n.op == KernelProgram.Op.INPUT) {
                firstInput = n.name;
                break;
            }
        }
        String dynN = "ttd_n";
        graph.message(1, node("Shape", dynN, new String[]{firstInput}));
        for (Node n : nodes) {
            String out = name(n);
            switch (n.op) {
                case INPUT -> graph.message(11, valueInfo(n.name, FLOAT, -1));
                case TABLE -> graph.message(11, valueInfo(n.name, elemType(n.type), n.tableLength));
                case CONST -> graph.message(5, n.type == KernelProgram.Type.F32 ? scalarF(out, n.constF) : scalarI(out, n.constI));
                case ADD -> graph.message(1, node("Add", out, args(nodes, n)));
                case SUB -> graph.message(1, node("Sub", out, args(nodes, n)));
                case MUL -> graph.message(1, node("Mul", out, args(nodes, n)));
                case MIN -> graph.message(1, node("Min", out, args(nodes, n)));
                case MAX -> graph.message(1, node("Max", out, args(nodes, n)));
                case ABS -> graph.message(1, node("Abs", out, args(nodes, n)));
                case FLOOR -> graph.message(1, node("Floor", out, args(nodes, n)));
                case LESS -> graph.message(1, node("Less", out, args(nodes, n)));
                case WHERE -> graph.message(1, node("Where", out, args(nodes, n)));
                case CAST_I64 -> graph.message(1, node("Cast", out, args(nodes, n)).message(5, intAttr("to", INT64)));
                case GATHER -> graph.message(1, node("Gather", out, args(nodes, n)).message(5, intAttr("axis", 0)));
                case CONCAT -> graph.message(1, node("Concat", out, args(nodes, n)).message(5, intAttr("axis", 0)));
                case SLICE -> {
                    String starts = out + "_s", ends = out + "_e", axes = out + "_a";
                    graph.message(5, vectorI(starts + "_k", n.sliceLane));
                    graph.message(5, vectorI(ends + "_k", n.sliceLane + 1L));
                    graph.message(1, node("Mul", starts, new String[]{dynN, starts + "_k"}));
                    graph.message(1, node("Mul", ends, new String[]{dynN, ends + "_k"}));
                    graph.message(5, vectorI(axes, 0));
                    graph.message(1, node("Slice", out, new String[]{name(nodes.get(n.args[0])), starts, ends, axes}));
                }
            }
        }
        List<Integer> outIds = program.outputIds();
        List<String> outNames = program.outputNames();
        for (int i = 0; i < outIds.size(); i++) {
            graph.message(1, node("Identity", outNames.get(i), new String[]{name(nodes.get(outIds.get(i)))}));
            graph.message(12, valueInfo(outNames.get(i), FLOAT, -1));
        }
        graph.string(2, Turbine.GRAPH_NAME);

        Proto model = new Proto();
        model.varint(1, IR_VERSION);
        model.string(2, "turbocharged-terrain-diffusion");
        model.message(7, graph);
        model.message(8, new Proto().string(1, "").varint(2, OPSET));
        return model.bytes();
    }

    private static String name(Node n) {
        return (n.op == KernelProgram.Op.INPUT || n.op == KernelProgram.Op.TABLE) ? n.name : "v" + n.id;
    }

    private static String[] args(List<Node> nodes, Node n) {
        String[] a = new String[n.args.length];
        for (int i = 0; i < a.length; i++) a[i] = name(nodes.get(n.args[i]));
        return a;
    }

    private static int elemType(KernelProgram.Type t) {
        return switch (t) {
            case F32 -> FLOAT;
            case I64 -> INT64;
            case BOOL -> BOOL;
        };
    }

    private static Proto node(String opType, String output, String[] inputs) {
        Proto p = new Proto();
        for (String in : inputs) p.string(1, in);
        p.string(2, output);
        p.string(3, output + "_op");
        p.string(4, opType);
        return p;
    }

    private static Proto intAttr(String name, long value) {
        return new Proto().string(1, name).varint(3, value).varint(20, 2);
    }

    private static Proto scalarF(String name, float value) {
        byte[] raw = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(value).array();
        return new Proto().varint(2, FLOAT).string(8, name).bytes(9, raw);
    }

    private static Proto scalarI(String name, long value) {
        byte[] raw = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).array();
        return new Proto().varint(2, INT64).string(8, name).bytes(9, raw);
    }

    private static Proto vectorI(String name, long value) {
        byte[] raw = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).array();
        return new Proto().varint(1, 1).varint(2, INT64).string(8, name).bytes(9, raw);
    }

    private static Proto valueInfo(String name, int elemType, long length) {
        // length < 0: the dynamic point count "N".
        Proto dim = length < 0 ? new Proto().string(2, "N") : new Proto().varint(1, length);
        Proto shape = new Proto().message(1, dim);
        Proto tensorType = new Proto().varint(1, elemType).message(2, shape);
        Proto type = new Proto().message(1, tensorType);
        return new Proto().string(1, name).message(2, type);
    }

    /** Minimal protobuf message writer. */
    private static final class Proto {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        Proto varint(int field, long value) {
            tag(field, 0);
            raw(value);
            return this;
        }

        Proto string(int field, String s) {
            return bytes(field, s.getBytes(StandardCharsets.UTF_8));
        }

        Proto bytes(int field, byte[] b) {
            tag(field, 2);
            raw(b.length);
            out.writeBytes(b);
            return this;
        }

        Proto message(int field, Proto m) {
            return bytes(field, m.bytes());
        }

        byte[] bytes() {
            return out.toByteArray();
        }

        private void tag(int field, int wire) {
            raw(((long) field << 3) | wire);
        }

        private void raw(long v) {
            while ((v & ~0x7FL) != 0) {
                out.write((int) ((v & 0x7F) | 0x80));
                v >>>= 7;
            }
            out.write((int) v);
        }
    }
}
