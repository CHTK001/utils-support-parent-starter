package com.chua.nativemetrics.support;

import com.chua.common.support.nativeapi.MetricsNativeSpi;
import com.chua.common.support.spi.annotations.Spi;

/**
 * {@link MetricsNativeSpi} 的 native 实现。
 *
 * @author CH
 * @since 4.0.0.50
 */
@Spi("native")
public final class NativeMetricsSpi implements MetricsNativeSpi {

    /**
     * 原生库实例；加载失败时为 {@code null}
     */
    private final MetricsNativeLibrary delegate = MetricsNativeLibrary.create();

    @Override
    public boolean available() {
        // Windows 指标改由 utils-support-native-sysinformer 提供；本模块不再产出 Windows 制品，
        // 即使 classpath 里残留旧 jar，也不在 Windows 上声明可用，避免把缺失误判为可用。
        if (System.getProperty("os.name", "").toLowerCase().contains("win")) {
            return false;
        }
        return delegate != null;
    }

    @Override
    public void start(long intervalMs) {
        require().start(intervalMs);
    }

    @Override
    public String poll() {
        return require().poll();
    }

    @Override
    public void close() {
        if (delegate != null) {
            delegate.close();
        }
    }

    private MetricsNativeLibrary require() {
        if (delegate == null) {
            throw new IllegalStateException("metrics_native 原生库未加载");
        }
        return delegate;
    }
}
