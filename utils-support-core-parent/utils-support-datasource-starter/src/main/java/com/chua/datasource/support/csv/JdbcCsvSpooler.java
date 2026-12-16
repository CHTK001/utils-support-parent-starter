package com.chua.datasource.support.csv;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * CSV 落地 + 分批导入的缓冲器（全量同步「文件导入」通道的底层实现）。
 *
 * <p>数据不攒在内存里等全部读完：每写满 {@code rowsPerFile} 行就落成一个分段文件，
 * 立刻用 {@link JdbcCsvLoader} 导入目标表，成功后删掉分段文件。这样：</p>
 * <ul>
 *   <li>内存占用只与 {@code rowsPerFile} 有关，与表行数无关（百万行不会 OOM）；</li>
 *   <li>首段写完就能落库，不用等全量导出结束（大表感知延迟从「整表」降到「一段」）；</li>
 *   <li>导入失败时该段文件留在目录里，可用 {@link #importPending()} 重试，
 *       调用方也可以定时扫描目录补导。</li>
 * </ul>
 *
 * <p><b>单线程使用</b>：一个实例对应一次同步目标，{@link #append(Map)} 必须由同一线程串行调用。
 * 目录由调用方指定并在构造时创建；{@link #close()} 只把未满的分段落盘、不导入，
 * 便于「先停、后补导」的运维场景。</p>
 *
 * @author CH
 * @since 4.0.0.44
 */
public final class JdbcCsvSpooler implements AutoCloseable {

    /**
     * 分段文件名前缀
     */
    public static final String PART_PREFIX = "part-";

    /**
     * 分段文件扩展名
     */
    public static final String PART_SUFFIX = ".csv";

    private final JdbcCsvLoader loader;

    private final JdbcCsvTarget target;

    private final String targetTable;

    private final List<String> columns;

    private final Path directory;

    private final int rowsPerFile;

    private final Charset charset;

    /**
     * 当前打开的分段（未落满时为 null 表示还没有数据）
     */
    private BufferedWriter writer;

    private Path currentPart;

    private long currentRows;

    private long importedRows;

    private int partsImported;

    private int nextPartSeq = 1;

    /**
     * 构造缓冲器并确保目录存在。
     *
     * @param loader      目标方言的导入实现
     * @param target      目标库连接信息
     * @param targetTable 目标表名（可带一段 {@code 库.表}，不带引号）
     * @param columns     目标列清单（CSV 表头顺序）
     * @param directory   分段文件目录（不存在则创建）
     * @param rowsPerFile 每段行数，小于 1 按 1 处理
     * @param encoding    文件字符集，空按 UTF-8
     * @throws IOException 目录创建或首段文件创建失败
     */
    public JdbcCsvSpooler(JdbcCsvLoader loader, JdbcCsvTarget target, String targetTable,
                          List<String> columns, Path directory, int rowsPerFile, String encoding) throws IOException {
        if (loader == null) {
            throw new IllegalArgumentException("CSV 导入实现不能为空");
        }
        if (target == null || target.url() == null || target.url().isBlank()) {
            throw new IllegalArgumentException("目标库 JDBC URL 不能为空");
        }
        if (targetTable == null || targetTable.isBlank()) {
            throw new IllegalArgumentException("目标表名不能为空");
        }
        if (columns == null || columns.isEmpty()) {
            throw new IllegalArgumentException("目标列清单不能为空");
        }
        if (directory == null) {
            throw new IllegalArgumentException("分段目录不能为空");
        }
        this.loader = loader;
        this.target = target;
        this.targetTable = targetTable.trim();
        this.columns = List.copyOf(columns);
        this.directory = directory;
        this.rowsPerFile = Math.max(1, rowsPerFile);
        this.charset = encoding == null || encoding.isBlank()
                ? StandardCharsets.UTF_8 : Charset.forName(encoding.trim());
        Files.createDirectories(directory);
        if (!Files.isDirectory(directory)) {
            throw new IOException("分段目录不是目录: " + directory);
        }
    }

    /**
     * 追加一行；写满一段时立即导入该段。
     *
     * @param row 行数据（键为列名）
     * @return 本次追加顺带导入的行数（未触发分段/导入时为 0）
     * @throws Exception 写盘或导入失败（失败的分段文件保留在目录里）
     */
    public long append(Map<String, Object> row) throws Exception {
        if (writer == null) {
            openPart();
        }
        StringBuilder line = new StringBuilder(64);
        for (int i = 0; i < columns.size(); i++) {
            if (i > 0) {
                line.append(',');
            }
            line.append(loader.csvCell(row == null ? null : row.get(columns.get(i))));
        }
        line.append('\n');
        writer.write(line.toString());
        currentRows++;
        if (currentRows >= rowsPerFile) {
            return importCurrentPart();
        }
        return 0L;
    }

    /**
     * 落盘剩余不足一段的数据并导入。
     *
     * @return 本次导入的行数（没有剩余数据时为 0）
     * @throws Exception 写盘或导入失败
     */
    public long flush() throws Exception {
        if (writer == null) {
            return 0L;
        }
        if (currentRows == 0L) {
              // 只有表头的空分段没有导入价值，删掉，避免 importPending 误处理
            Path emptyPart = currentPart;
            closeWriter();
            if (emptyPart != null) {
                Files.deleteIfExists(emptyPart);
            }
            currentPart = null;
            return 0L;
        }
        return importCurrentPart();
    }

    /**
     * 收尾：落盘剩余数据、导入，并返回累计导入行数。
     *
     * @return 累计导入行数
     * @throws Exception 写盘或导入失败
     */
    public long finish() throws Exception {
        flush();
        return importedRows;
    }

    /**
     * 导入目录里遗留的分段文件（按文件名顺序）。
     *
     * <p>用于导入失败后的重试或「定时处理目录」的运维模式；不处理当前正在写的分段。</p>
     *
     * @return 本次导入的行数
     * @throws Exception 导入失败（失败文件保留，按序中断）
     */
    public long importPending() throws Exception {
        List<Path> pending = new ArrayList<>();
        try (Stream<Path> files = Files.list(directory)) {
            files.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().startsWith(PART_PREFIX)
                            && path.getFileName().toString().endsWith(PART_SUFFIX))
                    .filter(path -> currentPart == null || !path.equals(currentPart))
                    .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                    .forEach(pending::add);
        }
        long total = 0L;
        for (Path part : pending) {
            total += importFile(part, countDataRows(part));
        }
        return total;
    }

    /**
     * 关闭当前分段文件（只落盘、不导入）。可重复调用。
     *
     * <p>关闭后把当前分段交回「遗留」集合（{@code currentPart} 置空），
     * 这样同一实例再调 {@link #importPending()} 也能补导它；否则关掉再补导会漏掉这一段。</p>
     *
     * @throws IOException 关闭失败
     */
    @Override
    public void close() throws IOException {
        closeWriter();
        currentPart = null;
        currentRows = 0L;
    }

    /**
     * 分段目录。
     *
     * @return 目录
     */
    public Path directory() {
        return directory;
    }

    /**
     * 累计导入行数。
     *
     * @return 行数
     */
    public long importedRows() {
        return importedRows;
    }

    /**
     * 已成功导入的分段数。
     *
     * @return 段数
     */
    public int partsImported() {
        return partsImported;
    }

    /**
     * 打开一个新的分段文件并写表头。
     *
     * @throws IOException 创建失败
     */
    private void openPart() throws IOException {
        currentPart = directory.resolve(String.format("%s%06d%s", PART_PREFIX, nextPartSeq++, PART_SUFFIX));
        writer = Files.newBufferedWriter(currentPart, charset);
        StringBuilder header = new StringBuilder(64);
        for (int i = 0; i < columns.size(); i++) {
            if (i > 0) {
                header.append(',');
            }
            header.append(loader.csvCell(columns.get(i)));
        }
        header.append('\n');
        writer.write(header.toString());
        currentRows = 0L;
    }

    /**
     * 落盘并导入当前分段，成功后删除文件。
     *
     * @return 实际导入行数
     * @throws Exception 导入失败（文件保留）
     */
    private long importCurrentPart() throws Exception {
        Path part = currentPart;
        long rows = currentRows;
        closeWriter();
        return importFile(part, rows);
    }

    /**
     * 导入一个分段文件并在成功后删除。
     *
     * @param part 分段文件
     * @param rows 该段的数据行数（驱动不回报行数时的兜底）
     * @return 实际导入行数
     * @throws Exception 导入失败（文件保留）
     */
    private long importFile(Path part, long rows) throws Exception {
        if (part == null) {
            return 0L;
        }
        long loaded = loader.load(target, targetTable, columns, part, charset.name());
        long effective = loaded > 0L ? loaded : rows;
        Files.deleteIfExists(part);
        importedRows += effective;
        partsImported++;
        if (currentPart != null && currentPart.equals(part)) {
            currentPart = null;
            currentRows = 0L;
        }
        return effective;
    }

    /**
     * 关闭写句柄（幂等）。
     *
     * @throws IOException 关闭失败
     */
    private void closeWriter() throws IOException {
        if (writer != null) {
            writer.flush();
            writer.close();
            writer = null;
        }
    }

    /**
     * 统计分段文件的数据行数（不含表头），用于驱动不回报行数时兜底。
     *
     * @param part 分段文件
     * @return 数据行数
     * @throws IOException 读取失败
     */
    private long countDataRows(Path part) throws IOException {
        try (Stream<String> lines = Files.lines(part, charset)) {
            return Math.max(0L, lines.count() - 1L);
        }
    }
}
