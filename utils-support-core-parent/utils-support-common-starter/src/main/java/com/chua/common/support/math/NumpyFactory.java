package com.chua.common.support.math;

import com.chua.common.support.image.MatType;
import com.chua.common.support.spi.ServiceProvider;

/**
 * Numpy 门户门面：按 SPI 选实现，统一构造 Numpy 实例。
 *
 * <p>SPI 索引文件：{@code META-INF/extensions/com.chua.common.support.math.NumpyFactory}</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class NumpyFactory {

    private NumpyFactory() {
    }

    /**
     * 创建全零 Numpy
     *
     * @param dtype 元素类型
     * @param shape 维度长度（1~4）
     * @return 新 Numpy
     */
    public static Numpy zeros(MatType dtype, int... shape) {
        return provider().zeros(dtype, shape);
    }

    /**
     * 从 double 数组构造（一维）
     *
     * @param values 元素值
     * @return 新 Numpy
     */
    public static Numpy fromDoubleArray(double[] values) {
        return provider().fromDoubleArray(values);
    }

    /**
     * 是否已有可用的 Numpy 实现
     *
     * @return 是则 true
     */
    public static boolean available() {
        try {
            return provider() != null;
        } catch (IllegalStateException ignored) {
            return false;
        }
    }

    /**
     * 按名字取实现
     *
     * @param name SPI 名
     * @return 实现
     * @throws IllegalStateException 未注册时抛出
     */
    public static NumpyFactory provider(String name) {
        NumpyFactory impl = ServiceProvider.of(NumpyFactory.class).getExtension(name);
        if (impl == null) {
            throw new IllegalStateException("NumpyFactory 未注册实现: " + name);
        }
        return impl;
    }

    /**
     * 默认实现
     *
     * @return 默认实现
     * @throws IllegalStateException 没有任何实现时抛出
     */
    public static NumpyFactory provider() {
        NumpyFactory impl = ServiceProvider.of(NumpyFactory.class).getExtension("");
        if (impl == null) {
            throw new IllegalStateException("未找到 NumpyFactory 实现；请引入 utils-support-javacv-starter");
        }
        return impl;
    }

    /**
     * 创建全零 Numpy（由实现覆盖）
     *
     * @param dtype 元素类型
     * @param shape 维度长度
     * @return 新 Numpy
     */
    public Numpy zeros(MatType dtype, int... shape) {
        throw new UnsupportedOperationException("NumpyFactory 子类必须实现 zeros");
    }

    /**
     * 从 double 数组构造（由实现覆盖）
     *
     * @param values 元素值
     * @return 新 Numpy
     */
    public Numpy fromDoubleArray(double[] values) {
        throw new UnsupportedOperationException("NumpyFactory 子类必须实现 fromDoubleArray");
    }
}
