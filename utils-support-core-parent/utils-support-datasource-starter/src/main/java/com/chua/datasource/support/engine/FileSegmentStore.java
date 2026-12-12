package com.chua.datasource.support.engine;

import com.chua.common.support.lang.json.Json;
import lombok.extern.slf4j.Slf4j;

import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;

/**
 * 文件引擎的分片存储底座：把「一张表」拆成按序的段文件（part-*.jsonl），
 * 内存只保留未落盘的热行，冷数据在磁盘上按需分段读取。
 *
 * <h2>为什么需要它</h2>
 * {@link FileEngine} 原实现把整表读进内存、每次更新/删除整表重写源文件：
 * 10 万行以上就会明显吃堆，写放大是 O(n)。本类把存储拆成
 * 「热缓冲 + 有序段文件」，读只碰命中的段、写只追加或重写受影响的段。
 *
 * <h2>目录布局</h2>
 * <pre>
 * &lt;源文件&gt;.d/
 *   meta.properties      columns=... / rowsPerSegment=...
 *   part-000001.jsonl
 *   part-000002.jsonl
 * </pre>
 * 段内是 <b>JSON Lines</b>（一行一个对象）：CSV 往返会把数字/布尔/空值统一变成字符串，
 * 刷盘后 {@code age > 60} 之类比较与排序会静默失效，因此段文件必须保留原始类型。
 * 首启从源文件导入一次；之后一切读写都走段目录，源文件仅作为「首次导入的初始数据」。
 *
 * <h2>持久化时机</h2>
 * <ul>
 *   <li>{@code flushIntervalMs > 0}：后台线程按间隔把热行刷成新段（默认 1000ms）；</li>
 *   <li>{@code syncImmediately = true}：每次追加后立刻落盘（实时持久化）；</li>
 *   <li>{@code flush()} / {@code close()}：显式刷盘（close 幂等）。</li>
 * </ul>
 *
 * <h2>内存口径</h2>
 * 常驻内存的只有「未落盘热行」与「当前正在扫描/重写的那一段」，
 * 段大小由 {@code rowsPerSegment} 控制（默认 5 万行）。
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
final class FileSegmentStore implements AutoCloseable {

    /**
     * 元数据文件名
     */
    private static final String META_FILE = "meta.properties";

    /**
     * 段文件名前缀
     */
    private static final String PART_PREFIX = "part-";

    /**
     * 段文件后缀
     */
    private static final String PART_SUFFIX = ".jsonl";

    /**
     * 每段默认行数
     */
    static final int DEFAULT_ROWS_PER_SEGMENT = 50_000;

    /**
     * 默认刷盘间隔（毫秒）
     */
    static final long DEFAULT_FLUSH_INTERVAL_MS = 1_000L;

    /**
     * 默认自动切换分段模式的行数阈值（低于此值保持纯内存，行为与历史版本一致）
     */
    static final long DEFAULT_AUTO_SEGMENT_THRESHOLD = 100_000L;

    /**
     * 段目录（{@code <源文件>.d}）
     */
    private final File dir;

    /**
     * 每段行数
     */
    private final int rowsPerSegment;

    /**
     * 是否每次追加后立即落盘
     */
    private final boolean syncImmediately;

    /**
     * 列顺序（写段与写回时的表头来源）
     */
    private final List<String> columns;

    /**
     * 有序段文件列表（只读视图给调用方，内部加锁维护）
     */
    private final List<File> parts = new ArrayList<>();

    /**
     * 未落盘热行（常驻内存的唯一数据）
     */
    private final List<Map<String, Object>> hot = new ArrayList<>();

    /**
     * 总行数（已落盘段 + 热行），近似值用于统计
     */
    private final AtomicLong totalRows = new AtomicLong();

    /**
     * 段序号（单调递增，保证文件名有序）
     */
    private final AtomicLong seq = new AtomicLong();

    /**
     * 串行锁：追加/刷盘/重写都在同一把锁下，避免段文件互相踩踏
     */
    private final Object lock = new Object();

    /**
     * 当前可追加的段（null 表示下次写入要新建）；同一段写满 {@code rowsPerSegment} 才换新文件。
     */
    private File currentPart;

    /**
     * 当前段已有的行数
     */
    private int currentPartRows;

    /**
     * 定时刷盘线程（flushIntervalMs > 0 时创建）
     */
    private final ScheduledExecutorService flusher;

    /**
     * 是否已关闭
     */
    private volatile boolean closed;

    /**
     * 私有构造：由 {@link #open} 统一初始化。
     */
    private FileSegmentStore(File dir, List<String> columns, int rowsPerSegment,
                             long flushIntervalMs, boolean syncImmediately) {
        this.dir = dir;
        this.columns = columns;
        this.rowsPerSegment = rowsPerSegment > 0 ? rowsPerSegment : DEFAULT_ROWS_PER_SEGMENT;
        this.syncImmediately = syncImmediately;
        this.flusher = flushIntervalMs > 0
                ? new java.util.concurrent.ScheduledThreadPoolExecutor(1, r -> {
                    Thread t = new Thread(r, "file-segment-flush-" + dir.getName());
                    t.setDaemon(true);
                    return t;
                })
                : null;
        if (flusher != null) {
            flusher.scheduleWithFixedDelay(this::safeFlush, flushIntervalMs, flushIntervalMs,
                    TimeUnit.MILLISECONDS);
        }
    }

    /**
     * 打开（或首次建立）分片目录。
     *
     * @param source          源文件（首次导入用）
     * @param initialColumns  源文件识别出的列顺序
     * @param initialRows     源文件已解析的行（首次导入用；为空表示目录已存在或空表）
     * @param rowsPerSegment  每段行数（≤0 用默认）
     * @param flushIntervalMs 刷盘间隔（≤0 表示不定时刷，仅显式 flush/close 落盘）
     * @param syncImmediately 是否每次追加即落盘
     * @return 分片存储实例
     * @throws IOException 目录或段文件读写失败
     */
    static FileSegmentStore open(File source, List<String> initialColumns,
                                 List<Map<String, Object>> initialRows,
                                 int rowsPerSegment, long flushIntervalMs,
                                 boolean syncImmediately) throws IOException {
        File dir = segmentsDir(source);
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("无法创建分片目录: " + dir.getAbsolutePath());
        }
        List<String> columns = initialColumns == null ? new ArrayList<>() : new ArrayList<>(initialColumns);
        if (columns.isEmpty()) {
            // 目录已存在时列顺序只能从 meta.properties 恢复：
            // 少了它 writeHeader 会写出空表头，后续追加行全部丢失
            columns.addAll(readColumns(dir));
        }
        FileSegmentStore store = new FileSegmentStore(dir, columns, rowsPerSegment,
                flushIntervalMs, syncImmediately);
        boolean firstTime = store.partsOf(dir).isEmpty();
        if (firstTime && initialRows != null && !initialRows.isEmpty()) {
            // 首次导入：整表已在内存（调用方读源文件时产生），一次写成若干段后即释放
            store.importRows(initialRows);
        } else {
            store.reloadParts();
        }
        store.recountRows();
        store.syncCurrentPart();
        store.writeMeta();
        return store;
    }

    /**
     * 从 {@code meta.properties} 恢复列顺序（文件不存在或损坏时返回空列表）。
     *
     * @param dir 段目录
     * @return 列名列表
     */
    private static List<String> readColumns(File dir) {
        File meta = new File(dir, META_FILE);
        if (!meta.isFile()) {
            return new ArrayList<>();
        }
        java.util.Properties properties = new java.util.Properties();
        try (java.io.Reader reader = new java.io.InputStreamReader(
                Files.newInputStream(meta.toPath()), StandardCharsets.UTF_8)) {
            properties.load(reader);
        } catch (IOException e) {
            log.warn("[FileSegment] 读元数据失败: {}", meta.getAbsolutePath());
            return new ArrayList<>();
        }
        String raw = properties.getProperty("columns", "");
        if (raw.isEmpty()) {
            return new ArrayList<>();
        }
        return new ArrayList<>(java.util.Arrays.asList(raw.split(",", -1)));
    }

    /**
     * 源文件是否已经有分片段目录（有则说明该表已处于分段模式，可直接沿用）。
     *
     * @param source 源文件
     * @return true 表示存在至少一个段文件
     */
    static boolean hasSegments(File source) {
        if (source == null) {
            return false;
        }
        File dir = segmentsDir(source);
        // 段可能已被删光（删掉全部行）只剩 meta.properties：
        // 此时必须继续按分段表打开（读到空表），回落去读源文件种子会把已删数据复活。
        return dir.isDirectory() && new File(dir, META_FILE).isFile();
    }

    /**
     * 分片段目录：{@code <源文件>.d}，与源文件同级。
     *
     * @param source 源文件
     * @return 段目录
     */
    private static File segmentsDir(File source) {
        File parent = source.getParentFile();
        return new File(parent == null ? new File(".") : parent, source.getName() + ".d");
    }

    /**
     * 首次导入：按段大小切分写入，不保留内存副本。
     */
    private void importRows(List<Map<String, Object>> rows) throws IOException {
        synchronized (lock) {
            currentPart = null;
            currentPartRows = 0;
            for (Map<String, Object> row : rows) {
                hot.add(new LinkedHashMap<>(row));
                if (hot.size() >= rowsPerSegment) {
                    drainLocked();
                }
            }
            drainLocked();
        }
        log.info("[FileSegment] 首次导入 {} 行到 {} 段: {}", rows.size(), parts.size(), dir.getAbsolutePath());
    }

    /**
     * 打开已有目录时，令「当前段」指向最后一个未写满的段（可直接续写）。
     */
    private void syncCurrentPart() {
        synchronized (lock) {
            currentPart = parts.isEmpty() ? null : parts.get(parts.size() - 1);
            currentPartRows = 0;
            if (currentPart != null) {
                try {
                    currentPartRows = (int) countLines(currentPart);
                } catch (IOException e) {
                    log.warn("[FileSegment] 统计当前段行数失败: {}", currentPart.getAbsolutePath());
                }
                if (currentPartRows >= rowsPerSegment) {
                    currentPart = null;
                    currentPartRows = 0;
                }
            }
        }
    }

    /**
     * 追加一行（进热缓冲；达段上限或 syncImmediately 时落盘）。
     *
     * @param row 行数据
     */
    void append(Map<String, Object> row) {
        if (row == null) {
            return;
        }
        appendAll(Collections.singletonList(row));
    }

    /**
     * 批量追加：**同一把锁内一次落盘**。
     *
     * <p>实时持久化（{@code syncImmediately}）下逐行调用 {@link #append(Map)}
     * 会每行开关一次段文件；批量插入必须走本方法，否则 1000 行就是 1000 次文件开闭。</p>
     *
     * @param rows 行数据
     */
    void appendAll(List<Map<String, Object>> rows) {
        if (rows == null || rows.isEmpty() || closed) {
            return;
        }
        synchronized (lock) {
            if (closed) {
                return;
            }
            for (Map<String, Object> row : rows) {
                if (row == null) {
                    continue;
                }
                hot.add(new LinkedHashMap<>(row));
                totalRows.incrementAndGet();
            }
            if (syncImmediately || hot.size() >= rowsPerSegment) {
                // 「清空热行 + 写新段」必须在同一把锁内完成：
                // 否则中间窗口里读者既看不到新段、hot 又已被清空 —— 会静默丢行。
                drainLocked();
            }
        }
    }

    /**
     * 把热行刷成新段（调用方须持锁）。
     *
     * <p>写失败时把行回填到热行，宁可下次重试也不能丢数据。</p>
     *
     * @return 本次落盘的行数
     */
    private int drainLocked() {
        if (hot.isEmpty()) {
            return 0;
        }
        List<Map<String, Object>> toWrite = new ArrayList<>(hot);
        hot.clear();
        try {
            int index = 0;
            while (index < toWrite.size()) {
                if (currentPart == null || currentPartRows >= rowsPerSegment) {
                    currentPart = newPartFile();
                    currentPartRows = 0;
                }
                int capacity = rowsPerSegment - currentPartRows;
                int end = Math.min(index + capacity, toWrite.size());
                appendToPart(currentPart, toWrite.subList(index, end));
                currentPartRows += end - index;
                index = end;
            }
            return toWrite.size();
        } catch (IOException e) {
            // 写失败：回填热行，宁可下次重试也不丢数据
            hot.addAll(0, toWrite);
            throw new IllegalStateException("分片写入失败: " + dir.getAbsolutePath(), e);
        }
    }

    /**
     * 新建一个段文件并登记（调用方须持锁）。
     *
     * @return 段文件
     * @throws IOException 创建失败
     */
    private File newPartFile() throws IOException {
        File part = new File(dir, PART_PREFIX + String.format("%09d", seq.incrementAndGet()) + PART_SUFFIX);
        if (!part.createNewFile() && !part.isFile()) {
            throw new IOException("无法创建段文件: " + part.getAbsolutePath());
        }
        parts.add(part);
        return part;
    }

    /**
     * 往段文件追加若干行（JSON Lines）。
     *
     * @param part 段文件
     * @param rows 行
     * @throws IOException 写入失败
     */
    private void appendToPart(File part, List<Map<String, Object>> rows) throws IOException {
        try (Writer writer = new BufferedWriter(new OutputStreamWriter(
                Files.newOutputStream(part.toPath(), StandardOpenOption.APPEND,
                        StandardOpenOption.CREATE), StandardCharsets.UTF_8), 1 << 16)) {
            for (Map<String, Object> row : rows) {
                writer.write(Json.toJson(row));
                writer.write('\n');
            }
        }
    }

    /**
     * 把当前热行刷成新段（后台线程与显式调用共用）。
     */
    void flush() {
        synchronized (lock) {
            if (closed || hot.isEmpty()) {
                return;
            }
            try {
                drainLocked();
            } catch (RuntimeException e) {
                log.error("[FileSegment] 刷盘失败: {}", dir.getAbsolutePath(), e);
            }
        }
    }

    /**
     * 定时刷盘包装：吞异常只记日志，避免定时任务被异常终止。
     */
    private void safeFlush() {
        try {
            flush();
        } catch (RuntimeException e) {
            log.warn("[FileSegment] 定时刷盘异常: {}", e.getMessage());
        }
    }

    /**
     * 列顺序。
     *
     * @return 只读列名列表
     */
    List<String> columns() {
        return Collections.unmodifiableList(columns);
    }

    /**
     * 近似总行数（已落盘段 + 热行）。
     *
     * @return 行数
     */
    long rowCount() {
        return totalRows.get();
    }

    /**
     * 段数量（含热行未落盘时不额外计）。
     *
     * @return 段数
     */
    int segmentCount() {
        synchronized (lock) {
            return parts.size();
        }
    }

    /**
     * 是否还有未落盘热行。
     *
     * @return true 表示内存里有待刷数据
     */
    boolean hasPending() {
        synchronized (lock) {
            return !hot.isEmpty();
        }
    }

    /**
     * 流式扫描：逐段读、逐行判定，只把命中项收进结果（不整表进内存）。
     *
     * <p>顺序：段按文件名升序、段内按写入顺序；热行排在所有段之后。</p>
     *
     * @param filter 行谓词（返回 true 表示命中）
     * @param limit  命中行数上限（≤0 不限）
     * @param offset 命中行数跳过数（≥0）
     * @param mapper 命中行转换（可为 null，表示原样输出 Map）
     * @param sink   结果接收器
     * @return 命中并输出的行数
     */
    int scan(RowPredicate filter, int limit, int offset, RowMapper mapper,
             BiConsumer<Map<String, Object>, Object> sink) {
        if (closed) {
            return 0;
        }
        int skipped = 0;
        long[] counters = new long[2];
        // 段与热行必须在同一把锁下取快照：否则「刷盘正好发生在两次快照之间」时，
        // 同一行既不在快照段里、又已从热行移走 —— 读请求会静默丢行。
        List<File> snapshot;
        List<Map<String, Object>> hotSnapshot;
        synchronized (lock) {
            snapshot = new ArrayList<>(parts);
            hotSnapshot = new ArrayList<>(hot);
        }
        for (File part : snapshot) {
            if (limitReached(counters, limit)) {
                return (int) counters[0];
            }
            List<Map<String, Object>> rows;
            try {
                rows = readPart(part);
            } catch (IOException e) {
                throw new IllegalStateException("分片段读取失败: " + part.getAbsolutePath(), e);
            }
            for (Map<String, Object> row : rows) {
                if (limitReached(counters, limit)) {
                    return (int) counters[0];
                }
                if (filter != null && !filter.test(row)) {
                    continue;
                }
                if (skipped++ < offset) {
                    continue;
                }
                emit(row, mapper, sink);
                counters[0]++;
            }
        }
        // 热行：最后处理（快照已在入口同一把锁下取得，保证「段 + 热行」的顺序与不丢行）
        for (Map<String, Object> row : hotSnapshot) {
            if (limitReached(counters, limit)) {
                break;
            }
            if (filter != null && !filter.test(row)) {
                continue;
            }
            if (skipped++ < offset) {
                continue;
            }
            emit(row, mapper, sink);
            counters[0]++;
        }
        return (int) counters[0];
    }

    /**
     * 命中上限判定。
     */
    private static boolean limitReached(long[] counters, int limit) {
        return limit > 0 && counters[0] >= limit;
    }

    /**
     * 输出一行。
     */
    @SuppressWarnings("unchecked")
    private void emit(Map<String, Object> row, RowMapper mapper,
                      BiConsumer<Map<String, Object>, Object> sink) {
        Object out = mapper == null ? row : mapper.map(row);
        sink.accept(row, out);
    }

    /**
     * 段级更新：只重写「有命中行」的段，未命中的段原样跳过。
     *
     * @param matcher 命中判定
     * @param mutator 命中行的修改（原地修改传入的 Map）
     * @return 受影响行数
     */
    int update(RowPredicate matcher, java.util.function.Consumer<Map<String, Object>> mutator) {
        int affected = 0;
        List<File> snapshot;
        synchronized (lock) {
            snapshot = new ArrayList<>(parts);
        }
        for (File part : snapshot) {
            List<Map<String, Object>> rows;
            try {
                rows = readPart(part);
            } catch (IOException e) {
                throw new IllegalStateException("分片段读取失败: " + part.getAbsolutePath(), e);
            }
            boolean changed = false;
            for (Map<String, Object> row : rows) {
                if (matcher == null || matcher.test(row)) {
                    mutator.accept(row);
                    changed = true;
                    affected++;
                }
            }
            if (changed) {
                try {
                    synchronized (lock) {
                        writePart(part, rows);
                        if (part.equals(currentPart)) {
                            currentPartRows = rows.size();
                        }
                    }
                } catch (IOException e) {
                    throw new IllegalStateException("分片段写回失败: " + part.getAbsolutePath(), e);
                }
            }
        }
        // 热行就地修改，无需刷盘（仍在内存）
        synchronized (lock) {
            for (Map<String, Object> row : hot) {
                if (matcher == null || matcher.test(row)) {
                    mutator.accept(row);
                    affected++;
                }
            }
        }
        return affected;
    }

    /**
     * 段级删除：只重写「有命中行」的段，空段直接删除。
     *
     * @param matcher 命中判定（返回 true 的行被删除）
     * @return 删除行数
     */
    int remove(RowPredicate matcher) {
        int removed = 0;
        List<File> snapshot;
        synchronized (lock) {
            snapshot = new ArrayList<>(parts);
        }
        for (File part : snapshot) {
            List<Map<String, Object>> rows;
            try {
                rows = readPart(part);
            } catch (IOException e) {
                throw new IllegalStateException("分片段读取失败: " + part.getAbsolutePath(), e);
            }
            List<Map<String, Object>> keep = new ArrayList<>(rows.size());
            int dropped = 0;
            for (Map<String, Object> row : rows) {
                if (matcher != null && matcher.test(row)) {
                    dropped++;
                } else {
                    keep.add(row);
                }
            }
            if (dropped == 0) {
                continue;
            }
            removed += dropped;
            try {
                synchronized (lock) {
                    if (keep.isEmpty()) {
                        Files.deleteIfExists(part.toPath());
                        parts.remove(part);
                        if (part.equals(currentPart)) {
                            currentPart = null;
                            currentPartRows = 0;
                        }
                    } else {
                        writePart(part, keep);
                        if (part.equals(currentPart)) {
                            currentPartRows = keep.size();
                        }
                    }
                }
            } catch (IOException e) {
                throw new IllegalStateException("分片段写回失败: " + part.getAbsolutePath(), e);
            }
        }
        synchronized (lock) {
            int before = hot.size();
            hot.removeIf(row -> matcher != null && matcher.test(row));
            removed += before - hot.size();
        }
        totalRows.addAndGet(-removed);
        return removed;
    }

    /**
     * 清空全部段与热行（整表覆盖写时使用）。
     */
    void clear() {
        synchronized (lock) {
            hot.clear();
            for (File part : new ArrayList<>(parts)) {
                try {
                    Files.deleteIfExists(part.toPath());
                } catch (IOException e) {
                    log.warn("[FileSegment] 删除段失败: {}", part.getAbsolutePath());
                }
            }
            parts.clear();
            currentPart = null;
            currentPartRows = 0;
            totalRows.set(0);
        }
        writeMeta();
    }

    /**
     * 整表替换：清空现有段与热行后按段大小重新切段写入。
     *
     * <p>用于「整体写入」与原生 DML（UPDATE/DELETE/INSERT 作用于全表）后的落盘。
     * 调用方需自行把整表读入列表，因此这是 O(n) 内存的显式操作；
     * 常规追加写请用 {@link #append(Map)}。</p>
     *
     * @param rows 新全量行
     */
    void replaceAll(List<Map<String, Object>> rows) {
        synchronized (lock) {
            hot.clear();
            for (File part : new ArrayList<>(parts)) {
                try {
                    Files.deleteIfExists(part.toPath());
                } catch (IOException e) {
                    log.warn("[FileSegment] 删除段失败: {}", part.getAbsolutePath());
                }
            }
            parts.clear();
            currentPart = null;
            currentPartRows = 0;
            totalRows.set(0);
            if (rows != null) {
                for (Map<String, Object> row : rows) {
                    hot.add(row);
                    if (hot.size() >= rowsPerSegment) {
                        drainLocked();
                    }
                }
                drainLocked();
            }
            totalRows.set(rows == null ? 0 : rows.size());
        }
        writeMeta();
    }

    /**
     * 关闭：刷盘并停后台线程（幂等）。
     */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        flush();
        closed = true;
        if (flusher != null) {
            flusher.shutdown();
            try {
                flusher.awaitTermination(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        log.info("[FileSegment] 关闭: {} 段={} 行={}", dir.getAbsolutePath(), segmentCount(), rowCount());
    }

    // ==================== 段文件读写 ====================

    /**
     * 原子写一个段文件（临时文件 + 改名）。
     *
     * <p>段内是 JSON Lines（一行一个对象）：CSV 往返会把数字/布尔/空值统统变成字符串，
     * 导致刷盘后 {@code age > 60} 这类比较与排序静默失效；JSON 保留原始类型。</p>
     */
    private void writePart(File target, List<Map<String, Object>> rows) throws IOException {
        File tmp = new File(dir, target.getName() + ".writing");
        try (Writer writer = new BufferedWriter(new OutputStreamWriter(
                Files.newOutputStream(tmp.toPath()), StandardCharsets.UTF_8), 1 << 16)) {
            for (Map<String, Object> row : rows) {
                writer.write(Json.toJson(row));
                writer.write('\n');
            }
        }
        try {
            Files.move(tmp.toPath(), target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp.toPath());
        }
    }

    /**
     * 读取一个段（整段进内存；段大小由 rowsPerSegment 控制）。
     */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> readPart(File part) throws IOException {
        List<Map<String, Object>> rows = new ArrayList<>();
        if (!part.isFile() || part.length() == 0L) {
            return rows;
        }
        try (java.io.BufferedReader reader = Files.newBufferedReader(part.toPath(), StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                try {
                    Map<String, Object> row = Json.fromJson(line, Map.class);
                    if (row != null) {
                        rows.add(new LinkedHashMap<>(row));
                    }
                } catch (RuntimeException e) {
                    // 崩溃可能留下半行；跳过它继续读，别让整张表不可读
                    log.warn("[FileSegment] 跳过损坏行（{}…）: {}",
                            line.length() > 80 ? line.substring(0, 80) : line, part.getAbsolutePath());
                }
            }
        }
        return rows;
    }

    /**
     * 列出目录下的段文件（按名升序，名字里带 9 位序号保证顺序）。
     */
    private static List<File> partsOf(File dir) {
        File[] files = dir.listFiles((d, name) -> name.startsWith(PART_PREFIX) && name.endsWith(PART_SUFFIX));
        List<File> out = new ArrayList<>();
        if (files != null) {
            Collections.addAll(out, files);
            out.sort((a, b) -> a.getName().compareTo(b.getName()));
        }
        return out;
    }

    /**
     * 重新扫描段目录。
     */
    private void reloadParts() {
        synchronized (lock) {
            parts.clear();
            parts.addAll(partsOf(dir));
            // 段序号从已有文件名继续，避免重名覆盖
            long max = 0;
            for (File part : parts) {
                String name = part.getName();
                try {
                    long value = Long.parseLong(name.substring(PART_PREFIX.length(),
                            name.length() - PART_SUFFIX.length()));
                    max = Math.max(max, value);
                } catch (RuntimeException ignored) {
                    // 非标准命名的段不参与序号推断
                }
            }
            seq.set(max);
        }
    }

    /**
     * 重新统计行数（打开已有目录时调用，一次扫描各段行数）。
     */
    private void recountRows() {
        long total = 0;
        List<File> snapshot;
        synchronized (lock) {
            snapshot = new ArrayList<>(parts);
        }
        for (File part : snapshot) {
            try {
                total += Math.max(0, countLines(part));
            } catch (IOException e) {
                log.warn("[FileSegment] 统计行数失败: {}", part.getAbsolutePath());
            }
        }
        totalRows.set(total + hot.size());
    }

    /**
     * 统计段文件的有效行数（JSON Lines 每行一条记录）。
     *
     * @param part 段文件
     * @return 行数
     * @throws IOException 读取失败
     */
    private static long countLines(File part) throws IOException {
        if (!part.isFile()) {
            return 0L;
        }
        long count = 0L;
        try (java.io.BufferedReader reader = Files.newBufferedReader(part.toPath(), StandardCharsets.UTF_8)) {
            while (reader.readLine() != null) {
                count++;
            }
        }
        return count;
    }

    /**
     * 写元数据（列顺序），供其它进程/会话打开时恢复表头。
     */
    private void writeMeta() {
        File meta = new File(dir, META_FILE);
        java.util.Properties properties = new java.util.Properties();
        properties.setProperty("columns", String.join(",", columns));
        properties.setProperty("rowsPerSegment", String.valueOf(rowsPerSegment));
        try (Writer writer = new OutputStreamWriter(Files.newOutputStream(meta.toPath()),
                StandardCharsets.UTF_8)) {
            properties.store(writer, "file engine segment meta");
        } catch (IOException e) {
            log.warn("[FileSegment] 写元数据失败: {}", meta.getAbsolutePath());
        }
    }

    /**
     * 行谓词。
     */
    @FunctionalInterface
    interface RowPredicate {

        /**
         * 判定一行。
         *
         * @param row 行数据
         * @return 命中返回 true
         */
        boolean test(Map<String, Object> row);
    }

    /**
     * 行转换器。
     */
    @FunctionalInterface
    interface RowMapper {

        /**
         * 转换一行。
         *
         * @param row 原行
         * @return 转换结果
         */
        Object map(Map<String, Object> row);
    }
}