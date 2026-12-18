package com.chua.datasource.support.csv;

import com.chua.common.support.database.JdbcUtils;
import com.chua.common.support.spi.annotations.Spi;
import lombok.extern.slf4j.Slf4j;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

/**
 * MySQL CSV 快速导入实现（{@code LOAD DATA LOCAL INFILE}）。
 *
 * <p>把规范 CSV 通过 MySQL 的原生 LOAD 语句直灌目标表：文件在应用侧，
 * 用 {@code LOCAL} 关键字让驱动把文件内容经连接流送进服务端，绕开
 * {@code secure_file_priv} 对「服务端读文件路径」的限制，同时避免逐行 insert
 * 的开销——百万行场景下 LOAD 比逐行快一个数量级。</p>
 *
 * <p>目标 JDBC URL 若未带 {@code allowLoadLocalInfile=true}，这里在连接前
 * 把它补上（MySQL 8 驱动默认禁 LOCAL 读取）；口令等其余参数原样保留。</p>
 *
 * @author CH
 * @since 4.0.0.44
 */
@Slf4j
@Spi("mysql")
public class MysqlCsvLoader implements JdbcCsvLoader {

    /**
     * LOAD 语句里的转义规则：FIELDS TERMINATED BY ',' ENCLOSED BY '"' ESCAPED BY '\\'
     * 与规范 CSV 产出的形态完全一致（首行表头用 IGNORE 1 LINES 跳过）。
     */
    private static final String FIELDS_CLAUSE =
            "FIELDS TERMINATED BY ',' ENCLOSED BY '\"' ESCAPED BY '\\\\' LINES TERMINATED BY '\\n'";

    @Override
    public String name() {
        return "mysql";
    }

    @Override
    public boolean supports(String jdbcUrl) {
        return jdbcUrl != null && jdbcUrl.toLowerCase(Locale.ROOT).startsWith("jdbc:mysql:");
    }

    @Override
    public long load(JdbcCsvTarget target, String targetTable, List<String> columns, Path csvFile, String encoding)
            throws Exception {
        String url = ensureLocalInfile(target.url());
        Properties props = new Properties();
        props.setProperty("user", target.username());
        props.setProperty("password", target.password());
        // 统一按 UTF-8 读取（规范 CSV 是 UTF-8 无 BOM）
        props.setProperty("characterEncoding", "UTF-8");
        props.setProperty("allowLoadLocalInfile", "true");
        String table = quoteTable(targetTable);
        String columnList = String.join(", ", columns.stream().map(MysqlCsvLoader::quote).toList());
        String sql = "LOAD DATA LOCAL INFILE '" + quoteFileName(csvFile) + "' "
                + "INTO TABLE " + table + " " + FIELDS_CLAUSE + " IGNORE 1 LINES (" + columnList + ")";
        log.info("[jdbc-csv] MySQL LOAD 直灌 {} 表 {}，文件 {}，列 {} 个", table, targetTable, csvFile, columns.size());
        try (Connection connection = JdbcUtils.getConnection(url, props);
             Statement statement = connection.createStatement()) {
            statement.execute(sql);
            return statement.getUpdateCount();
        }
    }

    /**
     * NULL 在 {@code LOAD DATA} 里是字面 {@code \N}（不带引号），不是空字段。
     *
     * @return {@code \N}
     */
    @Override
    public String nullCell() {
        return "\\N";
    }

    /**
     * MySQL 的 {@code ESCAPED BY '\\'} 需要把反斜杠、换行、回车、制表与 NUL 先转义，
     * 再对含逗号/引号/空串的字段加双引号（内部引号翻倍）。
     *
     * <p>不做反斜杠转义会把含 {@code \} 的值写坏（{@code \n} 会被当成换行）。</p>
     *
     * @param value 行值，可为 null
     * @return CSV 单元格
     */
    @Override
    public String csvCell(Object value) {
        if (value == null) {
            return nullCell();
        }
        String text = String.valueOf(value);
        StringBuilder escaped = new StringBuilder(text.length() + 8);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '\\' -> escaped.append("\\\\");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\t' -> escaped.append("\\t");
                case '\0' -> escaped.append("\\0");
                default -> escaped.append(c);
            }
        }
        String cell = escaped.toString();
        if (text.isEmpty() || cell.indexOf(',') >= 0 || cell.indexOf('"') >= 0) {
            return "\"" + cell.replace("\"", "\"\"") + "\"";
        }
        return cell;
    }

    /**
     * 把本地 CSV 路径转成 {@code LOAD DATA} 语句里的字面量。
     *
     * <p>MySQL 会按字符串转义规则解析文件名：Windows 路径里的反斜杠会被当成转义前缀
     * （{@code D:\monitor\tmp\...} 里的 {@code \t} 变成制表符），驱动打开文件时直接报
     * 「文件名、目录名或卷标语法不正确」。因此必须先转义反斜杠，再转义单引号。</p>
     *
     * @param csvFile CSV 文件路径
     * @return SQL 字面量内容（不含两侧引号）
     */
    static String quoteFileName(Path csvFile) {
        return csvFile.toString().replace("\\", "\\\\").replace("'", "\\'");
    }

    /**
     * 表名加反引号，支持一段 {@code 库.表}。
     *
     * @param tableName 表名（可带库前缀，不带引号）
     * @return 反引号包裹的限定名
     */
    static String quoteTable(String tableName) {
        String[] parts = tableName.trim().split("\\.", 2);
        if (parts.length == 1) {
            return quote(parts[0]);
        }
        return quote(parts[0]) + "." + quote(parts[1]);
    }

    /**
     * 在 JDBC URL 上补 allowLoadLocalInfile=true（若未显式设置）。
     *
     * @param url 原始 JDBC URL
     * @return 确保 LOCAL INFILE 可用的 URL
     */
    private static String ensureLocalInfile(String url) {
        if (url == null || url.contains("allowLoadLocalInfile")) {
            return url;
        }
        return url + (url.contains("?") ? "&" : "?") + "allowLoadLocalInfile=true";
    }

    /**
     * 表名/列名加反引号（MySQL 方言）。
     *
     * @param name 名称
     * @return 反引号包裹
     */
    private static String quote(String name) {
        return "`" + name.replace("`", "``") + "`";
    }
}
