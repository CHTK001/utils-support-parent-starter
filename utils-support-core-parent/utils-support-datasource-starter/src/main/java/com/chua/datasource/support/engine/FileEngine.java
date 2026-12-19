package com.chua.datasource.support.engine;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.file.FileSystem;
import com.chua.common.support.file.builder.ReadBuilder;
import com.chua.common.support.file.builder.WriteBuilder;
import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.engine.EngineDataSource;
import com.chua.common.support.lang.datasource.engine.wrapper.DeleteSql;
import com.chua.common.support.lang.datasource.engine.wrapper.UpdateSql;
import com.chua.common.support.lang.json.Json;
import com.chua.common.support.network.server.transfer.TransferConnector;
import com.chua.common.support.network.server.transfer.TransferContext;
import com.chua.common.support.network.server.transfer.TransferFrame;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.reflection.ReflectUtils;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.ClassUtils;
import com.chua.common.support.utils.FileUtils;
import lombok.extern.slf4j.Slf4j;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.chua.common.support.utils.StringUtils;
import com.chua.common.support.utils.CollectionUtils;

/**
 * 文件引擎实现，支持 CSV、Excel、JSON、DBF 等表格文件的 Lambda ORM 查询。
 * <p>
 * 通过 {@link #load(String, String)} 加载表格文件，利用 {@link MemoryWhereParser}
 * 解析 WHERE 条件，完整支持 lambda 查询包装器 / 更新包装器 / 删除包装器。
 * </p>
 * <p>
 * 支持自动持久化：更新 / 删除 操作默认写回源文件，可通过 {@link #autoPersist(boolean)} 全局关闭，
 * 或通过 {@link #autoPersist(String, boolean)} 按表关闭。也可手动调用 {@link #save(String)} / {@link #saveAll()}。
 * </p>
 * <p>
 * <b>冷热分离（可选）</b>：默认 10 万行以内的文件整表进内存；达到 {@link #autoSegmentThreshold(long)}
 * 阈值（或用 {@link #segmentStore(boolean)} 显式开启）后改为「热行内存 + {@code <源文件>.d/part-*.jsonl} 分片」：
 * 插入只追加、更新/删除只重写命中段、查询逐段流式扫描，常驻内存从「整表」降到「一个段」。
 * 分段模式下源文件只是首次导入的种子，需要同步回去用 {@link #export(String)}。
 * </p>
 *
 * <pre>{@code
 * FileEngine engine = new FileEngine();
 * engine.load("user", "user.csv")
 *       .autoPersist(true);          // 默认开启，可省略
 *
 * // 查询
 * List<User> list = engine.query(User.class)
 *     .eq(User::getName, "张三")
 *     .list();
 *
 * // 更新（自动写回 user.csv）
 * engine.update(User.class)
 *     .set(User::getAge, 25)
 *     .eq(User::getName, "张三")
 *     .update();
 *
 * // 删除（自动写回 user.csv）
 * engine.delete(User.class)
 *     .eq(User::getId, 1L)
 *     .remove();
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
@Spi("file")
public class FileEngine extends AbstractEngine {

    /**
     * 表格文件白名单（仅支持可映射为表的格式）。
     * <ul>
     *   <li>csv / tsv → csv</li>
     *   <li>xls / xlsx → excel</li>
     *   <li>json / json5 → json</li>
     *   <li>dbf → dbf</li>
     * </ul>
     */
    public static final Set<String> SUPPORTED_TYPES = Set.of(
            "csv", "tsv", "excel", "xls", "xlsx", "json", "json5", "dbf"
    );

    /**
     * 文件表元数据
     * @author CH
     * @since 4.0.0
     */
    private static class TableMeta {
        File file; // 文件
        String fileType; // 文件类型
        boolean autoPersist; // autopersist
        /**
         * 是否为 TSV（制表符分隔）：归一化后同为 csv，但分隔符不同，不能丢。
         */
        boolean tabDelimited;
        /**
         * 加载时使用的数据源名称。
         * <p>实体表名（如 {@code Row → row}）常与加载名（如 {@code users}）不一致，
         * 写入/写回必须回到「这个」列表，否则会写到另一张影子表、把源文件截断。</p>
         */
        String name;
        /**
         * 加载时识别出的列顺序，写回时固定表头。
         * <p>为空表写回时没有行可以推断列，必须靠它保留表头，
         * 否则文件会被清成 0 字节，下次 load 连列名都没有。</p>
         */
        List<String> columns;

        /**
         * 分片存储（非 null 表示该表走分段模式：冷数据在 {@code <源文件>.d/part-*.jsonl}，
         * 内存只保留未落盘热行）。
         */
        FileSegmentStore store;

        /**
         * Table Meta
         * @param autoPersist 布尔值
         * @param file 文件
         * @param fileType 字符串
         * @return 返回值
        */
        TableMeta(File file, String fileType, boolean autoPersist) {
            this.file = file;
            this.fileType = fileType;
            this.autoPersist = autoPersist;
        }

        /**
         * 是否走分段模式。
         *
         * @return true 表示该表的数据在分片目录而非内存
         */
        boolean segmented() {
            return store != null;
        }
    }

    /**
     * 文件表元数据映射
     */
    private final Map<String, TableMeta> tableMetas = new ConcurrentHashMap<>();

    /**
     * 默认自动持久化开关
     */
    private boolean defaultAutoPersist = true;

    /**
     * 自动切换分段模式的行数阈值：源文件行数达到该值即以分片段承载，
     * 不再把整表常驻内存。≤0 关闭自动切换（只按 {@link #segmentStore(boolean)} 显式开启）。
     * <p>默认 10 万行——低于此值的文件行为与历史版本完全一致。</p>
     */
    private long autoSegmentThreshold = FileSegmentStore.DEFAULT_AUTO_SEGMENT_THRESHOLD;

    /**
     * 显式开启分段模式（对所有后续 load 的表生效）
     */
    private boolean segmentEnabled;

    /**
     * 每段行数
     */
    private int rowsPerSegment = FileSegmentStore.DEFAULT_ROWS_PER_SEGMENT;

    /**
     * 调用方是否显式设过 {@link #rowsPerSegment(int)}：未设时重开沿用目录 meta 记录的值
     */
    private boolean rowsPerSegmentExplicit;

    /**
     * 定时刷盘间隔（毫秒，≤0 表示不定时刷、只在显式 flush/close 时落盘）
     */
    private long flushIntervalMs = FileSegmentStore.DEFAULT_FLUSH_INTERVAL_MS;

    /**
     * 每次写入立即落盘（实时持久化；代价是每批一次文件写）
     */
    private boolean syncOnWrite;

    /**
     * 分片段落盘密钥（为空表示明文，与历史行为一致）。
     *
     * <p>配了密钥时新写段逐行 AES-256-GCM 加密、文件名不透明化（序号加密，
     * 内存 {@code Map<序号, File>} 解密建表）；旧明文段直读，整表重写后转密。
     * 密钥错误时读取直接抛错，不返回空表。</p>
     */
    private String segmentKey;

    /**
     * 每段最大字节数（≤0 表示只按 {@link #rowsPerSegment} 切段）。
     */
    private long segmentBytes;

    /**
     * 段加解密算法名（为空表示默认 {@code aes-gcm}；仅加密模式生效）。
     */
    private String segmentCipherName;

    /**
     * 可选自增主键列名（为空表示不启用；仅分段模式生效，内存模式不发号）。
     * 启用后插入时该列为空则回填下一个水位并写回实体，重启从存量最大值续号。
     */
    private String autoIncrementColumn;

    /**
     * 行进/出段的转换连接器（为空表示直通）。同步桥：行组 {@code MESSAGE} 帧，
     * 经 {@code transferOnce(...).block()} 换一帧，载荷再反序列化为行。
     * 连接器未注册/不可用时告警直通（与 {@code TransferChatClient.wrap} 同口径）。
     */
    private volatile TransferConnector rowConnector;

    /**
     * 行转换上下文（源/目标与方向信息，供连接器决策）。
     */
    private volatile TransferContext rowTransferContext;

    // ==================== 分段存储配置 ====================

    /**
     * 开启/关闭分段模式（对后续 {@code load} 的表生效）。
     *
     * <p>开启后：整表不再常驻内存——冷数据落在 {@code <源文件>.d/part-*.jsonl}，
     * 内存只保留未落盘热行；写入是追加 + 定时/即时刷盘，不再每次整表重写。</p>
     *
     * @param enabled 是否开启
     * @return 当前引擎实例
     */
    public FileEngine segmentStore(boolean enabled) {
        this.segmentEnabled = enabled;
        return this;
    }

    /**
     * 自动切换分段模式的行数阈值。
     *
     * @param rows 行数阈值，≤0 关闭自动切换
     * @return 当前引擎实例
     */
    public FileEngine autoSegmentThreshold(long rows) {
        this.autoSegmentThreshold = rows;
        return this;
    }

    /**
     * 每段行数（越小越省内存、段越多；越大则单段扫描更快）。
     *
     * <p>重开已有分片目录时若未调用本方法，沿用目录 {@code meta.properties} 里记录的
     * 每段行数（旧目录无该键才用默认值）；显式传 ≤0 用默认值。</p>
     *
     * @param rows 每段行数，≤0 用默认值
     * @return 当前引擎实例
     */
    public FileEngine rowsPerSegment(int rows) {
        this.rowsPerSegmentExplicit = true;
        this.rowsPerSegment = rows > 0 ? rows : FileSegmentStore.DEFAULT_ROWS_PER_SEGMENT;
        return this;
    }

    /**
     * 每段最大字节数（与 {@link #rowsPerSegment(int)} 二者取先到者）。
     *
     * <p>行大小差异大时（长文本、宽表），单纯按行数切出的段可能有几十 MB，
     * 单段读取与整段重写都会明显变慢；给出字节上限后，写入过程达到
     * 「行数或字节」任一上限即换新段。≤0 表示沿用目录 meta 记录的上限（没有记录则只看行数、与历史行为一致）。</p>
     *
     * @param bytes 每段最大字节数，≤0 表示沿用 meta 记录（无记录则不限）
     * @return 当前引擎实例
     */
    public FileEngine segmentSize(long bytes) {
        this.segmentBytes = Math.max(bytes, 0L);
        return this;
    }

    /**
     * 段加解密算法名（仅加密模式下生效，默认 {@code aes-gcm}）。
     *
     * <p>算法按 SPI 解析（{@code com.chua.common.support.lang.datasource.engine.cipher.SegmentCipher}），
     * 外部模块（如 fory）可实现并注册自己的算法，再用本方法选用；算法名会写进
     * {@code meta.properties}，重开时若未显式指定则沿用目录里记录的算法。
     * 给了未注册的名字会直接抛错，不静默回落默认算法。</p>
     *
     * @param name 算法名；为空表示默认算法
     * @return 当前引擎实例
     */
    public FileEngine segmentCipher(String name) {
        this.segmentCipherName = name == null || name.isBlank() ? null : name.trim();
        return this;
    }

    /**
     * 定时刷盘间隔。
     *
     * @param millis 间隔毫秒，≤0 表示不定时刷（只在显式 flush/close 时落盘）
     * @return 当前引擎实例
     */
    public FileEngine flushInterval(long millis) {
        this.flushIntervalMs = millis;
        return this;
    }

    /**
     * 是否每次写入立即落盘（实时持久化）。
     *
     * @param sync true 表示每条写入即刷盘
     * @return 当前引擎实例
     */
    public FileEngine syncOnWrite(boolean sync) {
        this.syncOnWrite = sync;
        return this;
    }

    /**
     * 设置分片段落盘密钥（对后续 {@code load} 的表生效）。
     *
     * <p>为空表示明文。配了密钥必须在读取密文段的同一进程用同一密钥打开，
     * 否则分片读取会抛「密钥不匹配或数据被篡改」——不会静默返回空表。
     * 密钥只驻留内存，不落盘、不进日志。</p>
     *
     * @param key 密钥原文（内部 SHA-256 派生 AES-256 密钥），可为 null/空（明文）
     * @return 当前引擎实例
     */
    public FileEngine segmentKey(String key) {
        this.segmentKey = key == null || key.isBlank() ? null : key;
        return this;
    }

    /**
     * 启用/关闭可选自增主键（仅分段模式生效，对后续 {@code load} 的表生效）。
     *
     * <p>启用后：插入时该列为空则分配下一个水位并回填实体（数字列写数值，
     * 字符串列写数字文本）；非空则保留原值且水位至少推进到该值 +1。
     * 重启从存量最大值与落盘水位取大续号，不重号。内存模式无持久水位，不发号。</p>
     *
     * @param column 自增列名（与表头一致）；为空表示关闭
     * @return 当前引擎实例
     */
    public FileEngine autoIncrement(String column) {
        this.autoIncrementColumn = column == null || column.isBlank() ? null : column.trim();
        return this;
    }

    /**
     * 按 SPI 名设置行转换连接器（对后续 {@code load} 的表生效）。
     *
     * <p>连接器未注册或不可用时告警并直通（与 {@code TransferChatClient.wrap}
     * 同口径：桥接配置失败不让引擎整体不可用）。行转换走同步桥
     * {@code transferOnce(...).block()}，连接器必须能在一帧内返回结果帧。</p>
     *
     * @param connectorName 连接器 SPI 名（如 {@code file-row} / {@code http}）
     * @return 当前引擎实例
     */
    public FileEngine rowConnector(String connectorName) {
        if (connectorName == null || connectorName.isBlank()) {
            this.rowConnector = null;
            this.rowTransferContext = null;
            return this;
        }
        TransferConnector connector = ServiceProvider.of(TransferConnector.class)
                .getExtension(connectorName.trim());
        if (connector == null) {
            log.warn("[FileEngine] 行转换连接器 {} 未注册，行直通", connectorName);
            this.rowConnector = null;
            this.rowTransferContext = null;
            return this;
        }
        return rowConnector(connector);
    }

    /**
     * 按实例设置行转换连接器（对后续 {@code load} 的表生效）。
     *
     * @param connector 连接器实例；为 null 表示直通
     * @return 当前引擎实例
     */
    public FileEngine rowConnector(TransferConnector connector) {
        this.rowConnector = connector;
        this.rowTransferContext = connector == null ? null
                : new TransferContext(connector.capability().inputType(),
                        connector.capability().outputType(),
                        Map.of("direction", "file-row"));
        return this;
    }

    /**
     * 当前行转换连接器（未配置返回 null，表示直通）。
     */
    public TransferConnector rowConnector() {
        return rowConnector;
    }

    /**
     * 同步桥：把一行经行转换连接器换一帧后还原为行（无连接器直通）。
     *
     * <p>连接器异常一律上抛（不静默吞）：转换失败留半截行比直通更危险，
     * 调用方能感知并决定重试。返回 null 载荷按原行保留。</p>
     *
     * @param row      原始行（Map）
     * @param direction 方向标记（{@code write} 落盘前 / {@code read} 读出后）
     * @return 转换后的行
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> transferRow(Map<String, Object> row, String direction) {
        if (rowConnector == null || row == null) {
            return row;
        }
        TransferContext ctx = rowTransferContext == null
                ? new TransferContext("file", "file", Map.of("direction", String.valueOf(direction)))
                : new TransferContext(rowTransferContext.source(), rowTransferContext.target(),
                        Map.of("direction", String.valueOf(direction)));
        TransferFrame in = new TransferFrame(TransferFrame.Type.MESSAGE,
                Json.toJson(row).getBytes(java.nio.charset.StandardCharsets.UTF_8),
                Map.of("direction", String.valueOf(direction)));
        TransferFrame out;
        try {
            out = rowConnector.transferOnce(ctx, in).block();
        } catch (RuntimeException e) {
            throw new IllegalStateException("行转换失败（direction=" + direction + "）: " + e.getMessage(), e);
        }
        if (out == null || out.payload() == null) {
            return row;
        }
        Object payload = out.payload();
        String text = payload instanceof byte[] bytes
                ? new String(bytes, java.nio.charset.StandardCharsets.UTF_8)
                : String.valueOf(payload);
        Map<String, Object> converted = Json.fromJson(text, LinkedHashMap.class);
        return converted == null ? row : converted;
    }

    // ==================== 加载 ====================

    /**
     * 按文件路径自动识别类型并加载到默认数据源。
     *
     * @param filePath 文件路径
     * @param <T>      实体类型
     * @return 当前引擎实例
     */
    public <T> FileEngine load(String filePath) {
        return load("default", new File(filePath), null);
    }

    /**
     * 加载文件到指定名称的数据源，文件类型自动识别。
     *
     * @param name     数据源名称
     * @param filePath 文件路径
     * @param <T>      实体类型
     * @return 当前引擎实例
     */
    public <T> FileEngine load(String name, String filePath) {
        return load(name, new File(filePath), null);
    }

    /**
     * 按指定类型加载文件。
     *
     * @param name     数据源名称
     * @param filePath 文件路径
     * @param type     文件类型（csv/excel/json/dbf），空 则自动识别
     * @param <T>      实体类型
     * @return 当前引擎实例
     */
    public <T> FileEngine load(String name, String filePath, String type) {
        return load(name, new File(filePath), type);
    }

    /**
     * 加载文件到指定名称的数据源。
     *
     * @param name   数据源名称
     * @param file   文件对象
     * @param type   文件类型（csv/excel/json/dbf），空 则自动识别
     * @param <T>    实体类型
     * @return 当前引擎实例
     */
    @SuppressWarnings("unchecked")
    public <T> FileEngine load(String name, File file, String type) {
        String resolved = resolveSupportedType(file, type);
        TableMeta meta = new TableMeta(file, resolved, defaultAutoPersist);
        meta.tabDelimited = isTsv(file, type);

        // 磁盘上已有分片段目录：直接沿用，不再把整个文件解析进内存
        if (FileSegmentStore.hasSegments(file)) {
            attachSegmentStore(meta, name, null);
            return finishLoad(name, meta);
        }

        // tsv 归一化后类型为 csv，文件系统实现不变；只是分隔符不同（见 load 里的 tabDelimited）
        FileSystem fs = requireFileSystem(resolved);
        ReadBuilder reader = fs.read(file);
        if (meta.tabDelimited && reader instanceof com.chua.common.support.file.impl.CsvFileSystem.CsvReadBuilder csvReader) {
            reader = csvReader.withDelimiter('\t');
        }
        Object result = reader.read();
        if (!(result instanceof List)) {
            throw new UnsupportedOperationException("文件格式不支持表格读取: " + file.getName());
        }
        List<Map<String, Object>> rows = (List<Map<String, Object>>) result;
        rows = normalizeEmptyStrings(rows);

        // 记录列顺序：空表写回时必须靠它保留表头
        if (!rows.isEmpty()) {
            meta.columns = new ArrayList<>(rows.getFirst().keySet());
        }

        if (shouldSegment(rows.size())) {
            attachSegmentStore(meta, name, rows);
        } else {
            tableMetas.put(name, meta);
            dataStores.put(name, Wraps.list(rows));
        }
        return finishLoad(name, meta);
    }

    /**
     * 是否应走分段模式（显式开启，或行数达到自动阈值）。
     *
     * @param rows 源文件行数
     * @return true 表示以分片目录承载
     */
    private boolean shouldSegment(int rows) {
        return segmentEnabled || (autoSegmentThreshold > 0 && rows >= autoSegmentThreshold);
    }

    /**
     * 挂载分片存储：成功后该表由 {@code <源文件>.d/part-*.jsonl} 承载，
     * 内存只留未落盘热行。
     *
     * @param meta 表元数据
     * @param name 数据源名称
     * @param rows 首次导入的行（目录已存在时传 null）
     */
    private void attachSegmentStore(TableMeta meta, String name, List<Map<String, Object>> rows) {
        meta.name = name;
        try {
            FileSegmentStore store = FileSegmentStore.open(meta.file, meta.columns, rows,
                    rowsPerSegmentExplicit ? rowsPerSegment : 0, flushIntervalMs, syncOnWrite, segmentKey,
                    autoIncrementColumn, rowConnector, segmentBytes, segmentCipherName);
            meta.store = store;
            if (meta.columns == null || meta.columns.isEmpty()) {
                meta.columns = new ArrayList<>(store.columns());
            }
            tableMetas.put(name, meta);
            // 分段表不在内存保留整表；空列表用于标识「表已挂载」而非「未加载」
            dataStores.put(name, Wraps.list());
        } catch (IOException e) {
            throw new IllegalStateException("打开分片存储失败: " + meta.file.getAbsolutePath(), e);
        }
    }

    /**
     * 加载收尾：登记默认数据源名。
     *
     * @param name 数据源名称
     * @param meta 表元数据
     * @param <T>  实体类型
     * @return 当前引擎实例
     */
    private <T> FileEngine finishLoad(String name, TableMeta meta) {
        meta.name = name;
        tableMetas.putIfAbsent(name, meta);
        if (defaultDataSourceName == null) {
            defaultDataSourceName = name;
        }
        return this;
    }

    /**
     * 注册已解析好的行数据（由异步通道解析完成后调用）。
     *
     * <p>响应式引擎用 {@code AsynchronousFileChannel} 自己解析 CSV/JSON，不经过
     * {@link #load(String, File, String)}，但写回链路（{@link #save(String)} /
     * {@code persistIfAuto}）依赖 {@code tableMetas} 里的文件路径与 autoPersist 开关。
     * 早期异步通道直接调用 {@code store()}，元数据没注册，
     * 结果是「更新/删除在内存中生效，但源文件永远是旧的」。</p>
     *
     * @param name  数据源名称
     * @param file  源文件
     * @param type  文件类型（csv/json 等 SPI 类型名）
     * @param rows  已解析的行（Map 形式）
     * @return 当前引擎实例
     */
    public FileEngine registerRows(String name, File file, String type, List<Map<String, Object>> rows) {
        List<Map<String, Object>> normalized = normalizeEmptyStrings(rows);
        TableMeta meta = new TableMeta(file, type, defaultAutoPersist);
        // 记录列顺序：空表写回时必须靠它保留表头
        if (CollectionUtils.isNotEmpty(normalized)) {
            meta.columns = new ArrayList<>(normalized.getFirst().keySet());
        }

        List<Map<String, Object>> safeRows = normalized == null ? List.of() : normalized;
        if (FileSegmentStore.hasSegments(file) || shouldSegment(safeRows.size())) {
            attachSegmentStore(meta, name, safeRows);
        } else {
            tableMetas.put(name, meta);
            dataStores.put(name, Wraps.list(safeRows));
        }
        return finishLoad(name, meta);
    }

    /**
     * 解析并校验表格文件类型，仅允许 {@link #SUPPORTED_TYPES}。
     *
     * @param file 文件
     * @param type 显式类型，可为 空（按扩展名识别）
     * @return SPI 类型名：csv / excel / json / dbf
     */
    static String resolveSupportedType(File file, String type) {
        String raw = (StringUtils.isBlank(type))
                ? FileUtils.getExtension(file)
                : type.trim().toLowerCase(Locale.ROOT);
        if (StringUtils.isBlank(raw)) {
            throw new UnsupportedOperationException(
                    "无法识别文件类型，请显式指定 type（csv/excel/json/dbf）: " + file.getName());
        }
        raw = raw.toLowerCase(Locale.ROOT);
        if (!SUPPORTED_TYPES.contains(raw)) {
            throw new UnsupportedOperationException(
                    "FileEngine 仅支持表格文件: csv/tsv/excel/xls/xlsx/json/json5/dbf，实际: "
                            + raw + " (" + file.getName() + ")");
        }
        return switch (raw) {
            case "tsv" -> "csv";
            case "xls", "xlsx" -> "excel";
            case "json5" -> "json";
            default -> raw;
        };
    }

    /**
     * 是否为 TSV（制表符分隔）。
     *
     * @param file 文件
     * @param type 显式类型
     * @return true 表示按制表符切分
     */
    private static boolean isTsv(File file, String type) {
        String raw = StringUtils.isBlank(type)
                ? FileUtils.getExtension(file)
                : type.trim().toLowerCase(Locale.ROOT);
        return raw != null && "tsv".equalsIgnoreCase(raw.trim());
    }

    /**
     * 取表格文件系统：SPI 未装配时给出可读错误，而不是返回 null 后崩在调用处。
     *
     * @param type SPI 类型名
     * @return 文件系统
     * @throws UnsupportedOperationException 该格式没有可用实现（需引入对应 starter）
     */
    private static FileSystem requireFileSystem(String type) {
        FileSystem fs = FileSystem.create(type);
        if (fs == null) {
            throw new UnsupportedOperationException(
                    "未找到表格文件实现: " + type + "（需引入对应的 filesystem starter 后才能读写）");
        }
        return fs;
    }

    // ==================== 持久化配置 ====================

    /**
     * 全局开关：是否开启自动持久化，默认 true。
     * <p>
     * 开启后，更新 / 删除 操作会自动将变更写回源文件。
     * </p>
     *
     * @param autoPersist 是否自动持久化
     * @return 当前引擎实例
     */
    public FileEngine autoPersist(boolean autoPersist) {
        this.defaultAutoPersist = autoPersist;
        // 全局开关必须对已加载的表同样生效：load 之后再调用是常见用法，
        // 只改「未来加载」的默认值会让当前表的写回行为静默不变。
        for (TableMeta meta : tableMetas.values()) {
            meta.autoPersist = autoPersist;
        }
        return this;
    }

    /**
     * 为指定表设置自动持久化开关。
     *
     * @param name        表名
     * @param autoPersist 是否自动持久化
     * @return 当前引擎实例
     */
    public FileEngine autoPersist(String name, boolean autoPersist) {
        TableMeta meta = tableMetas.get(name);
        if (meta != null) {
            meta.autoPersist = autoPersist;
        }
        return this;
    }

    /**
     * 手动将指定表数据写回文件。
     *
     * @param name 表名
     */
    @SuppressWarnings("unchecked")
    public void save(String name) {
        TableMeta meta = resolveMeta(name);
        if (meta == null) {
            return;
        }
        if (meta.segmented()) {
            // 分段表的数据已经在分片段里：这里的「保存」= 把热行刷盘，
            // 不再整表重写源文件（那正是历史上的写放大来源）。
            meta.store.flush();
            return;
        }

        List<?> raw = resolveDataStore(name);
        if (raw == null || raw.isEmpty()) {
            writeFile(meta, Collections.emptyList());
            return;
        }

        List<Map<String, Object>> maps;
        if (raw.getFirst() instanceof Map) {
            maps = (List<Map<String, Object>>) raw;
        } else {
            maps = entitiesToMaps((List<Object>) raw);
        }
        writeFile(meta, maps);
    }

    /**
     * 解析表元数据：优先按名称，其次默认数据源，最后任意首个。
     * @param name 名称
     * @return resolveMeta的结果
     */
    private TableMeta resolveMeta(String name) {
        if (tableMetas.isEmpty()) {
            return null;
        }
        TableMeta meta = name == null ? null : tableMetas.get(name);
        if (meta == null && defaultDataSourceName != null) {
            meta = tableMetas.get(defaultDataSourceName);
        }
        if (meta == null) {
            meta = tableMetas.values().iterator().next();
        }
        return meta;
    }

    /**
     * 取实体类对应的表元数据（兼容「加载名」与「实体表名」不一致）。
     *
     * @param entityClass 实体类
     * @return 表元数据，null 表示没有已加载的表
     */
    private TableMeta metaOf(Class<?> entityClass) {
        if (tableMetas.isEmpty() || entityClass == null) {
            return null;
        }
        String table = getTableName(entityClass);
        TableMeta meta = tableMetas.get(table);
        return meta != null ? meta : resolveMeta(table);
    }

    /**
     * 取实体类对应的分片存储（非分段表返回 null）。
     *
     * @param entityClass 实体类
     * @return 分片存储，null 表示该表走内存模式
     */
    private FileSegmentStore storeOf(Class<?> entityClass) {
        TableMeta meta = metaOf(entityClass);
        return meta == null ? null : meta.store;
    }

    /**
     * 取表名对应的分片存储（非分段表返回 null）。
     *
     * @param table 表名
     * @return 分片存储，null 表示该表走内存模式
     */
    private FileSegmentStore storeOfTable(String table) {
        // 分段判定必须用「精确表名」：resolveMeta 会回落到任意一张已加载表，
        // 那样 insert into 未加载表时也会被误路由到分段存储并写盘，而不是明确拒绝。
        TableMeta meta = table == null ? null : tableMetas.get(table);
        return meta == null ? null : meta.store;
    }

    /**
     * 解析内存数据：优先实体表名，其次 加载 时的 名称/默认。
     * <p>
     * 惰性 映射→实体 转换后数据可能挂在实体表名下，而 meta 仍用 加载 名称。
     * </p>
     * @param name 名称
     * @return resolve数据存储的结果
     */
    private List<?> resolveDataStore(String name) {
        List<?> raw = dataStores.get(name);
        if (raw == null && defaultDataSourceName != null) {
            raw = dataStores.get(defaultDataSourceName);
        }
        if (raw == null) {
            raw = dataStores.get("default");
        }
        if (raw == null && !dataStores.isEmpty()) {
 // 优先取实体列表（非 映射 行）
            for (List<?> list : dataStores.values()) {
                if (CollectionUtils.isNotEmpty(list) && !(list.getFirst() instanceof Map)) {
                    return list;
                }
            }
            raw = dataStores.values().iterator().next();
        }
        return raw;
    }

    /**
     * 手动将所有表数据写回文件。
     */
    public void saveAll() {
        for (String name : tableMetas.keySet()) {
            save(name);
        }
    }

    /**
     * 把所有分段表的热行刷盘。
     */
    public void flushAll() {
        for (TableMeta meta : tableMetas.values()) {
            if (meta.segmented()) {
                meta.store.flush();
            }
        }
    }

    /**
     * 把分段表的全部数据导出回源文件（一次性整表写出）。
     *
     * <p>分段模式下源文件只是「首次导入的种子」，日常读写都走分片段；
     * 需要把最新数据同步回源文件（交给只认原文件的工具）时才调用本方法。
     * 导出需要把整表读成列表，内存开销随表大小线性增长，请按需调用。</p>
     *
     * @param name 表名
     */
    @SuppressWarnings("unchecked")
    public void export(String name) {
        TableMeta meta = resolveMeta(name);
        if (meta == null) {
            return;
        }
        if (!meta.segmented()) {
            save(name);
            return;
        }
        List<Map<String, Object>> rows = materialize(meta);
        writeFile(meta, rows);
    }

    /**
     * 把所有分段表的数据导出回各自源文件。
     */
    public void exportAll() {
        for (String name : tableMetas.keySet()) {
            export(name);
        }
    }

    /**
     * 关闭引擎：先刷盘并关闭全部分片存储（停后台刷盘线程），再走基类收尾。
     */
    @Override
    public void close() {
        for (TableMeta meta : tableMetas.values()) {
            if (meta.store != null) {
                try {
                    meta.store.close();
                } catch (RuntimeException e) {
                    log.warn("[file-engine] 关闭分片存储失败: {}, cause={}",
                            meta.file == null ? null : meta.file.getAbsolutePath(), e.getMessage());
                }
            }
        }
        super.close();
    }

    /**
     * 卸载数据源：关闭分片存储（把热行刷盘并停掉后台线程）并移除表登记。
     *
     * <p>基类只处理 {@code addDataSource} 注册的数据源，文件表挂在 {@code tableMetas} 上，
     * 不覆写的话「卸载」是空操作：热行不刷盘、刷盘线程也不会退出。
     * 只卸载内存视图，磁盘上的 {@code .d/} 段目录保留，可再次 {@code load} 回来。</p>
     *
     * @param name 数据源名称
     * @return 当前引擎实例
     */
    @Override
    public Engine removeDataSource(String name) {
        if (name == null) {
            throw new IllegalArgumentException("数据源名称不能为空");
        }
        TableMeta meta = tableMetas.remove(name);
        TableMeta aliased = null;
        if (meta == null && tableMetas.size() == 1) {
            // 只有一张表时才回落到它（实体表名与加载名不一致的常见情形）；多表时不猜
            String only = tableMetas.keySet().iterator().next();
            aliased = tableMetas.remove(only);
            if (aliased != null) {
                meta = aliased;
                dataStores.remove(only);
            }
        }
        if (meta != null && meta.store != null) {
            try {
                meta.store.close();
            } catch (RuntimeException e) {
                log.warn("[file-engine] 卸载时关闭分片存储失败: {}, cause={}",
                        meta.file == null ? null : meta.file.getAbsolutePath(), e.getMessage());
            }
        }
        dataStores.remove(name);
        if (name.equals(defaultDataSourceName)) {
            defaultDataSourceName = tableMetas.isEmpty() ? null : tableMetas.keySet().iterator().next();
        }
        return super.removeDataSource(name);
    }

    /**
     * 把一张分段表的全部行读成列表（冷数据逐段读、读完即释放）。
     *
     * @param meta 表元数据
     * @return 全部行
     */
    private List<Map<String, Object>> materialize(TableMeta meta) {
        List<Map<String, Object>> rows = Wraps.list();
        if (meta == null || !meta.segmented()) {
            return rows;
        }
        meta.store.scan(null, 0, 0, null, (raw, out) -> rows.add(raw));
        return rows;
    }

    // ==================== 查询 ====================

    /**
     * 执行新查询
     *
     * @param where where
     * @param args 参数
     * @param clazz clazz
     * @param limit 限制
     * @param offset 偏移量
     * @return 执行新查询的结果
     */
    @Override
    @SuppressWarnings("unchecked")
    protected <T> List<T> executeNewQuery(String where, Object[] args, Class<T> clazz, int limit, int offset) {
        FileSegmentStore store = storeOf(clazz);
        if (store != null) {
            return segmentQuery(store, where, args, clazz, limit, offset);
        }
        List<T> data = getData(clazz);
        if (data.isEmpty()) {
            return data;
        }
        if (where == null || where.trim().isEmpty()) {
            return data;
        }
        MemoryWhereParser parser = new MemoryWhereParser();
        List<Object> paramList = (args != null)
                ? Arrays.asList(args)
                : Collections.emptyList();
        var predicate = parser.parse(where, paramList);
        List<T> filtered = data.stream().filter(predicate).toList();
        return limit <= 0 && offset <= 0 ? filtered : limitSlice(filtered, limit, offset);
    }

    /**
     * 分段表查询：逐段流式扫描，命中行即时转实体并收集，
     * 全程只把「本次结果」留在内存，不加载整表。
     *
     * @param store  分片存储
     * @param where  WHERE 条件（null/空 表示全表）
     * @param args   WHERE 绑定参数
     * @param clazz  实体类型
     * @param limit  最大命中行数（≤0 不限）
     * @param offset 跳过命中行数
     * @param <T>    实体类型
     * @return 结果
     */
    private <T> List<T> segmentQuery(FileSegmentStore store, String where, Object[] args,
                                     Class<T> clazz, int limit, int offset) {
        Predicate<Object> predicate = compileWhere(where, args);
        RowEvaluator<T> evaluator = new RowEvaluator<>(clazz);
        List<T> out = Wraps.list();
        store.scan(
                predicate == null ? null : row -> predicate.test(evaluator.entity(row)),
                limit, offset, null,
                (row, ignored) -> out.add(evaluator.entity(row)));
        return out;
    }

    /**
     * 编译 WHERE 谓词，空条件返回 null（表示全命中）。
     *
     * @param where WHERE 子句
     * @param args  绑定参数
     * @return 谓词，null 表示无过滤
     */
    private static Predicate<Object> compileWhere(String where, Object[] args) {
        if (StringUtils.isBlank(where)) {
            return null;
        }
        List<Object> params = args == null ? Collections.emptyList() : Arrays.asList(args);
        return new MemoryWhereParser().parse(where, params);
    }

    /**
     * 行求值器：同一行的「谓词判定」与「结果输出」复用同一次 Map→实体 转换。
     *
     * @param <T> 实体类型
     */
    private static final class RowEvaluator<T> {
        /**
         * 目标实体类型
         */
        private final Class<T> clazz;
        /**
         * 上一次转换的行引用与结果
         */
        private Map<String, Object> lastRow;
        private T lastEntity;

        private RowEvaluator(Class<T> clazz) {
            this.clazz = clazz;
        }

        private T entity(Map<String, Object> row) {
            if (row != lastRow) {
                lastRow = row;
                lastEntity = mapToEntity(row, clazz);
            }
            return lastEntity;
        }
    }

    /**
     * 获取指定实体类对应的数据列表，并在首次访问时将 列表&lt;映射&gt; 惰性转换为 列表&lt;T&gt;。
     * <p>
     * 转换后 数据存储 中存储实体对象，后续 更新 / 删除 的 入-内存 操作可直接使用 getter/setter。
     * </p>
     * @param entityClass 实体类
     * @return 获取数据的结果
     */
    @Override
    @SuppressWarnings("unchecked")
    protected <T> List<T> getData(Class<T> entityClass) {
        TableMeta segmented = metaOf(entityClass);
        if (segmented != null && segmented.segmented()) {
            // 分段表：只返回本次读到的实体副本，绝不写回 dataStores
            List<Map<String, Object>> rows = materialize(segmented);
            List<T> entities = Wraps.list(rows.size());
            for (Map<String, Object> row : rows) {
                entities.add(mapToEntity(row, entityClass));
            }
            return entities;
        }

        String tableName = getTableName(entityClass);
        String storeKey = tableName;
        List<?> data = dataStores.get(tableName);
        if (data == null && defaultDataSourceName != null) {
            storeKey = defaultDataSourceName;
            data = dataStores.get(defaultDataSourceName);
        }
        if (data == null) {
            storeKey = "default";
            data = dataStores.get("default");
        }
        if (data == null) {
            for (Map.Entry<String, List<?>> e : dataStores.entrySet()) {
                storeKey = e.getKey();
                data = e.getValue();
                break;
            }
        }
        if (data == null) {
            return Collections.emptyList();
        }

        if (!data.isEmpty() && data.getFirst() instanceof Map) {
            List<T> entities = Wraps.list(data.size());
            for (Object item : data) {
                entities.add(mapToEntity((Map<String, Object>) item, entityClass));
            }
 // 统一挂到实体表名 + 原 加载 名，避免 保存/更新 找不到最新数据
            dataStores.put(tableName, entities);
            dataStores.put(storeKey, entities);
            if (defaultDataSourceName != null) {
                dataStores.put(defaultDataSourceName, entities);
            }
            return entities;
        }
        return (List<T>) data;
    }

    // ==================== 插入 / 整体写入（分段模式直接追加） ====================

    /**
     * 插入单个实体。
     *
     * <p>实体表名（{@code Row → row}）与加载名（{@code users}）常不一致，
     * 因此这里统一解析到「加载时那张表」再写：分段表追加到分片，内存表追加到同一行列表。
     * 否则会写到另一张影子表，{@code save} 再把影子表整表写回源文件 —— 源文件被截断。</p>
     *
     * @param entityClass 实体类类型
     * @param entity      待插入实体
     * @param <T>         实体类型
     * @return 影响行数
     */
    @Override
    public <T> int insert(Class<T> entityClass, T entity) {
        if (entity == null) {
            throw new IllegalArgumentException("待插入实体不能为空");
        }
        return insertBatch(entityClass, List.of(entity));
    }

    /**
     * 批量插入：统一写入「加载时那张表」（分段表追加到分片，内存表追加到同一行列表）。
     *
     * @param entityClass 实体类类型
     * @param entities    待插入实体列表
     * @param <T>         实体类型
     * @return 影响行数
     */
    @Override
    public <T> int insertBatch(Class<T> entityClass, List<T> entities) {
        if (entityClass == null) {
            throw new IllegalArgumentException("实体类不能为空");
        }
        if (CollectionUtils.isEmpty(entities)) {
            return 0;
        }
        ensureOpen("批量插入 " + getTableName(entityClass));
        for (T entity : entities) {
            if (entity == null) {
                throw new IllegalArgumentException("待插入实体列表中存在 null 元素");
            }
        }
        TableMeta meta = metaOf(entityClass);
        if (meta == null) {
            return super.insertBatch(entityClass, entities);
        }
        if (meta.segmented()) {
            // 一次批量追加：实时持久化下也只是一次落盘，不是每行一次文件开闭
            List<Map<String, Object>> rows = Wraps.list(entities.size());
            for (T entity : entities) {
                Map<String, Object> row = new LinkedHashMap<>(toRow(entity));
                applyAutoIncrement(entity, row, meta.store);
                rows.add(transferRow(row, "write"));
            }
            meta.store.appendAll(rows);
            return entities.size();
        }
        List<Object> target = rowStoreOf(meta);
        for (T entity : entities) {
            target.add(toRow(entity));
        }
        afterMemoryInsert(entityClass, entities.size());
        return entities.size();
    }

    /**
     * 自增回填：该列为空（null/空白）时分配水位并写回行与实体；
     * 非空则保留原值（数字字符串按数值推进水位下界）。
     *
     * <p>实体回写走 bean 属性反射（列名即属性名，兼容 {@code id} 这类常见命名）：
     * 找不到同名 setter 时只回填行 Map，实体侧保持原值 —— 不因列名对不上而失败。</p>
     *
     * @param entity 实体（回写目标，可为 null）
     * @param row    行 Map（原地回填）
     * @param store  分片存储（水位来源）
     */
    private void applyAutoIncrement(Object entity, Map<String, Object> row, FileSegmentStore store) {
        String column = autoIncrementColumn;
        if (column == null || store == null || !store.hasAutoIncrement()) {
            return;
        }
        Object current = row.get(column);
        boolean blank = current == null || (current instanceof String s && s.isBlank());
        if (blank) {
            long next = store.nextId();
            row.put(column, next);
            writeBackEntity(entity, column, next);
        }
    }

    /**
     * 把自增值写回实体同名属性（数字列写 long，字符串列写数字文本）。
     */
    private void writeBackEntity(Object entity, String column, long value) {
        if (entity == null || column == null || column.isBlank()) {
            return;
        }
        String setterName = "set" + column.substring(0, 1).toUpperCase(java.util.Locale.ROOT) + column.substring(1);
        try {
            java.lang.reflect.Method setter = null;
            for (java.lang.reflect.Method method : entity.getClass().getMethods()) {
                if (setterName.equals(method.getName()) && method.getParameterCount() == 1) {
                    setter = method;
                    break;
                }
            }
            if (setter == null) {
                return;
            }
            Class<?> type = setter.getParameterTypes()[0];
            Object arg;
            if (Number.class.isAssignableFrom(type) || type == long.class || type == int.class) {
                arg = type == int.class ? Integer.valueOf((int) value) : Long.valueOf(value);
            } else if (type == String.class) {
                arg = Long.toString(value);
            } else {
                return;
            }
            ReflectUtils.setAccessibleAccessible(setter);
            setter.invoke(entity, arg);
        } catch (RuntimeException | java.lang.reflect.InvocationTargetException
                 | IllegalAccessException ignored) {
            // 回写失败只影响实体侧可见值，行已落盘不受影响
        }
    }

    /**
     * 取「加载时那张表」的可变行列表（不新建影子表）。
     *
     * @param meta 表元数据
     * @return 可变行列表
     */
    @SuppressWarnings("unchecked")
    private List<Object> rowStoreOf(TableMeta meta) {
        String key = meta.name != null ? meta.name : defaultDataSourceName;
        if (key == null) {
            key = "default";
        }
        List<Object> rows = (List<Object>) dataStores.get(key);
        if (rows == null) {
            rows = Wraps.list();
            dataStores.put(key, rows);
        }
        return rows;
    }

    /**
     * 整体写入：分段表清空后按段大小重新切段（不会常驻内存）。
     *
     * @param name 表名
     * @param data 行数据（实体或 Map）
     * @param <T>  数据类型
     * @return 当前引擎实例
     */
    @Override
    public <T> Engine store(String name, List<T> data) {
        FileSegmentStore store = storeOfTable(name);
        if (store == null) {
            return super.store(name, data);
        }
        ensureOpen("写入分段表 " + name);
        List<Map<String, Object>> rows = Wraps.list();
        if (data != null) {
            for (T item : data) {
                if (item instanceof Map<?, ?> map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> row = (Map<String, Object>) map;
                    rows.add(row);
                } else if (item != null) {
                    rows.add(toRow(item));
                }
            }
        }
        store.replaceAll(rows);
        if (defaultDataSourceName == null) {
            defaultDataSourceName = name;
        }
        return this;
    }

    /**
     * 实体摊平为「列名 → 值」的有序映射（列序按声明顺序，父类字段在前）。
     *
     * @param entity 实体实例
     * @return 列值映射
     */
    private Map<String, Object> toRow(Object entity) {
        Map<String, Object> row = Wraps.linkedMap();
        collectFields(entity, entity.getClass(), row);
        return row;
    }

    // ==================== 更新 / 删除（自动持久化） ====================
    /**
     * 执行更新
     *
     * @param sql SQL
     * @return 执行更新的结果
     */
    @Override
    @SuppressWarnings("unchecked")
    public <T> int executeUpdate(UpdateSql<T> sql) {
        FileSegmentStore store = storeOf(sql.entityClass());
        if (store != null) {
            Object[] args = sql.params() == null ? new Object[0] : sql.params().toArray(new Object[0]);
            return interceptUpdate(sql.whereClause(), args, () -> updateSegment(store, sql));
        }
        int rows = super.executeUpdate(sql);
        if (rows > 0) {
            persistIfAuto(sql.entityClass());
        }
        return rows;
    }

    /**
     * 分段表更新：只重写「有命中行」的段，未命中的段原样跳过。
     *
     * @param store 分片存储
     * @param sql   更新信息
     * @param <T>   实体类型
     * @return 影响行数
     */
    private <T> int updateSegment(FileSegmentStore store, UpdateSql<T> sql) {
        if (!sql.hasSet()) {
            return 0;
        }
        List<Object> params = sql.params() == null ? Collections.emptyList() : sql.params();
        int[] paramIdx = new int[]{0};
        Map<String, Object> setValues = parseSetClause(sql.setClause(), params, paramIdx);
        if (setValues.isEmpty()) {
            return 0;
        }
        int setParamCount = paramIdx[0];
        List<Object> whereParams = params.size() > setParamCount
                ? params.subList(setParamCount, params.size())
                : Collections.emptyList();
        Class<T> clazz = sql.entityClass();
        Predicate<Object> predicate = sql.hasWhere()
                ? new MemoryWhereParser().parse(sql.whereClause(), Wraps.list(whereParams))
                : null;
        RowEvaluator<T> evaluator = new RowEvaluator<>(clazz);
        return store.update(
                predicate == null ? null : row -> predicate.test(evaluator.entity(row)),
                row -> row.putAll(setValues));
    }

    /**
     * 执行删除
     *
     * @param sql SQL
     * @return 执行删除的结果
     */
    @Override
    @SuppressWarnings("unchecked")
    public <T> int executeDelete(DeleteSql<T> sql) {
        FileSegmentStore store = storeOf(sql.entityClass());
        if (store != null) {
            Object[] args = sql.params() == null ? new Object[0] : sql.params().toArray(new Object[0]);
            return interceptUpdate(sql.whereClause(), args, () -> deleteSegment(store, sql));
        }
        int rows = super.executeDelete(sql);
        if (rows > 0) {
            persistIfAuto(sql.entityClass());
        }
        return rows;
    }

    /**
     * 分段表删除：只重写「有命中行」的段，删空的段直接移除。
     *
     * @param store 分片存储
     * @param sql   删除信息
     * @param <T>   实体类型
     * @return 删除行数
     */
    private <T> int deleteSegment(FileSegmentStore store, DeleteSql<T> sql) {
        if (!sql.hasWhere()) {
            return 0;
        }
        List<Object> params = sql.params() == null ? Collections.emptyList() : sql.params();
        Class<T> clazz = sql.entityClass();
        Predicate<Object> predicate = new MemoryWhereParser().parse(sql.whereClause(), Wraps.list(params));
        RowEvaluator<T> evaluator = new RowEvaluator<>(clazz);
        return store.remove(row -> predicate.test(evaluator.entity(row)));
    }

    // ==================== 原生 SQL（AST → 行引用 + 自动持久化） ====================

    /**
     * 执行原生 选择：SQL 编译为 AST 后在表行引用上求值。
     *
     * <p>本引擎没有 {@code SqlExecutor}，原生语句能力完全由本方法提供，
     * 因此必须覆写接口规范入口 {@link Engine#querySql(String, Object...)}；
     * 执行前后由基类的 {@code interceptQuery} 统一回调 {@code EngineInterceptor}。</p>
     *
     * @param sql    选择 语句（支持 WHERE/订单 BY/限制/数量(*)）
     * @param params ? 绑定参数
     * @return 结果行
     */
    @Override
    public List<Map<String, Object>> querySql(String sql, Object... params) {
        if (sql == null) {
            throw new IllegalArgumentException("sql 不能为空");
        }
        ensureOpen("查询 " + extractTable(sql));
        Object[] args = params == null ? new Object[0] : params;
        String table = extractTable(sql);
        FileSegmentStore store = storeOfTable(table);
        List<?> rows;
        if (store != null) {
            rows = materialize(resolveMeta(table));
        } else {
            // 未加载表与 DML 同口径明确拒绝（不再静默返回空集——那与真实空表无法区分）
            TableMeta meta = tableMetas.get(table);
            if (meta == null) {
                throw new IllegalStateException("表未加载，请先 load: " + table);
            }
            rows = dataStores.getOrDefault(table, Collections.emptyList());
        }
        return interceptQuery(sql, args, () -> new MemorySqlParser().executeQuery(sql, rows, args));
    }

    /**
     * 执行原生查询并按行类型映射。
     *
     * <p>文件引擎没有 {@link SqlExecutor}，接口默认实现会按
     * {@code getExecutor() == null} 直接抛不支持异常 —— 但本引擎
     * {@link #supportsSql()} 为 true 且已具备完整语句通道，因此必须覆写本方法，
     * 否则能力声明与实际行为不一致。映射复用与
     * {@code FileReactorEngine} 同一套 {@link MemorySqlLex.RowAccessor#toBean}。</p>
     *
     * @param ql      查询语句，不允许为 null
     * @param rowType 行类型，不允许为 null
     * @param params  绑定参数，可为 null（按无参处理）
     * @param <T>     行类型
     * @return 类型化结果列表
     * @throws IllegalArgumentException 语句或行类型为 null 时抛出
     */
    @Override
    public <T> List<T> querySql(String ql, Class<T> rowType, Object... params) {
        if (ql == null) {
            throw new IllegalArgumentException("ql 不能为空");
        }
        if (rowType == null) {
            throw new IllegalArgumentException("rowType 不能为空");
        }
        List<Map<String, Object>> rows = querySql(ql, params);
        List<T> out = Wraps.list(rows.size());
        for (Map<String, Object> row : rows) {
            out.add(MemorySqlLex.RowAccessor.toBean(row, rowType));
        }
        return out;
    }

    /**
     * 执行原生 DML：插入 / 更新 / 删除 作用于表行引用，
     * 影响行数大于零时按 autopersist 配置自动写回源文件。
     *
     * <p>覆写接口规范入口 {@link Engine#executeSql(String, Object...)}，
     * 执行前后由基类的 {@code interceptUpdate} 统一回调 {@code EngineInterceptor}。</p>
     *
     * @param sql    DML 语句
     * @param params ? 绑定参数
     * @return 影响行数
     */
    @Override
    public int executeSql(String sql, Object... params) {
        Objects.requireNonNull(sql, "sql must not be null");
        Object[] args = params == null ? new Object[0] : params;
        return interceptUpdate(sql, args, () -> {
            var plan = new MemorySqlParser().parseDml(sql);
            List<Object> plist = Arrays.asList(args);
            FileSegmentStore store = storeOfTable(plan.table());
            if (store != null) {
                // 分段表：原生 DML 需要完整行集，这里按段读入一次性执行后整体重写分片
                List<Object> rows = new ArrayList<>(materialize(resolveMeta(plan.table())));
                int affected = MemorySqlAst.executeDml(plan, plist, () -> rows);
                if (affected > 0) {
                    List<Map<String, Object>> after = Wraps.list(rows.size());
                    for (Object row : rows) {
                        if (row instanceof Map<?, ?> map) {
                            after.add((Map<String, Object>) map);
                        }
                    }
                    store.replaceAll(after);
                }
                return affected;
            }
            List<Object> rows = resolveMutableRows(plan.table());
            int affected = MemorySqlAst.executeDml(plan, plist, () -> rows);
            if (affected > 0) {
                TableMeta meta = resolveMeta(plan.table());
                if (meta != null && meta.autoPersist) {
                    save(plan.table());
                }
            }
            return affected;
        });
    }

    /**
     * 是否支持原生语句执行
     * <p>文件引擎自带完整 SQL 解析与求值链路（{@link MemorySqlParser}），
     * 只是没有 JDBC 执行器，因此必须显式覆写返回 true，
     * 否则调用方会按 {@code getExecutor() == null} 误判为不支持 SQL。</p>
     *
     * @return 恒为 true
     */
    @Override
    public boolean supportsSql() {
        return true;
    }

    /**
     * 文件引擎没有 JDBC 方言，按别名 {@code file} 解析 CDC 实现（分段文件追加追尾）。
     *
     * <p>默认实现按 {@code getDialect().protocol()} 取 SPI，而文件引擎没有方言，
     * 不显式按别名解析就永远是「不支持 CDC」（2026-12-17 修）。</p>
     *
     * @return CDC 实现（未装实现时为空）
     */
    @Override
    public java.util.Optional<com.chua.common.support.lang.datasource.engine.cdc.CdcEngine> cdcEngine() {
        return java.util.Optional.ofNullable(ServiceProvider
                .of(com.chua.common.support.lang.datasource.engine.cdc.CdcEngine.class)
                .getExtension("file"));
    }

    /**
     * 内存通道插入后的收尾
     * <p>文件引擎的内存表是源文件的投影，插入后需按 autopersist 配置写回，
     * 否则新数据只存在于内存、下次 load 就消失。</p>
     *
     * @param entityClass 实体类类型
     * @param affected 本次插入行数
     */
    @Override
    protected void afterMemoryInsert(Class<?> entityClass, int affected) {
        if (affected > 0) {
            persistIfAuto(entityClass);
        }
    }

    /**
     * 解析目标表的可变行引用，未加载的表直接拒绝。
     *
     * @param table 表名
     * @return 可变行引用列表
     * @throws IllegalStateException 表未通过 加载 加载时抛出
     */
    private List<Object> resolveMutableRows(String table) {
        List<?> rows = dataStores.get(table);
        if (rows == null && defaultDataSourceName != null && table.equals(defaultDataSourceName)) {
            rows = dataStores.get("default");
        }
        if (rows == null) {
            throw new IllegalStateException("表未加载，请先 load: " + table);
        }
        @SuppressWarnings("unchecked")
        List<Object> mutable = (List<Object>) rows;
        return mutable;
    }

    /**
     * 提取 从 子句后的表名，供原生 SQL 定位数据。
     *
     * @param sql 选择 或 DML 语句
     * @return 表名
     * @throws IllegalArgumentException 缺少 从 子句时抛出
     */
    /**
     * 匹配 FROM 子句后表名的预编译正则；extractTable 位于查询热路径，
     * 预编译复用可避免每次调用重复 {@code Pattern.compile}。
     */
    private static final Pattern FROM_TABLE_PATTERN = Pattern.compile("(?i)FROM\\s+([\\w]+)");

    private static String extractTable(String sql) {
        Matcher m = FROM_TABLE_PATTERN.matcher(sql);
        if (!m.find()) {
            throw new IllegalArgumentException("缺少 FROM 子句: " + sql);
        }
        return m.group(1);
    }

    // ==================== 内部方法 ====================

    /**
     * normalize空字符串
     *
     * @param rows rows
     * @return normalize空字符串的结果
     */
    private static List<Map<String, Object>> normalizeEmptyStrings(List<Map<String, Object>> rows) {
        if (CollectionUtils.isEmpty(rows)) {
            return rows;
        }
        List<Map<String, Object>> result = Wraps.list(rows.size());
        for (Map<String, Object> row : rows) {
            Map<String, Object> map = Wraps.linkedMap();
            for (Map.Entry<String, Object> entry : row.entrySet()) {
                Object value = entry.getValue();
                map.put(entry.getKey(), value instanceof String s && s.isBlank() ? null : value);
            }
            result.add(map);
        }
        return result;
    }

    /**
     * persistifauto
     *
     * @param clazz clazz
     */
    private <T> void persistIfAuto(Class<T> clazz) {
        String tableName = getTableName(clazz);
        TableMeta meta = resolveMeta(tableName);
        if (meta != null && meta.autoPersist) {
 // 保存 内部会 resolvemeta + resolve数据存储，兼容 加载 名与实体表名不一致
            save(tableName);
        }
    }

    /**
     * 写入文件
     *
     * @param meta meta
     * @param maps 映射
     */
    private <T> void writeFile(TableMeta meta, List<Map<String, Object>> maps) {
        FileSystem fs = requireFileSystem(meta.fileType);
        WriteBuilder writer = fs.write(meta.file);
        if (meta.tabDelimited && writer instanceof com.chua.common.support.file.impl.CsvFileSystem.CsvWriteBuilder csvWriter) {
            writer = csvWriter.withDelimiter('\t');
        }
        // 固定表头：空表也要写出列名，否则文件被清空、下次 load 丢失列结构
        if (meta.columns != null && !meta.columns.isEmpty()) {
            writer.withHeaders(meta.columns);
        }
        if (!maps.isEmpty() && meta.columns == null) {
            meta.columns = new ArrayList<>(maps.getFirst().keySet());
            writer.withHeaders(meta.columns);
        }
        writer.write(maps);
        writer.finish();
    }

        /**
         * 映射转为实体
         *
         * @param map 映射
         * @param clazz clazz
         * @return 映射转为实体的结果
         */
