package com.chua.common.support.image;

/**
 * Mat 门户：跨实现通用的图像像素容器。
 *
 * <p>本接口只声明像素级操作，不引用任何 JavaCPP / OpenCV 类型。具体承载
 * 由 SPI 提供，例如：
 * <ul>
 *   <li>JavaCPP 实现（{@code utils-support-javacv-starter}）用 {@code org.bytedeco.javacpp.Pointer} 承载</li>
 *   <li>OpenCV 实现（{@code utils-support-deeplearning-opencv-starter}）用 {@code org.opencv.core.Mat} 承载</li>
 * </ul>
 * 外部代码只通过本接口访问，不必感知底层 native 句柄。</p>
 *
 * <p>生命周期：实现必须是 {@link AutoCloseable}，遵循 try-with-resources；{@link #close()}
 * 必须是幂等的，二次调用不能抛异常。实现提供 native 句柄时必须在 {@code close()} 中释放。</p>
 *
 * <p>像素布局：按行优先存放；{@code data()} 返回 {@code rows * cols * channels * type.getByteSize()}
 * 字节数组的副本，便于跨 SPI 边界传递。读取尺寸与类型时不会触发 native 分配。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface Mat extends AutoCloseable {

    /**
     * 行数
     *
     * @return 行数
     */
    int rows();

    /**
     * 列数
     *
     * @return 列数
     */
    int cols();

    /**
     * 通道数（1=灰度，3=BGR/RGB，4=RGBA/BGRA）
     *
     * @return 通道数
     */
    int channels();

    /**
     * 元素类型
     *
     * @return 元素类型
     */
    MatType type();

    /**
     * 行跨度（一行像素字节数，包含通道）
     *
     * @return 行跨度
     */
    default long rowStride() {
        return (long) cols() * channels() * type().getByteSize();
    }

    /**
     * 总字节数
     *
     * @return 总字节数
     */
    default long totalBytes() {
        return rowStride() * rows();
    }

    /**
     * 读出为字节数组（行优先）
     *
     * <p>这是跨 SPI 边界的标准导出；返回的是新分配的副本，修改它不影响底层 Mat。</p>
     *
     * @return 像素字节数组
     */
    byte[] data();

    /**
     * 在指定行区间写入字节（行优先，覆盖该区间全部像素）
     *
     * @param rowOffset 起始行（含）
     * @param rowCount  写入行数
     * @param bytes     像素字节数组（长度必须等于 {@code rowCount * rowStride()}）
     * @throws IllegalArgumentException 参数不匹配时抛出
     */
    void putRows(int rowOffset, int rowCount, byte[] bytes);

    /**
     * 裁剪为新的 Mat（原 Mat 保持不变）
     *
     * @param x      左上角 x
     * @param y      左上角 y
     * @param width  宽
     * @param height 高
     * @return 新的 Mat，必须单独关闭
     */
    Mat crop(int x, int y, int width, int height);

    /**
     * 缩放为新的 Mat
     *
     * @param width  目标宽
     * @param height 目标高
     * @return 新的 Mat，必须单独关闭
     */
    Mat resize(int width, int height);

    /**
     * 转为指定元素类型的新 Mat（灰度/浮点等）
     *
     * @param targetType 目标元素类型
     * @return 新的 Mat，必须单独关闭
     */
    Mat convertTo(MatType targetType);

    /**
     * 克隆为新 Mat（内容一致）
     *
     * @return 新的 Mat，必须单独关闭
     */
    Mat clone();

    /**
     * 是否已关闭
     *
     * @return 已关闭返回 true
     */
    boolean closed();

    @Override
    void close();
}
