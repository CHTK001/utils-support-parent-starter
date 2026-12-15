package com.chua.rocksdb.support.engine;

import com.chua.common.support.lang.datasource.engine.interceptor.EngineInterceptor;
import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.lang.datasource.engine.interceptor.EngineInterceptor;
import com.chua.common.support.lang.datasource.dialect.SqlName;
import com.chua.common.support.lang.datasource.engine.interceptor.EngineInterceptor;
import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.engine.interceptor.EngineInterceptor;
import com.chua.common.support.lang.datasource.engine.EngineDataSource;
import com.chua.common.support.lang.datasource.engine.interceptor.EngineInterceptor;
import com.chua.common.support.lang.datasource.engine.wrapper.DeleteSql;
import com.chua.common.support.lang.datasource.engine.interceptor.EngineInterceptor;
import com.chua.common.support.lang.datasource.engine.wrapper.UpdateSql;
import com.chua.common.support.lang.datasource.engine.interceptor.EngineInterceptor;
import com.chua.common.support.lang.datasource.kv.KvEngine;
import com.chua.common.support.lang.datasource.engine.interceptor.EngineInterceptor;
import com.chua.common.support.lang.datasource.search.DocumentStore;
import com.chua.common.support.lang.datasource.engine.interceptor.EngineInterceptor;
import com.chua.common.support.lang.datasource.search.FulltextSearch;
import com.chua.common.support.lang.datasource.engine.interceptor.EngineInterceptor;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.lang.datasource.engine.interceptor.EngineInterceptor;
import com.chua.datasource.support.engine.AbstractEngine;
import com.chua.common.support.lang.datasource.engine.interceptor.EngineInterceptor;
import com.chua.rocksdb.support.datasource.RocksDbEngineDataSource;
import com.chua.common.support.lang.datasource.engine.interceptor.EngineInterceptor;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.chua.common.support.lang.datasource.engine.interceptor.EngineInterceptor;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.chua.common.support.lang.datasource.engine.interceptor.EngineInterceptor;
import lombok.extern.slf4j.Slf4j;
import com.chua.common.support.lang.datasource.engine.interceptor.EngineInterceptor;
import org.rocksdb.Options;
import com.chua.common.support.lang.datasource.engine.interceptor.EngineInterceptor;
import org.rocksdb.RocksDB;
import com.chua.common.support.lang.datasource.engine.interceptor.EngineInterceptor;
import org.rocksdb.RocksDBException;
import com.chua.common.support.lang.datasource.engine.interceptor.EngineInterceptor;
import org.rocksdb.RocksIterator;
import com.chua.common.support.lang.datasource.engine.interceptor.EngineInterceptor;
import org.rocksdb.WriteBatch;
import com.chua.common.support.lang.datasource.engine.interceptor.EngineInterceptor;
import org.rocksdb.WriteOptions;

import com.chua.common.support.lang.datasource.engine.interceptor.EngineInterceptor;
import java.nio.charset.StandardCharsets;
import com.chua.common.support.lang.datasource.engine.interceptor.EngineInterceptor;
import java.util.Collections;
import com.chua.common.support.lang.datasource.engine.interceptor.EngineInterceptor;
import java.util.List;
import com.chua.common.support.lang.datasource.engine.interceptor.EngineInterceptor;
import java.util.Map;
import com.chua.common.support.lang.datasource.engine.interceptor.EngineInterceptor;
import java.util.Set;
import com.chua.common.support.lang.datasource.engine.interceptor.EngineInterceptor;
import java.util.concurrent.ConcurrentHashMap;
import com.chua.common.support.utils.StringUtils;

