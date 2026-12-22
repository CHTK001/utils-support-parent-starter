package com.chua.javacv.support;

import com.chua.common.support.image.MatType;
import com.chua.common.support.math.Numpy;
import com.chua.common.support.math.NumpyFactory;
import com.chua.common.support.spi.annotations.Spi;

/**
 * JavaCPP 承载的 Numpy 实现（SPI 名 {@code javacpp}）。
 *
 * <p>使用 {@link JavacppNumpy} 在 native 堆上承载 C 顺序元素；只依赖 {@code org.bytedeco.javacpp}。
 * 当前仅承载一维至四维数组的读写与类型转换，不做 numpy 原生预设。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi(value = "javacpp", order = 100)
public final class JavacppNumpyFactory extends NumpyFactory {

    @Override
    public Numpy doZeros(MatType dtype, int... shape) {
        return new JavacppNumpy(dtype, shape);
    }

    @Override
    public Numpy doFromDoubleArray(double[] values) {
        if (values == null) {
            throw new IllegalArgumentException("values 不能为 null");
        }
        JavacppNumpy numpy = new JavacppNumpy(MatType.FLOAT64, new int[]{values.length});
        numpy.put(values);
        return numpy;
    }
}
