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
 * DuckDB 的 CSV 快速导入实现（{@code COPY ... FROM 'file' (FORMAT CSV)}）。
 *
 * <p>DuckDB 原生支持从本地文件 {@code COPY} 整表装载，比逐行 {@code INSERT} 快一个数量级；
 * 文件路径按 <b>DuckDB 进程所在机器</b>解析（嵌入式即本进程）。</p>
 *
 * <p>NULL 与空串按标准 CSV 约定：不加引号的空字段是 NULL，{@code ""} 是空字符串，
 * 与本项目写入侧一致。表名可带一段 {@code 库.表}（DuckDB 的 schema.table）。</p>
 *
 * @author CH
 * @since 4.0.0.44
 */
@Slf4j
@Spi("duckdb")
public class DuckdbCsvLoader implements JdbcCsvLoader {

    @Override
    public String name() {
        return "duckdb";
    }

    @Override
    public boolean supports(String jdbcUrl) {
        return jdbcUrl != null && jdbcUrl.toLowerCase(Locale.ROOT).startsWith("jdbc:duckdb:");
    }

    @Override
    public long load(JdbcCsvTarget target, String targetTable, List<String> columns, Path csvFile, String encoding)
            throws Exception {
        Properties props = new Properties();
        props.setProperty("user", target.username());
        props.setProperty("password", target.password());
        String table = targetTable.trim();
        String columnList = String.join(", ", columns);
        String sql = "COPY " + table + " (" + columnList + ") FROM '" + escapeLiteral(csvFile) + "' "
                + "(FORMAT CSV, HEADER true)";
        log.info("[jdbc-csv] DuckDB COPY 直灌表 {}，文件 {}，列 {} 个", table, csvFile, columns.size());
        try (Connection connection = JdbcUtils.getConnection(target.url(), props);
             Statement statement = connection.createStatement()) {
            return statement.executeUpdate(sql);
        }
    }

    /**
     * DuckDB 不支持 {@code TRUNCATE TABLE}，用 {@code DELETE FROM} 清空。
     *
     * @param target      目标库连接信息
     * @param targetTable 目标表名
     * @throws Exception 清空失败
     */
    @Override
    public void truncate(JdbcCsvTarget target, String targetTable) throws Exception {
        Properties props = new Properties();
        props.setProperty("user", target.username());
        props.setProperty("password", target.password());
        try (Connection connection = JdbcUtils.getConnection(target.url(), props);
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("DELETE FROM " + targetTable.trim());
        }
    }

    /**
     * DuckDB 的文件路径用正斜杠；单引号按 SQL 字面量翻倍。
     *
     * @param file CSV 文件
     * @return 转义后的路径（不含外层引号）
     */
    private static String escapeLiteral(Path file) {
        return file.toAbsolutePath().toString().replace('\\', '/').replace("'", "''");
    }
}
