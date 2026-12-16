package com.chua.zookeeper.support.kv;

import com.chua.common.support.lang.datasource.kv.KvEngine;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.zookeeper.support.client.ZookeeperClient;
import org.apache.zookeeper.KeeperException;
import org.apache.zookeeper.data.Stat;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;

/**
 * ZooKeeper 版 {@link KvEngine}：每个 key 一个 znode，值存在节点数据里。
 *
 * <p><b>布局</b>：所有 key 平铺在 {@code rootPath} 下（默认 {@code /chua/kv}），
 * 节点名是 URL 编码后的 key——key 里的 {@code /}、空格、中文都不会把层级打乱。
 * 前缀查询只需列举 {@code rootPath} 的直接子节点并过滤，不做全树遍历。</p>
 *
 * <p><b>能力与边界</b>：</p>
 * <ul>
 *   <li>{@code get/put/containsKey/delete/findAllByPrefix} 完整实现；</li>
 *   <li>{@code incr} 用 znode 版本号做 CAS 重试，是**真原子**（并发自增不会丢计数）；</li>
 *   <li>TTL 不支持（ZooKeeper 没有过期语义），沿用 {@link KvEngine} 默认的
 *       {@link UnsupportedOperationException}；</li>
 *   <li>写入是「先查存在再 create/setData」，两步不是事务；并发 create 撞车会退化成 setData（最后写赢）。</li>
 * </ul>
 *
 * <p><b>SPI</b>：{@code ServiceProvider.of(KvEngine.class).getNewExtension("zookeeper", props)}，
 * props 支持 {@code connectString/address}、{@code sessionTimeoutMs}、{@code connectionTimeoutMs}、
 * {@code root}、{@code namespace}（Curator 命名空间，可选）。</p>
 */
@Spi("zookeeper")
public class ZookeeperKvEngine implements KvEngine, AutoCloseable {

    /** 默认根路径。 */
    public static final String DEFAULT_ROOT = "/chua/kv";
    /** 原子自增的最大 CAS 重试次数。 */
    private static final int INCR_MAX_RETRIES = 32;

    private final ZookeeperClient client;
    private final String root;
    private final boolean ownsClient;

    /**
     * SPI 构造：从属性建连接。
     *
     * @param properties 连接与路径参数
     */
    public ZookeeperKvEngine(Properties properties) {
        Objects.requireNonNull(properties, "properties 不能为 null");
        String connectString = firstNonBlank(
                properties.getProperty("connectString"),
                properties.getProperty("address"),
                "127.0.0.1:2181");
        int sessionTimeoutMs = intProperty(properties, 30000, "sessionTimeoutMs", "sessionTimeout");
        int connectionTimeoutMs = intProperty(properties, 15000, "connectionTimeoutMs", "connectionTimeout");
        String namespace = properties.getProperty("namespace");
        ZookeeperClient.Builder builder = ZookeeperClient.builder()
                .connectString(connectString)
                .sessionTimeoutMs(sessionTimeoutMs)
                .connectionTimeoutMs(connectionTimeoutMs);
        if (namespace != null && !namespace.isBlank()) {
            builder.namespace(namespace.trim());
        }
        this.client = builder.build().start();
        this.root = normalizeRoot(properties.getProperty("root"));
        this.ownsClient = true;
    }

    /**
     * 无参构造：从系统属性取连接（{@code kv.zookeeper.connect} / {@code kv.zookeeper.root} /
     * {@code kv.zookeeper.sessionTimeoutMs}），缺省 {@code 127.0.0.1:2181} 与 {@code /chua/kv}。
     * SPI 的 {@code getExtension("zookeeper")} 走此构造。
     */
    public ZookeeperKvEngine() {
        this(systemProperties());
    }

    /**
     * 复用外部已建连接（不负责关闭）。
     *
     * @param client 已启动的客户端
     */
    public ZookeeperKvEngine(ZookeeperClient client) {
        this(client, DEFAULT_ROOT);
    }

    /**
     * 复用外部已建连接并指定根路径。
     *
     * @param client 已启动的客户端
     * @param root   根路径
     */
    public ZookeeperKvEngine(ZookeeperClient client, String root) {
        this.client = Objects.requireNonNull(client, "client 不能为 null");
        this.root = normalizeRoot(root);
        this.ownsClient = false;
    }

