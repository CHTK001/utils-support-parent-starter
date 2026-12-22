package com.chua.common.support.image;

import com.chua.common.support.spi.ServiceProvider;

/**
 * Mat 门户门面：按 SPI 选实现，统一构造 Mat 实例。
 *
 * <p>调用方通过 {@link #create(int, int, int, MatType, byte[])} 或
 * {@link #fromBytes(byte[], int, int, int, MatType)} 取得 Mat，不必感知底层 SPI
 * 实现。实现注册在 {@code META-INF/extensions/com.chua.common.support.image.MatFactory}
 * 索引中，按 SPI {@code order} 优先级自动挑选。</p>
 *
 * <p>推荐用法：
 * <pre>{@code
 * try (Mat m = MatFactory.fromBytes(rgb, 480, 640, 3, MatType.UINT8)) {
 *     try (Mat small = m.resize(320, 240)) {
 *         byte[] out = small.data();
 *     }
 * }
 * }</pre>
 * </p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class MatFactory {

    private MatFactory() {
    }

    /**
     * 创建空 Mat（内容为零）
     *
     * @param rows     行数
     * @param cols     列数
     * @param channels 通道数
     * @param type     元素类型
     * @return 新 Mat，必须关闭
     */
    public static Mat create(int rows, int cols, int channels, MatType type) {
        return provider().create(rows, cols, channels, type);
    }

    /**
     * 从字节数组构造 Mat
     *
     * @param data     像素字节（行优先，长度必须等于 {@code rows * cols * channels * type.getByteSize()}）
     * @param rows     行数
     * @param cols     列数
     * @param channels 通道数
     * @param type     元素类型
     * @return 新 Mat，必须关闭
     */
    public static Mat fromBytes(byte[] data, int rows, int cols, int channels, MatType type) {
        return provider().fromBytes(data, rows, cols, channels, type);
    }

    /**
     * 是否已有可用的 Mat 实现
     *
     * @return 是则 true
     */
    public static boolean available() {
        return provider() != null;
    }

    /**
     * 按名字取指定实现
     *
     * @param name SPI 名（例如 {@code javacpp} / {@code opencv}）
     * @return 实现
     * @throws IllegalStateException 未注册时抛出
     */
    public static MatFactory provider(String name) {
        MatFactory impl = ServiceProvider.of(MatFactory.class).getExtension(name);
        if (impl == null) {
            throw new IllegalStateException("MatFactory 未注册实现: " + name);
        }
        return impl;
    }

    /**
     * 默认实现（按 SPI order 最高优先级）
     *
     * @return 默认实现
     * @throws IllegalStateException 没有任何实现时抛出
     */
    public static MatFactory provider() {
        MatFactory impl = ServiceProvider.of(MatFactory.class).getExtension("");
        if (impl == null) {
            throw new IllegalStateException("未找到 MatFactory 实现；请引入 utils-support-javacv-starter 或 utils-support-deeplearning-opencv-starter");
        }
        return impl;
    }

    /**
     * 创建空 Mat（由实现覆盖）
     *
     * @param rows     行数
     * @param cols     列数
     * @param channels 通道数
     * @param type     元素类型
     * @return 新 Mat
     */
    public Mat create(int rows, int cols, int channels, MatType type) {
        return fromBytes(new byte[(int) ((long) rows * cols * channels * type.getByteSize())], rows, cols, channels, type);
    }

    /**
     * 从字节数组构造 Mat（由实现覆盖）
     *
     * @param data     像素字节
     * @param rows     行数
     * @param cols     列数
     * @param channels 通道数
     * @param type     元素类型
     * @return 新 Mat
     */
    public Mat fromBytes(byte[] data, int rows, int cols, int channels, MatType type) {
        throw new UnsupportedOperationException("MatFactory 子类必须实现 fromBytes");
    }
}
