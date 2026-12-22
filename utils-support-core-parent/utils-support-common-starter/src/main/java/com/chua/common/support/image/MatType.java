package com.chua.common.support.image;

/**
 * 像素数据类型（Mat 元素类型）。
 *
 * <p>覆盖图像处理最常见的数值族：8/16/32/64 位整数、16/32/64 位浮点、二值。通道数另行声明，
 * 与 OpenCV 的 {@code CV_8UC3} / {@code CV_32FC1} 一一对应。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public enum MatType {

    /**
     * 8 位无符号整数
     */
    UINT8(1, 0),
    /**
     * 8 位有符号整数
     */
    INT8(1, 1),
    /**
     * 16 位无符号整数
     */
    UINT16(2, 2),
    /**
     * 16 位有符号整数
     */
    INT16(2, 3),
    /**
     * 32 位有符号整数
     */
    INT32(4, 4),
    /**
     * 32 位浮点
     */
    FLOAT32(4, 5),
    /**
     * 64 位浮点
     */
    FLOAT64(8, 6),
    /**
     * 1 位二值（按字节对齐存放，最低位有效）
     */
    BIT(1, 7);

    private final int byteSize;
    private final int ordinal;

    MatType(int byteSize, int ordinal) {
        this.byteSize = byteSize;
        this.ordinal = ordinal;
    }

    /**
     * 单元素字节数
     *
     * @return 单元素字节数
     */
    public int getByteSize() {
        return byteSize;
    }

    /**
     * 与 OpenCV {@code CV_<n>} 中位宽字段对齐的顺序号
     *
     * @return 顺序号
     */
    public int getOrdinal() {
        return ordinal;
    }

    /**
     * 是否为浮点类型
     *
     * @return 是否为浮点类型
     */
    public boolean isFloating() {
        return this == FLOAT32 || this == FLOAT64;
    }

    /**
     * 是否为整数类型
     *
     * @return 是否为整数类型
     */
    public boolean isIntegral() {
        return !isFloating() && this != BIT;
    }

    /**
     * 计算给定通道数下的单像素字节数
     *
     * @param channels 通道数（1~4）
     * @return 单像素字节数
     */
    public int bytesPerPixel(int channels) {
        return byteSize * channels;
    }
}
