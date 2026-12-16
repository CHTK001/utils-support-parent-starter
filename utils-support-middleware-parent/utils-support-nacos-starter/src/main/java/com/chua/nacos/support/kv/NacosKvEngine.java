package com.chua.nacos.support.kv;

import com.chua.common.support.lang.datasource.kv.KvEngine;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.nacos.support.client.NacosClient;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;

/**
 * Nacos 版 {@link KvEngine}：一个 key 对应一条 Nacos 配置（dataId = {@code prefix + key}，content = value）。
 *
 * <p><b>为什么用配置中心</b>：Nacos 的配置服务本身是「按 dataId 存取字符串」，与 KV 语义一致，
 * 且天然支持监听、历史和命名空间隔离；命名服务（服务实例）语义是注册发现，不适合当 KS 存储。</p>
 *
 * <p><b>前缀查询的取舍</b>：Nacos 客户端没有「列出某个前缀的全部 dataId」的公开 API
 * （配置检索只在服务端 OpenAPI 上）。本实现维护一条索引配置 {@code indexDataId}
 * （换行分隔的 key 列表），{@code put/delete} 时同步维护，{@code findAllByPrefix} 先读索引再逐条取值。
 * <b>代价必须知道</b>：① 索引不是事务性的，进程崩溃或并发写会留下偏差；
 * ② 绕过本引擎直接写 Nacos 的 key 不会进索引；③ 索引是一条配置，key 数量受 Nacos 单条配置内容上限约束。
 * 需要强一致全量列举时，应改用服务端检索接口或换 Redis/文件等支持 SCAN 的实现。</p>
 *
 * <p><b>原子性</b>：{@code incr} 是「读-改-写」，Nacos 没有 CAS，<b>不是原子操作</b>，并发自增可能丢计数；
 * 需要原子计数请用 Redis / ZooKeeper 实现。</p>
 *
 * <p><b>故障语义</b>：读路径（{@code get}/{@code containsKey}/{@code findAllByPrefix}）在服务端不可达且
 * 无本地快照时，Nacos 客户端返回 {@code null}——与「key 不存在」<b>不可区分</b>，因此
 * <b>不能用 {@code get()==null} 判服务健康</b>（要判活用配置中心自身的健康检查）。
 * 写路径不可达时 {@code publishConfig} 返回 {@code false}（客户端抛 {@code NacosException} 时则转成
 * {@code NacosClientException}），本层统一抛可读异常，<b>不假装写成功</b>。</p>
 *
 * <p><b>SPI</b>：{@code ServiceProvider.of(KvEngine.class).getNewExtension("nacos", props)}，
 * props 支持 {@code serverAddr/address}、{@code namespace}、{@code username}、{@code password}、
 * {@code group}（默认 DEFAULT_GROUP）、{@code prefix}（dataId 前缀，默认 {@code chua-kv:}）、
 * {@code indexDataId}、{@code timeoutMs}。</p>
 */
@Spi("nacos")
public class NacosKvEngine implements KvEngine, AutoCloseable {

    /** 默认分组。 */
    public static final String DEFAULT_GROUP = "DEFAULT_GROUP";
    /** 默认 dataId 前缀。 */
    public static final String DEFAULT_DATA_ID_PREFIX = "chua-kv:";
    /** 默认索引 dataId。 */
    public static final String DEFAULT_INDEX_DATA_ID = "chua-kv-index";
    /** 索引内容分隔符。 */
    private static final String INDEX_SEPARATOR = "\n";

    private final NacosClient client;
    private final String group;
    private final String dataIdPrefix;
    private final String indexDataId;
    private final long timeoutMs;
    private final boolean ownsClient;

