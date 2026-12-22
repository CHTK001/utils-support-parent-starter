package com.chua.datalake.support.manager;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.condition.Precondition;
import com.chua.datalake.support.spi.sink.AccessSink;
import com.chua.datalake.support.spi.sink.DataSink;
import lombok.extern.slf4j.Slf4j;
import java.util.List;
import java.util.Map;

/**
 * Sink 管理器，负责注册及管理所有 Sink 实例。
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
public class SinkManager {

    /**
     * 所有已注册 sink
     */
    private final Map<String, DataSink> sinkMap;

    /**
     * 构造 sink管理器
     *
     * @param sinkMap 类型 → implementation 映射
     */
    public SinkManager(Map<String, DataSink> sinkMap) {
        this.sinkMap = sinkMap;
    }

    /**
     * 注册或覆盖一个 Sink（同一 type 后写覆盖先写）。
     *
     * <p>供宿主装配层使用：当同一 {@code type} 存在新旧两代实现（如 travel 的
     * {@code TravelHistorySink} 与旧 delta 的 {@code HistorySink} 同为 {@code history}）
     * 时，由宿主显式注册当前实现，避免 SPI 索引顺序决定实际写入目标。</p>
     *
     * @param sink 待注册 Sink
     */
    public void register(DataSink sink) {
        if (sink != null && sink.type() != null && !sink.type().isBlank()) {
            sinkMap.put(sink.type(), sink);
        }
    }

    /**
     * 启动所有已注册 sink
     */
    public void start() {
        log.info("[datalake-server] SinkManager 启动 {} 个 sink", sinkMap.size());
        int started = 0;
        for (DataSink sink : sinkMap.values()) {
            try {
                sink.start();
                started++;
            } catch (Exception e) {
                // 单个 Sink 启动失败（如数据源地址不可达）不得影响其余通道
                log.error("[datalake-server] sink 启动失败: type={}", sink.type(), e);
            }
        }
        if (started < sinkMap.size()) {
            log.warn("[datalake-server] SinkManager 仅启动 {}/{} 个 sink", started, sinkMap.size());
        }
    }

    /**
     * 停止所有 sink
     */
    public void stop() {
        for (DataSink sink : sinkMap.values()) {
            Precondition.tryRun(sink::stop).orElse(e -> {
                // 停机阶段同样隔离，保证每个 sink 都有释放资源的机会
                log.error("[datalake-server] sink 停止失败: type={}", sink.type(), e);
            });
        }
    }

    /**
     * 查询存储型 sink（有 数据源）
     *
     * @return 存储型 sink 列表
     */
    public List<DataSink> storeSinks() {
        List<DataSink> result = Wraps.list();
        for (DataSink sink : sinkMap.values()) {
            if (!(sink instanceof AccessSink) && sink.getDataSource() != null) {
                result.add(sink);
            }
        }
        return result;
    }

    /**
     * 查询全部已注册 sink
     *
     * @return 全部 sink 列表
     */
    public List<DataSink> allSinks() {
        List<DataSink> result = Wraps.list();
        result.addAll(sinkMap.values());
        return result;
    }
}
