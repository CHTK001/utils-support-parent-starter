package com.chua.common.support.nativeapi;

/**
 * 系统指标采样原生库 SPI。
 *
 * <p>实现 {@code com.chua.nativemetrics.support.NativeMetricsSpi} 与 {@code metrics_native} 动态库随
 * {@code utils-support-metrics-starter} 一起发布（2026-12-18 由独立 native 模块并入），
 * 对应 start / poll / close 三个原语。</p>
 *
 * @author CH
 * @since 4.0.0.50
 */
public interface MetricsNativeSpi extends NativeService {

    /**
     * 启动采样器。
     *
     * @param intervalMs 采样间隔（毫秒）
     */
    void start(long intervalMs);

    /**
     * 拉取当前快照。
     *
     * @return JSON 快照；未启动或拉取失败返回 {@code null}
     */
    String poll();

    /**
     * 停止采样器（幂等）。
     */
    void close();
}
