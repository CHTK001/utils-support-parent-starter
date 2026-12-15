package com.chua.chronicle.support.kv;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.lang.datasource.kv.KvEngine;
import com.chua.common.support.spi.annotations.Spi;
import net.openhft.chronicle.map.ChronicleMap;
import net.openhft.chronicle.map.ChronicleMapBuilder;

import java.io.File;
import java.io.IOException;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/**
 * 基于 chronicle映射 的键值对（KV）操作实现，作为 {@link KvEngine} 的 SPI 后端。
 * <p>
 * 本实现覆盖 {@code get / put / containsKey / delete / incr} 等核心字符串型 KV 能力，
 * 以及 {@link KvEngine#findAllByPrefix(String)} 前缀查询能力、CAS 原子比较更新与 TTL。
 * chronicle-map 3.27ea2 无条目级过期 API，TTL 以值内嵌尾段实现：
 * 编码 {@code \u0001<expiresAtMillis>\u0001<value>}（无 TTL 时 expiresAt=0），
 * 旧裸值（无前缀）按不过期兼容读；业务值本身以 {@code \u0001} 开头时会被误判为带 TTL 段，
 * 控制字符开头的值属病态输入，不在契约保证内。
 * CAS 走 {@code compute} 的条目级原子读-改-写（同 {@link #incr} 口径）。
 * </p>
 *
 * <h2>SPI 注册</h2>
 * <pre>{@code
 * // META-INF/services/com.chua.common.support.lang.datasource.kv.KvOperations
 * // com.chua.chronicle.support.kv.ChronicleMapKv
 *
 * Properties props = new Properties();
 * props.setProperty("file", "/data/kv.dat");   // 可选，缺省为内存型
 * props.setProperty("name", "chronicle-kv");   // 可选，默认 chronicle-kv
 * props.setProperty("entries", "10000");        // 可选，默认 10000
 * KvEngine engine = ServiceProvider.of(KvEngine.class).getNewExtension("chronicle", props);
 * }</pre>ceProvider.of(KvEngine.class).getNewExtension("chronicle", props);
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Spi("chronicle")
public class ChronicleMapKv implements KvEngine, AutoCloseable {

    /**
     * 底层 chronicle映射 实例。
     */
    private final ChronicleMap<String, String> map;

    /**
     * 是否 已 关闭（关闭 后 拒绝 读写，防止 使用 已 释放 的 堆外 内存）。
     */
    private volatile boolean closed;

    /**
     * 构造基于指定 chronicle映射 的 KV 操作实现。
     *
     * @param map 底层 chronicle映射 实例，不可为 空
     */
    public ChronicleMapKv(ChronicleMap<String, String> map) {
        this.map = map;
    }

    /**
     * 构造基于 SPI 配置的 KV 操作实现，供 {@code ServiceProvider.of(KvOperations.class).getNewExtension("chronicle", props)} 调用。
     * <p>支持属性：file（持久化文件路径，可选）、name（地图名称，默认 chronicle-kv）、entries（容量，默认 10000）、
     * averageKeySize（键平均字节数，默认 32）、averageValueSize（值平均字节数，默认 512）。</p>
     *
     * @param properties SPI 配置，不可为 空
     */
    public ChronicleMapKv(Properties properties) {
        String name = properties.getProperty("name", "chronicle-kv");
        String file = properties.getProperty("file");
        long entries = Long.parseLong(properties.getProperty("entries", "10000"));
        long averageKeySize = Long.parseLong(properties.getProperty("averageKeySize", "32"));
        long averageValueSize = Long.parseLong(properties.getProperty("averageValueSize", "512"));
        this.map = buildMap(name, file != null ? new File(file) : null, entries, averageKeySize, averageValueSize);
    }

    /**
     * 构造内存型 KV 操作实现（默认名称 chronicle-kv，容量 10000）。
     */
    public ChronicleMapKv() {
        this.map = buildMap("chronicle-kv", null, 10_000L, 32L, 512L);
    }

    /**
     * 构造持久化到指定文件的 KV 操作实现。
     *
     * @param file 持久化文件路径，不可为 空
     */
    public ChronicleMapKv(File file) {
        this.map = buildMap("chronicle-kv", file, 10_000L, 32L, 512L);
    }

    /**
     * 根据参数构建 chronicle映射 实例。
     * <p>变长 String 键值必须配置近似字节数（否则 ChronicleMap 直接抛
     * "Key size in serialized form must be configured"），
     * {@code maxChunksPerEntry} 放宽到 128 以容纳远超均值的长值（3.20+ 自动跨块重分配）。</p>
     *
     * @param name             地图名称
     * @param file             持久化文件，为 空 时构建内存型
     * @param entries          预估条目数
     * @param averageKeySize   键平均序列化字节数
     * @param averageValueSize 值平均序列化字节数
     * @return ChronicleMap 实例
     */
    private static ChronicleMap<String, String> buildMap(String name, File file, long entries,
                                                         long averageKeySize, long averageValueSize) {
        ChronicleMapBuilder<String, String> builder = ChronicleMap
                .of(String.class, String.class)
                .name(name)
                .averageKeySize(averageKeySize)
                .averageValueSize(averageValueSize)
                .maxChunksPerEntry(128)
                .entries(entries);
        if (file != null) {
            try {
                return builder.createPersistedTo(file);
            } catch (IOException e) {
                throw new IllegalStateException("创建持久化 ChronicleMap 失败: " + file, e);
            }
        }
        return builder.create();
    }

    /**
     * 获取
    */
    @Override
    public String get(String key) {
        ensureOpen();
        Decoded d = liveEntry(key);
        return d == null ? null : d.value();
    }

    /**
     * 放入（value 为 空 时 等效 删除，KvEngine 契约；ChronicleMap 本身 拒绝 null 值）
    */
    @Override
    public void put(String key, String value) {
        ensureOpen();
        if (value == null) {
            map.remove(key);
            return;
        }
        map.put(key, encode(value, 0L));
    }

    /**
     * contains键
    */
    @Override
    public boolean containsKey(String key) {
        ensureOpen();
        return liveEntry(key) != null;
    }

    /**
     * 删除
    */
    @Override
    public boolean delete(String key) {
        ensureOpen();
        return map.remove(key) != null;
    }

    /**
     * Incr（ChronicleMap 重写 了 compute，条 目 级 锁 内 读-改-写 原子；非 数值 旧 值 显式 抛）
    */
    @Override
    public long incr(String key) {
        ensureOpen();
        String updated = map.compute(key, (k, v) -> {
            Decoded d = decode(v);
            long base;
            long keep = 0L;
            if (d == null || expired(d)) {
                base = 0L;
            } else {
                keep = d.expiresAt();
                try {
                    base = Long.parseLong(d.value().isEmpty() ? "0" : d.value());
                } catch (NumberFormatException e) {
                    throw new IllegalStateException("Chronicle KV 键值非数值，无法递增: " + k, e);
                }
            }
            return encode(String.valueOf(base + 1L), keep);
        });
        return Long.parseLong(decode(updated).value());
    }

    /**
     * 查找所有以指定前缀开头的键值对。
     * <p>ChronicleMap 无原生前缀查询能力，采用线性扫描所有键；
     * 空 前缀 表 示 返回 全部 键 值 对（与 其 它 KvEngine 后端 语义 一致）。</p>
     *
     * @param prefix 键前缀，为 空 时 视 为 空 字符串（全 量）
     * @return 匹配前缀的键值对映射；无匹配时返回空 映射
     */
    @Override
    public Map<String, String> findAllByPrefix(String prefix) {
        ensureOpen();
        String p = prefix == null ? "" : prefix;
        Map<String, String> result = Wraps.linkedMap();
        Set<String> keys = map.keySet();
        for (String key : keys) {
            if (key.startsWith(p)) {
                Decoded d = liveEntry(key);
                if (d != null) {
                    result.put(key, d.value());
                }
            }
        }
        return result;
    }

    /** 值内嵌 TTL 前缀分隔符（SOH；业务值以此开头会被误判为带 TTL 段，见类注释）。 */
    private static final char TTL_SEP = '\u0001';

    /** 解码后的逻辑条目：纯值 + 绝对过期毫秒（0 表示不过期）。 */
    private record Decoded(String value, long expiresAt) {
    }

    private static String encode(String value, long expiresAt) {
        return TTL_SEP + Long.toString(expiresAt) + TTL_SEP + value;
    }

    private static Decoded decode(String raw) {
        if (raw == null) {
            return null;
        }
        if (raw.length() > 1 && raw.charAt(0) == TTL_SEP) {
            int second = raw.indexOf(TTL_SEP, 1);
            if (second > 1) {
                try {
                    return new Decoded(raw.substring(second + 1),
                            Long.parseLong(raw.substring(1, second)));
                } catch (NumberFormatException ignored) {
                    // 非数字尾段：按裸值处理
                }
            }
        }
        return new Decoded(raw, 0L);
    }

    private static boolean expired(Decoded d) {
        return d != null && d.expiresAt() > 0L && d.expiresAt() <= System.currentTimeMillis();
    }

    /** 取活键解码条目；已过期返回 null（读路径不物理删除，写路径覆盖时自然清理）。 */
    private Decoded liveEntry(String key) {
        Decoded d = decode(map.get(key));
        return expired(d) ? null : d;
    }

    @Override
    public boolean supportsCompareAndSet() {
        return true;
    }

    /**
     * 原子比较更新：{@code compute} 条目级锁内读-改-写。已过期键视为不存在。
     * {@code ttl} 非空设新过期，为空保留原过期；条件创建（expected=null）必须带 TTL。
     */
    @Override
    public boolean compareAndSet(String key, String expectedValue, String newValue, java.time.Duration ttl) {
        ensureOpen();
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("键不能为空");
        }
        if (ttl != null && (ttl.isNegative() || ttl.isZero())) {
            throw new IllegalArgumentException("过期时长必须为正时长: " + ttl);
        }
        if (expectedValue == null && newValue != null && ttl == null) {
            throw new IllegalArgumentException("条件创建必须指定过期时长");
        }
        boolean[] matched = {false};
        map.compute(key, (k, raw) -> {
            Decoded current = expired(decode(raw)) ? null : decode(raw);
            String currentValue = current == null ? null : current.value();
            boolean ok = expectedValue == null ? currentValue == null
                    : expectedValue.equals(currentValue);
            if (!ok) {
                return raw;
            }
            matched[0] = true;
            if (newValue == null) {
                return null;
            }
            long expiresAt = ttl != null
                    ? System.currentTimeMillis() + ttl.toMillis()
                    : (current == null ? 0L : current.expiresAt());
            return encode(newValue, expiresAt);
        });
        return matched[0];
    }

    @Override
    public boolean supportsTtl() {
        return true;
    }

    @Override
    public void put(String key, String value, java.time.Duration ttl) {
        ensureOpen();
        if (ttl == null || ttl.isNegative() || ttl.isZero()) {
            throw new IllegalArgumentException("TTL 必须为正时长: " + ttl);
        }
        if (value == null) {
            map.remove(key);
            return;
        }
        map.put(key, encode(value, System.currentTimeMillis() + ttl.toMillis()));
    }

    @Override
    public long ttl(String key) {
        ensureOpen();
        Decoded d = liveEntry(key);
        if (d == null) {
            return -2L;
        }
        if (d.expiresAt() <= 0L) {
            return -1L;
        }
        long remainingMs = d.expiresAt() - System.currentTimeMillis();
        return remainingMs <= 0L ? -2L : (remainingMs + 999L) / 1000L;
    }

    @Override
    public void expire(String key, long seconds) {
        ensureOpen();
        if (seconds <= 0L) {
            throw new IllegalArgumentException("过期秒数必须大于 0: " + seconds);
        }
        boolean[] done = {false};
        map.compute(key, (k, raw) -> {
            Decoded current = decode(raw);
            if (current == null || expired(current)) {
                return raw;
            }
            done[0] = true;
            return encode(current.value(), System.currentTimeMillis() + seconds * 1000L);
        });
        if (!done[0]) {
            throw new IllegalStateException("键不存在或已过期: " + key);
        }
    }

    /**
     * 关闭（释放 ChronicleMap 堆外 内存 与 文件 锁，重复 调用 无 害）
     */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        map.close();
    }

    /**
     * 确保未关闭
     */
    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("ChronicleMap KV 已 关闭");
        }
    }
}