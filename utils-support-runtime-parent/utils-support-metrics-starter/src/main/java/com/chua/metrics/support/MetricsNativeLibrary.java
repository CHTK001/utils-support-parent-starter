package com.chua.metrics.support;

import com.chua.common.support.nativeapi.MetricsNativeSpi;
import com.chua.common.support.nativeapi.NativeServices;

/**
 * 指标原生库门面。
 *
 * <p>Rust 动态库（`metrics_native`）与 SPI 实现（{@code com.chua.nativemetrics.support.NativeMetricsSpi}）
 * 随本模块 jar 一起发布，经 {@link MetricsNativeSpi} 契约由 `NativeServices` 取得，本类不反射 native 类。</p>
 *
 * @author CH
 * @since 4.0.0.50
 */
final class MetricsNativeLibrary {

    private final MetricsNativeSpi delegate;

    private MetricsNativeLibrary(MetricsNativeSpi delegate) {
        this.delegate = delegate;
    }

    /**
     * 查找可用的指标原生实现。
     *
     * @return 门面实例；未引入 native 制品或加载失败时返回 {@code null}
     */
    static MetricsNativeLibrary create() {
        MetricsNativeSpi spi = NativeServices.get(MetricsNativeSpi.class);
        return spi == null || !spi.available() ? null : new MetricsNativeLibrary(spi);
    }

    /**
     * 启动采样器。
     *
     * @param intervalMs 采样间隔（毫秒）
     */
    void start(long intervalMs) {
        delegate.start(intervalMs);
    }

    /**
     * 拉取当前快照。
     *
     * @return JSON 快照
     */
    String poll() {
        return delegate.poll();
    }

    /**
     * 停止采样器。
     */
    void close() {
        delegate.close();
    }
}