/**
 * RocksDB 引擎实现（嵌入式本地文件目录）。
 * <p>
 * RocksDB 为 LSM-Tree 键值数据库，本引擎暴露真实领域 API：
 * 字节 KV（{@link #putBytes} / {@link #getBytes} / {@link #deleteBytes} / {@link #scanBytes}）、
 * 字符串 KV（{@link KvEngine}，真实 写 入 RocksDB {@code SKV:} 键 空间）、
 * 批量写入（{@link #writeBatch}）、
 * 文档存储（{@link DocumentStore}，JSON 序列化，文档 与 全文 索引 同 批 原子 写 入）、
 * 全文检索（{@link FulltextSearch}，倒排 索引 单 值 键 布局，集合 级 锁 保证 并 发 安全）、
 * 以及 Lambda ORM（{@link #executeNewQuery} / {@link #executeUpdate} / {@link #executeDelete} /
 * {@link #store}，基于 {@code RocksDbOrmStore} 前缀 扫描 + 内存 WHERE 过滤，键 布局
 * {@code ORM:<table>:<id>}，实体 JSON 序列化，表 级 锁 串行化 读-改-写 循环）。
 * SPI 键 {@code "rocksdb"}；数据源 支持 传入 目录 路径 或 现成 {@code RocksDB} 实例。
 * </p>
 *
 * <p><b>并 发 语义</b>：单 个 {@code RocksDB} 实例 本身 线程 安全（RocksDB 官方 契约）。
 * 引擎 层 的 复合 操作（incr 计数、FTS 倒排 条目 维护、文档+索引 原子 写 入、
 * ORM 读-改-写）通过 键/集合/表 级 {@link Object} 锁 串行化，避免 丢失 更新
 * 与 重复 行 键。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
@Spi("rocksdb")
public class RocksDbEngine extends AbstractEngine implements KvEngine, DocumentStore, FulltextSearch {

    /**
     * 文档键前缀
    */
    private static final String DOC_PREFIX = "DOC:";
    /**
     * 全文倒排索引键前缀
    */
    private static final String FTS_PREFIX = "FTS_";
    /**
     * JSON 序列化器
    */
    private static final ObjectMapper MAPPER = new ObjectMapper();
    /**
     * 数据源未找到错误前缀
    */
    private static final String ERROR_DATASOURCE_NOT_FOUND = "RocksDB 数据源未找到: ";

    /**
     * RocksDB 数据库映射表，键为数据源名称
    */
    private final ConcurrentHashMap<String, RocksDB> databases = new ConcurrentHashMap<>();
    /**
     * 字符串 KV 键 级 锁：完整 键 → {@link Object}（incr 读-改-写 串行化）
     */
    private final ConcurrentHashMap<String, Object> kvKeyLocks = new ConcurrentHashMap<>();
    /**
     * FTS 集合 级 锁：集合名 → {@link Object}（倒排 条目 读-改-写 串行化）
     */
    private final ConcurrentHashMap<String, Object> ftsCollectionLocks = new ConcurrentHashMap<>();
    /**
     * ORM 表 级 锁：表名 → {@link Object}（序号 分配 与 读-改-写 串行化，跨 引擎 内 所有 ORM 操作 共享）
     */
    private final ConcurrentHashMap<String, Object> ormTableLocks = new ConcurrentHashMap<>();

    /**
     * 添加一个 RocksDB 数据源。
     *
     * @param name 数据源名称
     * @param path 数据库目录路径
     * @return this
     */
    public RocksDbEngine addDataSource(String name, String path) {
        RocksDB db;
        try {
            db = openDatabase(path);
        } catch (RocksDBException e) {
            throw new IllegalStateException("RocksDB 打开失败: " + path, e);
        }
        register(name, db, path, true);
        return this;
    }

    /**
     * 添加一个已打开的 RocksDB 数据源（外部实例，close 时不关闭）。
     *
     * @param name 数据源名称
     * @param db   RocksDB 实例
     * @param path 数据库目录路径
     * @return this
     */
    public RocksDbEngine addDataSource(String name, RocksDB db, String path) {
        register(name, db, path, false);
        return this;
    }

    /**
     * 本引擎自建（按路径打开）的数据源名称集合，仅这些实例由本引擎负责关闭。
     */
    private final Set<String> ownedDataSources =
            Collections.synchronizedSet(Wraps.set());

    /**
     * 注册数据源到引擎内部映射；同名替换时关闭旧的自建实例（外部实例不关）。
     *
     * @param name   数据源名称
     * @param db     RocksDB 实例
     * @param path   数据库目录路径
     * @param owned  是否由本引擎打开（决定关闭责任）
     * @return this
     */
    private RocksDbEngine register(String name, RocksDB db, String path, boolean owned) {
        boolean previousOwned = ownedDataSources.contains(name);
        RocksDB previous = databases.put(name, db);
        if (owned) {
            ownedDataSources.add(name);
        } else {
            ownedDataSources.remove(name);
        }
        if (previous != null && previous != db && previousOwned) {
            try {
                previous.close();
            } catch (Exception e) {
                // 替换数据源时旧实例关闭失败会泄漏 RocksDB 本地句柄，必须留痕
                log.warn("RocksDB 旧实例关闭失败 name={}: {}", name, e.getMessage(), e);
            }
        }
        super.addDataSource(name, new RocksDbEngineDataSource(name, path, db));
        return this;
    }

    /**
     * 以默认选项打开 RocksDB 数据库。
     *
     * @param path 数据库目录路径
     * @return 打开的数据库实例
     * @throws RocksDBException 打开失败
     */
    private static RocksDB openDatabase(String path) throws RocksDBException {
        RocksDB.loadLibrary();
        try (Options options = new Options()) {
            options.setCreateIfMissing(true);
            return RocksDB.open(options, path);
        }
    }

    /**
     * 获取 RocksDB 实例。
     *
     * @param name 数据源名称
     * @return 数据库实例
     */
    public RocksDB getDB(String name) {
        return databases.get(name);
    }

    /**
     * 获取当前默认数据源对应的 RocksDB 实例。
     *
     * @return 数据库实例
     */
    private RocksDB currentDB() {
        if (defaultDataSourceName == null) {
            if (databases.size() == 1) {
                return databases.values().iterator().next();
            }
            if (databases.size() > 1) {
                throw new IllegalStateException(
                        "未指定默认 RocksDB 数据源且存在多个数据源: " + databases.keySet());
            }
            return null;
        }
        return databases.get(defaultDataSourceName);
    }

    // ==================== 字节 KV 领域 API ====================

    /**
     * 字节写入（真实 放入）。
     *
     * @param name  数据源名称
     * @param key   键（字节）
     * @param value 值（字节）
     * @return this
     */
    public RocksDbEngine putBytes(String name, byte[] key, byte[] value) {
        RocksDB db = requireDB(name);
        try {
            db.put(key, value);
            return this;
        } catch (RocksDBException e) {
            throw new IllegalStateException("RocksDB put 失败: " + new String(key, StandardCharsets.UTF_8), e);
        }
    }

    /**
     * 字节读取（真实 获取）。
     *
     * @param name 数据源名称
     * @param key  键（字节）
     * @return 值字节，不存在返回 空
     */
    public byte[] getBytes(String name, byte[] key) {
        RocksDB db = requireDB(name);
        try {
            return db.get(key);
        } catch (RocksDBException e) {
            throw new IllegalStateException("RocksDB get 失败: " + new String(key, StandardCharsets.UTF_8), e);
        }
    }

    /**
     * 字节删除（真实 删除）。
     *
     * @param name 数据源名称
     * @param key  键（字节）
     * @return this
     */
    public RocksDbEngine deleteBytes(String name, byte[] key) {
        RocksDB db = requireDB(name);
        try {
            db.delete(key);
            return this;
        } catch (RocksDBException e) {
            throw new IllegalStateException("RocksDB delete 失败: " + new String(key, StandardCharsets.UTF_8), e);
        }
    }

    /**
     * 字节全量扫描（真实 扫描）。
     *
     * @param name 数据源名称
     * @return 键值对列表
     */
    public List<Map.Entry<byte[], byte[]>> scanBytes(String name) {
        RocksDB db = requireDB(name);
        List<Map.Entry<byte[], byte[]>> rows = Wraps.list();
        try (RocksIterator iter = db.newIterator()) {
            for (iter.seekToFirst(); iter.isValid(); iter.next()) {
                rows.add(Map.entry(iter.key(), iter.value()));
            }
        }
        return rows;
    }

    /**
     * 字节前缀扫描。
     *
     * @param name   数据源名称
     * @param prefix 键前缀（字节）
     * @return 匹配前缀的键值对列表
     */
    public List<Map.Entry<byte[], byte[]>> scanBytes(String name, byte[] prefix) {
        RocksDB db = requireDB(name);
        List<Map.Entry<byte[], byte[]>> rows = Wraps.list();
        try (RocksIterator iter = db.newIterator()) {
            for (iter.seek(prefix); iter.isValid() && startsWith(iter.key(), prefix); iter.next()) {
                rows.add(Map.entry(iter.key(), iter.value()));
            }
        }
        return rows;
    }

    /**
     * 原子批量写入。
     *
     * @param name 数据源名称
     * @param ops  批量操作列表，每项为 [op, key, value]（op: 0=put, 1=delete）
     * @return this
     */
    public RocksDbEngine writeBatch(String name, List<byte[][]> ops) {
        RocksDB db = requireDB(name);
        WriteBatch batch = new WriteBatch();
        try {
            for (byte[][] op : ops) {
                if (op[0][0] == 0) {
                    batch.put(op[1], op[2]);
                } else {
                    batch.delete(op[1]);
                }
            }
            try (WriteOptions writeOptions = new WriteOptions()) {
                db.write(writeOptions, batch);
            }
            return this;
        } catch (RocksDBException e) {
            throw new IllegalStateException("RocksDB writeBatch 失败", e);
        } finally {
            batch.close();
        }
    }

    /**
     * 获取指定数据源的 RocksDB 实例（必须存在）。
     *
     * @param name 数据源名称
     * @return 数据库实例
     */
    private RocksDB requireDB(String name) {
        RocksDB db = databases.get(name);
        if (db == null) {
            throw new IllegalArgumentException(ERROR_DATASOURCE_NOT_FOUND + name);
        }
        return db;
    }

    /**
     * 判断字节数组是否以指定前缀开头。
     *
     * @param data   数据
     * @param prefix 前缀
     * @return true 表示匹配
     */
    private static boolean startsWith(byte[] data, byte[] prefix) {
        if (data.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (data[i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    // ==================== KvEngine 字符串 KV 实现（RocksDB 真实 存储） ====================

    /**
     * 字符串 KV 键 前缀（与 字节/文档/ORM/FTS 键 空间 隔离，避免 跨 能力 键 冲突）。
     */
    private static final String STR_KV_PREFIX = "SKV:";

    /**
     * SET 子句中 "col = ?" 占位符对的解析模式。
     */
    private static final java.util.regex.Pattern SET_ASSIGNMENT =
            java.util.regex.Pattern.compile("([A-Za-z_][A-Za-z0-9_]*)\\s*=\\s*\\?");

    /**
     * 获取（RocksDB 真实 读取，重启 后 仍可 读 回）
    */
    @Override
    public String get(String key) {
        RocksDB db = currentDB();
        if (db == null) {
            return null;
        }
        try {
            byte[] value = db.get(kvKey(key));
            if (value == null) {
                return null;
            }
            Decoded d = decodeTtl(new String(value, StandardCharsets.UTF_8));
            return expired(d) ? null : d.value();
        } catch (RocksDBException e) {
            throw new IllegalStateException("RocksDB 字符串 KV 读取 失败: " + key, e);
        }
    }

    /**
     * 放入（value 为 空 时 等效 删除，RocksDB 真实 写入）
    */
    @Override
    public void put(String key, String value) {
        RocksDB db = currentDB();
        if (db == null) {
            throw new IllegalStateException("RocksDB 数据源未连接");
        }
        try {
            if (value == null) {
                db.delete(kvKey(key));
            } else {
                db.put(kvKey(key), encodeTtl(value, 0L));
            }
        } catch (RocksDBException e) {
            throw new IllegalStateException("RocksDB 字符串 KV 写入 失败: " + key, e);
        }
    }

    /**
     * 判断键 是否 存在（RocksDB 真实 读取）
    */
    @Override
    public boolean containsKey(String key) {
        return get(key) != null;
    }

    /**
     * 删除（RocksDB 真实 删除）
    */
    @Override
    public boolean delete(String key) {
        if (get(key) == null) {
            return false;
        }
        RocksDB db = currentDB();
        try {
            db.delete(kvKey(key));
            return true;
        } catch (RocksDBException e) {
            throw new IllegalStateException("RocksDB 字符串 KV 删除 失败: " + key, e);
        }
    }

    /**
     * 递增（键 级 锁 串行化 读-改-写，并 发 下 计数 不 丢失；RocksDB 真实 存储）。
     *
     * @param key 键
     * @return 递增 后 的 最新 值
     */
    @Override
    public long incr(String key) {
        RocksDB db = currentDB();
        if (db == null) {
            throw new IllegalStateException("RocksDB 数据源未连接");
        }
        synchronized (kvKeyLock(key)) {
            try {
                byte[] raw = db.get(kvKey(key));
                long newValue = 1L;
                long keep = 0L;
                if (raw != null) {
                    Decoded d = decodeTtl(new String(raw, StandardCharsets.UTF_8));
                    if (!expired(d)) {
                        keep = d.expiresAt();
                        try {
                            newValue = Long.parseLong(d.value().isEmpty() ? "0" : d.value()) + 1;
                        } catch (NumberFormatException e) {
                            throw new IllegalStateException(
                                    "RocksDB 键值非数值，无法递增: " + key, e);
                        }
                    }
                }
                db.put(kvKey(key), encodeTtl(String.valueOf(newValue), keep));
                return newValue;
            } catch (RocksDBException e) {
                throw new IllegalStateException("RocksDB 字符串 KV 递增 失败: " + key, e);
            }
        }
    }

    /**
     * 查找 前缀（RocksDB 前缀 扫描，仅 返回 字符串 KV 键 空间 内 键）
     */
    @Override
    public Map<String, String> findAllByPrefix(String prefix) {
        RocksDB db = currentDB();
        Map<String, String> result = Wraps.linkedMap();
        if (db == null) {
            return result;
        }
        byte[] scanPrefix = (STR_KV_PREFIX + prefix).getBytes(StandardCharsets.UTF_8);
        try (RocksIterator iter = db.newIterator()) {
            for (iter.seek(scanPrefix); iter.isValid() && startsWith(iter.key(), scanPrefix); iter.next()) {
                byte[] rawKey = iter.key();
                String fullKey = new String(rawKey, StandardCharsets.UTF_8);
                String bizKey = fullKey.substring(STR_KV_PREFIX.length());
                Decoded d = decodeTtl(new String(iter.value(), StandardCharsets.UTF_8));
                if (!expired(d)) {
                    result.put(bizKey, d.value());
                }
            }
        }
        return result;
    }

    /**
     * 构造 字符串 KV 完整 键（业务 键 加 前缀 以 隔离 键 空间）。
     *
     * @param key 业务 键
     * @return 完整 键 字节
     */
    private static byte[] kvKey(String key) {
        return (STR_KV_PREFIX + key).getBytes(StandardCharsets.UTF_8);
    }

    /**
     * 获取 键 级 锁 句柄（同 键 共享 同一 锁，跨 键 互不 影响）。
     *
     * @param key 业务 键
     * @return 锁 句柄
     */
    private Object kvKeyLock(String key) {
        return kvKeyLocks.computeIfAbsent(key, k -> new Object());
    }

    /** TTL 解码条目：纯值 + 绝对过期毫秒（0 表示不过期）。 */
    private record Decoded(String value, long expiresAt) {
    }

    /** 值尾段编码（与 FileKvEngine 同口径）：{@code value\t<expiresAtMillis>}，无 TTL 时裸值。 */
    private static byte[] encodeTtl(String value, long expiresAt) {
        String raw = expiresAt > 0L ? value + '\t' + expiresAt : value;
        return raw.getBytes(StandardCharsets.UTF_8);
    }

    private static Decoded decodeTtl(String raw) {
        if (raw == null) {
            return null;
        }
        int tab = raw.lastIndexOf('\t');
        if (tab > 0) {
            try {
                long expiresAt = Long.parseLong(raw.substring(tab + 1));
                if (expiresAt > 0L) {
                    return new Decoded(raw.substring(0, tab), expiresAt);
                }
            } catch (NumberFormatException ignored) {
                // 非数字尾段：按裸值处理
            }
        }
        return new Decoded(raw, 0L);
    }

    private static boolean expired(Decoded d) {
        return d != null && d.expiresAt() > 0L && d.expiresAt() <= System.currentTimeMillis();
    }

    @Override
    public boolean supportsCompareAndSet() {
        return true;
    }

    /**
     * 原子比较更新：既有键级锁串行读-改-写（与 incr 同口径，进程内原子）。
     * 已过期键视为不存在；{@code ttl} 非空设新过期，为空保留原过期；条件创建必须带 TTL。
     */
    @Override
    public boolean compareAndSet(String key, String expectedValue, String newValue, java.time.Duration ttl) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("键不能为空");
        }
        if (ttl != null && (ttl.isNegative() || ttl.isZero())) {
            throw new IllegalArgumentException("过期时长必须为正时长: " + ttl);
        }
        if (expectedValue == null && newValue != null && ttl == null) {
            throw new IllegalArgumentException("条件创建必须指定过期时长");
        }
        RocksDB db = currentDB();
        if (db == null) {
            throw new IllegalStateException("RocksDB 数据源未连接");
        }
        synchronized (kvKeyLock(key)) {
            try {
                byte[] raw = db.get(kvKey(key));
                Decoded current = raw == null ? null : decodeTtl(new String(raw, StandardCharsets.UTF_8));
                if (expired(current)) {
                    current = null;
                }
                String currentValue = current == null ? null : current.value();
                boolean matched = expectedValue == null ? currentValue == null
                        : expectedValue.equals(currentValue);
                if (!matched) {
                    return false;
                }
                if (newValue == null) {
                    db.delete(kvKey(key));
                } else {
                    long expiresAt = ttl != null
                            ? System.currentTimeMillis() + ttl.toMillis()
                            : (current == null ? 0L : current.expiresAt());
                    db.put(kvKey(key), encodeTtl(newValue, expiresAt));
                }
                return true;
            } catch (RocksDBException e) {
                throw new IllegalStateException("RocksDB 字符串 KV 比较更新失败: " + key, e);
            }
        }
    }

    @Override
    public boolean supportsTtl() {
        return true;
    }

    @Override
    public void put(String key, String value, java.time.Duration ttl) {
        if (ttl == null || ttl.isNegative() || ttl.isZero()) {
            throw new IllegalArgumentException("TTL 必须为正时长: " + ttl);
        }
        RocksDB db = currentDB();
        if (db == null) {
            throw new IllegalStateException("RocksDB 数据源未连接");
        }
        try {
            if (value == null) {
                db.delete(kvKey(key));
            } else {
                db.put(kvKey(key), encodeTtl(value, System.currentTimeMillis() + ttl.toMillis()));
            }
        } catch (RocksDBException e) {
            throw new IllegalStateException("RocksDB 字符串 KV 写入(TTL)失败: " + key, e);
        }
    }

    @Override
    public long ttl(String key) {
        RocksDB db = currentDB();
        if (db == null) {
            return -2L;
        }
        try {
            byte[] raw = db.get(kvKey(key));
            if (raw == null) {
                return -2L;
            }
            Decoded d = decodeTtl(new String(raw, StandardCharsets.UTF_8));
            if (d == null || expired(d)) {
                return -2L;
            }
            if (d.expiresAt() <= 0L) {
                return -1L;
            }
            long remainingMs = d.expiresAt() - System.currentTimeMillis();
            return remainingMs <= 0L ? -2L : (remainingMs + 999L) / 1000L;
        } catch (RocksDBException e) {
            throw new IllegalStateException("RocksDB 字符串 KV ttl 读取失败: " + key, e);
        }
    }

    @Override
    public void expire(String key, long seconds) {
        if (seconds <= 0L) {
            throw new IllegalArgumentException("过期秒数必须大于 0: " + seconds);
        }
        RocksDB db = currentDB();
        if (db == null) {
            throw new IllegalStateException("RocksDB 数据源未连接");
        }
        synchronized (kvKeyLock(key)) {
            try {
                byte[] raw = db.get(kvKey(key));
                Decoded current = raw == null ? null : decodeTtl(new String(raw, StandardCharsets.UTF_8));
                if (current == null || expired(current)) {
                    throw new IllegalStateException("键不存在或已过期: " + key);
                }
                db.put(kvKey(key), encodeTtl(current.value(),
                        System.currentTimeMillis() + seconds * 1000L));
            } catch (RocksDBException e) {
                throw new IllegalStateException("RocksDB 字符串 KV expire 失败: " + key, e);
            }
        }
    }

    // ==================== DocumentStore 文档实现 ====================

    /**
     * 插入（文档 与 FTS 索引 条目 同 批 原子 写 入，集合 级 锁 串行化，崩溃 不 产生 孤 文档）
     */
    @Override
    public <T> T insert(String collection, T document) {
        RocksDB db = currentDB();
        if (db == null) {
            throw new IllegalStateException("RocksDB 数据源未连接");
        }
        Map<String, Object> docMap = toDocumentMap(document);
        Object rawId = docMap.get("id");
        if (rawId == null || String.valueOf(rawId).isEmpty()) {
            throw new IllegalArgumentException("RocksDB 文档缺少 id 字段，无法插入集合: " + collection);
        }
        String id = String.valueOf(rawId);
        String key = DOC_PREFIX + collection + ":" + id;
        byte[] docJson = toJson(docMap).getBytes(StandardCharsets.UTF_8);
        synchronized (ftsCollectionLock(collection)) {
            buildFtsIndex(db, collection, docMap, key, docJson);
        }
        return document;
    }

    /**
     * 查找byid
    */
    @Override
    @SuppressWarnings("unchecked")
    public <T> T findById(String collection, Object id, Class<T> documentClass) {
        RocksDB db = currentDB();
        if (db == null) {
            return null;
        }
        String key = DOC_PREFIX + collection + ":" + id;
        try {
            byte[] value = db.get(key.getBytes(StandardCharsets.UTF_8));
            if (value == null) {
                return null;
            }
            return fromJson(new String(value, StandardCharsets.UTF_8), documentClass);
        } catch (RocksDBException e) {
            throw new IllegalStateException("RocksDB 文档读取失败: " + key, e);
        }
    }

    /**
     * 更新（旧 索引 移除 + 新 文档 + 新 索引 同 批 原子 写 入，集合 级 锁 串行化）
     */
    @Override
    @SuppressWarnings("unchecked")
    public <T> T update(String collection, Object id, T document) {
        RocksDB db = currentDB();
        if (db == null) {
            return null;
        }
        String key = DOC_PREFIX + collection + ":" + id;
        synchronized (ftsCollectionLock(collection)) {
            try {
                byte[] existing = db.get(key.getBytes(StandardCharsets.UTF_8));
                if (existing == null) {
                    return null;
                }
                Map<String, Object> docMap = toDocumentMap(document);
                docMap.putIfAbsent("id", String.valueOf(id));
                Map<String, Object> oldDoc = MAPPER.readValue(new String(existing, StandardCharsets.UTF_8), Map.class);
                byte[] docJson = toJson(docMap).getBytes(StandardCharsets.UTF_8);
                removeFtsIndex(db, collection, oldDoc, key, docJson, docMap);
                return document;
            } catch (RocksDBException e) {
                throw new IllegalStateException("RocksDB 文档更新失败: " + key, e);
            } catch (JsonProcessingException e) {
                throw new IllegalStateException("RocksDB 文档更新失败: 反序列化旧文档", e);
            }
        }
    }

    /**
     * 删除（文档 + FTS 索引 条目 同 批 原子 移除，集合 级 锁 串行化）
    */
    @Override
    public boolean delete(String collection, Object id) {
        RocksDB db = currentDB();
        if (db == null) {
            return false;
        }
        String key = DOC_PREFIX + collection + ":" + id;
        synchronized (ftsCollectionLock(collection)) {
            try {
                byte[] existing = db.get(key.getBytes(StandardCharsets.UTF_8));
                if (existing == null) {
                    return false;
                }
                Map<String, Object> oldDoc = MAPPER.readValue(new String(existing, StandardCharsets.UTF_8), Map.class);
                removeFtsIndex(db, collection, oldDoc, key, null, null);
                return true;
            } catch (RocksDBException e) {
                throw new IllegalStateException("RocksDB 文档删除失败: " + key, e);
            } catch (JsonProcessingException e) {
                throw new IllegalStateException("RocksDB 文档删除失败: 反序列化旧文档", e);
            }
        }
    }

    /**
     * 查找全部
    */
    @Override
    @SuppressWarnings("unchecked")
    public <T> List<T> findAll(String collection, Class<T> documentClass) {
        RocksDB db = currentDB();
        if (db == null) {
            return Collections.emptyList();
        }
        byte[] prefix = (DOC_PREFIX + collection + ":").getBytes(StandardCharsets.UTF_8);
        List<T> results = Wraps.list();
        try (RocksIterator iter = db.newIterator()) {
            for (iter.seek(prefix); iter.isValid() && startsWith(iter.key(), prefix); iter.next()) {
                byte[] value = iter.value();
                T doc = fromJson(new String(value, StandardCharsets.UTF_8), documentClass);
                if (doc != null) {
                    results.add(doc);
                }
            }
        }
        return results;
    }

    // ==================== FulltextSearch 全文检索实现 ====================

    /**
     * 创建全文索引（索引 在 insert/update 时 自动 维护，此 方法 为空 操作）
     */
    @Override
    public <T> void createFulltextIndex(Class<T> entityClass, String... fieldNames) {
        // no-op
    }

    /**
     * 搜索
    */
    @Override
    public <T> List<T> search(String query, Class<T> entityClass) {
        return search(query, entityClass, Integer.MAX_VALUE);
    }

    /**
     * 搜索（FTS 单 值 键 布局：FTS_<collection>:<token>:<docId> → 文档 键 字节，按 token 段 匹配）
     */
    @Override
    @SuppressWarnings("unchecked")
    public <T> List<T> search(String query, Class<T> entityClass, int limit) {
        RocksDB db = currentDB();
        if (db == null || StringUtils.isBlank(query)) {
            return Collections.emptyList();
        }
        String token = normalizeToken(query);
        byte[] ftsPrefix = FTS_PREFIX.getBytes(StandardCharsets.UTF_8);
        List<T> results = Wraps.list();
        try (RocksIterator iter = db.newIterator()) {
            for (iter.seek(ftsPrefix); iter.isValid() && startsWith(iter.key(), ftsPrefix); iter.next()) {
                byte[] keyBytes = iter.key();
                String keyStr = new String(keyBytes, StandardCharsets.UTF_8);
                // 键 布局 FTS_<collection>:<token>:<docId>，按 token 段 精确 匹配
                // （collection 与 docId 均 可能 含 冒 号，故 取 倒数 第 二 段 作为 token）
                int lastColon = keyStr.lastIndexOf(':');
                if (lastColon <= 0) {
                    continue;
                }
                int secondLastColon = keyStr.lastIndexOf(':', lastColon - 1);
                if (secondLastColon < 0) {
                    continue;
                }
                String keyToken = keyStr.substring(secondLastColon + 1, lastColon);
                if (!keyToken.equals(token)) {
                    continue;
                }
                // 值 即 文档 键 字节，直 接 读 文档
                byte[] docKey = iter.value();
                byte[] docValue;
                try {
                    docValue = db.get(docKey);
                } catch (RocksDBException e) {
                    throw new IllegalStateException("RocksDB 全文检索 文档 读 取 失败: " + query, e);
                }
                if (docValue != null) {
                    T doc = fromJson(new String(docValue, StandardCharsets.UTF_8), entityClass);
                    if (doc != null) {
                        results.add(doc);
                        if (results.size() >= limit) {
                            break;
                        }
                    }
                }
            }
        }
        return results;
    }

    /**
     * 删除全文索引（集合 级 锁 内 前缀 批量 删除）
    */
    @Override
    public <T> void dropFulltextIndex(Class<T> entityClass, String... fieldNames) {
        RocksDB db = currentDB();
        if (db == null) {
            return;
        }
        String collection = resolveCollection(entityClass);
        byte[] prefix = (FTS_PREFIX + collection + ":").getBytes(StandardCharsets.UTF_8);
        synchronized (ftsCollectionLock(collection)) {
            List<byte[]> keys = Wraps.list();
            try (RocksIterator iter = db.newIterator()) {
                for (iter.seek(prefix); iter.isValid() && startsWith(iter.key(), prefix); iter.next()) {
                    keys.add(iter.key());
                }
            }
            if (keys.isEmpty()) {
                return;
            }
            try (WriteBatch batch = new WriteBatch()) {
                for (byte[] key : keys) {
                    batch.delete(key);
                }
                try (WriteOptions writeOptions = new WriteOptions()) {
                    db.write(writeOptions, batch);
                }
            } catch (RocksDBException e) {
                throw new IllegalStateException("RocksDB 全文索引删除失败: " + collection, e);
            }
        }
    }

    /**
     * 获取 FTS 集合 级 锁 句柄（同 集合 共享 同一 锁，跨 集合 互不 影响）。
     *
     * @param collection 集合名
     * @return 锁 句柄
     */
    private Object ftsCollectionLock(String collection) {
        return ftsCollectionLocks.computeIfAbsent(collection, k -> new Object());
    }

    // ==================== 全文索引辅助方法（单 值 键 布局 + 同 批 原子 写 入） ====================

    /**
     * 为 文档 构建 全文 倒排 索引。
     * <p>FTS 键 布局：{@code FTS_<collection>:<token>:<docId>}，值 为 文档 键 字节
     * （单 值 键，无 多 值 逗号 拼接 的 竞态 与 键 冲突 问题）。
     * 新 索引 条目 与 文档 写 入 共 用 同一 {@link WriteBatch}（{@code newDocJson} 非 空 时
     * 合并 写 入），保证 崩溃 一致 性（C1/C2/L3 修复）。</p>
     *
     * @param db         数据库 实例
     * @param collection 集合名
     * @param docMap     文档 映射
     * @param docKey     文档 键
     * @param newDocJson 新 文档 JSON 字节（非 空 时 同 批 写 入 文档），插入 场景 传 非 空
     */
    private void buildFtsIndex(RocksDB db, String collection, Map<String, Object> docMap, String docKey,
                               byte[] newDocJson) {
        Set<String> ftsKeys = ftsKeysOf(collection, docMap, docIdOf(docKey));
        byte[] docKeyBytes = docKey.getBytes(StandardCharsets.UTF_8);
        if (ftsKeys.isEmpty() && newDocJson == null) {
            return;
        }
        try (WriteBatch batch = new WriteBatch()) {
            if (newDocJson != null) {
                batch.put(docKeyBytes, newDocJson);
            }
            for (String ftsKey : ftsKeys) {
                batch.put(ftsKey.getBytes(StandardCharsets.UTF_8), docKeyBytes);
            }
            try (WriteOptions writeOptions = new WriteOptions()) {
                db.write(writeOptions, batch);
            }
        } catch (RocksDBException e) {
            throw new IllegalStateException("RocksDB 全文索引构建失败: " + collection, e);
        }
    }

    /**
     * 移除 文档 的 全文 倒排 索引（更新 场景 同时 重建 新 词条 条目）。
     * <p>FTS 单 值 键 直接 删除（无 多 值 拼接 竞态）。
     * 与 文档 操作 共 用 同一 {@link WriteBatch}：{@code newDocJson} 非 空 时 同 批 更新 文档，
     * 否则 同 批 删除 文档 键（删除 场景）。{@code newDocMap} 非 空 时 计算 新 词条
     * 集合并 与 旧 集合 求 差：仅 删 失去 的 条目、仅 加 新增 的 条目，共享 条目 不动。</p>
     *
     * @param db         数据库 实例
     * @param collection 集合名
     * @param docMap     旧 文档 映射
     * @param docKey     文档 键
     * @param newDocJson 新 文档 JSON 字节（更新 场景 非 空；删除 场景 传 空 → 同 批 删 文档 键）
     * @param newDocMap  新 文档 映射（更新 场景 非 空，用于 重建 新增 词条；删除 场景 传 空）
     */
    private void removeFtsIndex(RocksDB db, String collection, Map<String, Object> docMap, String docKey,
                                byte[] newDocJson, Map<String, Object> newDocMap) {
        String docId = docIdOf(docKey);
        Set<String> oldKeys = ftsKeysOf(collection, docMap, docId);
        Set<String> newKeys = newDocMap == null ? Collections.emptySet() : ftsKeysOf(collection, newDocMap, docId);
        Set<String> toRemove = Wraps.linkedSet(oldKeys);
        toRemove.removeAll(newKeys);
        Set<String> toAdd = Wraps.linkedSet(newKeys);
        toAdd.removeAll(oldKeys);
        if (toRemove.isEmpty() && toAdd.isEmpty() && newDocJson == null) {
            // 无 FTS 条目 变更 且 无 文档 变更，无需 写 入
            return;
        }
        try (WriteBatch batch = new WriteBatch()) {
            byte[] docKeyBytes = docKey.getBytes(StandardCharsets.UTF_8);
            if (newDocJson != null) {
                batch.put(docKeyBytes, newDocJson);
            } else {
                batch.delete(docKeyBytes);
            }
            for (String ftsKey : toRemove) {
                batch.delete(ftsKey.getBytes(StandardCharsets.UTF_8));
            }
            for (String ftsKey : toAdd) {
                batch.put(ftsKey.getBytes(StandardCharsets.UTF_8), docKeyBytes);
            }
            try (WriteOptions writeOptions = new WriteOptions()) {
                db.write(writeOptions, batch);
            }
        } catch (RocksDBException e) {
            throw new IllegalStateException("RocksDB 全文索引移除失败: " + collection, e);
        }
    }

    /**
     * 计算 文档 的 全部 FTS 条目 键（{@code FTS_<collection>:<token>:<docId>}）。
     *
     * @param collection 集合名
     * @param docMap     文档 映射
     * @param docId      文档 id 段
     * @return 条目 键 集合（去 重，保持 出现 顺序）
     */
    private static Set<String> ftsKeysOf(String collection, Map<String, Object> docMap, String docId) {
        Set<String> keys = Wraps.linkedSet();
        for (Map.Entry<String, Object> entry : docMap.entrySet()) {
            if (entry.getValue() instanceof String text) {
                for (String token : tokenize(text)) {
                    keys.add(FTS_PREFIX + collection + ":" + token + ":" + docId);
                }
            }
        }
        return keys;
    }

    /**
     * 从 文档 键 提取 文档 id（{@code DOC:<collection>:<id>} → {@code <id>}）。
     *
     * @param docKey 文档 键
     * @return 文档 id
     */
    private static String docIdOf(String docKey) {
        int lastColon = docKey.lastIndexOf(':');
        return lastColon > 0 ? docKey.substring(lastColon + 1) : docKey;
    }

    /**
     * 分词（简单 按 空格/标点 切 分，转 小 写）。
     *
     * @param text 文本
     * @return 分 词 结果 列表
     */
    private static List<String> tokenize(String text) {
        List<String> tokens = Wraps.list();
        for (String part : text.toLowerCase().split("[^\\p{L}\\p{N}]+")) {
            if (!part.isEmpty()) {
                tokens.add(part);
            }
        }
        return tokens;
    }

    /**
     * 规范 化 检索 词（小 写）。
     *
     * @param token 检索 词
     * @return 规范 化 结果
     */
    private static String normalizeToken(String token) {
        return token.toLowerCase();
    }

    /**
     * 解析 实体 类 对应 的 集合 名（委托 {@link #resolveTableName}）。
     *
     * @param entityClass 实体 类
     * @param <T> 实体 类型
     * @return 集合 名
     */
    private static <T> String resolveCollection(Class<T> entityClass) {
        return AbstractEngine.resolveTableName(entityClass);
    }

    /**
     * 解析 实体 类 对应 的 表 名（委托 基 类 静态 方法，供 ORM 存储 复用）。
     *
     * @param entityClass 实体 类
     * @param <T> 实体 类型
     * @return 表 名
     */
    public static <T> String resolveTableName(Class<T> entityClass) {
        return AbstractEngine.resolveTableName(entityClass);
    }

    // ==================== 文档 序列化 辅助 方法 ====================

    /**
     * 将 通用 对象 转换 为 文档 映射。
     *
     * @param source 源 对象
     * @return 文档 映射
     */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> toDocumentMap(Object source) {
        if (source instanceof Map<?, ?> map) {
            Map<String, Object> result = Wraps.linkedMap();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                result.put(String.valueOf(entry.getKey()), entry.getValue());
            }
            return result;
        }
        return MAPPER.convertValue(source, Map.class);
    }

    /**
     * 将 文档 映射 序列化 为 JSON。
     *
     * @param docMap 文档 映射
     * @return JSON 字符串
     */
    private static String toJson(Map<String, Object> docMap) {
        try {
            return MAPPER.writeValueAsString(docMap);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("文档序列化失败", e);
        }
    }

    /**
     * 将 JSON 反 序列化 为 目标 类型。
     * <p>反 序列化 失败 时 记录 告警 日志（M2 修复），返回 空 让 调用 方 决定 跳 过 策略。</p>
     *
     * @param json          JSON 字符串
     * @param documentClass 目标 类型
     * @param <T>           目标 泛 型
     * @return 目标 类型 实例
     */
    @SuppressWarnings("unchecked")
    private static <T> T fromJson(String json, Class<T> documentClass) {
        try {
            if (documentClass == Map.class) {
                return (T) MAPPER.readValue(json, Map.class);
            }
            return MAPPER.readValue(json, documentClass);
        } catch (JsonProcessingException e) {
            log.warn("RocksDB 文档 反 序列化 失败，跳 过 该 行: {}", documentClass.getName(), e);
            return null;
        }
    }

    // ==================== Lambda ORM 支持 ====================

    /**
     * 当前 引擎 是否 支持 数据库 物理 分页。
     * <p>RocksDB ORM 走 内存 分页（前缀 扫描 后 截取），不支持 物理 计数。</p>
     *
     * @param entityClass 实体 类 类型
     * @return false
     */
    @Override
    protected boolean supportsNativePaging(Class<?> entityClass) {
        return false;
    }

    /**
     * 获取 当前 默认 数据源 对应 的 ORM 存储（与 引擎 共享 表 级 锁 映射，保证 跨 调用 串行）。
     *
     * @return ORM 存储 实例，未 连接 时 返回 空
     */
    private RocksDbOrmStore ormStore() {
        RocksDB db = currentDB();
        return db == null ? null : new RocksDbOrmStore(db, ormTableLocks);
    }

    /**
     * 持久化 实体 列表 到 RocksDB。
     * <p>表 名 取 {@code name}（尊重 调用 者 传入 值，M1 修复——不再 静默 改 写 为
     * 实体 推导 表名）。行 键 按 实体 id 或 自增 序号 分配（序号 分配 在 表 级 锁 内
     * 原子 完成）。</p>
     *
     * @param name 表名
     * @param data 实体 列表
     * @param <T>  实体 类型
     * @return this
     */
    @Override
    public <T> Engine store(String name, List<T> data) {
        RocksDbOrmStore store = ormStore();
        if (store == null) {
            throw new IllegalStateException("RocksDB 数据源未连接");
        }
        if (data == null || data.isEmpty()) {
            return this;
        }
        store.store(name, data);
        return this;
    }

    /**
     * 执行 实体 查询：RocksDB 前缀 扫描 + 可选 WHERE 内存 过滤。
     *
     * @param where       WHERE 子句
     * @param params      参数 数组
     * @param entityClass 实体 类 类型
     * @param limit       限制
     * @param offset      偏移 量
     * @param <T>         实体 类型
     * @return 查询 结果
     */
    @Override
    protected <T> List<T> executeNewQuery(String where, Object[] params, Class<T> entityClass, int limit, int offset) {
        RocksDbOrmStore store = ormStore();
        if (store == null) {
            return Collections.emptyList();
        }
        List<Object> paramList = params != null ? java.util.Arrays.asList(params) : Collections.emptyList();
        return store.query(where, paramList, entityClass, limit, offset);
    }

    /**
     * 执行 实体 更新：WHERE 过滤 命中 行，应用 SET 字段 后 原子 回写 RocksDB。
     * <p>执行前后 依次 回调 {@code EngineInterceptor} 扩展 的
     * {@code beforeUpdate / afterUpdate / onError}。读-改-写 循环 在 表 级 锁 内
     * 串行化（H3 修复）。</p>
     *
     * @param sql 更新 SQL 信息
     * @param <T> 实体 类型
     * @return 影响 行数
     */
    @Override
    public <T> int executeUpdate(UpdateSql<T> sql) {
        String ql = sql.whereClause();
        Object[] params = sql.params() == null ? new Object[0] : sql.params().toArray(new Object[0]);
        List<EngineInterceptor> interceptorList = interceptors();
        for (EngineInterceptor interceptor : interceptorList) {
            interceptor.beforeUpdate(ql, params);
        }
        try {
            int affected = executeUpdateInRocks(sql);
            for (EngineInterceptor interceptor : interceptorList) {
                interceptor.afterUpdate(ql, params, affected);
            }
            return affected;
        } catch (RuntimeException re) {
            for (EngineInterceptor interceptor : interceptorList) {
                interceptor.onError(ql, params, re);
            }
            throw re;
        }
    }

    /**
     * RocksDB ORM 更新 核心 逻辑（解析 SET 子句 + WHERE 参数，回写 命中 行）。
     *
     * @param sql 更新 SQL 信息
     * @param <T> 实体 类型
     * @return 影响 行数
     */
    private <T> int executeUpdateInRocks(UpdateSql<T> sql) {
        RocksDbOrmStore store = ormStore();
        if (store == null) {
            throw new IllegalStateException("RocksDB 数据源未连接");
        }
        // 解析 SET 子句 与 WHERE 参数 边界（与 Lucene 引擎同 语法：正则 逐个 消费 "col = ?"）
        java.util.Map<String, Object> setValues = Wraps.linkedMap();
        String setClause = sql.setClause();
        java.util.List<Object> allParams = sql.params() == null
                ? java.util.Collections.emptyList() : sql.params();
        int paramIdx = 0;
        if (StringUtils.isNotEmpty(setClause)) {
            java.util.regex.Matcher m = SET_ASSIGNMENT.matcher(setClause);
            while (m.find()) {
                if (paramIdx >= allParams.size()) {
                    throw new IllegalStateException("SET 子句占位符数量超过参数数量");
                }
                String col = m.group(1);
                if (!SqlName.isSimple(col)) {
                    throw new IllegalArgumentException("非法字段名: " + col);
                }
                setValues.put(col, allParams.get(paramIdx++));
            }
            if (setValues.isEmpty()) {
                throw new IllegalArgumentException("SET 子句无法解析: " + setClause);
            }
        }
        java.util.List<Object> whereParams = paramIdx < allParams.size()
                ? allParams.subList(paramIdx, allParams.size())
                : java.util.Collections.emptyList();
        return store.update(sql.whereClause(), whereParams, setValues, sql.entityClass());
    }

    /**
     * 执行 实体 删除：WHERE 过滤 命中 行，原子 移除 RocksDB 对应 键。
     * <p>执行前后 依次 回调 {@code EngineInterceptor} 扩展 的
     * {@code beforeUpdate / afterUpdate / onError}。读-删 循环 在 表 级 锁 内
     * 串行化（H3 修复）。</p>
     *
     * @param sql 删除 SQL 信息
     * @param <T> 实体 类型
     * @return 影响 行数
     */
    @Override
    public <T> int executeDelete(DeleteSql<T> sql) {
        String ql = sql.whereClause();
        Object[] params = sql.params() == null ? new Object[0] : sql.params().toArray(new Object[0]);
        List<EngineInterceptor> interceptorList = interceptors();
        for (EngineInterceptor interceptor : interceptorList) {
            interceptor.beforeUpdate(ql, params);
        }
        try {
            int affected = executeDeleteInRocks(sql);
            for (EngineInterceptor interceptor : interceptorList) {
                interceptor.afterUpdate(ql, params, affected);
            }
            return affected;
        } catch (RuntimeException re) {
            for (EngineInterceptor interceptor : interceptorList) {
                interceptor.onError(ql, params, re);
            }
            throw re;
        }
    }

    /**
     * RocksDB ORM 删除 核心 逻辑（WHERE 过滤 命中 行，原子 移除 键）。
     *
     * @param sql 删除 SQL 信息
     * @param <T> 实体 类型
     * @return 影响 行数
     */
    private <T> int executeDeleteInRocks(DeleteSql<T> sql) {
        RocksDbOrmStore store = ormStore();
        if (store == null) {
            throw new IllegalStateException("RocksDB 数据源未连接");
        }
        java.util.List<Object> paramList = sql.params() == null ? java.util.Collections.emptyList() : sql.params();
        return store.delete(sql.whereClause(), paramList, sql.entityClass());
    }

    /**
     * 关闭所有由本引擎自建的数据源（外部传入的 RocksDB 实例不关闭），并清空映射
    */
    @Override
    public void close() {
        for (Map.Entry<String, RocksDB> entry : databases.entrySet()) {
            if (!ownedDataSources.contains(entry.getKey())) {
                continue;
            }
            try {
                entry.getValue().close();
            } catch (Exception e) {
                // 单个数据源关闭失败不阻断其余关闭，但必须留痕
                log.warn("RocksDB 数据源关闭失败 name={}: {}", entry.getKey(), e.getMessage(), e);
            }
        }
        databases.clear();
        ownedDataSources.clear();
        dataSources.clear();
    }
}
