package com.chua.datasource.support.kv;

import com.chua.common.support.lang.datasource.kv.KvEngine;
import com.chua.common.support.spi.annotations.Spi;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 基于文件的 {@link KvEngine} 实现：与 {@code FileEngine} 同源落盘口径。
 *
 * <p>数据文件为行：{@code key=value}（无 TTL）或 {@code key=value\t<expiresAtMillis>}
 * （带 TTL 尾段；值可含等号，首个 {@code =} 分隔；键禁止含换行/制表符）。
 * 旧两段格式仍可读（值含制表符时按「最后一个制表符后纯数字」判定尾段）；
 * 每次写入整表原子替换（临时文件 + {@code ATOMIC_MOVE}），
 * 读时走内存缓存、失效后回源；进程内单锁串行写，与 FileEngine 分段表「单写者」同口径，
 * 跨进程并发写不做锁（后写覆盖先写，与 FileEngine 单进程口径一致）。</p>
 *
 * <p>SPI 别名为 {@code file}，可经 {@code ServiceProvider.of(KvEngine.class).getExtension("file")}
 * 取用；默认文件可经 {@code -Dkv.file.path} 或无参构造后 {@link #setFile(File)} 指定，
 * 缺省为 {@code {user.home}/.chua/kv/file-kv.tsv}。</p>
 *
 * <p>TTL：带 TTL 的写入在尾段落盘绝对过期毫秒；读时惰性剔除已过期键
 * （{@link #get} / {@link #containsKey} / {@link #findAllByPrefix} 均不返回已过期键），
 * 与 Redis / JDBC 引擎的惰性过期语义一致。进程内缓存持有到期时间并在每次访问时判读。</p>
 */
@Spi("file")
public class FileKvEngine implements KvEngine, AutoCloseable {

    /** 默认 KV 文件属性名。 */
    public static final String FILE_PROPERTY = "kv.file.path";

    private volatile File file;
    /** 键 → 值 + 过期毫秒（0 表示不过期）；过期键在访问时惰性剔除不回。 */
    private final ConcurrentHashMap<String, Entry> cache = new ConcurrentHashMap<>();
    private volatile boolean loaded;
    private final Object lock = new Object();
    private final AtomicLong version = new AtomicLong();

    /**
     * 无参构造：文件取系统属性 {@code kv.file.path}，缺省为 {@code ~/.chua/kv/file-kv.tsv}。
     * SPI 按名取用走此构造，首次读写时惰性加载。
     */
    public FileKvEngine() {
        String p = System.getProperty(FILE_PROPERTY);
        this.file = (p == null || p.isBlank())
                ? new File(System.getProperty("user.home"), ".chua/kv/file-kv.tsv")
                : new File(p);
    }

    /**
     * 指定文件构造（编程装配，测试与显式落盘用）。
     *
     * @param file KV 文件
     */
    public FileKvEngine(File file) {
        if (file == null) {
            throw new IllegalArgumentException("KV 文件不能为空");
        }
        this.file = file;
    }

    /**
     * 设置 KV 文件并失效缓存（切换后下一次读写回源）。
     *
     * @param file KV 文件
     */
    public void setFile(File file) {
        if (file == null) {
            throw new IllegalArgumentException("KV 文件不能为空");
        }
        synchronized (lock) {
            this.file = file;
            cache.clear();
            loaded = false;
        }
    }

    /** 当前 KV 文件。 */
    public File getFile() {
        return file;
    }

    @Override
    public String get(String key) {
        requireKey(key);
        ensureLoaded();
        Entry entry = liveEntry(key);
        return entry == null ? null : entry.value();
    }

    @Override
    public void put(String key, String value) {
        requireKey(key);
        synchronized (lock) {
            ensureLoadedLocked();
            if (value == null) {
                cache.remove(key);
            } else {
                cache.put(key, new Entry(value, 0L));
            }
            persistLocked();
            version.incrementAndGet();
        }
    }

    @Override
    public boolean containsKey(String key) {
        requireKey(key);
        ensureLoaded();
        return liveEntry(key) != null;
    }

    @Override
    public boolean delete(String key) {
        requireKey(key);
        synchronized (lock) {
            ensureLoadedLocked();
            boolean removed = cache.remove(key) != null;
            if (removed) {
                persistLocked();
                version.incrementAndGet();
            }
            return removed;
        }
    }

    @Override
    public long incr(String key) {
        requireKey(key);
        synchronized (lock) {
            ensureLoadedLocked();
            Entry cur = liveEntryLocked(key);
            long next = (cur == null ? 0L : parseLongOrZero(cur.value())) + 1L;
            // 递增保留既有 TTL（Redis INCR 不改过期语义）；过期键从 1 起计。
            long keep = cur == null ? 0L : cur.expiresAt();
            cache.put(key, new Entry(Long.toString(next), keep));
            persistLocked();
            version.incrementAndGet();
            return next;
        }
    }

    @Override
    public Map<String, String> findAllByPrefix(String prefix) {
        if (prefix == null) {
            throw new IllegalArgumentException("前缀不能为空");
        }
        ensureLoaded();
        long now = System.currentTimeMillis();
        TreeMap<String, String> out = new TreeMap<>();
        for (Map.Entry<String, Entry> e : cache.entrySet()) {
            if (e.getKey().startsWith(prefix) && !isExpired(e.getValue(), now)) {
                out.put(e.getKey(), e.getValue().value());
            }
        }
        return out;
    }

    @Override
    public boolean supportsCompareAndSet() {
        return true;
    }

    /**
     * 原子比较更新（进程内单锁内完成比较与写入，跨进程不保证原子性，与 FileEngine 单写者同口径）。
     * <p>{@code expectedValue} 为 null 表示键不存在（已过期键视为不存在）；
     * {@code newValue} 为 null 表示删除；{@code ttl} 非空设置新过期（尾段落盘），
     * 为空保留原过期；创建新键时 {@code ttl} 为空直接拒绝（KvEngine 契约）。</p>
     */
    @Override
    public boolean compareAndSet(String key, String expectedValue, String newValue, Duration ttl) {
        requireKey(key);
        if (ttl != null && (ttl.isNegative() || ttl.isZero())) {
            throw new IllegalArgumentException("过期时长必须为正时长: " + ttl);
        }
        synchronized (lock) {
            ensureLoadedLocked();
            Entry current = liveEntryLocked(key);
            String currentValue = current == null ? null : current.value();
            boolean matched = expectedValue == null ? currentValue == null
                    : expectedValue.equals(currentValue);
            if (!matched) {
                return false;
            }
            if (expectedValue == null && newValue != null && ttl == null) {
                throw new IllegalArgumentException("条件创建必须指定过期时长");
            }
            if (newValue == null) {
                cache.remove(key);
            } else {
                long expiresAt = ttl != null
                        ? System.currentTimeMillis() + ttl.toMillis()
                        : (current == null ? 0L : current.expiresAt());
                cache.put(key, new Entry(newValue, expiresAt));
            }
            persistLocked();
            version.incrementAndGet();
            return true;
        }
    }

    @Override
    public boolean supportsTtl() {
        return true;
    }

    @Override
    public void put(String key, String value, Duration ttl) {
        requireKey(key);
        if (ttl == null || ttl.isNegative() || ttl.isZero()) {
            throw new IllegalArgumentException("TTL 必须为正时长: " + ttl);
        }
        synchronized (lock) {
            ensureLoadedLocked();
            if (value == null) {
                cache.remove(key);
            } else {
                cache.put(key, new Entry(value, System.currentTimeMillis() + ttl.toMillis()));
            }
            persistLocked();
            version.incrementAndGet();
        }
    }

    @Override
    public long ttl(String key) {
        requireKey(key);
        ensureLoaded();
        Entry entry = liveEntry(key);
        if (entry == null) {
            return -2L;
        }
        if (entry.expiresAt() <= 0L) {
            return -1L;
        }
        long remainingMs = entry.expiresAt() - System.currentTimeMillis();
        if (remainingMs <= 0L) {
            return -2L;
        }
        return (remainingMs + 999L) / 1000L;
    }

    @Override
    public void expire(String key, long seconds) {
        requireKey(key);
        if (seconds <= 0L) {
            throw new IllegalArgumentException("过期秒数必须大于 0: " + seconds);
        }
        synchronized (lock) {
            ensureLoadedLocked();
            Entry current = liveEntryLocked(key);
            if (current == null) {
                throw new IllegalStateException("键不存在或已过期: " + key);
            }
            cache.put(key, new Entry(current.value(),
                    System.currentTimeMillis() + seconds * 1000L));
            persistLocked();
            version.incrementAndGet();
        }
    }

    @Override
    public void close() {
        // 落盘已在每次写入后完成，close 仅清缓存
        synchronized (lock) {
            cache.clear();
            loaded = false;
        }
    }

    private void requireKey(String key) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("键不能为空");
        }
        if (key.indexOf('\n') >= 0 || key.indexOf('\r') >= 0 || key.indexOf('\t') >= 0) {
            throw new IllegalArgumentException("键禁止含换行或制表符: " + key);
        }
    }

    private void ensureLoaded() {
        if (loaded) {
            return;
        }
        synchronized (lock) {
            ensureLoadedLocked();
        }
    }

    private void ensureLoadedLocked() {
        if (loaded) {
            return;
        }
        cache.clear();
        Path p = file.toPath();
        if (Files.exists(p)) {
            try (BufferedReader r = Files.newBufferedReader(p, StandardCharsets.UTF_8)) {
                String line;
                while ((line = r.readLine()) != null) {
                    if (line.isEmpty() || line.startsWith("#")) {
                        continue;
                    }
                    int idx = line.indexOf('=');
                    if (idx <= 0) {
                        continue;
                    }
                    String rawValue = line.substring(idx + 1);
                    // 尾段判定：最后一个制表符之后为纯数字且 >0 视为过期毫秒；其余整体为值
                    //（值本身含制表符 + 数字后缀时会误判——旧格式文件该组合极少，新写出恒三段）。
                    int tab = rawValue.lastIndexOf('\t');
                    if (tab > 0) {
                        String tail = rawValue.substring(tab + 1);
                        try {
                            long expiresAt = Long.parseLong(tail);
                            if (expiresAt > 0L) {
                                cache.put(line.substring(0, idx),
                                        new Entry(rawValue.substring(0, tab), expiresAt));
                                continue;
                            }
                        } catch (NumberFormatException ignored) {
                            // 非纯数字尾段：整体为值
                        }
                    }
                    cache.put(line.substring(0, idx), new Entry(rawValue, 0L));
                }
            } catch (IOException e) {
                throw new IllegalStateException("读取 KV 文件失败: " + p, e);
            }
        }
        loaded = true;
    }

    private void persistLocked() {
        Path target = file.toPath();
        try {
            Path parent = target.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
            try (BufferedWriter w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
                long now = System.currentTimeMillis();
                for (Map.Entry<String, Entry> e : cache.entrySet()) {
                    // 落盘时顺手清掉已过期键，文件不长期累积死键
                    if (isExpired(e.getValue(), now)) {
                        continue;
                    }
                    w.write(e.getKey());
                    w.write('=');
                    w.write(e.getValue().value());
                    if (e.getValue().expiresAt() > 0L) {
                        w.write('\t');
                        w.write(Long.toString(e.getValue().expiresAt()));
                    }
                    w.write('\n');
                }
            }
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new IllegalStateException("写入 KV 文件失败: " + target, e);
        }
    }

    private long parseLongOrZero(String v) {
        try {
            return Long.parseLong(v.trim());
        } catch (RuntimeException e) {
            return 0L;
        }
    }

    /** 缓存条目：值 + 绝对过期毫秒（0 表示不过期）。 */
    private record Entry(String value, long expiresAt) {
    }

    private boolean isExpired(Entry entry, long now) {
        return entry.expiresAt() > 0L && entry.expiresAt() <= now;
    }

    /** 读路径取活键（已过期返回 null 并顺手剔除）。调用方须已持有 lock 或不在写路径。 */
    private Entry liveEntry(String key) {
        Entry entry = cache.get(key);
        if (entry == null) {
            return null;
        }
        if (isExpired(entry, System.currentTimeMillis())) {
            cache.remove(key, entry);
            synchronized (lock) {
                persistLocked();
            }
            return null;
        }
        return entry;
    }

    /** 写路径（lock 内）取活键：已过期视为不存在并剔除。 */
    private Entry liveEntryLocked(String key) {
        Entry entry = cache.get(key);
        if (entry != null && isExpired(entry, System.currentTimeMillis())) {
            cache.remove(key, entry);
            return null;
        }
        return entry;
    }
}
