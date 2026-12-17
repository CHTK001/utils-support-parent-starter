package com.chua.travel.spi;

import com.chua.travel.model.TimeRawRecord;

import java.util.function.Consumer;

/**
 * 变更捕获门户：把源端变更归一化为 {@link TimeRawRecord} 后交给存储。
 *
 * <p>SPI 索引：{@code META-INF/extensions/com.chua.travel.spi.ChangeCapture}。
 * 内核实现 {@code cdc} 经 {@code com.chua.common.support.lang.datasource.engine.cdc.CdcEngine}
 * 订阅（MySQL binlog / PostgreSQL WAL / SQL Server CDC / Redis keyspace / File 追加），
 * 其它实现（如 JDBC 轮询比对）按同一门户登记，存储侧不感知来源差异。</p>
 *
 * <p>实现只负责「捕获 + 归一化 + 位点」，落库、去重与清理由调用方（spring 装配层）
 * 组合 {@link TimeRawEngine} 完成——捕获实现不持有存储实例。</p>
 *
 * @author CH
 * @since 4.0.0.53
 */
public interface ChangeCapture {

    /**
     * 捕获方式标识（SPI 名，如 {@code cdc} / {@code jdbc-diff}）。
     *
     * @return 标识
     */
    String name();

    /**
     * 当前是否可启动（依赖的引擎实现是否可用）。
     *
     * @return 可用返回 true
     */
    default boolean available() {
        return true;
    }

    /**
     * 启动订阅：变更记录逐条交给 {@code sink}。
     *
     * @param config 捕获配置
     * @param sink   记录消费者（非空）
     * @throws Exception 连不上 / 权限不足 / 未开 binlog 等启动失败
     */
    void start(CaptureConfig config, Consumer<TimeRawRecord> sink) throws Exception;

    /**
     * 停止订阅并释放资源（幂等）。
     */
    void stop();

    /**
     * 当前位点（未启动或无位点返回空串）。
     *
     * @return 位点
     */
    default String position() {
        return "";
    }
}
