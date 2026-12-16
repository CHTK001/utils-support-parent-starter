package com.chua.debezium.support.collector;

import org.apache.kafka.connect.runtime.WorkerConfig;
import org.apache.kafka.connect.storage.OffsetBackingStore;
import org.apache.kafka.connect.util.Callback;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 内存 + 回调式 OffsetBackingStore。
 *
 * <p>Debezium 引擎通过 Kafka Connect 的 offset 存储接口管理位点。默认的
 * {@code FileOffsetBackingStore} 把 offset 写到固定文件，无法把位点回传给宿主。
 * 本实现做三件事：</p>
 * <ol>
 *   <li>启动时用宿主给的初始位点作为种子（{@link #seed(Map)}），引擎重启即可续读；</li>
 *   <li>引擎每次提交位点时回调 {@link Listener#onCommit(Map)}，宿主据此回写自己的位点存储；</li>
 *   <li>{@link #currentOffset()} 返回当前位点，供宿主做断点持久化与监控。</li>
 * </ol>
 *
 * <h2>为什么用静态注册表</h2>
 * <p>Debezium 通过 {@code offset.storage=<类名>} 反射实例化存储，只能走无参构造，
 * 无法直接注入监听器与种子位点。采集器先用 {@link #register()} 登记一个带监听器的
 * 实例，再把 {@code offset.storage.key} 写进 Debezium 属性；引擎反射创建的实例在
 * {@link #configure(WorkerConfig)} 里按 key 找到登记实例并委托，这样种子与回调都能生效。</p>
 *
 * <p><b>持久化责任在宿主</b>：本类只在进程内保存位点；宿主必须在
 * {@link Listener#onCommit(Map)} 里把位点写进自己的台账/文件，重启时再 {@link #seed(Map)}
 * 回来。进程崩溃且宿主未持久化时，位点会回到种子值，最坏是重复消费
 * （Debezium 快照 + 日志续读保证至少一次）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class DebeziumOffsetStore implements OffsetBackingStore {

    private static final Logger log = LoggerFactory.getLogger(DebeziumOffsetStore.class);

    /**
     * 自定义属性：登记键。引擎反射实例按它找到带监听器的委托实例。
     */
    public static final String KEY_PROPERTY = "offset.storage.key";

    /**
     * 登记表：key → 带监听器/种子的真实实例。
     */
    private static final Map<String, DebeziumOffsetStore> REGISTRY = new ConcurrentHashMap<>();

    /**
     * 位点提交监听器。
     *
     * @author CH
     * @since 4.0.0.51
     */
    @FunctionalInterface
    public interface Listener {

        /**
         * Debezium 引擎提交位点时回调。
         *
         * @param offset 分区 → 位点字节（JSON）
         */
        void onCommit(Map<ByteBuffer, ByteBuffer> offset);
    }

    /**
     * 当前位点。
     */
    private final Map<ByteBuffer, ByteBuffer> data = new ConcurrentHashMap<>();

    /**
     * 位点提交监听器，可为 null。
     */
    private final Listener listener;

    /**
     * 异步回调执行器。
     */
    private ExecutorService callbackExecutor;

    /**
     * 反射实例的委托目标；无参实例在 configure 后指向登记实例。
     */
    private volatile DebeziumOffsetStore delegate;

    /**
     * 登记键。
     */
    private final String registryKey = UUID.randomUUID().toString();

    /**
     * 位点 JSON 解析器。
     */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * MySQL {@code 文件:位点} 格式。
     */
    private static final Pattern MYSQL_POSITION = Pattern.compile("^(.+):(\\d+)$");

    /**
     * 无参构造（Debezium 反射实例化用）。
     */
    public DebeziumOffsetStore() {
        this.listener = null;
    }

    /**
     * 构造一个带监听器的真实存储。
     *
     * @param listener 位点提交回调，可为 null
     */
    public DebeziumOffsetStore(Listener listener) {
        this.listener = listener;
    }

    /**
     * 登记本实例并返回登记键。
     *
     * @return 登记键
     */
    public String register() {
        REGISTRY.put(registryKey, this);
        return registryKey;
    }

    /**
     * 注销本实例。
     */
    public void unregister() {
        REGISTRY.remove(registryKey);
    }

    /**
     * 预置初始位点（必须在 {@link #start()} 之前调用）。
     *
     * @param offset 初始位点
     */
    public void seed(Map<ByteBuffer, ByteBuffer> offset) {
        if (offset == null || offset.isEmpty()) {
            return;
        }
        data.clear();
        data.putAll(offset);
        log.info("[debezium-collector] 位点已预置: {}", describe(offset));
    }

    /**
     * 把 {@code position()} 的偏移 JSON 抽成连接器认可的规范位点。
     *
     * <p>MySQL 族取 {@code file+pos}，PostgreSQL 族取 {@code lsn}（数字按 hi/lo 十六进制还原）。
     * 完整 offset JSON 里的 {@code ts_sec/row/server_id/txId} 等键不属于可预置键集，
     * 原样回灌会被连接器当成无效位点后静默从当前位置起流。</p>
     *
     * @param json 偏移 JSON
     * @return 规范位点 JSON；无法识别时原样返回
     */
    private static String offsetFromJson(String json) {
        try {
            JsonNode node = MAPPER.readTree(json);
            if (node == null || !node.isObject()) {
                return json;
            }
            String file = node.path("file").asText("");
            if (!file.isBlank() && node.hasNonNull("pos")) {
                return "{\"file\":\"" + file + "\",\"pos\":\"" + node.get("pos").asText() + "\"}";
            }
            if (node.hasNonNull("lsn")) {
                JsonNode lsn = node.get("lsn");
                // PostgreSQL 的 PostgresOffsetContext.Loader 用 (Number) 强转读取 lsn，
                // 写成字符串会 ClassCastException；MySQL 相反，file/pos 必须是字符串
                long value = lsn.isNumber() ? lsn.asLong() : parsePgLsn(lsn.asText());
                return "{\"lsn\":" + value + "}";
            }
        } catch (Exception e) {
            log.warn("[debezium-collector] 偏移 JSON 解析失败，按原值预置: {}", e.getMessage());
        }
        return json;
    }

    /**
     * PostgreSQL 的 LSN 文本（{@code hi/lo} 十六进制，如 {@code 0/19D9B98}）还原成数字。
     *
     * @param text LSN 文本
     * @return 原始 LSN
     */
    private static long parsePgLsn(String text) {
        int slash = text.indexOf('/');
        if (slash < 0) {
            return Long.parseLong(text.trim());
        }
        long hi = Long.parseLong(text.substring(0, slash).trim(), 16);
        long lo = Long.parseLong(text.substring(slash + 1).trim(), 16);
        return (hi << 32) | lo;
    }

    /**
     * 以「文件:位点」或 LSN 预置位点。
     *
     * <p>Debezium 的 offset 是 Kafka Connect 的分区→JSON 字节。MySQL 需要
     * {@code {"file":...,"pos":...}}，PostgreSQL 需要 {@code {"lsn":...}}；
     * 分区键用 {@code {"server":"<listenPath>"}}。</p>
     *
     * @param listenPath Debezium 的 server name / topic prefix
     * @param position   位点串，可为空
     */
    public void seedFromPosition(String listenPath, String position) {
        seedFromPosition(null, listenPath, position);
    }

    /**
     * 以连接器名 + 分区预置位点。
     *
     * <p>Debezium 的 {@code OffsetStorageReader} 用 {@code [连接器名, 分区]} 复合键读取位点
     * （实测字节形如 {@code ["debezium-passive",{"server":"cdc_test-cdc"}]}），
     * 只写裸分区键会永远 miss、静默从当前位置起流（2026-12-16 实测定因）。</p>
     *
     * @param connectorName 连接器名（Debezium 的 {@code name}），可为空
     * @param listenPath    分区键里的 server / topic prefix
     * @param position      位点串
     */
    public void seedFromPosition(String connectorName, String listenPath, String position) {
        if (position == null || position.isBlank() || listenPath == null) {
            return;
        }
        String value;
        String trimmed = position.trim();
        if (trimmed.startsWith("{")) {
            // position() 返回的是 Debezium 完整 offset JSON（含 ts_sec/row/server_id/gtids 或 txId/ts_usec），
            // 连接器只认自己的最小键集，原样回灌会被判无效（表现为「从当前位置开始」、停采期间事件丢失）。
            // 这里抽成 MySQL 的 file/pos 或 PostgreSQL 的 lsn 两种规范形态（2026-12-16 修）
            value = offsetFromJson(trimmed);
        } else {
            Matcher matcher = MYSQL_POSITION.matcher(trimmed);
            if (matcher.matches()) {
                // 位点值同样必须是字符串（Kafka Connect 偏移表要求）
                value = "{\"file\":\"" + matcher.group(1) + "\",\"pos\":\"" + matcher.group(2) + "\"}";
            } else {
                // 裸值按 PostgreSQL LSN 文本（hi/lo 十六进制）还原成数字；解析不了再退回字符串
                try {
                    value = "{\"lsn\":" + parsePgLsn(trimmed) + "}";
                } catch (RuntimeException e) {
                    value = "{\"lsn\":\"" + trimmed + "\"}";
                }
            }
        }
        String partition = "{\"server\":\"" + listenPath + "\"}";
        Map<ByteBuffer, ByteBuffer> seed = new HashMap<>();
        seed.put(ByteBuffer.wrap(partition.getBytes(StandardCharsets.UTF_8)),
                ByteBuffer.wrap(value.getBytes(StandardCharsets.UTF_8)));
        if (connectorName != null && !connectorName.isBlank()) {
            String composite = "[\"" + connectorName + "\"," + partition + "]";
            seed.put(ByteBuffer.wrap(composite.getBytes(StandardCharsets.UTF_8)),
                    ByteBuffer.wrap(value.getBytes(StandardCharsets.UTF_8)));
        }
        seed(seed);
    }

    /**
     * 读取当前位点：MySQL 返回 {@code 文件:位点}，PostgreSQL 返回 LSN。
     *
     * @return 位点串；取不到返回 null
     */
    public String currentPosition() {
        for (ByteBuffer value : currentOffset().values()) {
            String text = text(value);
            try {
                JsonNode node = MAPPER.readTree(text);
                if (node.hasNonNull("file") && node.hasNonNull("pos")) {
                    return node.get("file").asText() + ":" + node.get("pos").asLong();
                }
                if (node.hasNonNull("lsn")) {
                    return node.get("lsn").asText();
                }
            } catch (Exception ignored) {
                // 非 JSON 的 offset（其它 connector）跳过
            }
        }
        return null;
    }

    /**
     * 当前位点快照（非接口方法，供宿主读取）。
     *
     * @return 位点快照
     */
    public Map<ByteBuffer, ByteBuffer> currentOffset() {
        DebeziumOffsetStore target = delegate();
        return new HashMap<>(target.data);
    }

    /**
     * 解析真实实例。
     *
     * @return 真实实例
     */
    private DebeziumOffsetStore delegate() {
        DebeziumOffsetStore target = delegate;
        return target == null ? this : target;
    }

    @Override
    public void configure(WorkerConfig config) {
        if (config == null) {
            return;
        }
        Object key = config.originals().get(KEY_PROPERTY);
        if (key != null) {
            DebeziumOffsetStore registered = REGISTRY.get(key.toString());
            if (registered != null) {
                this.delegate = registered;
            }
            log.debug("[debezium-collector] offset store inject: key={} hit={}", key, registered != null);
        } else {
            log.debug("[debezium-collector] offset store inject failed: missing {}", KEY_PROPERTY);
        }
    }

    @Override
    public void start() {
        DebeziumOffsetStore target = delegate();
        if (target != this) {
            target.start();
            return;
        }
        if (callbackExecutor == null) {
            callbackExecutor = new java.util.concurrent.ThreadPoolExecutor(
                    1, 1, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
                    new java.util.concurrent.LinkedBlockingQueue<>(), r -> {
                Thread t = new Thread(r, "debezium-offset-commit");
                t.setDaemon(true);
                return t;
            });
        }
    }

    @Override
    public void stop() {
        DebeziumOffsetStore target = delegate();
        if (target != this) {
            target.stop();
            return;
        }
        if (callbackExecutor != null) {
            callbackExecutor.shutdownNow();
            callbackExecutor = null;
        }
    }

    @Override
    public Future<Map<ByteBuffer, ByteBuffer>> get(Collection<ByteBuffer> keys) {
        DebeziumOffsetStore target = delegate();
        if (target != this) {
            return target.get(keys);
        }
        StringBuilder requested = new StringBuilder();
        Map<ByteBuffer, ByteBuffer> result = new HashMap<>();
        for (ByteBuffer key : keys) {
            ByteBuffer value = data.get(key);
            if (value != null) {
                result.put(key, value);
            }
            if (requested.length() > 0) {
                requested.append(" | ");
            }
            requested.append(StandardCharsets.UTF_8.decode(key.duplicate()));
        }
        log.debug("[debezium-collector] offset get: requested={} hit={} keys=[{}]",
                keys.size(), result.size(), requested);
        return CompletableFuture.completedFuture(result);
    }

    @Override
    public Future<Void> set(Map<ByteBuffer, ByteBuffer> values, Callback<Void> callback) {
        DebeziumOffsetStore target = delegate();
        if (target != this) {
            return target.set(values, callback);
        }
        data.putAll(values);
        if (callbackExecutor != null && listener != null) {
            final Map<ByteBuffer, ByteBuffer> snapshot = new HashMap<>(values);
            callbackExecutor.submit(() -> {
                try {
                    listener.onCommit(snapshot);
                } catch (Throwable t) {
                    log.warn("[debezium-collector] 位点回调异常: {}", t.getMessage());
                }
            });
        }
        if (callback != null) {
            callback.onCompletion(null, null);
        }
        return CompletableFuture.completedFuture(null);
    }

    @Override
    public Set<Map<String, Object>> connectorPartitions(String connectorName) {
        return Collections.emptySet();
    }

    /**
     * 人类可读的位点描述（仅用于日志）。
     *
     * @param offset 位点字节
     * @return 摘要串
     */
    private static String describe(Map<ByteBuffer, ByteBuffer> offset) {
        if (offset == null || offset.isEmpty()) {
            return "{}";
        }
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<ByteBuffer, ByteBuffer> entry : offset.entrySet()) {
            if (!first) {
                sb.append(", ");
            }
            first = false;
            sb.append(text(entry.getKey())).append('=').append(text(entry.getValue()));
        }
        return sb.append('}').toString();
    }

    /**
     * 字节转可打印字符串。
     *
     * @param buffer 字节缓冲
     * @return 字符串
     */
    private static String text(ByteBuffer buffer) {
        if (buffer == null || !buffer.hasRemaining()) {
            return "";
        }
        byte[] bytes = new byte[buffer.remaining()];
        buffer.duplicate().get(bytes);
        String s = new String(bytes, StandardCharsets.UTF_8);
        return s.chars().allMatch(c -> c >= 0x20 && c < 0x7F) ? s : ("<" + bytes.length + "B>");
    }
}
