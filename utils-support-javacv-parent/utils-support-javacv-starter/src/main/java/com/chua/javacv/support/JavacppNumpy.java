package com.chua.javacv.support;

import com.chua.common.support.image.MatType;
import com.chua.common.support.math.Numpy;
import org.bytedeco.javacpp.BytePointer;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 基于 JavaCPP {@link BytePointer} 的 Numpy 实现。
 *
 * <p>元素按 C 顺序（行优先）在 native 堆上连续存放；读 {@code toDoubleArray} 等按
 * {@link MatType#getByteSize()} 逐元素解析，写 {@code put(double[])} 反向编码。
 * 全部跨边界操作都产出副本，不暴露 native 指针。</p>
 *
 * <p>生命周期：{@link #close()} 通过 {@link BytePointer#deallocate()} 显式释放，
 * 幂等；{@link #clone()} 返回新实例，必须单独关闭。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
final class JavacppNumpy implements Numpy {

    private final MatType dtype;
    private final int[] shape;
    private final long size;
    private final BytePointer pointer;
    private final AtomicBoolean closed = new AtomicBoolean(false);

    JavacppNumpy(MatType dtype, int[] shape) {
        if (dtype == null) {
            throw new IllegalArgumentException("Numpy dtype 不能为 null");
        }
        if (shape == null || shape.length == 0 || shape.length > 4) {
            throw new IllegalArgumentException("Numpy shape 长度必须在 1..4，实际=" + (shape == null ? "null" : shape.length));
        }
        long total = 1L;
        int[] copy = new int[shape.length];
        for (int i = 0; i < shape.length; i++) {
            int dim = shape[i];
            if (dim <= 0) {
                throw new IllegalArgumentException("Numpy 维度必须为正数：shape[" + i + "]=" + dim);
            }
            copy[i] = dim;
            total *= dim;
        }
        this.dtype = dtype;
        this.shape = copy;
        this.size = total;
        this.pointer = new BytePointer(total * dtype.getByteSize());
        this.pointer.zero();
    }

    private JavacppNumpy(MatType dtype, int[] shape, BytePointer pointer, long size) {
        this.dtype = dtype;
        this.shape = shape;
        this.size = size;
        this.pointer = pointer;
    }

    @Override
    public int ndim() {
        return shape.length;
    }

    @Override
    public int shape(int axis) {
        if (axis < 0 || axis >= shape.length) {
            throw new IndexOutOfBoundsException("axis=" + axis + ", ndim=" + shape.length);
        }
        return shape[axis];
    }

    @Override
    public int[] shape() {
        return shape.clone();
    }

    @Override
    public MatType dtype() {
        return dtype;
    }

    @Override
    public double[] toDoubleArray() {
        ensureOpen();
        double[] out = new double[(int) size];
        for (int i = 0; i < out.length; i++) {
            out[i] = readElement(i);
        }
        return out;
    }

    @Override
    public float[] toFloatArray() {
        double[] values = toDoubleArray();
        float[] out = new float[values.length];
        for (int i = 0; i < out.length; i++) {
            out[i] = (float) values[i];
        }
        return out;
    }

    @Override
    public int[] toIntArray() {
        double[] values = toDoubleArray();
        int[] out = new int[values.length];
        for (int i = 0; i < out.length; i++) {
            out[i] = (int) Math.round(values[i]);
        }
        return out;
    }

    @Override
    public byte[] data() {
        ensureOpen();
        long total = size * dtype.getByteSize();
        if (total > Integer.MAX_VALUE) {
            throw new IllegalStateException("Numpy 超出单数组容量：bytes=" + total);
        }
        byte[] out = new byte[(int) total];
        pointer.get(out);
        return out;
    }

    @Override
    public void put(double[] values) {
        ensureOpen();
        if (values == null) {
            throw new IllegalArgumentException("values 不能为 null");
        }
        if (values.length != size) {
            throw new IllegalArgumentException("values 长度不匹配：期望 " + size + "，实际 " + values.length);
        }
        int byteSize = dtype.getByteSize();
        byte[] bytes = new byte[(int) (size * byteSize)];
        for (int i = 0; i < values.length; i++) {
            writeElement(bytes, (long) i * byteSize, values[i]);
        }
        pointer.put(bytes);
    }

    @Override
    public Numpy clone() {
        ensureOpen();
        BytePointer copy = new BytePointer(size * dtype.getByteSize());
        copy.put(data());
        return new JavacppNumpy(dtype, shape.clone(), copy, size);
    }

    @Override
    public boolean closed() {
        return closed.get();
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            pointer.deallocate();
        }
    }

    private void ensureOpen() {
        if (closed.get()) {
            throw new IllegalStateException("Numpy 已关闭");
        }
    }

    private double readElement(long i) {
        long off = i * dtype.getByteSize();
        switch (dtype) {
            case UINT8:
                return Byte.toUnsignedInt(pointer.get(off));
            case INT8:
                return pointer.get(off);
            case UINT16:
                return Short.toUnsignedInt(readShort(off));
            case INT16:
                return readShort(off);
            case INT32:
                return readInt(off);
            case FLOAT32:
                return Float.intBitsToFloat(readInt(off));
            case FLOAT64:
                return Double.longBitsToDouble(readLong(off));
            case BIT:
                return (Byte.toUnsignedInt(pointer.get(off)) & 0x01);
            default:
                throw new IllegalStateException("未知 MatType: " + dtype);
        }
    }

    private void writeElement(byte[] dst, long off, double value) {
        switch (dtype) {
            case UINT8:
                dst[(int) off] = (byte) clampRound(value, 0, 255);
                return;
            case INT8:
                dst[(int) off] = (byte) clampRound(value, -128, 127);
                return;
            case UINT16:
                writeShort(dst, off, (short) clampRound(value, 0, 65535));
                return;
            case INT16:
                writeShort(dst, off, (short) clampRound(value, -32768, 32767));
                return;
            case INT32:
                writeInt(dst, off, (int) clampRound(value, Integer.MIN_VALUE, Integer.MAX_VALUE));
                return;
            case FLOAT32:
                writeInt(dst, off, Float.floatToIntBits((float) value));
                return;
            case FLOAT64:
                writeLong(dst, off, Double.doubleToLongBits(value));
                return;
            case BIT:
                dst[(int) off] = (byte) (clampRound(value, 0, 1) != 0 ? 0x01 : 0x00);
                return;
            default:
                throw new IllegalStateException("未知 MatType: " + dtype);
        }
    }

    private static long clampRound(double value, long lo, long hi) {
        long v = Math.round(value);
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private short readShort(long off) {
        return (short) (Byte.toUnsignedInt(pointer.get(off)) | (Byte.toUnsignedInt(pointer.get(off + 1)) << 8));
    }

    private int readInt(long off) {
        return Byte.toUnsignedInt(pointer.get(off))
                | (Byte.toUnsignedInt(pointer.get(off + 1)) << 8)
                | (Byte.toUnsignedInt(pointer.get(off + 2)) << 16)
                | (Byte.toUnsignedInt(pointer.get(off + 3)) << 24);
    }

    private long readLong(long off) {
        long lo = Integer.toUnsignedLong(readInt(off));
        long hi = Integer.toUnsignedLong(readInt(off + 4));
        return (hi << 32) | lo;
    }

    private static void writeShort(byte[] dst, long off, short v) {
        dst[(int) off] = (byte) (v & 0xFF);
        dst[(int) (off + 1)] = (byte) ((v >>> 8) & 0xFF);
    }

    private static void writeInt(byte[] dst, long off, int v) {
        dst[(int) off] = (byte) (v & 0xFF);
        dst[(int) (off + 1)] = (byte) ((v >>> 8) & 0xFF);
        dst[(int) (off + 2)] = (byte) ((v >>> 16) & 0xFF);
        dst[(int) (off + 3)] = (byte) ((v >>> 24) & 0xFF);
    }

    private static void writeLong(byte[] dst, long off, long v) {
        writeInt(dst, off, (int) (v & 0xFFFFFFFFL));
        writeInt(dst, off + 4, (int) ((v >>> 32) & 0xFFFFFFFFL));
    }
}
