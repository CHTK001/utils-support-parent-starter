package com.chua.javacv.support;

import com.chua.common.support.image.Mat;
import com.chua.common.support.image.MatFactory;
import com.chua.common.support.image.MatType;
import com.chua.common.support.spi.annotations.Spi;

/**
 * JavaCPP 承载的 Mat 实现（SPI 名 {@code javacpp}）。
 *
 * <p>使用 {@link JavacppMat} 在 native 堆上承载像素；只依赖 {@code org.bytedeco.javacpp}
 * （不引 javacv / opencv 任何预设），因此无需加载 ffmpeg / opencv 原生库即可使用。</p>
 *
 * <p>宿主同时存在 opencv 实现时，本实现的 order 高于 {@code opencv}，避免自动选到需要
 * {@code nu.pattern.OpenCV.loadLocally()} 的实现；调用方可显式 {@code MatFactory.provider("opencv")} 取 opencv 版。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi(value = "javacpp", order = 100)
public final class JavacppMatFactory extends MatFactory {

    @Override
    public Mat doCreate(int rows, int cols, int channels, MatType type) {
        return new JavacppMat(rows, cols, channels, type);
    }

    @Override
    public Mat doFromBytes(byte[] data, int rows, int cols, int channels, MatType type) {
        return JavacppMat.fromBytes(data, rows, cols, channels, type);
    }
}
