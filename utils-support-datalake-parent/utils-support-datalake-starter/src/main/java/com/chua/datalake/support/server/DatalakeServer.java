package com.chua.datalake.support.server;

import com.chua.common.support.concurrent.dispatcher.DispatcherProvider;
import com.chua.common.support.concurrent.offset.OffsetFlow;
import com.chua.common.support.network.server.Server;
import com.chua.datalake.support.manager.CollectorManager;
import com.chua.datalake.support.manager.SinkManager;
import com.chua.datalake.support.manager.SubscriberManager;
import com.chua.datalake.support.spi.pipeline.PipelineEngine;
import com.chua.datalake.support.spi.pipeline.PipelineManager;
import lombok.extern.slf4j.Slf4j;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 数据湖服务端 — 数据中台控制中心。
 *
 * <p>维护 Pipeline 引擎、SinkManager、SubscriberManager、Dispatcher 及 ApiServer。
 * 启动时统一拉起所有服务：Datasync（可选）、管线管理、sink 及其订阅器和对外 API。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
public class DatalakeServer {

    /**
     * 管线配置管理器
     */
    private final PipelineManager pipelineManager;

    /**
     * 管线执行引擎
     */
    private final PipelineEngine pipelineEngine;

    /**
     * 数据分发器
     */
    private final DispatcherProvider dispatcher;

    /**
     * Sink 管理器
     */
    private final SinkManager sinkManager;

    /**
     * 订阅管理器
     */
    private final SubscriberManager subscriberManager;

    /**
     * 被动采集器管理器
     */
    private final CollectorManager collectorManager;

    /**
     * 偏移量 门面
     */
    private final OffsetFlow offsetFlow;

    /**
     * API 服务器，由宿主注入；为空表示本服务不开设任何 HTTP 端口
     */
    private final Server apiServer;

    /**
     * 运行状态
     */
    private final AtomicBoolean running = new AtomicBoolean(false);

    /**
     * 创建 数据湖服务端 实例
     * @param pipelineManager   管线配置管理器
     * @param pipelineEngine    管线执行引擎
     * @param dispatcher        数据分发器
     * @param sinkManager       Sink 管理器
     * @param subscriberManager 订阅管理器
     * @param collectorManager  被动采集器管理器
     * @param offsetFlow        位点门面
     * @param apiServer         对外 API 服务端
     */
    public DatalakeServer(
            PipelineManager pipelineManager,
            PipelineEngine pipelineEngine,
            DispatcherProvider dispatcher,
            SinkManager sinkManager,
            SubscriberManager subscriberManager,
            CollectorManager collectorManager,
            OffsetFlow offsetFlow,
            Server apiServer) {
        this.pipelineManager = pipelineManager;
        this.pipelineEngine = pipelineEngine;
        this.dispatcher = dispatcher;
        this.sinkManager = sinkManager;
        this.subscriberManager = subscriberManager;
        this.collectorManager = collectorManager;
        this.offsetFlow = offsetFlow;
        this.apiServer = apiServer;
        if (collectorManager != null) {
            // 采集器统一走管线：事件到达后由引擎分发到 DSL 声明的 Sink
            collectorManager.setHandler(pipelineEngine::execute);
        }
    }

    /**
     * 启动 数据湖 服务
     */
    public void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        log.info("[datalake-server] DatalakeServer 启动中");
        sinkManager.start();
        subscriberManager.start();
        if (collectorManager != null) {
            collectorManager.start();
        }
        if (apiServer != null) {
            apiServer.start();
        }
        log.info("[datalake-server] DatalakeServer 启动完成");
    }

    /**
     * 停止 数据湖 服务
     */
    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        log.info("[datalake-server] DatalakeServer 停止中");
        if (apiServer != null) {
            apiServer.stop();
        }
        if (collectorManager != null) {
            collectorManager.stop();
        }
        subscriberManager.stop();
        sinkManager.stop();
        if (dispatcher != null) {
            dispatcher.close();
        }
        if (offsetFlow != null) {
            offsetFlow.close();
        }
        log.info("[datalake-server] DatalakeServer 已停止");
    }

    /**
     * 返回 pipeline管理器
     * @return 获取pipeline管理器的结果
     */
    public PipelineManager getPipelineManager() {
        return pipelineManager;
    }

    /**
     * 返回 pipelineengine
     * @return 获取pipelineengine的结果
     */
    public PipelineEngine getPipelineEngine() {
        return pipelineEngine;
    }

    /**
     * 返回位点管理器。
     *
     * <p>订阅器（如 HTTP 推送）需要它记录「消费成功才推进」的位点；
     * 由宿主创建订阅器时复用同一实例，不要各自新建——分开的位点会让
     * 同一条数据被两个订阅器独立计数。</p>
     *
     * @return 位点管理器
     */
    public OffsetFlow getOffsetFlow() {
        return offsetFlow;
    }

    /**
     * 返回 sink 管理器
     * @return 获取sink管理器的结果
     */
    public SinkManager getSinkManager() {
        return sinkManager;
    }

    /**
     * 返回订阅管理器
     * @return 获取订阅管理器的结果
     */
    public SubscriberManager getSubscriberManager() {
        return subscriberManager;
    }

    /**
     * 返回被动采集器管理器
     *
     * @return 采集器管理器；未注入时为 null
     */
    public CollectorManager getCollectorManager() {
        return collectorManager;
    }
}
