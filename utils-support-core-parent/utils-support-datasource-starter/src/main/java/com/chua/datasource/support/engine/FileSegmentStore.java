package com.chua.datasource.support.engine;

import com.chua.common.support.lang.algorithm.crypto.Codec;
import com.chua.common.support.lang.datasource.engine.cipher.SegmentCipher;
import com.chua.common.support.lang.json.Json;
import com.chua.datasource.support.engine.cipher.SegmentCiphers;
import lombok.extern.slf4j.Slf4j;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.RandomAccessFile;
import java.io.Writer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;

/**
 * 文件引擎的分片存储底座：把「一张表」拆成按序的段文件，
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
 *   meta.properties      columns=... / rowsPerSegment=... / encrypted=...
 *   明文段（未设密钥）: &lt;序号 9 位&gt;.jsonl     例: part-000001.jsonl
 *   加密段（配了密钥）: &lt;密文名&gt;.seg            例: Ay2x...Q.seg（序号加密后 Base64URL）
 * </pre>
 * 明文段内是 <b>JSON Lines</b>（一行一个对象）：CSV 往返会把数字/布尔/空值统一变成字符串，
 * 刷盘后 {@code age > 60} 之类比较与排序会静默失效，因此段内容必须保留原始类型
 * （密文解密后仍是同一份 JSON Lines）。
 *
 * <h2>加密口径（配了 {@code segmentKey} 时）</h2>
 * <p>只加密文件名不安全：内容仍是明文 JSONL，谁都能直接读，文件名至多是混淆。
 * 因此密钥非空时同口径做两件事：</p>
 * <ul>
 *   <li><b>内容</b>：逐行 AES-256-GCM 加密（与 {@code AesGcmCodec} 同算法：SHA-256 派生密钥、
 *       12B 随机 IV、16B 认证标签），行首 {@code enc1~} 前缀区分新旧格式；</li>
 *   <li><b>文件名</b>：段序号经同一密钥加密后 Base64URL 编码（无明文序号），
 *       后缀 {@code .seg}；内存用 {@code Map<Long, File>}（序号 → 文件）解密建表，
 *       扫描按序号升序遍历 —— 顺序在内存里，不依赖文件名字典序。</li>
 * </ul>
 * <p>旧明文目录（{@code part-*.jsonl}）在配了密钥时最后一遍全量重写时顺带转密；
 * 未配密钥时保持明文行为不变。混写（新密文段 + 旧明文段）逐段按前缀判定，顺序两段统一按序号排。</p>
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
     * 加密段文件后缀（密钥非空时使用；内容与文件名均已加密，不暴露序号）
     */
    private static final String ENC_SUFFIX = ".seg";

    /**
     * 加密行前缀：新密文行以 {@code enc1~} 开头，旧明文行无此缀。
     * 与前端 codec 的 {@code enc1~} 同记法（仓内既有约定），逐行判定不靠扩展名猜。
     */
    private static final String ENC_LINE_PREFIX = "enc1~";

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
     * 每段最大字节数（≤0 表示只按行数切段，与历史行为一致）。
     *
     * <p>行大小差异大时（长文本/宽表），按行数切出的段可能几十 MB，导致单段读取与
     * 重写都变慢；给了字节上限后，达到「行数或字节」任一上限即换新段。</p>
     */
    private final long segmentBytes;

    /**
     * 段加解密算法（{@code null} 表示明文模式）。
     */
    private final SegmentCipher cipher;

    /**
     * 密钥材料（{@code null} 表示明文模式）；由 {@link SegmentCipher} 自行派生成实际密钥。
     */
    private final byte[] keyMaterial;

    /**
     * 是否每次追加后立即落盘
     */
    private final boolean syncImmediately;

    /**
     * 列顺序（写段与写回时的表头来源）
     */
    private final List<String> columns;

    /**
     * 段内容加密密钥材料（{@code null} 表示明文，与历史行为一致；非空表示新写段全加密）。
     * 密钥本身只驻留在内存，落盘内容与文件名都是密文，密钥取错时解密直接抛错，
     * 不返回半截明文。
     */
    private final String segmentKey;

    /**
     * 内存序号表：段序号 → 段文件。加密模式下文件名是序号的密文，磁盘上看不到顺序，
     * 必须靠这张表解密建表后按序号升序遍历 —— 这就是「内部内存 map 解密」。
     * 明文模式下同样维护（序号从明文文件名反解），两条路径共用一套扫描口径。
     */
    private final Map<Long, File> partsBySeq = new TreeMap<>();

    /**
     * 有序段文件列表（{@link #partsBySeq} 按序号升序的视图；内部加锁维护）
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
     * 当前段已写入的字节数（含换行），用于 {@link #segmentBytes} 上限判定。
     */
    private long currentPartBytes;

    /**
     * 定时刷盘线程（flushIntervalMs > 0 时创建）
     */
    private final ScheduledExecutorService flusher;

    /**
     * 是否已关闭
     */
    private volatile boolean closed;

    /**
     * 单写者锁文件通道与锁：{@code .lock} 文件整目录独占。
     * 双进程同开同一分片目录时后者直接抛错，避免序号/段内容互相踩踏
     * （进程内单锁防不住跨进程）。锁在 {@link #close()} 与进程退出时释放。
     */
    private RandomAccessFile lockFileChannel;
    private FileLock dirLock;

    /**
     * 自增主键列名（为空表示不启用）；水位计数器在打开时从存量最大值续号。
     */
    private final String autoIncrementColumn;

    /**
     * 自增水位（下一个可用值）；每次分配后随 flush 落 {@code meta.properties}，
     * 重启续号取 {@code max(落盘水位, 存量最大值 + 1)}，不跳号、不重号。
     */
    private final AtomicLong autoSeq = new AtomicLong(1L);

    /**
     * 行进/出段的转换连接器（为空表示直通）；同步桥见 {@code FileEngine#transferRow}。
     */
    private final com.chua.common.support.network.server.transfer.TransferConnector rowConnector;

    /**
     * 私有构造：由 {@link #open} 统一初始化。
     */
    private FileSegmentStore(File dir, List<String> columns, int rowsPerSegment,
                             long flushIntervalMs, boolean syncImmediately, String segmentKey,
                             String autoIncrementColumn,
                             com.chua.common.support.network.server.transfer.TransferConnector rowConnector,
                             long segmentBytes, String cipherName) {
        this.dir = dir;
        this.columns = columns;
        this.rowsPerSegment = rowsPerSegment > 0 ? rowsPerSegment : DEFAULT_ROWS_PER_SEGMENT;
        this.segmentBytes = Math.max(segmentBytes, 0L);
        this.syncImmediately = syncImmediately;
        this.segmentKey = segmentKey == null || segmentKey.isBlank() ? null : segmentKey;
        this.keyMaterial = this.segmentKey == null ? null
                : this.segmentKey.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        // 明文模式不解析算法（避免无谓的 SPI 查找）；加密模式按名取，取不到直接抛错
        this.cipher = this.keyMaterial == null ? null : SegmentCiphers.resolve(cipherName);
        this.autoIncrementColumn = autoIncrementColumn == null || autoIncrementColumn.isBlank()
                ? null : autoIncrementColumn.trim();
        this.rowConnector = rowConnector;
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
     * @param rowsPerSegment  每段行数（≤0 沿用 meta 记录，无记录用默认 5 万行）
     * @param flushIntervalMs 刷盘间隔（≤0 表示不定时刷，仅显式 flush/close 落盘）
     * @param syncImmediately 是否每次追加即落盘
     * @return 分片存储实例
     * @throws IOException 目录或段文件读写失败
     */
    static FileSegmentStore open(File source, List<String> initialColumns,
                                 List<Map<String, Object>> initialRows,
                                 int rowsPerSegment, long flushIntervalMs,
                                 boolean syncImmediately) throws IOException {
        return open(source, initialColumns, initialRows, rowsPerSegment,
                flushIntervalMs, syncImmediately, null);
    }

    /**
     * 打开（或首次建立）分片目录，可指定段加密密钥。
     *
     * <p>密钥非空时：新段内容逐行加密、文件名不透明化。已存在的明文段保持直读，
     * 需要转密时由全量重写（{@code replaceAll}）顺带完成，不在打开时改动旧文件
     * （避免一次开库就把用户数据改格式）。</p>
     *
     * @param source          源文件（首次导入用）
     * @param initialColumns  源文件识别出的列顺序
     * @param initialRows     源文件已解析的行（首次导入用；为空表示目录已存在或空表）
     * @param rowsPerSegment  每段行数（≤0 沿用 meta 记录，无记录用默认 5 万行）
     * @param flushIntervalMs 刷盘间隔（≤0 表示不定时刷，仅显式 flush/close 落盘）
     * @param syncImmediately 是否每次追加即落盘
     * @param segmentKey      段加密密钥；为空表示明文（与历史行为一致）
     * @return 分片存储实例
     * @throws IOException 目录或段文件读写失败
     */
    static FileSegmentStore open(File source, List<String> initialColumns,
                                 List<Map<String, Object>> initialRows,
                                 int rowsPerSegment, long flushIntervalMs,
                                 boolean syncImmediately, String segmentKey) throws IOException {
        return open(source, initialColumns, initialRows, rowsPerSegment,
                flushIntervalMs, syncImmediately, segmentKey, null, null);
    }

    /**
     * 打开（或首次建立）分片目录，可指定段加密密钥、自增列与行转换连接器。
     *
     * <p>单写者锁在打开时就拿（{@code dir/.lock} 整目录独占）：拿不到直接抛
     * {@link IOException}，不会先挂载再在使用时踩踏。自增列非空时在打开末尾
     * 从存量最大值与落盘水位取大值续号。</p>
     *
     * @param segmentKey         段加密密钥；为空表示明文
     * @param autoIncrementColumn 自增主键列名；为空表示不启用
     * @param rowConnector       行进/出段的转换连接器（同步桥）；为空表示直通
     * @return 分片存储实例
     * @throws IOException 目录读写失败或目录已被另一进程占用
     */
    static FileSegmentStore open(File source, List<String> initialColumns,
                                 List<Map<String, Object>> initialRows,
                                 int rowsPerSegment, long flushIntervalMs,
                                 boolean syncImmediately, String segmentKey,
                                 String autoIncrementColumn,
                                 com.chua.common.support.network.server.transfer.TransferConnector rowConnector)
            throws IOException {
        return open(source, initialColumns, initialRows, rowsPerSegment, flushIntervalMs,
                syncImmediately, segmentKey, autoIncrementColumn, rowConnector, 0L, null);
    }

    /**
     * 打开（或首次建立）分片目录，可额外指定「每段字节上限」与「段加解密算法」。
     *
     * <p>{@code segmentBytes ≤ 0} 表示沿用 meta 记录的上限（没有记录则只按行数切段）；
     * {@code cipherName} 为空表示默认算法（{@code aes-gcm}），给了名字必须已注册，否则直接抛错。</p>
     *
     * @param segmentBytes 每段最大字节数；≤0 表示沿用目录 meta 记录（无记录则不限）
     * @param cipherName   段加解密算法名；为空表示沿用 meta 记录/默认
     * @return 分片存储实例
     * @throws IOException 目录读写失败或目录已被另一进程占用
     */
    static FileSegmentStore open(File source, List<String> initialColumns,
                                 List<Map<String, Object>> initialRows,
                                 int rowsPerSegment, long flushIntervalMs,
                                 boolean syncImmediately, String segmentKey,
                                 String autoIncrementColumn,
                                 com.chua.common.support.network.server.transfer.TransferConnector rowConnector,
                                 long segmentBytes, String cipherName)
            throws IOException {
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
        // 未显式指定算法/行数/字节上限时沿用 meta 记录：自定义算法与切段参数重开不能悄悄退回默认
        String effectiveCipher = cipherName == null || cipherName.isBlank() ? readMetaCipher(dir) : cipherName;
        int effectiveRowsPerSegment = rowsPerSegment > 0 ? rowsPerSegment : readMetaRowsPerSegment(dir);
        long effectiveSegmentBytes = segmentBytes > 0 ? segmentBytes : readMetaSegmentBytes(dir);
        FileSegmentStore store = new FileSegmentStore(dir, columns, effectiveRowsPerSegment,
                flushIntervalMs, syncImmediately, segmentKey, autoIncrementColumn, rowConnector,
                effectiveSegmentBytes, effectiveCipher);
        store.acquireDirLock();
        try {
            boolean firstTime = partsOf(dir, segmentKey, effectiveCipher).isEmpty();
            if (firstTime && initialRows != null && !initialRows.isEmpty()) {
                // 首次导入：整表已在内存（调用方读源文件时产生），一次写成若干段后即释放
                store.importRows(initialRows);
            } else {
                store.reloadParts();
            }
            store.recountRows();
            store.syncCurrentPart();
            if (autoIncrementColumn != null && !autoIncrementColumn.isBlank()) {
                store.initAutoSeq();
            }
            store.writeMeta();
            return store;
        } catch (IOException | RuntimeException e) {
            store.releaseDirLock();
            throw e;
        }
    }

    /**
     * 拿整目录单写者锁（{@code tryLock} 非阻塞）：已被占用直接抛错，不排队、不静默双写。
     */
    private void acquireDirLock() throws IOException {
        File lockFile = new File(dir, ".lock");
        lockFileChannel = new RandomAccessFile(lockFile, "rw");
        try {
            dirLock = lockFileChannel.getChannel().tryLock();
        } catch (OverlappingFileLockException e) {
            dirLock = null;
        }
        if (dirLock == null) {
            try {
                lockFileChannel.close();
            } catch (IOException ignored) {
                // 关闭失败只影响残留句柄，不改变「已被占用」的结论
            }
            lockFileChannel = null;
            throw new IOException("分片目录已被另一进程占用（单写者）: " + dir.getAbsolutePath());
        }
    }

    /**
     * 释放单写者锁（幂等）。
     */
    private void releaseDirLock() {
        if (dirLock != null) {
            try {
                dirLock.release();
            } catch (IOException ignored) {
                // 释放失败随通道关闭一并回收
            }
            dirLock = null;
        }
        if (lockFileChannel != null) {
            try {
                lockFileChannel.close();
            } catch (IOException ignored) {
                // 句柄关闭失败不改变已释放的行数结论
            }
            lockFileChannel = null;
        }
    }

    /**
     * 自增水位续号：取 {@code max(meta 落盘水位, 存量自增列最大值 + 1)}。
     * 存量扫描只读段文件（逐段解密），不进热行；初始行已在热缓冲的让 {@code importRows} 之后再续。
     */
    private void initAutoSeq() {
        long stored = readAutoSeqWatermark(dir);
        long maxExisting = 0L;
        synchronized (lock) {
            for (Map<String, Object> row : hot) {
                maxExisting = Math.max(maxExisting, numericValue(row.get(autoIncrementColumn)));
            }
        }
        List<File> snapshot;
        synchronized (lock) {
            snapshot = new ArrayList<>(parts);
        }
        for (File part : snapshot) {
            try {
                for (Map<String, Object> row : readPart(part)) {
                    maxExisting = Math.max(maxExisting, numericValue(row.get(autoIncrementColumn)));
                }
            } catch (IOException e) {
                throw new IllegalStateException("自增续号扫描分片段失败: " + part.getAbsolutePath(), e);
            }
        }
        autoSeq.set(Math.max(stored, maxExisting + 1L));
        if (autoSeq.get() < 1L) {
            autoSeq.set(1L);
        }
    }

    /**
     * 读落盘水位（下一个可用值）；无记录或损坏按 1。
     */
    private static long readAutoSeqWatermark(File dir) {
        File meta = new File(dir, META_FILE);
        if (!meta.isFile()) {
            return 1L;
        }
        java.util.Properties properties = new java.util.Properties();
        try (java.io.Reader reader = new java.io.InputStreamReader(
                Files.newInputStream(meta.toPath()), StandardCharsets.UTF_8)) {
            properties.load(reader);
        } catch (IOException e) {
            return 1L;
        }
        try {
            long value = Long.parseLong(properties.getProperty("autoSeqNext", "1").trim());
            return Math.max(1L, value);
        } catch (RuntimeException e) {
            return 1L;
        }
    }

    /**
     * 值转 long（自增列兼容数字与数字字符串）；非数值按 0。
     */
    private static long numericValue(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text) {
            try {
                return Long.parseLong(text.trim());
            } catch (NumberFormatException e) {
                return 0L;
            }
        }
        return 0L;
    }

    /**
     * 分配下一个自增主键值（调用方须保证 {@code autoIncrementColumn} 已启用）。
     *
     * @return 下一个 id
     */
    long nextId() {
        return autoSeq.getAndIncrement();
    }

    /**
     * 是否启用了自增主键。
     */
    boolean hasAutoIncrement() {
        return autoIncrementColumn != null;
    }

    /**
     * 是否处于加密模式（配了密钥）。
     *
     * @return true 表示新写段将加密
     */
    boolean encrypted() {
        return segmentKey != null;
    }

    /**
     * 加密一行明文 JSONL（返回带 {@link #ENC_LINE_PREFIX} 的密文行）。
     */
    private String encryptLine(String plainJson) {
        if (cipher == null) {
            return plainJson;
        }
        byte[] sealed = cipher.encrypt(plainJson.getBytes(StandardCharsets.UTF_8), keyMaterial);
        return ENC_LINE_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(sealed);
    }

    /**
     * 解密一行（带前缀才解密；无前缀按旧明文直读）。密钥取错时抛错，不返回半截。
     */
    private String decryptLine(String line) {
        if (line == null || !line.startsWith(ENC_LINE_PREFIX)) {
            return line;
        }
        if (cipher == null) {
            throw new IllegalStateException("分片段为密文行，但未配置段密钥");
        }
        try {
            byte[] sealed = Base64.getUrlDecoder().decode(line.substring(ENC_LINE_PREFIX.length()));
            return new String(cipher.decrypt(sealed, keyMaterial), StandardCharsets.UTF_8);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("分片行解密失败（密钥不匹配或数据被篡改）", e);
        }
    }

    /**
     * 段序号 → 不透明文件名（加密模式）；明文模式直接拼 {@code part-%09d.jsonl}。
     *
     * <p>加密文件名每次随机 IV → 同一序号每次得到不同文件名，这是刻意的：
     * 文件名不出现在契约里，内存序号表才是唯一顺序来源（见 {@link #partsBySeq}）。
     * 崩溃恢复靠 {@link #reloadParts()} 逐个试解密文件名重建序号表，不依赖字典序。</p>
     */
    private String partNameForSeq(long seqValue) {
        if (cipher == null) {
            return PART_PREFIX + String.format("%09d", seqValue) + PART_SUFFIX;
        }
        byte[] sealed = cipher.encrypt(Long.toString(seqValue).getBytes(StandardCharsets.UTF_8), keyMaterial);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(sealed) + ENC_SUFFIX;
    }

    /**
     * 不透明文件名 → 段序号（加密模式）；无法解密返回 {@code null}（不是本目录的段）。
     */
    private Long seqOfEncryptedName(String name) {
        if (cipher == null || name == null || !name.endsWith(ENC_SUFFIX)) {
            return null;
        }
        String body = name.substring(0, name.length() - ENC_SUFFIX.length());
        try {
            byte[] sealed = Base64.getUrlDecoder().decode(body);
            byte[] plain = cipher.decrypt(sealed, keyMaterial);
            return Long.parseLong(new String(plain, StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 明文文件名 → 段序号；非法名返回 {@code null}。
     */
    private static Long seqOfPlainName(String name) {
        if (name == null || !name.startsWith(PART_PREFIX) || !name.endsWith(PART_SUFFIX)) {
            return null;
        }
        try {
            return Long.parseLong(name.substring(PART_PREFIX.length(),
                    name.length() - PART_SUFFIX.length()));
        } catch (RuntimeException e) {
            return null;
        }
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
     * 读目录 meta 里记录的段加解密算法名。
     *
     * <p>旧目录没有该键（历史版本固定 AES-GCM）时返回 {@code null}，由
     * {@link SegmentCiphers#resolve(String)} 走默认算法，保证老数据可读。</p>
     *
     * @param dir 段目录
     * @return 算法名；未记录返回 null
     */
    private static String readMetaCipher(File dir) {
        File meta = new File(dir, META_FILE);
        if (!meta.isFile()) {
            return null;
        }
        try (java.io.InputStream in = new java.io.FileInputStream(meta)) {
            java.util.Properties properties = new java.util.Properties();
            properties.load(new java.io.InputStreamReader(in, StandardCharsets.UTF_8));
            String name = properties.getProperty("cipher");
            return name == null || name.isBlank() ? null : name.trim();
        } catch (IOException e) {
            log.warn("[FileSegment] 读元数据失败: {}", meta.getAbsolutePath());
            return null;
        }
    }

    /**
     * 读目录 meta 里记录的「每段行数」。
     *
     * <p>旧目录没有该键时返回 0（构造函数按默认 5 万行处理）；非数字也按 0 处理，不阻断打开。</p>
     *
     * @param dir 段目录
     * @return 每段行数；未记录/非法返回 0
     */
    private static int readMetaRowsPerSegment(File dir) {
        File meta = new File(dir, META_FILE);
        if (!meta.isFile()) {
            return 0;
        }
        try (java.io.InputStream in = new java.io.FileInputStream(meta)) {
            java.util.Properties properties = new java.util.Properties();
            properties.load(new java.io.InputStreamReader(in, StandardCharsets.UTF_8));
            String raw = properties.getProperty("rowsPerSegment");
            if (raw == null || raw.isBlank()) {
                return 0;
            }
            return Math.max(Integer.parseInt(raw.trim()), 0);
        } catch (IOException | NumberFormatException e) {
            log.warn("[FileSegment] 读元数据失败: {}", meta.getAbsolutePath());
            return 0;
        }
    }

    /**
     * 读目录 meta 里记录的「每段字节上限」。
     *
     * <p>旧目录没有该键时返回 0（表示不限）；非数字也按 0 处理，不阻断打开。</p>
     *
     * @param dir 段目录
     * @return 字节上限；未记录/非法返回 0
     */
    private static long readMetaSegmentBytes(File dir) {
        File meta = new File(dir, META_FILE);
        if (!meta.isFile()) {
            return 0L;
        }
        try (java.io.InputStream in = new java.io.FileInputStream(meta)) {
            java.util.Properties properties = new java.util.Properties();
            properties.load(new java.io.InputStreamReader(in, StandardCharsets.UTF_8));
            String raw = properties.getProperty("segmentBytes");
            if (raw == null || raw.isBlank()) {
                return 0L;
            }
            long value = Long.parseLong(raw.trim());
            return Math.max(value, 0L);
        } catch (IOException | NumberFormatException e) {
            log.warn("[FileSegment] 读元数据失败: {}", meta.getAbsolutePath());
            return 0L;
        }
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
                // 打开时按文件实际长度恢复字节水位，否则「字节上限」在重启后会从 0 重新计
                currentPartBytes = currentPart.length();
                if (needsNewPart()) {
                    currentPart = null;
                    currentPartRows = 0;
                    currentPartBytes = 0;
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
            // 先序列化（含加密）一次，再按「行数上限 + 字节上限」双约束切批：
            // 行只序列化一次，保证字节预算与实际落盘一致
            List<String> lines = new ArrayList<>(toWrite.size());
            for (Map<String, Object> row : toWrite) {
                lines.add(encryptLine(Json.toJson(row)));
            }
            while (index < lines.size()) {
                if (needsNewPart()) {
                    currentPart = newPartFile();
                    currentPartRows = 0;
                    currentPartBytes = 0;
                }
                int capacity = Math.max(1, rowsPerSegment - currentPartRows);
                int end = index;
                long bytes = 0;
                while (end < lines.size() && (end - index) < capacity) {
                    long len = lineBytes(lines.get(end));
                    if (segmentBytes > 0 && currentPartBytes + bytes > 0
                            && currentPartBytes + bytes + len > segmentBytes) {
                        break;
                    }
                    bytes += len;
                    end++;
                }
                if (end == index) {
                    // 单行就超过字节上限：至少写这一行，避免死循环（该段允许略超上限）
                    bytes = lineBytes(lines.get(index));
                    end = index + 1;
                }
                appendToPart(currentPart, lines.subList(index, end));
                currentPartRows += end - index;
                currentPartBytes += bytes;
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
        long seqValue = seq.incrementAndGet();
        File part = new File(dir, partNameForSeq(seqValue));
        if (!part.createNewFile() && !part.isFile()) {
            throw new IOException("无法创建段文件: " + part.getAbsolutePath());
        }
        partsBySeq.put(seqValue, part);
        rebuildPartsViewLocked();
        return part;
    }

    /**
     * 按序号表重建有序视图（调用方须持锁或在构造期单线程调用）。
     */
    private void rebuildPartsViewLocked() {
        parts.clear();
        parts.addAll(partsBySeq.values());
    }

    /**
     * 是否该换新段：行数达上限，或字节数达上限（{@code segmentBytes ≤ 0} 时不看字节）。
     *
     * @return true 表示下次写入要新建段文件
     */
    private boolean needsNewPart() {
        if (currentPart == null || currentPartRows >= rowsPerSegment) {
            return true;
        }
        return segmentBytes > 0 && currentPartBytes >= segmentBytes;
    }

    /**
     * 一行（含换行符）在 UTF-8 下占用的字节数，用于 {@link #segmentBytes} 预算。
     *
     * @param line 已序列化（含加密）的行文本
     * @return 字节数
     */
    private static long lineBytes(String line) {
        return line.getBytes(StandardCharsets.UTF_8).length + 1L;
    }

    /**
     * 往段文件追加若干行（JSON Lines）。
     *
     * @param part 段文件
     * @param lines 已序列化（含加密）的行文本
     * @throws IOException 写入失败
     */
    private void appendToPart(File part, List<String> lines) throws IOException {
        try (java.io.OutputStream raw = Files.newOutputStream(part.toPath(), StandardOpenOption.APPEND,
                StandardOpenOption.CREATE);
             Writer writer = new BufferedWriter(new OutputStreamWriter(raw, StandardCharsets.UTF_8), 1 << 16)) {
            for (String line : lines) {
                writer.write(line);
                writer.write('\n');
            }
            writer.flush();
            // fsync：没有 force 时断电会丢已「落盘」的行（OS 缓冲未回写）。
            // 只对追加段同步最新 fd —— 整段重写走 writePart 的原子改名 + 同步。
            if (raw instanceof java.io.FileOutputStream fos) {
                fos.getChannel().force(true);
            }
        }
    }

    /**
     * 对已关闭写的文件做一次元数据同步（整段重写改名后同步目录项语义）。
     * 通过重新打开只读通道 {@code force} 实现，不持有额外句柄。
     */
    private static void syncFile(File file) throws IOException {
        try (FileChannel channel = FileChannel.open(file.toPath(), java.nio.file.StandardOpenOption.READ)) {
            channel.force(true);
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
        // 水位随 flush 落盘：崩溃后重启取 max(水位, 存量+1) 续号，不重号。
        if (autoIncrementColumn != null) {
            writeMeta();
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
                            currentPartBytes = part.length();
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
                        partsBySeq.values().removeIf(f -> f.equals(part));
                        rebuildPartsViewLocked();
                        if (part.equals(currentPart)) {
                            currentPart = null;
                            currentPartRows = 0;
                            currentPartBytes = 0;
                        }
                    } else {
                        writePart(part, keep);
                        if (part.equals(currentPart)) {
                            currentPartRows = keep.size();
                            currentPartBytes = part.length();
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
            partsBySeq.clear();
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
            partsBySeq.clear();
            parts.clear();
            currentPart = null;
            currentPartRows = 0;
            currentPartBytes = 0;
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
        writeMeta();
        closed = true;
        releaseDirLock();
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
                writer.write(encryptLine(Json.toJson(row)));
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
        // 改名后同步文件数据与元数据：只改名不刷盘时断电可能改回旧内容。
        syncFile(target);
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
        try (BufferedReader reader = Files.newBufferedReader(part.toPath(), StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                String plain;
                try {
                    plain = decryptLine(line);
                } catch (RuntimeException e) {
                    // 密钥取错/密文被篡改属于数据完整性错误，必须上抛，
                    // 不能按「损坏行」静默跳过（那会把密钥配错伪装成丢数据）。
                    throw new IllegalStateException("分片段解密失败: " + part.getAbsolutePath(), e);
                }
                try {
                    Map<String, Object> row = Json.fromJson(plain, Map.class);
                    if (row != null) {
                        rows.add(new LinkedHashMap<>(row));
                    }
                } catch (RuntimeException e) {
                    // 崩溃可能留下半行；明文模式跳过它继续读，别让整张表不可读。
                    // 加密模式例外：崩溃只会截断密文正文（行首 enc1~ 仍在，走上面的解密失败分支），
                    // 走到这里说明要么密文行前缀被改坏（被当旧明文直读）、要么明文字节被毁；
                    // 静默跳过会把篡改伪装成「少一行」，必须按完整性错误上抛。
                    if (cipher != null) {
                        throw new IllegalStateException("分片段行损坏（加密模式下无法解析的行）: " + part.getAbsolutePath(), e);
                    }
                    log.warn("[FileSegment] 跳过损坏行（{}…）: {}",
                            plain.length() > 80 ? plain.substring(0, 80) : plain, part.getAbsolutePath());
                }
            }
        }
        return rows;
    }

    /**
     * 列出目录下的段文件并解密出序号（按序号升序）。
     *
     * <p>明文段序号在文件名里；密文段文件名是随机密文，字典序毫无意义，
     * 必须逐个试解密文件名拿到序号再排序。用它是静态方法（{@code open()} 在建表前
     * 需要先知道有没有既存段），因此密钥以参数传入，不依赖实例字段。</p>
     *
     * @param dir        段目录
     * @param segmentKey 段密钥；为空时只认明文段
     * @return 序号 → 文件（升序）
     */
    private static Map<Long, File> partsOf(File dir, String segmentKey, String cipherName) {
        Map<Long, File> bySeq = new TreeMap<>();
        File[] files = dir.listFiles();
        if (files == null) {
            return bySeq;
        }
        for (File f : files) {
            if (!f.isFile()) {
                continue;
            }
            String name = f.getName();
            Long seqValue = null;
            if (name.startsWith(PART_PREFIX) && name.endsWith(PART_SUFFIX)) {
                seqValue = seqOfPlainName(name);
            } else if (segmentKey != null && name.endsWith(ENC_SUFFIX)) {
                seqValue = seqOfEncryptedNameForKey(name, segmentKey, cipherName);
            }
            if (seqValue != null) {
                bySeq.put(seqValue, f);
            }
        }
        return bySeq;
    }

    /**
     * 不透明文件名 → 序号（静态密钥版，供建表前枚举用；语义同 {@link #seqOfEncryptedName}）。
     */
    private static Long seqOfEncryptedNameForKey(String name, String key, String cipherName) {
        if (name == null || key == null || !name.endsWith(ENC_SUFFIX)) {
            return null;
        }
        String body = name.substring(0, name.length() - ENC_SUFFIX.length());
        try {
            SegmentCipher algorithm = SegmentCiphers.resolve(cipherName);
            byte[] plain = algorithm.decrypt(Base64.getUrlDecoder().decode(body),
                    key.getBytes(StandardCharsets.UTF_8));
            return Long.parseLong(new String(plain, StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 重新扫描段目录并按解密序号建表。
     *
     * <p>密文模式下顺序只活在内存 {@link #partsBySeq} 里：文件名是随机 IV 密文，
     * 重启后靠逐个试解密文件名重建序号表（密钥取错则整表为空并在首次读段时抛错，
     * 不静默返回空表冒充「已删光」）。</p>
     */
    private void reloadParts() {
        synchronized (lock) {
            partsBySeq.clear();
            partsBySeq.putAll(partsOf(dir, segmentKey, cipher == null ? null : cipher.name()));
            // 目录里存在 .seg 却一个序号都解不出 = 密钥不对（或文件名被篡改）。
            // 静默按空表打开会把「密钥配错」伪装成「已删光」，是数据结论错误，必须抛。
            if (segmentKey != null && partsBySeq.isEmpty()) {
                File[] files = dir.listFiles();
                if (files != null) {
                    for (File f : files) {
                        if (f.isFile() && f.getName().endsWith(ENC_SUFFIX)) {
                            throw new IllegalStateException(
                                    "分片目录包含加密段但无法用当前密钥解密文件名（密钥不匹配或文件被篡改）: "
                                            + dir.getAbsolutePath());
                        }
                    }
                }
            }
            rebuildPartsViewLocked();
            long max = partsBySeq.isEmpty() ? 0L : Collections.max(partsBySeq.keySet());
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
        // 段字节上限（0 表示只按行数切）；重开时据此恢复切段口径
        properties.setProperty("segmentBytes", String.valueOf(segmentBytes));
        // 只记「当时是否加密」与「用哪种算法」，密钥本身绝不落盘；旧目录无 cipher 键按默认算法解读
        properties.setProperty("encrypted", String.valueOf(segmentKey != null));
        if (cipher != null) {
            properties.setProperty("cipher", cipher.name());
        }
        if (autoIncrementColumn != null) {
            properties.setProperty("autoSeqNext", String.valueOf(autoSeq.get()));
        }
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