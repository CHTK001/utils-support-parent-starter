package com.chua.apollo.support.kv;

import com.chua.apollo.support.client.ApolloClient;
import com.chua.common.support.lang.datasource.kv.KvEngine;
import com.chua.common.support.spi.annotations.Spi;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;

/**
 * Apollo 版 {@link KvEngine}——<b>只读实现</b>：把 Apollo 配置当 KV 读。
 *
 * <p><b>为什么只读</b>：`apollo-client` 的公开 API 只有「读配置 + 变更监听」，
 * 没有写入能力；Apollo 的写必须走 <b>OpenAPI</b>
 * （`POST /openapi/v1/envs/{env}/apps/{appId}/clusters/{cluster}/namespaces/{ns}/items`
 * 建/改条目，再 `POST .../releases` 发布），需要管理端地址、集群名与管理员 token，
 * 且「改条目」与「发布」是两步（不发布等于没生效）。本模块不替调用方假设这些参数，
 * 因此 {@code put/delete/incr} 一律抛 {@link UnsupportedOperationException} 并给出上述路径，
 * 需要写 KV 请用 Redis / ZooKeeper / Nacos 实现。</p>
 *
 * <p><b>读语义</b>：一个 Apollo namespace（默认 {@code application}）里的每条配置就是一个 KV 键值；
 * {@code findAllByPrefix} 直接过滤该 namespace 的全部属性，<b>不需要额外索引</b>
 * （Apollo 客户端能列出当前 namespace 的属性名）。服务端不可达时 Apollo 客户端回落到本地缓存/
 * 默认值，此时读到的可能是空——<b>不能用「读不到」判服务端健康</b>。</p>
 *
 * <p><b>SPI</b>：{@code ServiceProvider.of(KvEngine.class).getNewExtension("apollo", props)}，
 * props 支持 {@code appId/app.id}（必填）、{@code meta/apollo.meta}、{@code namespace}（默认 application）、
 * {@code namespaces}（逗号分隔，额外预热的命名空间）。</p>
 */
@Spi("apollo")
public class ApolloKvEngine implements KvEngine, AutoCloseable {

    /** 默认命名空间。 */
    public static final String DEFAULT_NAMESPACE = "application";

    private final ApolloClient client;
    private final String namespace;
    private final boolean ownsClient;

    /**
     * SPI 构造：从属性建 Apollo 客户端。
     *
     * @param properties appId / meta / namespace 等
     */
    public ApolloKvEngine(Properties properties) {
        Objects.requireNonNull(properties, "properties 不能为 null");
        String appId = firstNonBlank(properties.getProperty("appId"), properties.getProperty("app.id"));
        if (appId == null) {
            throw new IllegalArgumentException("Apollo KV 需要 appId（属性 appId 或 app.id）");
        }
        String meta = firstNonBlank(properties.getProperty("meta"), properties.getProperty("apollo.meta"));
        String ns = firstNonBlank(properties.getProperty("namespace"), DEFAULT_NAMESPACE);
        String namespaces = properties.getProperty("namespaces");

        ApolloClient.Builder builder = ApolloClient.builder().appId(appId).addNamespace(ns);
        if (meta != null) {
            builder.meta(meta);
        }
        if (namespaces != null && !namespaces.isBlank()) {
            for (String extra : namespaces.split(",")) {
                String value = extra.trim();
                if (!value.isEmpty() && !value.equals(ns)) {
                    builder.addNamespace(value);
                }
            }
        }
        this.client = builder.build().start();
        this.namespace = ns;
        this.ownsClient = true;
    }

    /**
     * 无参构造：从系统属性取（{@code kv.apollo.appId} / {@code kv.apollo.meta} / {@code kv.apollo.namespace}），
     * SPI 的 {@code getExtension("apollo")} 走此构造。
     */
    public ApolloKvEngine() {
        this(systemProperties());
    }

    /**
     * 复用外部已建客户端（不负责关闭）。
     *
     * @param client    已启动的客户端
     * @param namespace 读取的命名空间
     */
    public ApolloKvEngine(ApolloClient client, String namespace) {
        this.client = Objects.requireNonNull(client, "client 不能为 null");
        this.namespace = namespace == null || namespace.isBlank() ? DEFAULT_NAMESPACE : namespace;
        this.ownsClient = false;
    }

    @Override
    public String get(String key) {
        Objects.requireNonNull(key, "key 不能为 null");
        return config().getProperty(key);
    }

    /**
     * 不支持：apollo-client 无写 API。
     *
     * @throws UnsupportedOperationException 恒抛，文案给出 OpenAPI 路径
     */
    @Override
    public void put(String key, String value) {
        throw unsupportedWrite();
    }

    @Override
    public boolean containsKey(String key) {
        Objects.requireNonNull(key, "key 不能为 null");
        return config().containsProperty(key);
    }

    /**
     * 不支持：apollo-client 无写 API。
     *
     * @throws UnsupportedOperationException 恒抛
     */
    @Override
    public boolean delete(String key) {
        throw unsupportedWrite();
    }

    /**
     * 不支持：apollo-client 无写 API。
     *
     * @throws UnsupportedOperationException 恒抛
     */
    @Override
    public long incr(String key) {
        throw unsupportedWrite();
    }

    @Override
    public Map<String, String> findAllByPrefix(String prefix) {
        Objects.requireNonNull(prefix, "prefix 不能为 null");
        Map<String, String> out = new LinkedHashMap<>();
        Map<String, String> all = config().getPropertiesMap();
        if (all == null || all.isEmpty()) {
            return out;
        }
        for (Map.Entry<String, String> e : all.entrySet()) {
            if (e.getKey() != null && e.getKey().startsWith(prefix)) {
                out.put(e.getKey(), e.getValue());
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

    private ApolloClient.ConfigOperation config() {
        return client.config().namespace(namespace);
    }

    private static UnsupportedOperationException unsupportedWrite() {
        return new UnsupportedOperationException(
                "Apollo KvEngine 只读：写入需要 Apollo OpenAPI（建/改 items 后再 releases 发布），"
                        + "本模块不假设管理端地址/集群/令牌；需要可写 KV 请改用 redis / zookeeper / nacos 实现");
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
        copyProperty(properties, "appId", "kv.apollo.appId");
        copyProperty(properties, "meta", "kv.apollo.meta");
        copyProperty(properties, "namespace", "kv.apollo.namespace");
        copyProperty(properties, "namespaces", "kv.apollo.namespaces");
        return properties;
    }

    private static void copyProperty(Properties target, String key, String systemKey) {
        String value = System.getProperty(systemKey);
        if (value != null && !value.isBlank()) {
            target.setProperty(key, value);
        }
    }
}