    /**
     * SPI 构造：从属性建客户端。
     *
     * @param properties 连接与命名参数
     */
    public NacosKvEngine(Properties properties) {
        Objects.requireNonNull(properties, "properties 不能为 null");
        String serverAddr = firstNonBlank(
                properties.getProperty("serverAddr"),
                properties.getProperty("address"),
                "127.0.0.1:8848");
        this.group = firstNonBlank(properties.getProperty("group"), DEFAULT_GROUP);
        String prefix = properties.getProperty("prefix", properties.getProperty("dataIdPrefix"));
        this.dataIdPrefix = prefix == null || prefix.isBlank() ? DEFAULT_DATA_ID_PREFIX : prefix;
        String index = properties.getProperty("indexDataId");
        this.indexDataId = index == null || index.isBlank() ? DEFAULT_INDEX_DATA_ID : index.trim();
        this.timeoutMs = longProperty(properties, 5000L, "timeoutMs", "timeout");
        NacosClient.Builder builder = NacosClient.builder()
                .serverAddr(serverAddr)
                .timeout(timeoutMs);
        String namespace = properties.getProperty("namespace");
        if (namespace != null && !namespace.isBlank()) {
            builder.namespace(namespace.trim());
        }
        String username = properties.getProperty("username");
        if (username != null && !username.isBlank()) {
            builder.username(username.trim());
        }
        String password = properties.getProperty("password");
        if (password != null && !password.isBlank()) {
            builder.password(password);
        }
        try {
            this.client = builder.build().start();
        } catch (Exception e) {
            throw new IllegalStateException("Nacos 客户端启动失败: " + serverAddr, e);
        }
        this.ownsClient = true;
    }

    /**
     * 无参构造：从系统属性取连接（{@code kv.nacos.server} / {@code kv.nacos.namespace} /
     * {@code kv.nacos.group} / {@code kv.nacos.prefix}），缺省 {@code 127.0.0.1:8848}。
     * SPI 的 {@code getExtension("nacos")} 走此构造。
     */
    public NacosKvEngine() {
        this(systemProperties());
    }

    /**
     * 复用外部已建客户端（不负责关闭）。
     *
     * @param client 已启动的客户端
     */
    public NacosKvEngine(NacosClient client) {
        this(client, DEFAULT_GROUP, DEFAULT_DATA_ID_PREFIX, DEFAULT_INDEX_DATA_ID, 5000L);
    }

    /**
     * 复用外部已建客户端并指定分组/前缀/索引 dataId。
     *
     * @param client       已启动的客户端
     * @param group        分组
     * @param dataIdPrefix dataId 前缀
     * @param indexDataId  索引 dataId
     * @param timeoutMs    读取超时
     */
    public NacosKvEngine(NacosClient client, String group, String dataIdPrefix, String indexDataId, long timeoutMs) {
        this.client = Objects.requireNonNull(client, "client 不能为 null");
        this.group = group == null || group.isBlank() ? DEFAULT_GROUP : group;
        this.dataIdPrefix = dataIdPrefix == null || dataIdPrefix.isBlank() ? DEFAULT_DATA_ID_PREFIX : dataIdPrefix;
        this.indexDataId = indexDataId == null || indexDataId.isBlank() ? DEFAULT_INDEX_DATA_ID : indexDataId;
        this.timeoutMs = timeoutMs > 0 ? timeoutMs : 5000L;
        this.ownsClient = false;
    }

    @Override
    public String get(String key) {
        Objects.requireNonNull(key, "key 不能为 null");
        return config(dataId(key)).get();
    }

    @Override
    public void put(String key, String value) {
        Objects.requireNonNull(key, "key 不能为 null");
        if (value == null) {
            delete(key);
            return;
        }
        boolean published = config(dataId(key)).publish(value);
        if (!published) {
            throw new IllegalStateException("Nacos KV 写入失败（服务端拒绝）: " + key);
        }
        Set<String> keys = readIndex();
        if (keys.add(key)) {
            writeIndex(keys);
        }
    }

    @Override
    public boolean containsKey(String key) {
        Objects.requireNonNull(key, "key 不能为 null");
        return config(dataId(key)).get() != null;
    }

