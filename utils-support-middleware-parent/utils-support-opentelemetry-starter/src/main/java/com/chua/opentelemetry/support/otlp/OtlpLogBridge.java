package com.chua.opentelemetry.support.otlp;

import com.chua.common.support.apm.OtnlQuery;
import com.chua.common.support.apm.OtnlTag;
import com.chua.common.support.apm.model.OtnlLogRecord;
import com.chua.common.support.utils.StringUtils;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;

/**
 * 日志 → 链路 的收敛入口（OTLP 日志）。
 *
 * <p>一次采集做三件事，缺一不可：</p>
 * <ol>
 *   <li><b>补链路上下文</b>：从 OTel 当前 {@link SpanContext} 取 {@code traceId}/{@code spanId}，
 *       让这条日志能挂到正在执行的那条链路上——没有它，日志页与链路页永远是两份数据；</li>
 *   <li><b>进本地缓冲</b>：{@link OtlpLogStore} 供 {@code OtnlEngine.logs()} 就地查询，
 *       没装 OTLP 后端时也能在链路详情里看到日志；</li>
 *   <li><b>异步外发</b>：配置了 {@code plugin.logger.opentelemetry.endpoint} 时投递到 {@code /v1/logs}，
 *       有界队列满了直接丢弃并计数，绝不阻塞业务线程。</li>
 * </ol>
 *
 * <p><b>为什么是静态入口</b>：日志采集方（logback appender / 过滤器）在任意线程被调用，
 * 拿不到 Spring 依赖注入；用静态持有实例，未安装时退化为纯内存/无操作，不改变宿主行为。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
public final class OtlpLogBridge {

    /**
     * 单例
     */
    private static volatile OtlpLogBridge instance;

    /**
     * 引用计数：进程内多个 {@code OpenTelemetryClient} 共用同一桥时，
     * 任一客户端单独关闭不应把另一个还在用的桥拆掉；计数归零才真正关闭。
     * 仅受 {@code synchronized} 方法内的静态读写保护，不单独用原子类以免和装配状态撕裂。
     */
    private static int refCount;

    /**
     * 本地缓冲
     */
    private final OtlpLogStore store;

    /**
     * 外发器，可为 null（未配置端点）
     */
    private final OtlpLogExporter exporter;

    /**
     * 待发送队列
     */
    private final BlockingQueue<OtlpLogData> queue;

    /**
     * 发送线程
     */
    private final Thread worker;

    /**
     * 关闭标记
     */
    private final AtomicBoolean closed = new AtomicBoolean(false);

    /**
     * 队列满丢弃计数
     */
    private final LongAdder dropped = new LongAdder();

    /**
     * 已导出记录数
     */
    private final LongAdder exported = new LongAdder();

    /**
     * 服务名
     */
    private final String serviceName;

    /**
     * 实例名
     */
    private final String instanceName;

    /**
     * 单批上限
     */
    private static final int BATCH_SIZE = 256;

    /**
     * 构造收敛器。
     *
     * @param store        本地缓冲
     * @param exporter     外发器，可为 null
     * @param serviceName  服务名
     * @param instanceName 实例名
     * @param queueSize    队列容量
     */
    private OtlpLogBridge(OtlpLogStore store, OtlpLogExporter exporter,
                          String serviceName, String instanceName, int queueSize) {
        this.store = store;
        this.exporter = exporter;
        this.serviceName = serviceName == null ? "unknown-service" : serviceName;
        this.instanceName = instanceName;
        this.queue = new ArrayBlockingQueue<>(Math.max(64, queueSize));
        this.worker = exporter == null ? null : startWorker();
    }

    /**
     * 安装（引用计数复用）：进程内多客户端共用同一个桥。
     *
     * <p>同 {@code serviceName + instanceName} 再次安装时直接复用现有实例并 +1，
     * 不替换、不关旧桥——旧实现的「替换并关旧」会让先建客户端的日志出口断掉，
     * 而新客户端关时又会把后建者的桥一并拆掉。配置不同（服务/实例名不同）时
     * 仍按最后一次安装为准并关旧桥，与旧语义一致。</p>
     *
     * @param setting      设置，可为 null（只保留本地缓冲）
     * @param serviceName  服务名
     * @param instanceName 实例名
     * @return 安装后（或复用）的实例
     */
    public static synchronized OtlpLogBridge install(OtlpSetting setting, String serviceName, String instanceName) {
        OtlpLogBridge reuse = instance;
        if (reuse != null && !reuse.closed.get()
                && java.util.Objects.equals(reuse.serviceName, serviceName)
                && java.util.Objects.equals(reuse.instanceName, instanceName)) {
            refCount++;
            return reuse;
        }
        OtlpLogExporter exporter = setting == null || !setting.usable() ? null : new OtlpLogExporter(setting);
        OtlpLogBridge created = new OtlpLogBridge(new OtlpLogStore(OtlpLogStore.DEFAULT_CAPACITY),
                exporter, serviceName, instanceName, 4096);
        OtlpLogBridge old = instance;
        instance = created;
        refCount = 1;
        if (old != null) {
            old.close();
        }
        return created;
    }

    /**
     * 释放一次引用（{@link OpenTelemetryClient} 关闭时调用）。
     * <p>引用归零才真正卸载并关闭；仍有其他客户端在用时保持桥存活。
     * 无安装时为 no-op。</p>
     */
    public static synchronized void release() {
        if (instance == null) {
            return;
        }
        if (refCount > 1) {
            refCount--;
            return;
        }
        refCount = 0;
        OtlpLogBridge old = instance;
        instance = null;
        old.close();
    }

    /**
     * 强制卸载（无条件）：清引用并关闭当前桥。
     * <p>供测试与进程级强制收尾；业务关闭走 {@link #release()}。</p>
     */
    public static synchronized void uninstall() {
        refCount = 0;
        OtlpLogBridge old = instance;
        instance = null;
        if (old != null) {
            old.close();
        }
    }

    /**
     * 当前实例。
     *
     * @return 实例；未安装返回 null
     */
    public static OtlpLogBridge get() {
        return instance;
    }

    /**
     * 统一的日志入口；未安装时静默丢弃（不改变宿主日志行为）。
     *
     * @param level      级别
     * @param loggerName 日志器名
     * @param message    正文
     * @param error      异常，可为 null
     */
    public static void log(String level, String loggerName, String message, Throwable error) {
        OtlpLogBridge current = instance;
        if (current == null) {
            return;
        }
        current.accept(level, loggerName, message, error);
    }

    /**
     * 带显式链路 ID 的日志入口。
     *
     * <p>异步线程（线程池、定时任务）里 {@code Span.current()} 往往为空，但日志框架的 MDC
     * 仍带着请求线程留下的 traceId/spanId。由采集方把 MDC 里的 ID 传进来，才能保持关联；
     * 传空则回落到当前 Span。</p>
     *
     * @param level      级别
     * @param loggerName 日志器名
     * @param message    正文
     * @param traceId    链路 ID（MDC），可空
     * @param spanId     Span ID（MDC），可空
     * @param error      异常，可为 null
     */
    public static void log(String level, String loggerName, String message,
                           String traceId, String spanId, Throwable error) {
        OtlpLogBridge current = instance;
        if (current == null) {
            return;
        }
        current.accept(level, loggerName, message, traceId, spanId, error);
    }

    /**
     * 记录一条日志。
     *
     * @param level      级别
     * @param loggerName 日志器名
     * @param message    正文
     * @param error      异常，可为 null
     */
    public void accept(String level, String loggerName, String message, Throwable error) {
        accept(level, loggerName, message, null, null, error);
    }

    /**
     * 记录一条日志（可显式指定链路 ID）。
     *
     * @param level      级别
     * @param loggerName 日志器名
     * @param message    正文
     * @param traceId    链路 ID，可空（空则取当前 Span）
     * @param spanId     Span ID，可空（空则取当前 Span）
     * @param error      异常，可为 null
     */
    public void accept(String level, String loggerName, String message,
                       String traceId, String spanId, Throwable error) {
        if (closed.get()) {
            return;
        }
        String finalTraceId = traceId;
        String finalSpanId = spanId;
        if (StringUtils.isBlank(finalTraceId)) {
            SpanContext context = Span.current().getSpanContext();
            if (context != null && context.isValid()) {
                finalTraceId = context.getTraceId();
                finalSpanId = context.getSpanId();
            }
        }
        List<OtlpLogData.KeyValue> attributes = new ArrayList<>(2);
        if (error != null) {
            attributes.add(new OtlpLogData.KeyValue("error.type", error.getClass().getName()));
            String text = error.getMessage();
            if (StringUtils.isNotBlank(text)) {
                attributes.add(new OtlpLogData.KeyValue("error.message", abbreviate(text)));
            }
        }
        OtlpLogData record = new OtlpLogData(System.currentTimeMillis(),
                StringUtils.isBlank(level) ? "INFO" : level,
                loggerName, message == null ? "" : message,
                finalTraceId, finalSpanId, serviceName, instanceName, null, attributes);
        store.add(record);
        if (exporter != null && !queue.offer(record)) {
            dropped.increment();
        }
    }

    /**
     * 本地查询（供 {@code OtnlEngine.logs()}）。
     *
     * @param query 查询条件
     * @return Otnl 日志模型
     */
    public List<OtnlLogRecord> records(OtnlQuery query) {
        List<OtlpLogData> matched = store.query(query);
        List<OtnlLogRecord> result = new ArrayList<>(matched.size());
        for (OtlpLogData log : matched) {
            List<OtnlTag> tags = new ArrayList<>();
            if (log.loggerName() != null) {
                tags.add(OtnlTag.of("logger", log.loggerName()));
            }
            if (log.spanId() != null) {
                tags.add(OtnlTag.of("spanId", log.spanId()));
            }
            for (OtlpLogData.KeyValue kv : log.attributes()) {
                tags.add(OtnlTag.of(kv.key(), kv.value()));
            }
            result.add(new OtnlLogRecord(log.timestamp(), log.serviceName(), log.instanceName(),
                    log.endpointName(), log.traceId(), log.level(), "text/plain", log.message(), tags));
        }
        return result;
    }

    /**
     * 已导出条数。
     *
     * @return 条数
     */
    public long exportedCount() {
        return exported.sum();
    }

    /**
     * 队列满丢弃条数。
     *
     * @return 条数
     */
    public long droppedCount() {
        return dropped.sum();
    }

    /**
     * 是否配置了外发。
     *
     * @return 配置返回 true
     */
    public boolean exporting() {
        return exporter != null;
    }

    /**
     * 启动发送线程（守护线程 + 有界队列，慢后端不拖累业务）。
     *
     * @return 线程
     */
    private Thread startWorker() {
        Thread thread = new Thread(() -> {
            List<OtlpLogData> batch = new ArrayList<>(BATCH_SIZE);
            while (!closed.get()) {
                try {
                    OtlpLogData first = queue.poll(500, TimeUnit.MILLISECONDS);
                    if (first == null) {
                        continue;
                    }
                    batch.clear();
                    batch.add(first);
                    queue.drainTo(batch, BATCH_SIZE - 1);
                    if (exporter.export(batch)) {
                        exported.add(batch.size());
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (Throwable e) {
                    log.debug("[OTLP] 日志发送循环异常: {}", e.toString());
                }
            }
        }, "otlp-log-exporter");
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    /**
     * 关闭：冲刷残余队列并停线程。
     */
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        if (worker != null) {
            worker.interrupt();
        }
        if (exporter != null) {
            List<OtlpLogData> rest = new ArrayList<>();
            queue.drainTo(rest, BATCH_SIZE);
            if (!rest.isEmpty() && exporter.export(rest)) {
                exported.add(rest.size());
            }
            exporter.close();
        }
    }

    /**
     * 截断异常正文，避免一条日志把报文撑爆。
     *
     * @param text 原文
     * @return 截断结果
     */
    private static String abbreviate(String text) {
        return text.length() <= 512 ? text : text.substring(0, 512) + "...";
    }

    /**
     * 便捷构造标签表（用于扩展）。
     *
     * @param pairs key/value 交替
     * @return 只读表
     */
    public static Map<String, String> tags(String... pairs) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            map.put(pairs[i], pairs[i + 1]);
        }
        return Map.copyOf(map);
    }
}
