package com.github.xandergos.terraindiffusionmc.twinscroll;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * A tiny ONNX model writer for the hand-built TwinScroll graphs (opset 17, no trained weights).
 * The protobuf encoding is written by hand so no ONNX or protobuf library is added to the mod.
 * Dimensions may be fixed numbers or named (dynamic) dimensions.
 */
public final class OnnxBuilder {
    public static final int FLOAT = 1, UINT8 = 2, INT16 = 5, INT32 = 6, INT64 = 7, BOOL = 9;
    private static final int IR_VERSION = 8;
    private static final int OPSET = 17;

    private final Proto graph = new Proto();
    private int counter;

    /** Declares a graph input. Each dim is an Integer/Long (fixed) or a String (dynamic). */
    public OnnxBuilder input(String name, int elemType, Object... dims) {
        graph.message(11, valueInfo(name, elemType, dims));
        return this;
    }

    public OnnxBuilder output(String name, int elemType, Object... dims) {
        graph.message(12, valueInfo(name, elemType, dims));
        return this;
    }

    /** Adds a node and returns its (single) output name. Attributes via {@link #attrInt}/{@link #attrInts}. */
    public String op(String opType, String[] inputs, Proto... attrs) {
        String out = "t" + (counter++);
        opNamed(opType, out, inputs, attrs);
        return out;
    }

    public void opNamed(String opType, String output, String[] inputs, Proto... attrs) {
        Proto p = new Proto();
        for (String in : inputs) p.string(1, in);
        p.string(2, output);
        p.string(3, output + "_op");
        p.string(4, opType);
        for (Proto a : attrs) p.message(5, a);
        graph.message(1, p);
    }

    public String op(String opType, String... inputs) {
        return op(opType, inputs, new Proto[0]);
    }

    public static Proto attrInt(String name, long value) {
        return new Proto().string(1, name).varint(3, value).varint(20, 2);
    }

    public static Proto attrInts(String name, long... values) {
        Proto p = new Proto().string(1, name);
        for (long v : values) p.varint(8, v);
        return p.varint(20, 7);
    }

    /** A float constant with the given shape (empty shape = scalar). */
    public String constF(float[] values, long... shape) {
        String name = "c" + (counter++);
        ByteBuffer b = ByteBuffer.allocate(values.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (float v : values) b.putFloat(v);
        graph.message(5, tensor(name, FLOAT, shape, b.array()));
        return name;
    }

    public String constF(float value) {
        return constF(new float[]{value});
    }

    public String constI64(long[] values, long... shape) {
        String name = "c" + (counter++);
        ByteBuffer b = ByteBuffer.allocate(values.length * 8).order(ByteOrder.LITTLE_ENDIAN);
        for (long v : values) b.putLong(v);
        graph.message(5, tensor(name, INT64, shape, b.array()));
        return name;
    }

    public String constU8(int value) {
        String name = "c" + (counter++);
        graph.message(5, tensor(name, UINT8, new long[0], new byte[]{(byte) value}));
        return name;
    }

    public String constI32(int value) {
        String name = "c" + (counter++);
        byte[] raw = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array();
        graph.message(5, tensor(name, INT32, new long[0], raw));
        return name;
    }

    public byte[] build(String graphName) {
        graph.string(2, graphName);
        Proto model = new Proto();
        model.varint(1, IR_VERSION);
        model.string(2, "turbocharged-terrain-diffusion");
        model.message(7, graph);
        model.message(8, new Proto().string(1, "").varint(2, OPSET));
        return model.bytes();
    }

    private static Proto tensor(String name, int type, long[] shape, byte[] raw) {
        Proto p = new Proto();
        for (long d : shape) p.varint(1, d);
        return p.varint(2, type).string(8, name).bytes(9, raw);
    }

    private static Proto valueInfo(String name, int elemType, Object[] dims) {
        Proto shape = new Proto();
        for (Object d : dims) {
            Proto dim = new Proto();
            if (d instanceof String s) dim.string(2, s);
            else dim.varint(1, ((Number) d).longValue());
            shape.message(1, dim);
        }
        Proto tensorType = new Proto().varint(1, elemType).message(2, shape);
        Proto type = new Proto().message(1, tensorType);
        return new Proto().string(1, name).message(2, type);
    }

    /** Minimal protobuf message writer. */
    public static final class Proto {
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
