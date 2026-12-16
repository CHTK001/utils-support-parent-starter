package com.chua.datasource.support.csv;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.Properties;

/**
 * 数据库 CSV 快速导入 SPI（「LOAD 直灌」路径，与逐行 insert 的批量写入分离）。
 *
 * <p>每种关系型数据库一个实现类，实现类与接口同包（靠同包扫描发现），并用
 * {@code META-INF/extensions} 登记方言别名；取用方式：
 * {@code ServiceProvider.of(JdbcCsvLoader.class).getExtension(dbType)}，
 * 或按 JDBC URL 直接解析：{@link JdbcCsvLoaders#find(JdbcCsvTarget)}。
 * 未注册的数据库返回「不支持」，由调用方回退到逐行写入路径。</p>
 *
 * <p>约定：传入的 CSV 文件必须是<b>规范 CSV</b>（首行表头、UTF-8 无 BOM、逗号分隔、
 * 双引号转义、无多余表头行），由 {@link JdbcCsvSpooler} 或调用方统一书写。</p>
 *
 * @author CH
 * @since 4.0.0.44
 */
public interface JdbcCsvLoader {

    /**
     * SPI 名称（方言）：mysql / mariadb / postgresql / h2 / duckdb / ...
     *
     * @return 方言名
     */
    String name();

    /**
     * 是否支持该 JDBC URL 方言。
     *
     * @param jdbcUrl 目标库 JDBC URL
     * @return true 表示支持 LOAD 直灌
     */
    boolean supports(String jdbcUrl);

    /**
     * 把规范 CSV 灌入目标表。
     *
     * <p>列清单按 CSV 表头顺序对应：传入的 {@code columns} 与 CSV 表头顺序一致，
     * 实现方把列名拼进 LOAD/COPY 语句即可。</p>
     *
     * @param target      目标库连接信息
     * @param targetTable 目标表名（可带一段 {@code 库.表}，不带引号）
     * @param columns     目标列名清单（与 CSV 表头顺序一致）
     * @param csvFile     规范 CSV 文件（UTF-8 无 BOM，首行表头）
     * @param encoding    文件字符集（UTF-8）
     * @return 实际写入行数
     * @throws Exception 灌入失败时抛出，原因原文透出给调用方
     */
    long load(JdbcCsvTarget target, String targetTable, List<String> columns, Path csvFile, String encoding)
            throws Exception;

    /**
     * 清空目标表（OVERWRITE 通道在导入前调用）。
     *
     * <p>默认用标准 {@code TRUNCATE TABLE}；大表上比逐行 {@code DELETE} 快得多。
     * 语义是「不可回滚的整表清空」，调用方必须在全量覆盖场景才用。
     * 不支持 {@code TRUNCATE} 的方言（如 DuckDB）由实现覆写。</p>
     *
     * @param target      目标库连接信息
     * @param targetTable 目标表名（可带一段 {@code 库.表}，不带引号）
     * @throws Exception 清空失败
     */
    default void truncate(JdbcCsvTarget target, String targetTable) throws Exception {
        Properties props = new Properties();
        props.setProperty("user", target.username());
        props.setProperty("password", target.password());
        try (Connection connection = com.chua.common.support.database.JdbcUtils.getConnection(target.url(), props);
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("TRUNCATE TABLE " + targetTable.trim());
        }
    }

    /**
     * 写入 CSV 时，{@code null} 值对应的字面量。
     *
     * <p>标准 CSV（PostgreSQL {@code COPY ... FORMAT csv}、H2 {@code CSVREAD}、DuckDB
     * {@code COPY}）用「不加引号的空字段」表示 NULL，所以默认返回空串；MySQL 的
     * {@code LOAD DATA} 与 {@code \N} 约定不同，由实现覆写。</p>
     *
     * @return NULL 字面量
     */
    default String nullCell() {
        return "";
    }

    /**
     * 把一个行值编码成 CSV 单元格（含引号与转义）。
     *
     * <p>默认按 RFC 4180：含逗号/引号/换行的值用双引号包裹、内部引号翻倍；
     * <b>空字符串会被写成 {@code ""}</b>，以便与 NULL（不加引号的空字段）区分。
     * 有自定义转义规则的方言（MySQL 的 {@code ESCAPED BY '\\'}）覆写本方法。</p>
     *
     * @param value 行值，可为 null
     * @return CSV 单元格
     */
    default String csvCell(Object value) {
        if (value == null) {
            return nullCell();
        }
        String text = String.valueOf(value);
        if (text.isEmpty() || text.indexOf(',') >= 0 || text.indexOf('"') >= 0
                || text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0) {
            return "\"" + text.replace("\"", "\"\"") + "\"";
        }
        return text;
    }
}
