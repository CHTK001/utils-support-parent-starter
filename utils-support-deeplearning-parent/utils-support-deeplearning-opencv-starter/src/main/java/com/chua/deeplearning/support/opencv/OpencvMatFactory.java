package com.chua.deeplearning.support.opencv;

import com.chua.common.support.image.Mat;
import com.chua.common.support.image.MatFactory;
import com.chua.common.support.image.MatType;
import com.chua.common.support.spi.annotations.Spi;
import org.opencv.core.CvType;
import org.opencv.imgproc.Imgproc;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * OpenCV 承载的 Mat 实现（SPI 名 {@code opencv}）。
 *
 * <p>像素经 {@code org.opencv.core.Mat} 承载；{@link #doCreate} 时通过
 * {@link OpencvNative#ensureLoaded()} 确保原生库就位（openpnp 打包），无需宿主配置。</p>
 *
 * <p>元素类型映射：{@link MatType#getOrdinal()} 与 OpenCV 的 depth（{@code CV_8U=0}…
 * {@code CV_64F=6}）一一对应，{@code BIT} 视同 {@code CV_8U}。</p>
 *
 * <p>生命周期：所有派生 Mat 均产出新 {@link OpencvMat}；{@link #close()} 调用
 * {@code release()} 并置幂等标记。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi(value = "opencv", order = 50)
public final class OpencvMatFactory extends MatFactory {

    @Override
    public Mat doCreate(int rows, int cols, int channels, MatType type) {
        OpencvNative.ensureLoaded();
        return new OpencvMat(rows, cols, channels, type);
    }

    @Override
    public Mat doFromBytes(byte[] data, int rows, int cols, int channels, MatType type) {
        OpencvNative.ensureLoaded();
        return OpencvMat.fromBytes(data, rows, cols, channels, type);
    }

    /**
     * {@link MatType} 转 OpenCV type（{@code CV_<depth>C<channels>}）
     *
     * @param type     元素类型
     * @param channels 通道数
     * @return OpenCV type 常量
     */
    static int toCvType(MatType type, int channels) {
        int depth = type == MatType.BIT ? CvType.CV_8U : type.getOrdinal();
        return CvType.makeType(depth, Math.max(1, channels));
    }
}

/**
 * OpenCV Mat 实现
 */
final class OpencvMat implements Mat {

    private final int rows;
    private final int cols;
    private final int channels;
    private final MatType type;
    private final org.opencv.core.Mat delegate;
    private final AtomicBoolean closed = new AtomicBoolean(false);

    OpencvMat(int rows, int cols, int channels, MatType type) {
        this(rows, cols, channels, type, zeros(rows, cols, channels, type));
    }

    private static org.opencv.core.Mat zeros(int rows, int cols, int channels, MatType type) {
        return org.opencv.core.Mat.zeros(rows, cols, OpencvMatFactory.toCvType(type, channels));
    }

    private OpencvMat(int rows, int cols, int channels, MatType type, org.opencv.core.Mat delegate) {
        this.rows = rows;
        this.cols = cols;
        this.channels = channels;
        this.type = type;
        this.delegate = delegate;
    }

    static OpencvMat fromBytes(byte[] data, int rows, int cols, int channels, MatType type) {
        long expected = (long) rows * cols * channels * type.getByteSize();
        if (data == null) {
            throw new IllegalArgumentException("Mat 字节不能为 null");
        }
        if (data.length != expected) {
            throw new IllegalArgumentException("Mat 字节长度不匹配：期望 " + expected + "，实际 " + data.length);
        }
        org.opencv.core.Mat mat = new org.opencv.core.Mat(rows, cols, OpencvMatFactory.toCvType(type, channels));
        if (expected > 0) {
            mat.put(0, 0, data);
        }
        return new OpencvMat(rows, cols, channels, type, mat);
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
        if (total == 0) {
            return out;
        }
        // OpenCV 的 get(row,col,byte[]) 只适用于 8U；其它类型先读数值再编码
        if (type == MatType.UINT8 || type == MatType.INT8 || type == MatType.BIT) {
            int got = delegate.get(0, 0, out);
            if (got != out.length) {
                throw new IllegalStateException("读取 Mat 字节不完整：期望 " + out.length + "，实际 " + got);
            }
            return out;
        }
        long count = (long) rows * cols * channels;
        int byteSize = type.getByteSize();
        for (int i = 0; i < count; i++) {
            int row = i / (cols * channels);
            int col = (i % (cols * channels)) / channels;
            int ch = i % channels;
            double[] cell = delegate.get(row, col);
            double value = cell[ch];
            writeValue(out, (long) i * byteSize, type, value);
        }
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
        int perRow = (int) stride;
        for (int r = 0; r < rowCount; r++) {
            byte[] rowBytes = new byte[perRow];
            System.arraycopy(bytes, r * perRow, rowBytes, 0, perRow);
            int got = delegate.put(rowOffset + r, 0, rowBytes);
            if (got != perRow) {
                throw new IllegalStateException("写入行字节不完整：期望 " + perRow + "，实际 " + got);
            }
        }
    }

    @Override
    public Mat crop(int x, int y, int width, int height) {
        ensureOpen();
        if (x < 0 || y < 0 || width <= 0 || height <= 0 || x + width > cols || y + height > rows) {
            throw new IllegalArgumentException("裁剪区域越界：x=" + x + ", y=" + y + ", width=" + width + ", height=" + height
                    + ", cols=" + cols + ", rows=" + rows);
        }
        org.opencv.core.Mat sub = delegate.submat(y, y + height, x, x + width);
        return new OpencvMat(height, width, channels, type, sub);
    }

    @Override
    public Mat resize(int width, int height) {
        ensureOpen();
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("目标尺寸非法：width=" + width + ", height=" + height);
        }
        org.opencv.core.Mat dst = new org.opencv.core.Mat();
        Imgproc.resize(delegate, dst, new org.opencv.core.Size(width, height));
        return new OpencvMat(height, width, channels, type, dst);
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
        int targetDepth = targetType == MatType.BIT ? CvType.CV_8U : targetType.getOrdinal();
        org.opencv.core.Mat dst = new org.opencv.core.Mat();
        delegate.convertTo(dst, targetDepth);
        return new OpencvMat(rows, cols, channels, targetType, dst);
    }

    @Override
    public Mat clone() {
        ensureOpen();
        return new OpencvMat(rows, cols, channels, type, delegate.clone());
    }

    @Override
    public boolean closed() {
        return closed.get();
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            delegate.release();
        }
    }

    private void ensureOpen() {
        if (closed.get()) {
            throw new IllegalStateException("Mat 已关闭");
        }
    }

    private static void writeValue(byte[] dst, long off, MatType t, double value) {
        switch (t) {
            case UINT8:
            case INT8:
            case BIT:
                dst[(int) off] = (byte) clampRound(value, t == MatType.INT8 ? -128 : 0, t == MatType.INT8 ? 127 : 255);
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
            default:
                throw new IllegalStateException("未知 MatType: " + t);
        }
    }

    private static long clampRound(double value, long lo, long hi) {
        long v = Math.round(value);
        return v < lo ? lo : (v > hi ? hi : v);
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
