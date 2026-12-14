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
 * <p>数据文件为制表符分隔的 {@code key=value} 行（值可含等号，首个 {@code =} 分隔；
 * 键禁止含换行/制表符）。每次写入整表原子替换（临时文件 + {@code ATOMIC_MOVE}），
 * 读时走内存缓存、失效后回源；进程内单锁串行写，与 FileEngine 分段表「单写者」同口径，
 * 跨进程并发写不做锁（后写覆盖先写，与 FileEngine 单进程口径一致）。</p>
 *
 * <p>SPI 别名为 {@code file}，可经 {@code ServiceProvider.of(KvEngine.class).getExtension("file")}
 * 取用；默认文件可经 {@code -Dkv.file.path} 或无参构造后 {@link #setFile(File)} 指定，
 * 缺省为 {@code {user.home}/.chua/kv/file-kv.tsv}。</p>
 *
 * <p>TTL：落盘格式仅 key/value，不存过期时间，{@code supportsTtl()} 返回 false，
 * 带 TTL 的写入按契约默认抛 {@code UnsupportedOperationException}，不静默吞过期。</p>
 */
@Spi("file")
public class FileKvEngine implements KvEngine, AutoCloseable {

    /** 默认 KV 文件属性名。 */
    public static final String FILE_PROPERTY = "kv.file.path";

    private volatile File file;
    private final ConcurrentHashMap<String, String> cache = new ConcurrentHashMap<>();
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
        return cache.get(key);
    }

    @Override
    public void put(String key, String value) {
        requireKey(key);
        synchronized (lock) {
            ensureLoadedLocked();
            if (value == null) {
                cache.remove(key);
            } else {
                cache.put(key, value);
            }
            persistLocked();
            version.incrementAndGet();
        }
    }

    @Override
    public boolean containsKey(String key) {
        requireKey(key);
        ensureLoaded();
        return cache.containsKey(key);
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
            String cur = cache.get(key);
            long next = (cur == null ? 0L : parseLongOrZero(cur)) + 1L;
            cache.put(key, Long.toString(next));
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
        TreeMap<String, String> out = new TreeMap<>();
        for (Map.Entry<String, String> e : cache.entrySet()) {
            if (e.getKey().startsWith(prefix)) {
                out.put(e.getKey(), e.getValue());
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
     * <p>{@code expectedValue} 为 null 表示键不存在；{@code newValue} 为 null 表示删除；
     * {@code ttl} 非空视为不支持（落盘不存过期时间），拒绝时不写入任何数据。</p>
     */
    @Override
    public boolean compareAndSet(String key, String expectedValue, String newValue, Duration ttl) {
        requireKey(key);
        if (ttl != null) {
            throw new UnsupportedOperationException("该 KV 后端不支持 TTL");
        }
        synchronized (lock) {
            ensureLoadedLocked();
            String current = cache.get(key);
            boolean matched = expectedValue == null ? current == null : expectedValue.equals(current);
            if (!matched) {
                return false;
            }
            if (newValue == null) {
                cache.remove(key);
            } else {
                cache.put(key, newValue);
            }
            persistLocked();
            version.incrementAndGet();
            return true;
        }
    }

    @Override
    public boolean supportsTtl() {
        return false;
    }

    @Override
    public void put(String key, String value, Duration ttl) {
        throw new UnsupportedOperationException("该 KV 后端不支持 TTL");
    }

    @Override
    public long ttl(String key) {
        throw new UnsupportedOperationException("该 KV 后端不支持 TTL");
    }

    @Override
    public void expire(String key, long seconds) {
        throw new UnsupportedOperationException("该 KV 后端不支持 TTL");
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
                    cache.put(line.substring(0, idx), line.substring(idx + 1));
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
                for (Map.Entry<String, String> e : cache.entrySet()) {
                    w.write(e.getKey());
                    w.write('=');
                    w.write(e.getValue());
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
}
