package com.chua.datalake.support.collector;

import com.chua.common.support.lang.json.Json;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.task.script.ScriptFlow;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.collection.ActiveCollector;
import com.chua.datalake.support.spi.collection.DataHandler;
import lombok.extern.slf4j.Slf4j;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 脚本主动采集器：按固定间隔执行一个脚本，把脚本返回值当作一批行投递给管线。
 *
 * <p>适用于「没有现成 SPI 实现」的拉取型数据源（HTTP 接口、命令行输出、临时爬取等）：
 * 脚本返回 JSON 数组 / 集合，元素为对象即一行；返回对象按单行处理，返回字符串且像 JSON
 * 就解析，否则包成 {@code {"value": 原文}}。</p>
 *
 * <p>脚本引擎走 {@link ScriptFlow}（SPI {@code ScriptProvider}），宿主装了哪个引擎就能用哪个，
 * 本模块不绑定具体引擎。</p>
 *
 * <p>典型用法：</p>
 * <pre>{@code
 * ScriptActiveCollector collector = new ScriptActiveCollector();
 * collector.configure(Map.of(
 *         "engine", "groovy",
 *         "script", "/opt/datalake/fetch-orders.groovy",
 *         "source", "orders-api",
 *         "interval", "30000"));
 * collector.registerMapping("orders-api", "orders-pipeline");
 * collector.setHandler(engine::execute);
 * collector.start(0);
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("script")
public class ScriptActiveCollector implements ActiveCollector,
        com.chua.datalake.support.spi.collection.ConfigurableCollector {

    /**
     * 协议名。
     */
    public static final String PROTOCOL = "SCRIPT";

    /**
     * 默认执行间隔（毫秒）。
     */
    public static final long DEFAULT_INTERVAL_MILLIS = 60_000L;

    /**
     * 默认脚本引擎。
     */
    public static final String DEFAULT_ENGINE = "groovy";

    private volatile String engine = DEFAULT_ENGINE;

    private volatile String scriptPath;

    private volatile String source = "script";

    private volatile long intervalMillis = DEFAULT_INTERVAL_MILLIS;

    private volatile boolean running;

    private volatile DataHandler handler;

    private volatile ScriptFlow flow;

    private volatile ScheduledExecutorService scheduler;

    private final Map<String, String> topicToPipeline = new ConcurrentHashMap<>();

    private final Set<String> subscribedTopics = new CopyOnWriteArraySet<>();

    private final AtomicLong tickCount = new AtomicLong();

    private final AtomicLong eventCount = new AtomicLong();

    private final AtomicLong failureCount = new AtomicLong();

    private final AtomicLong skippedCount = new AtomicLong();

    /**
     * 已产出的行数（含被丢弃/未绑定而跳过的行）。
     *
     * <p>服务级运行时把各采集器 status 里的 {@code received}/{@code delivered} 累加成
     * 卡片上的「收 / 投」，脚本采集器必须报这两个键，否则主动实例永远显示 0/0。</p>
     */
    private final AtomicLong receivedCount = new AtomicLong();

    private volatile String lastError;

    /**
     * 采集模式：{@code script}（纯脚本，返回值即数据）或 {@code bean}（脚本转 bean，实例一次、按方法取数）。
     */
    public static final String MODE_SCRIPT = "script";

    /**
     * 脚本转 bean 模式。
     */
    public static final String MODE_BEAN = "bean";

    private volatile String mode = MODE_SCRIPT;

    /**
     * bean 模式下缓存的脚本实例（脚本只执行一次，之后每轮调用它的取数方法）。
     */
    private volatile Object bean;

    /**
     * 无参构造（SPI 反射实例化用），参数用 {@link #configure(Map)} 或 setter 给。
     */
    public ScriptActiveCollector() {
    }

    /**
     * 全参构造。
     *
     * @param engine         脚本引擎名（groovy / js / python …）
     * @param scriptPath     脚本文件路径
     * @param source         源标识（用于源→管线映射）
     * @param intervalMillis 执行间隔（毫秒），≤0 用默认值
     */
    public ScriptActiveCollector(String engine, String scriptPath, String source, long intervalMillis) {
        this.engine = blank(engine) ? DEFAULT_ENGINE : engine;
        this.scriptPath = scriptPath;
        this.source = blank(source) ? "script" : source;
        this.intervalMillis = intervalMillis <= 0 ? DEFAULT_INTERVAL_MILLIS : intervalMillis;
    }

    /**
     * 按配置表设置参数（对应 {@code DlServiceDefinition.CollectorSpec#config}）。
     *
     * @param config 支持 engine / script / source / interval / intervalMillis
     */
    public void configure(Map<String, Object> config) {
        if (config == null || config.isEmpty()) {
            return;
        }
        Object value = config.get("engine");
        if (value != null && !blank(String.valueOf(value))) {
            this.engine = String.valueOf(value);
        }
        value = config.get("script");
        if (value == null) {
            value = config.get("scriptPath");
        }
        if (value != null && !blank(String.valueOf(value))) {
            this.scriptPath = String.valueOf(value);
        }
        value = config.get("source");
        if (value != null && !blank(String.valueOf(value))) {
            this.source = String.valueOf(value);
        }
        value = config.get("mode");
        if (value != null && !blank(String.valueOf(value))) {
            this.mode = normalizeMode(String.valueOf(value));
        }
        value = config.get("interval");
        if (value == null) {
            value = config.get("intervalMillis");
        }
        if (value != null) {
            try {
                long millis = Long.parseLong(String.valueOf(value));
                if (millis > 0) {
                    this.intervalMillis = millis;
                }
            } catch (NumberFormatException e) {
                log.warn("[datalake-script] interval 不是整数，忽略: {}", value);
            }
        }
    }

    @Override
    public String protocol() {
        return PROTOCOL;
    }

    @Override
    public int defaultPort() {
        return 0;
    }

    @Override
    public void start(int port) {
        if (running) {
            return;
        }
        if (blank(scriptPath)) {
            throw new IllegalStateException("脚本采集器缺少 script 配置");
        }
        Path path = Path.of(scriptPath);
        if (!Files.isRegularFile(path)) {
            throw new IllegalStateException("脚本文件不存在: " + scriptPath);
        }
        flow = openFlow(engine);
        bean = null;
        running = true;
        scheduler = new java.util.concurrent.ScheduledThreadPoolExecutor(1, new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread thread = new Thread(r, "datalake-script-collector");
                thread.setDaemon(true);
                return thread;
            }
        });
        scheduler.scheduleWithFixedDelay(this::tickQuietly, 0L, intervalMillis, TimeUnit.MILLISECONDS);
        log.info("[datalake-script] 脚本采集器已启动: engine={}, script={}, interval={}ms",
                engine, scriptPath, intervalMillis);
    }

    /**
     * 打开脚本引擎：按原样取名，取不到再按小写重试。
     *
     * <p>`/spi?kind=script` 返回的引擎名是大写（`GROOVY`），而当前仓库的
     * `ScriptFlow.of` 走的是区分大小写的按名查找——直接透传会让「引擎装了却报未找到」，
     * 前端下拉选出来的值正好是大写，所以这里必须兜一层。</p>
     *
     * @param engineName 引擎名
     * @return 脚本流程
     */
    private static ScriptFlow openFlow(String engineName) {
        try {
            return ScriptFlow.of(engineName);
        } catch (RuntimeException original) {
            String lower = engineName == null ? null : engineName.trim().toLowerCase(java.util.Locale.ROOT);
            if (lower != null && !lower.equals(engineName)) {
                try {
                    return ScriptFlow.of(lower);
                } catch (RuntimeException ignored) {
                    // 回落到原始异常，保留调用方看到的引擎名
                }
            }
            throw original;
        }
    }

    @Override
    public void stop() {
        running = false;
        ScheduledExecutorService current = scheduler;
        scheduler = null;
        if (current != null) {
            current.shutdownNow();
        }
        log.info("[datalake-script] 脚本采集器已停止: events={}, failures={}", eventCount.get(), failureCount.get());
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public void registerMapping(String topic, String pipelineId) {
        if (blank(topic) || blank(pipelineId)) {
            return;
        }
        topicToPipeline.put(topic, pipelineId);
        subscribedTopics.add(topic);
    }

    @Override
    public void unregisterMapping(String topic) {
        if (blank(topic)) {
            return;
        }
        topicToPipeline.remove(topic);
        subscribedTopics.remove(topic);
    }

    @Override
    public Map<String, String> getMappings() {
        return Map.copyOf(topicToPipeline);
    }

    @Override
    public Set<String> subscribedTopics() {
        return Set.copyOf(subscribedTopics);
    }

    @Override
    public void setHandler(DataHandler handler) {
        this.handler = handler;
    }

    @Override
    public Map<String, Object> getStatus() {
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("protocol", PROTOCOL);
        status.put("running", running);
        status.put("engine", engine);
        status.put("mode", mode);
        status.put("beanClass", bean == null ? null : bean.getClass().getName());
        status.put("script", scriptPath);
        status.put("source", source);
        status.put("intervalMillis", intervalMillis);
        status.put("mappings", Map.copyOf(topicToPipeline));
        status.put("ticks", tickCount.get());
        status.put("eventCount", eventCount.get());
        // 服务卡片「收 / 投」直接累加这两个键（与被动采集器同口径）
        status.put("received", receivedCount.get());
        status.put("delivered", eventCount.get());
        status.put("failureCount", failureCount.get());
        status.put("skippedCount", skippedCount.get());
        status.put("lastError", lastError);
        return status;
    }

    /**
     * 单轮执行：异常不外抛，避免打断调度。
     */
    private void tickQuietly() {
        if (!running) {
            return;
        }
        try {
            tick();
        } catch (Throwable t) {
            failureCount.incrementAndGet();
            lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
            log.warn("[datalake-script] 脚本执行失败: {}", t.getMessage());
        }
    }

    /**
     * 执行脚本并投递结果。
     *
     * <p>两种模式：{@code script} 每轮执行脚本、返回值即数据；{@code bean} 只在首轮执行脚本
     * 得到一个 bean（Supplier/Callable/collect 方法），之后每轮调用它取数。</p>
     */
    private void tick() {
        tickCount.incrementAndGet();
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("source", source);
        context.put("tick", tickCount.get());
        context.put("timestamp", System.currentTimeMillis());
        List<Map<String, Object>> rows = MODE_BEAN.equals(mode)
                ? fetchFromBean(context)
                : toRows(executeScript(context));
        if (rows.isEmpty()) {
            return;
        }
        receivedCount.addAndGet(rows.size());
        String pipelineId = resolvePipeline();
        if (pipelineId == null) {
            skippedCount.addAndGet(rows.size());
            log.debug("[datalake-script] 未绑定管线，跳过 {} 行: source={}", rows.size(), source);
            return;
        }
        DataHandler target = handler;
        if (target == null) {
            skippedCount.addAndGet(rows.size());
            log.warn("[datalake-script] 未注入 DataHandler，跳过 {} 行", rows.size());
            return;
        }
        long now = System.currentTimeMillis();
        for (Map<String, Object> row : rows) {
            try {
                DataEnvelope envelope = new DataEnvelope(new LinkedHashMap<>(row));
                envelope.setPipelineId(pipelineId);
                envelope.setTimestamp(now);
                envelope.setTopics(Set.of(PROTOCOL.toLowerCase()));
                envelope.setTraceId("script-" + (eventCount.get() + 1));
                envelope.addTrace("[Script] source=" + source + ", mode=" + mode);
                target.handle(pipelineId, envelope);
                eventCount.incrementAndGet();
            } catch (Throwable t) {
                failureCount.incrementAndGet();
                lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
                log.warn("[datalake-script] 行投递失败: {}", t.getMessage());
            }
        }
    }

    /**
     * 执行一次脚本。
     *
     * @param context 上下文
     * @return 脚本返回值
     */
    private Object executeScript(Map<String, Object> context) {
        ScriptFlow current = flow;
        return current == null ? null : current.execute(Path.of(scriptPath), context);
    }

    /**
     * bean 模式取数：首轮执行脚本拿到 bean，之后每轮调用它的取数方法。
     *
     * @param context 上下文
     * @return 行列表
     */
    private List<Map<String, Object>> fetchFromBean(Map<String, Object> context) {
        Object current = bean;
        if (current == null) {
            current = executeScript(context);
            if (current == null) {
                throw new IllegalStateException("bean 模式下脚本未返回任何对象");
            }
            bean = current;
            log.info("[datalake-script] bean 已创建: {}", current.getClass().getName());
        }
        return toRows(invokeBean(current, context));
    }

    /**
     * 调用 bean 的取数入口：Supplier / Callable / collect|fetch|poll|rows 方法。
     *
     * @param target  bean 实例
     * @param context 上下文
     * @return 取数结果
     */
    private static Object invokeBean(Object target, Map<String, Object> context) {
        if (target instanceof java.util.function.Supplier<?> supplier) {
            return supplier.get();
        }
        if (target instanceof java.util.concurrent.Callable<?> callable) {
            try {
                return callable.call();
            } catch (Exception e) {
                throw new IllegalStateException("bean 取数失败: " + e.getMessage(), e);
            }
        }
        for (String name : new String[]{"collect", "fetch", "poll", "rows"}) {
            java.lang.reflect.Method method = com.chua.common.support.reflection.ReflectUtils
                    .findMethod(target.getClass(), name, Map.class);
            if (method == null) {
                method = com.chua.common.support.reflection.ReflectUtils
                        .findMethod(target.getClass(), name);
            }
            if (method == null) {
                continue;
            }
            com.chua.common.support.reflection.ReflectUtils.setAccessibleAccessible(method);
            try {
                return method.getParameterCount() == 1
                        ? method.invoke(target, context)
                        : method.invoke(target);
            } catch (Exception e) {
                throw new IllegalStateException("bean 方法 " + name + " 调用失败: " + e.getMessage(), e);
            }
        }
        throw new IllegalStateException("bean 模式要求脚本返回 Supplier/Callable 或提供 "
                + "collect/fetch/poll/rows 方法，实际类型: " + target.getClass().getName());
    }

    /**
     * 归一采集模式：{@code glue}/{@code bean} → bean，其它 → script。
     *
     * @param value 配置值
     * @return 归一后的模式
     */
    private static String normalizeMode(String value) {
        String normalized = value == null ? "" : value.trim().toLowerCase();
        return ("bean".equals(normalized) || "glue".equals(normalized)) ? MODE_BEAN : MODE_SCRIPT;
    }

    /**
     * 解析源对应的管线：先精确匹配 source，再退化为唯一映射。
     *
     * @return 管线标识，未绑定返回 null
     */
    private String resolvePipeline() {
        String exact = topicToPipeline.get(source);
        if (exact != null) {
            return exact;
        }
        return topicToPipeline.size() == 1 ? topicToPipeline.values().iterator().next() : null;
    }

    /**
     * 把脚本返回值转成行列表。
     *
     * @param result 脚本返回值
     * @return 行列表（不可变）
     */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> toRows(Object result) {
        if (result == null) {
            return List.of();
        }
        if (result instanceof Map<?, ?> map) {
            return List.of(new LinkedHashMap<>((Map<String, Object>) map));
        }
        if (result instanceof Collection<?> collection) {
            List<Map<String, Object>> rows = new ArrayList<>(collection.size());
            for (Object item : collection) {
                if (item instanceof Map<?, ?> map) {
                    rows.add(new LinkedHashMap<>((Map<String, Object>) map));
                } else if (item != null) {
                    rows.add(single("value", item));
                }
            }
            return rows;
        }
        String text = String.valueOf(result).trim();
        if (text.isEmpty()) {
            return List.of();
        }
        if (text.startsWith("[")) {
            List<Map<String, Object>> rows = parseList(text);
            if (!rows.isEmpty()) {
                return rows;
            }
        } else if (text.startsWith("{")) {
            Map<String, Object> row = parseMap(text);
            if (row != null) {
                return List.of(row);
            }
        }
        return List.of(single("value", text));
    }

    /**
     * 解析 JSON 数组为行列表（解析失败返回空）。
     *
     * @param text JSON 数组文本
     * @return 行列表
     */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> parseList(String text) {
        try {
            List<Map<String, Object>> rows = (List<Map<String, Object>>) (List<?>) Json.fromJsonToList(text, Map.class);
            return rows == null ? List.of() : rows;
        } catch (Throwable e) {
            // 缺 jackson / 格式不符等都按纯文本处理，不能让一条脏结果打断采集
            return List.of();
        }
    }

    /**
     * 解析 JSON 对象为单行（解析失败返回 null）。
     *
     * @param text JSON 对象文本
     * @return 行；解析失败返回 null
     */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> parseMap(String text) {
        try {
            return (Map<String, Object>) Json.fromJson(text, Map.class);
        } catch (Throwable e) {
            return null;
        }
    }

    private static Map<String, Object> single(String key, Object value) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put(key, value);
        return row;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