    @Override
    public String get(String key) {
        Objects.requireNonNull(key, "key 不能为 null");
        try {
            return client.getData().path(path(key)).forString();
        } catch (KeeperException.NoNodeException e) {
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public void put(String key, String value) {
        Objects.requireNonNull(key, "key 不能为 null");
        if (value == null) {
            delete(key);
            return;
        }
        String path = path(key);
        try {
            if (exists(path)) {
                client.setData().path(path).data(value).forPath();
                return;
            }
            try {
                client.create().path(path).data(value).creatingParentsIfNeeded(true).forPath();
            } catch (KeeperException.NodeExistsException race) {
                // 并发创建：后到者退化成覆盖写（最后写赢）
                client.setData().path(path).data(value).forPath();
            }
        } catch (Exception e) {
            throw new IllegalStateException("ZooKeeper KV 写入失败: " + key, e);
        }
    }

    @Override
    public boolean containsKey(String key) {
        Objects.requireNonNull(key, "key 不能为 null");
        try {
            return exists(path(key));
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public boolean delete(String key) {
        Objects.requireNonNull(key, "key 不能为 null");
        String path = path(key);
        try {
            if (!exists(path)) {
                return false;
            }
            client.delete().path(path).quiet(true).forPath();
            return true;
        } catch (KeeperException.NoNodeException e) {
            return false;
        } catch (Exception e) {
            throw new IllegalStateException("ZooKeeper KV 删除失败: " + key, e);
        }
    }

    /**
     * 原子自增：读 znode（带版本）→ setData(withVersion) → 版本冲突就重读重试。
     */
    @Override
    public long incr(String key) {
        Objects.requireNonNull(key, "key 不能为 null");
        String path = path(key);
        for (int attempt = 0; attempt < INCR_MAX_RETRIES; attempt++) {
            Stat stat = new Stat();
            try {
                byte[] raw = client.getCurator().getData().storingStatIn(stat).forPath(path);
                long current = parseLong(raw);
                long next = current + 1;
                client.getCurator().setData().withVersion(stat.getVersion()).forPath(path, bytes(next));
                return next;
            } catch (KeeperException.NoNodeException e) {
                try {
                    client.create().path(path).data(bytes(1L)).creatingParentsIfNeeded(true).forPath();
                    return 1L;
                } catch (KeeperException.NodeExistsException race) {
                    // 别人刚建好：回到循环按版本重试
                } catch (Exception createError) {
                    throw new IllegalStateException("ZooKeeper KV 自增失败: " + key, createError);
                }
            } catch (KeeperException.BadVersionException e) {
                // 版本冲突：重读重试
            } catch (Exception e) {
                throw new IllegalStateException("ZooKeeper KV 自增失败: " + key, e);
            }
        }
        throw new IllegalStateException("ZooKeeper KV 自增冲突次数过多: " + key);
    }

    @Override
    public Map<String, String> findAllByPrefix(String prefix) {
        Objects.requireNonNull(prefix, "prefix 不能为 null");
        Map<String, String> out = new LinkedHashMap<>();
        List<String> names;
        try {
            names = client.getChildren().path(root).forList();
        } catch (KeeperException.NoNodeException e) {
            return out;
        } catch (Exception e) {
            throw new IllegalStateException("ZooKeeper KV 前缀查询失败: " + prefix, e);
        }
        for (String name : names) {
            String key = decode(name);
            if (!key.startsWith(prefix)) {
                continue;
            }
            String value = get(key);
            if (value != null) {
                out.put(key, value);
            }
        }
        return out;
    }

    /** 是否持有连接（复用外部连接时为 false，不负责关闭）。 */
    public boolean ownsClient() {
        return ownsClient;
    }

    @Override
    public void close() {
        if (ownsClient) {
            client.close();
        }
    }

    private boolean exists(String path) throws Exception {
        return client.checkExists().path(path).forBool();
    }

    private String path(String key) {
        return root + "/" + encode(key);
    }

    private static String encode(String key) {
        return URLEncoder.encode(key, StandardCharsets.UTF_8);
    }

    private static String decode(String nodeName) {
        try {
            return URLDecoder.decode(nodeName, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return nodeName;
        }
    }

    private static byte[] bytes(long value) {
        return String.valueOf(value).getBytes(StandardCharsets.UTF_8);
    }

    private static long parseLong(byte[] raw) {
        if (raw == null || raw.length == 0) {
            return 0L;
        }
        String text = new String(raw, StandardCharsets.UTF_8).trim();
        if (text.isEmpty()) {
            return 0L;
        }
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private static String normalizeRoot(String root) {
        String value = root == null || root.isBlank() ? DEFAULT_ROOT : root.trim();
        if (!value.startsWith("/")) {
            value = "/" + value;
        }
        while (value.endsWith("/") && value.length() > 1) {
            value = value.substring(0, value.length() - 1);
        }
        return value;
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
        copyProperty(properties, "connectString", "kv.zookeeper.connect", "zookeeper.connect");
        copyProperty(properties, "root", "kv.zookeeper.root");
        copyProperty(properties, "sessionTimeoutMs", "kv.zookeeper.sessionTimeoutMs");
        copyProperty(properties, "connectionTimeoutMs", "kv.zookeeper.connectionTimeoutMs");
        copyProperty(properties, "namespace", "kv.zookeeper.namespace");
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

    private static int intProperty(Properties properties, int fallback, String... keys) {
        for (String key : keys) {
            String raw = properties.getProperty(key);
            if (raw == null || raw.isBlank()) {
                continue;
            }
            try {
                int value = Integer.parseInt(raw.trim());
                if (value > 0) {
                    return value;
                }
            } catch (NumberFormatException ignored) {
                // 非法值回落缺省，不把配置错误放大成连接失败
            }
        }
        return fallback;
    }
}
