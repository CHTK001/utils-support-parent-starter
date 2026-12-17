package com.chua.travel.clean;

import com.chua.common.support.task.clean.CleanPolicy;
import com.chua.common.support.task.clean.CleanProvider;
import com.chua.common.support.task.clean.CleanReport;
import com.chua.travel.spi.TimeRawEngine;

/**
 * 时间回溯清理提供方：把 {@link TimeRawEngine} 接入通用清理编排（{@code CleanFlow}）。
 *
 * <p>引擎需要数据源/连接，不能由 SPI 无参实例化，因此由宿主注册到编排器：
 * {@code flow.register(new TravelCleanProvider(engine))}。策略语义与备份保留策略一致
 * （保留天数 / 最大条数），另外支持行级 {@code expireAt} 过期清理。</p>
 *
 * @author CH
 * @since 4.0.0.53
 */
public class TravelCleanProvider implements CleanProvider {

    /**
     * 默认提供方名称。
     */
    public static final String DEFAULT_NAME = "travel";

    private final TimeRawEngine engine;
    private final String name;

    /**
     * 构造。
     *
     * @param engine 时间回溯引擎（非空）
     */
    public TravelCleanProvider(TimeRawEngine engine) {
        this(engine, DEFAULT_NAME);
    }

    /**
     * 构造。
     *
     * @param engine 时间回溯引擎（非空）
     * @param name   提供方名称（空则用默认名）
     */
    public TravelCleanProvider(TimeRawEngine engine, String name) {
        this.engine = engine;
        this.name = name == null || name.isBlank() ? DEFAULT_NAME : name;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public boolean available() {
        return engine != null && engine.available();
    }

    @Override
    public long cleanable(CleanPolicy policy) {
        return engine == null ? 0L : engine.cleanable(policy);
    }

    @Override
    public CleanReport clean(CleanPolicy policy, int limit) {
        long started = System.currentTimeMillis();
        if (engine == null) {
            return CleanReport.failed(name, "时间回溯引擎未装配", System.currentTimeMillis() - started);
        }
        try {
            long pending = engine.cleanable(policy);
            int purged = engine.purge(policy, limit);
            return new CleanReport(name, pending, purged, 0L, 0L,
                    System.currentTimeMillis() - started, null);
        } catch (Exception e) {
            return CleanReport.failed(name, String.valueOf(e.getMessage()), System.currentTimeMillis() - started);
        }
    }
}