    @Override
    public boolean delete(String key) {
        Objects.requireNonNull(key, "key 不能为 null");
        boolean existed = config(dataId(key)).get() != null;
        boolean removed = config(dataId(key)).remove();
        Set<String> keys = readIndex();
        if (keys.remove(key)) {
            writeIndex(keys);
        }
        return existed || removed;
    }

    /**
     * 自增：Nacos 无 CAS 语义，本方法是「读-改-写」，<b>并发下不保证原子</b>。
     */
    @Override
    public long incr(String key) {
        Objects.requireNonNull(key, "key 不能为 null");
        String current = config(dataId(key)).get();
        long next = parseLong(current) + 1;
        if (!config(dataId(key)).publish(String.valueOf(next))) {
            throw new IllegalStateException("Nacos KV 自增写入失败（服务端拒绝）: " + key);
        }
        Set<String> keys = readIndex();
        if (keys.add(key)) {
            writeIndex(keys);
        }
        return next;
    }

    @Override
    public Map<String, String> findAllByPrefix(String prefix) {
        Objects.requireNonNull(prefix, "prefix 不能为 null");
        Map<String, String> out = new LinkedHashMap<>();
        for (String key : readIndex()) {
            if (!key.startsWith(prefix)) {
                continue;
            }
            String value = config(dataId(key)).get();
            if (value != null) {
                out.put(key, value);
            }
        }
        return out;
    }

    /** 是否持有客户端（复用外部实例时为 false，不负责关闭）。 */
    public boolean ownsClient() {
        return ownsClient;
    }

    @Override
    public void close() {
        if (ownsClient) {
            client.close();
        }
    }

    private NacosClient.ConfigOperation config(String dataId) {
        return client.config().dataId(dataId).group(group).timeout(timeoutMs);
    }

    private String dataId(String key) {
        return dataIdPrefix + key;
    }

    private Set<String> readIndex() {
        Set<String> keys = new LinkedHashSet<>();
        String content = config(indexDataId).get();
        if (content == null || content.isEmpty()) {
            return keys;
        }
        for (String line : content.split(INDEX_SEPARATOR)) {
            String key = line.trim();
            if (!key.isEmpty()) {
                keys.add(key);
            }
        }
        return keys;
    }

    private void writeIndex(Set<String> keys) {
        if (keys.isEmpty()) {
            config(indexDataId).remove();
            return;
        }
        config(indexDataId).publish(String.join(INDEX_SEPARATOR, keys));
    }

    private static long parseLong(String value) {
        if (value == null || value.isBlank()) {
            return 0L;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return null;
    }

    private static Properties systemProperties() {
        Properties properties = new Properties();
        copyProperty(properties, "serverAddr", "kv.nacos.server", "nacos.server");
        copyProperty(properties, "namespace", "kv.nacos.namespace");
        copyProperty(properties, "group", "kv.nacos.group");
        copyProperty(properties, "prefix", "kv.nacos.prefix");
        copyProperty(properties, "indexDataId", "kv.nacos.indexDataId");
        copyProperty(properties, "username", "kv.nacos.username");
        copyProperty(properties, "password", "kv.nacos.password");
        copyProperty(properties, "timeoutMs", "kv.nacos.timeoutMs");
        return properties;
    }

    private static void copyProperty(Properties target, String key, String... systemKeys) {
        for (String systemKey : systemKeys) {
            String value = System.getProperty(systemKey);
            if (value != null && !value.isBlank()) {
                target.setProperty(key, value);
                return;
            }
        }
    }

    private static long longProperty(Properties properties, long fallback, String... keys) {
        for (String key : keys) {
            String raw = properties.getProperty(key);
            if (raw == null || raw.isBlank()) {
                continue;
            }
            try {
                long value = Long.parseLong(raw.trim());
                if (value > 0) {
                    return value;
                }
            } catch (NumberFormatException ignored) {
                // 非法值回落缺省
            }
        }
        return fallback;
    }
}