@SuppressWarnings("unchecked")
    private static <T> T mapToEntity(Map<String, Object> map, Class<T> clazz) {
        try {
            T instance = ReflectUtils.instantiate(clazz);
            for (Map.Entry<String, Object> entry : map.entrySet()) {
                setFieldValue(instance, entry.getKey(), entry.getValue());
            }
            return instance;
        } catch (Exception e) {
            throw new RuntimeException("Map 转实体失败: " + clazz.getSimpleName(), e);
        }
    }

    /**
     * 实体转为映射
     *
     * @param entities 实体
     * @return 实体转为映射的结果
     */
    private <T> List<Map<String, Object>> entitiesToMaps(List<T> entities) {
        if (entities.isEmpty()) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> maps = Wraps.list(entities.size());
        for (T entity : entities) {
            Map<String, Object> map = Wraps.linkedMap();
            collectFields(entity, entity.getClass(), map);
            maps.add(map);
        }
        return maps;
    }

    /**
     * collect字段（字段列表经 {@link ClassUtils#getLocalFields(Object)} 缓存，
     * 避免逐行反射调用 {@code getDeclaredFields}）。
     *
     * @param bean Bean
     * @param clazz clazz
     * @param map 映射
     */
    private static void collectFields(Object bean, Class<?> clazz, Map<String, Object> map) {
        for (Field field : ClassUtils.getLocalFields(clazz)) {
            Object value = ReflectUtils.getField(bean, field.getName());
            if (!map.containsKey(field.getName())) {
                map.put(field.getName(), value);
            }
        }
        Class<?> superclass = clazz.getSuperclass();
        if (superclass != null && superclass != Object.class) {
            collectFields(bean, superclass, map);
        }
    }

    /**
     * 设置字段值。
     *
     * <p>表格文件读出的列值统一是字符串（{@code "18"}），而实体属性普遍是
     * {@code Integer}/{@code int}。这里必须交给 {@link MethodCache#setValue}：
     * 它先按目标 setter 的形参类型收敛再写入，并在无 setter 时兜底写字段。
     * 早期实现按 {@code Object.class} 形参查找 setter，MethodHandle 精确匹配
     * 必然失败，列值被静默丢弃——表现为「加载成功但每个字段都是 null」。</p>
     *
     * @param obj obj
     * @param field 字段
     * @param value 值
     */
    private static void setFieldValue(Object obj, String field, Object value) {
        // 统一委托 EntityFieldMapper（注解列名优先 + 四层名称匹配 + Converter 类型归一），
        // 避免 FileEngine 与 JdbcEngine/HttpEngine 各有一套映射规则。
        EntityFieldMapper.setFieldValue(obj, field, value);
    }

    /**
     * 上限Slice。
     *
     * @param data 数据，不允许为 null
     * @param limit 上限，不允许为 null
     * @param offset 偏移量，不允许为 null
     * @return 结果列表，无数据时为空列表
     */
    private static <T> List<T> limitSlice(List<T> data, int limit, int offset) {
        if (limit <= 0 && offset <= 0) {
            return data;
        }
        int from = Math.min(offset, data.size());
        int to = limit > 0 ? Math.min(from + limit, data.size()) : data.size();
        return from >= data.size() ? Collections.emptyList() : data.subList(from, to);
    }
}

