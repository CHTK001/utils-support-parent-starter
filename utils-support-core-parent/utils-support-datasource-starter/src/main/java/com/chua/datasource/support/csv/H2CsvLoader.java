package com.chua.datasource.support.csv;

import com.chua.common.support.database.JdbcUtils;
import com.chua.common.support.spi.annotations.Spi;
import lombok.extern.slf4j.Slf4j;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

/**
 * H2 的 CSV 快速导入实现（{@code CSVREAD} 表函数）。
 *
 * <p>H2 没有 {@code LOAD DATA}/{@code COPY} 这类直灌语句，但提供
 * {@code CSVREAD('文件', 列清单, '选项')} 表函数：先把文件读成结果集，再用
 * {@code INSERT ... SELECT} 一次性入库。嵌入式与 TCP 服务端都可用，文件路径按
 * <b>数据库进程所在机器</b>解析。</p>
 *
 * <p><b>只传 {@code NULL} 列清单、由首行表头给列名</b>：传了列清单 H2 就不再跳过表头，
 * 表头会被当成一条数据行插入；不传时 H2 自动把首行当表头读。</p>
 *
 * <p>NULL 与空串按 H2 的 CSV 约定：不加引号的空字段是 NULL，{@code ""} 是空字符串
 * （与 PostgreSQL / DuckDB 一致，本项目写入侧也是这样产出）。</p>
 *
 * @author CH
 * @since 4.0.0.44
 */
@Slf4j
@Spi("h2")
public class H2CsvLoader implements JdbcCsvLoader {

    @Override
    public String name() {
        return "h2";
    }

    @Override
    public boolean supports(String jdbcUrl) {
        return jdbcUrl != null && jdbcUrl.toLowerCase(Locale.ROOT).startsWith("jdbc:h2:");
    }

    @Override
    public long load(JdbcCsvTarget target, String targetTable, List<String> columns, Path csvFile, String encoding)
            throws Exception {
        Properties props = new Properties();
        props.setProperty("user", target.username());
        props.setProperty("password", target.password());
        String table = targetTable.trim();
        String columnList = String.join(", ", columns);
        String charset = encoding == null || encoding.isBlank()
                ? StandardCharsets.UTF_8.name() : Charset.forName(encoding.trim()).name();
        String sql = "INSERT INTO " + table + " (" + columnList + ") "
                + "SELECT * FROM CSVREAD('" + escapeLiteral(csvFile.toString()) + "', NULL, 'charset="
                + charset + "')";
        log.info("[jdbc-csv] H2 CSVREAD 直灌表 {}，文件 {}，列 {} 个", table, csvFile, columns.size());
        try (Connection connection = JdbcUtils.getConnection(target.url(), props);
             Statement statement = connection.createStatement()) {
            return statement.executeUpdate(sql);
        }
    }

    /**
     * SQL 字符串字面量转义（H2 用单引号翻倍）。
     *
     * @param value 原值
     * @return 转义后的字面量内容（不含外层引号）
     */
    private static String escapeLiteral(String value) {
        return value.replace("'", "''");
    }
}
