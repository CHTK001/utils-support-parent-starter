package com.chua.datalake.support.server;

import com.chua.chronicle.support.dispatcher.ChronicleDispatcherProvider;
import com.chua.common.support.concurrent.dispatcher.DispatcherConfig;
import com.chua.common.support.concurrent.dispatcher.DispatcherProvider;
import com.chua.common.support.concurrent.offset.OffsetFlow;
import com.chua.common.support.network.server.Server;
import com.chua.common.support.objects.ObjectContext;
import com.chua.common.support.osgi.OsgiLauncher;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.datalake.support.engine.DefaultPipelineEngine;
import com.chua.datalake.support.executor.DatalakeExecutorManager;
import com.chua.datalake.support.lookup.ObjectContextServiceLookup;
import com.chua.datalake.support.lookup.OsgiServiceLookup;
import com.chua.datalake.support.lookup.ServiceLookup;
import com.chua.datalake.support.lookup.SpiServiceLookup;
import com.chua.datalake.support.manager.CollectorManager;
import com.chua.datalake.support.manager.SinkManager;
import com.chua.datalake.support.manager.SubscriberManager;
import com.chua.datalake.support.pipeline.DefaultPipelineManager;
import com.chua.datalake.support.spi.pipeline.PipelineEngine;
import com.chua.datalake.support.spi.pipeline.PipelineManager;
import com.chua.datalake.support.spi.sink.DataSink;
import com.chua.starter.datasync.DataSyncServer;
import com.chua.starter.datasync.DefaultDataSyncServer;
import lombok.extern.slf4j.Slf4j;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 数据湖服务端 构建器。
 *
 * <p>对外提供链式构建入口，统一注入依赖项。一旦 {@link #dataSyncServer(DataSyncServer)}
 * 被调用，构建时会自动把 数据同步 调度器的 执行器管理器 替换为 数据湖执行器管理器。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
public class DatalakeServerBuilder {

    /**
     * 管线配置管理器
     */
    private PipelineManager pipelineManager;

    /**
     * sink 注册表
     */
    private final Map<String, DataSink> sinkRegistry = new ConcurrentHashMap<>();

    /**
     * 编程注册的被动采集器（需要构造参数的实现）
     */
    private final java.util.List<com.chua.datalake.support.spi.collection.PassiveCollector> collectors =
            new java.util.ArrayList<>();

    /**
     * 外部注入的 数据同步服务端
     */
    private DataSyncServer dataSyncServer;

    /**
     * 编排决策客户端（宿主装配的 ai 决策渠道）；未注入时决策段 fail-closed。
     */
    private com.chua.common.support.ai.chat.DecisionsClient decisionsClient;

    /**
     * dispatcher提供者 实例
     */
    private DispatcherProvider dispatcher;

    /**
     * Chronicle 共享目录（用于跨进程通信）
     */
    private String dataPath;

    /**
     * 偏移量 门面
     */
    private OffsetFlow offsetFlow;

    /**
     * 索引（订阅位点）文件根目录；未设置时走 {@code datalake.offset.base-path} 系统属性
     * 或临时目录下的 {@code datalake/offset}。部署机应显式指向持久目录，避免重启丢位点。
     */
    private java.nio.file.Path offsetBasePath;

    /**
     * 宿主注入的 API 服务端；未注入时构建结果为空，数据湖服务本身不监听任何端口
     */
    private Server apiServer;

    /**
     * 服务查找器：OSGi / ObjectContext / Spring / SPI；未注入时用 SPI
     */
    private ServiceLookup serviceLookup;

    /**
     * 私有构造，强制使用 {@link #builder()} 创建。
     */
    private DatalakeServerBuilder() {
    }

    /**
     * 创建构建器实例
     *
     * @return 新构建器
     */
    public static DatalakeServerBuilder builder() {
        return new DatalakeServerBuilder();
    }

    /**
     * 设置管线管理器
     *
     * @param pipelineManager 管线管理器实例
     * @return 当前构建器
     */
    public DatalakeServerBuilder pipelineManager(PipelineManager pipelineManager) {
        this.pipelineManager = pipelineManager;
        return this;
    }

    /**
     * 注册单个 sink
     *
     * @param sink 待注册的 sink
     * @return 当前构建器
     */
    public DatalakeServerBuilder registerSink(DataSink sink) {
        this.sinkRegistry.put(sink.type(), sink);
        return this;
    }

    /**
     * 批量注册 sink
     *
     * @param sinks sink 集合
     * @return 当前构建器
     */
    public DatalakeServerBuilder sinks(Map<String, DataSink> sinks) {
        this.sinkRegistry.putAll(sinks);
        return this;
    }

    /**
     * 编程注册一个被动采集器（需要构造参数的实现，如 Debezium/MQTT）。
     *
     * @param collector 采集器
     * @return 当前构建器
     */
    public DatalakeServerBuilder collector(com.chua.datalake.support.spi.collection.PassiveCollector collector) {
        if (collector != null) {
            this.collectors.add(collector);
        }
        return this;
    }

    /**
     * 批量注册被动采集器。
     *
     * @param collectors 采集器集合
     * @return 当前构建器
     */
    public DatalakeServerBuilder collectors(
            java.util.Collection<com.chua.datalake.support.spi.collection.PassiveCollector> collectors) {
        if (collectors != null) {
            this.collectors.addAll(collectors);
        }
        return this;
    }

    /**
     * 注入 数据同步服务端
     *
     * @param dataSyncServer 数据同步服务端 实例
     * @return 当前构建器
     */
    /**
     * 注入编排决策客户端（宿主已装配的 ai 决策渠道）。
     *
     * @param decisionsClient 决策客户端，可为 null（未装配时决策段 fail-closed）
     * @return 当前构建器
     */
    public DatalakeServerBuilder decisionsClient(com.chua.common.support.ai.chat.DecisionsClient decisionsClient) {
        this.decisionsClient = decisionsClient;
        return this;
    }

    /**
     * 指定索引（订阅位点）文件根目录。
     *
     * @param offsetBasePath 位点根目录，可为 null（回落系统属性/默认临时目录）
     * @return 当前构建器
     */
    public DatalakeServerBuilder offsetBasePath(java.nio.file.Path offsetBasePath) {
        this.offsetBasePath = offsetBasePath;
        return this;
    }

    public DatalakeServerBuilder dataSyncServer(DataSyncServer dataSyncServer) {
        this.dataSyncServer = dataSyncServer;
        return this;
    }

    /**
     * 设置 Chronicle 共享目录
     *
     * @param dataPath 数据路径
     * @return 当前构建器
     */
    public DatalakeServerBuilder dataPath(String dataPath) {
        this.dataPath = dataPath;
        return this;
    }

    /**
     * 注入自定义 API 服务端
     *
     * @param apiServer API 服务端 实例
     * @return 当前构建器
     */
    public DatalakeServerBuilder apiServer(Server apiServer) {
        this.apiServer = apiServer;
        return this;
    }

    /**
     * 注入服务查找器。
     *
     * <p>传 {@code OsgiServiceLookup} 支持运行时安装/卸载；传 Spring 侧实现则从
     * {@code ListableBeanFactory} 取采集器 Bean；不注入时默认走 SPI。</p>
     *
     * @param serviceLookup 服务查找器
     * @return 当前构建器
     */
    public DatalakeServerBuilder serviceLookup(ServiceLookup serviceLookup) {
        this.serviceLookup = serviceLookup;
        return this;
    }

    /**
     * 使用 OSGi 服务注册表发现采集器。
     *
     * @param launcher OSGi 启动器
     * @return 当前构建器
     */
    public DatalakeServerBuilder osgiLauncher(OsgiLauncher launcher) {
        this.serviceLookup = new OsgiServiceLookup(launcher);
        return this;
    }

    /**
     * 使用轻量 IoC 容器发现采集器。
     *
     * @param context 对象容器
     * @return 当前构建器
     */
    public DatalakeServerBuilder objectContext(ObjectContext context) {
        this.serviceLookup = new ObjectContextServiceLookup(context);
        return this;
    }

    /**
     * 构建 数据湖服务端 实例
     *
     * @return 已配置的服务器
     */
    public DatalakeServer build() {
        if (pipelineManager == null) {
            pipelineManager = new DefaultPipelineManager();
        }
        if (dispatcher == null) {
            String path = dataPath != null ? dataPath : "datalake-dispatch";
            DispatcherConfig cfg = DispatcherConfig.builder().dataPath(path).build();
            dispatcher = new ChronicleDispatcherProvider(cfg);
        }
        dispatcher.start();
        if (offsetFlow == null) {
            if (offsetBasePath != null) {
                offsetFlow = OffsetFlow.of(com.chua.common.support.concurrent.offset.OffsetConfig.createDefault()
                        .setBasePath(offsetBasePath)).start();
            } else {
                offsetFlow = OffsetFlow.create().start();
            }
        }

        // SPI Sink 必须先于引擎与执行器装配：构建期内即可能被执行的管线要看到全量 Sink，
        // 未解析到的类型不会进编译缓存，晚注册的 Sink 下次执行才生效
        ServiceProvider<DataSink> sinkProvider = ServiceProvider.of(DataSink.class);
        for (String ext : sinkProvider.getExtensions()) {
            DataSink sink = sinkProvider.getNewExtension(ext);
            if (sink != null) {
                sinkRegistry.putIfAbsent(sink.type(), sink);
            }
        }

        var pipelineEngine = new DefaultPipelineEngine(
                pipelineManager,
                sinkRegistry,
                dispatcher,
                null,
                decisionsClient);

        SinkManager sinkManager = new SinkManager(sinkRegistry);
        SubscriberManager subscriberManager = new SubscriberManager();
        CollectorManager collectorManager = new CollectorManager(
                serviceLookup != null ? serviceLookup : new SpiServiceLookup());
        for (com.chua.datalake.support.spi.collection.PassiveCollector collector : collectors) {
            collectorManager.register(collector);
        }

        if (dataSyncServer instanceof DefaultDataSyncServer) {
            DefaultDataSyncServer defaultServer = (DefaultDataSyncServer) dataSyncServer;
            DatalakeExecutorManager execMgr = new DatalakeExecutorManager();
            execMgr.setPipelineEngine(null, pipelineEngine, sinkRegistry);
            execMgr.setDispatcherProvider(dispatcher);
            defaultServer.setExecutorManager(execMgr);
            log.info("[datalake-server] 已注入 DatalakeExecutorManager 到 DataSyncServer，共享 DispatcherProvider");
        }

        // 不默认开设 API 端口：本库不登记任何路由，自建监听只会暴露一个全 404 的端口，
        // 并可能因端口占用导致整个数据湖服务起不来。需要 HTTP 面时由 apiServer(Server) 注入。
        return new DatalakeServer(
                pipelineManager,
                pipelineEngine,
                dispatcher,
                sinkManager,
                subscriberManager,
                collectorManager,
                offsetFlow,
                apiServer);
    }
}
