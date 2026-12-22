package com.chua.javacv.support;

import com.chua.common.support.image.Mat;
import com.chua.common.support.image.MatType;
import org.bytedeco.javacpp.BytePointer;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 基于 JavaCPP {@link BytePointer} 的 Mat 实现。
 *
 * <p>像素字节统一落在 {@code BytePointer} 上，按行优先 C 顺序存放；读出/写入时通过
 * {@link BytePointer#get(byte[])} / {@link BytePointer#put(byte[])} 在 native 与堆之间搬运，
 * 因此 {@link #data()} 返回的是副本，修改不影响底层。</p>
 *
 * <p>生命周期：所有 {@code crop} / {@code resize} / {@code convertTo} / {@code clone} 都产出
 * 新的 {@link JavacppMat}，必须单独关闭；{@link #close()} 通过 {@link BytePointer#deallocate()}
 * 显式释放 native 内存，并置幂等标记。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
final class JavacppMat implements Mat {

    private final int rows;
    private final int cols;
    private final int channels;
    private final MatType type;
    private final BytePointer pointer;
    private final AtomicBoolean closed = new AtomicBoolean(false);

    JavacppMat(int rows, int cols, int channels, MatType type) {
        this(rows, cols, channels, type, zeroed(rows, cols, channels, type));
    }

    private static BytePointer zeroed(int rows, int cols, int channels, MatType type) {
        BytePointer pointer = new BytePointer((long) rows * cols * channels * type.getByteSize());
        pointer.zero();
        return pointer;
    }

    private JavacppMat(int rows, int cols, int channels, MatType type, BytePointer pointer) {
        this.rows = rows;
        this.cols = cols;
        this.channels = channels;
        this.type = type;
        this.pointer = pointer;
    }

    /**
     * 用 {@code data} 直接填充构造。
     *
     * @param data     像素字节（长度必须等于 {@code rows * cols * channels * type.getByteSize()}）
     * @param rows     行数
     * @param cols     列数
     * @param channels 通道数
     * @param type     元素类型
     * @return 新 Mat
     */
    static JavacppMat fromBytes(byte[] data, int rows, int cols, int channels, MatType type) {
        long expected = (long) rows * cols * channels * type.getByteSize();
        if (data == null) {
            throw new IllegalArgumentException("Mat 字节不能为 null");
        }
        if (data.length != expected) {
            throw new IllegalArgumentException("Mat 字节长度不匹配：期望 " + expected + "，实际 " + data.length);
        }
        BytePointer pointer = new BytePointer(data.length);
        pointer.put(data);
        return new JavacppMat(rows, cols, channels, type, pointer);
    }

    @Override
    public int rows() {
        return rows;
    }

    @Override
    public int cols() {
        return cols;
    }

    @Override
    public int channels() {
        return channels;
    }

    @Override
    public MatType type() {
        return type;
    }

    @Override
    public byte[] data() {
        ensureOpen();
        long total = totalBytes();
        if (total > Integer.MAX_VALUE) {
            throw new IllegalStateException("Mat 超出单数组容量：bytes=" + total);
        }
        byte[] out = new byte[(int) total];
        pointer.get(out);
        return out;
    }

    @Override
    public void putRows(int rowOffset, int rowCount, byte[] bytes) {
        ensureOpen();
        if (rowOffset < 0 || rowCount < 0 || rowOffset + rowCount > rows) {
            throw new IllegalArgumentException("行区间越界：offset=" + rowOffset + ", count=" + rowCount + ", rows=" + rows);
        }
        long stride = rowStride();
        long expected = stride * rowCount;
        if (bytes == null) {
            throw new IllegalArgumentException("字节数组不能为 null");
        }
        if (bytes.length != expected) {
            throw new IllegalArgumentException("行字节长度不匹配：期望 " + expected + "，实际 " + bytes.length);
        }
        pointer.position(stride * rowOffset).put(bytes).position(0);
    }

    @Override
    public Mat crop(int x, int y, int width, int height) {
        ensureOpen();
        if (x < 0 || y < 0 || width <= 0 || height <= 0 || x + width > cols || y + height > rows) {
            throw new IllegalArgumentException("裁剪区域越界：x=" + x + ", y=" + y + ", width=" + width + ", height=" + height
                    + ", cols=" + cols + ", rows=" + rows);
        }
        long srcStride = rowStride();
        int perPixel = channels * type.getByteSize();
        int dstStride = width * perPixel;
        byte[] src = data();
        byte[] dst = new byte[dstStride * height];
        for (int r = 0; r < height; r++) {
            int srcOff = (int) (srcStride * (y + r) + (long) x * perPixel);
            System.arraycopy(src, srcOff, dst, r * dstStride, dstStride);
        }
        return fromBytes(dst, height, width, channels, type);
    }

    @Override
    public Mat resize(int width, int height) {
        ensureOpen();
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("目标尺寸非法：width=" + width + ", height=" + height);
        }
        long srcStride = rowStride();
        int perPixel = channels * type.getByteSize();
        int dstStride = width * perPixel;
        byte[] src = data();
        byte[] dst = new byte[dstStride * height];
        double yScale = (double) Math.max(0, rows - 1) / Math.max(1, height - 1);
        double xScale = (double) Math.max(0, cols - 1) / Math.max(1, width - 1);
        for (int ty = 0; ty < height; ty++) {
            int sy = (int) (ty * yScale);
            long srcRowOff = srcStride * sy;
            int dstRowOff = dstStride * ty;
            for (int tx = 0; tx < width; tx++) {
                int sx = (int) (tx * xScale);
                System.arraycopy(src, (int) (srcRowOff + (long) sx * perPixel),
                        dst, dstRowOff + tx * perPixel, perPixel);
            }
        }
        return fromBytes(dst, height, width, channels, type);
    }

    @Override
    public Mat convertTo(MatType targetType) {
        ensureOpen();
        if (targetType == null) {
            throw new IllegalArgumentException("目标类型不能为 null");
        }
        if (targetType == type) {
            return clone();
        }
        long count = (long) rows * cols * channels;
        int dstSize = targetType.getByteSize();
        long dstStride = (long) cols * channels * dstSize;
        byte[] dst = new byte[(int) (dstStride * rows)];
        for (long i = 0; i < count; i++) {
            double value = readValue(i);
            writeValue(dst, i * dstSize, targetType, value);
        }
        return fromBytes(dst, rows, cols, channels, targetType);
    }

    @Override
    public Mat clone() {
        ensureOpen();
        return fromBytes(data(), rows, cols, channels, type);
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
            throw new IllegalStateException("Mat 已关闭");
        }
    }

    private double readValue(long i) {
        long byteOffset = i * type.getByteSize();
        switch (type) {
            case UINT8:
                return Byte.toUnsignedInt(pointer.get(byteOffset));
            case INT8:
                return pointer.get(byteOffset);
            case UINT16:
                return Short.toUnsignedInt(readShort(byteOffset));
            case INT16:
                return readShort(byteOffset);
            case INT32:
                return readInt(byteOffset);
            case FLOAT32:
                return readFloat(byteOffset);
            case FLOAT64:
                return readDouble(byteOffset);
            case BIT:
                return (Byte.toUnsignedInt(pointer.get(byteOffset)) & 0x01);
            default:
                throw new IllegalStateException("未知 MatType: " + type);
        }
    }

    private static void writeValue(byte[] dst, long off, MatType dstType, double value) {
        switch (dstType) {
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
                throw new IllegalStateException("未知 MatType: " + dstType);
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

    private float readFloat(long off) {
        return Float.intBitsToFloat(readInt(off));
    }

    private double readDouble(long off) {
        long lo = Integer.toUnsignedLong(readInt(off));
        long hi = Integer.toUnsignedLong(readInt(off + 4));
        return Double.longBitsToDouble((hi << 32) | lo);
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
