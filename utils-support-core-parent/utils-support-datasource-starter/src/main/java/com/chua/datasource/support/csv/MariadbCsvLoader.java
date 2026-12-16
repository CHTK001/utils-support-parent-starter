package com.chua.datasource.support.csv;

import com.chua.common.support.spi.annotations.Spi;

import java.util.Locale;

/**
 * MariaDB 的 CSV 快速导入实现。
 *
 * <p>MariaDB 与 MySQL 共用 {@code LOAD DATA [LOCAL] INFILE} 语法，也共用 MySQL 协议驱动
 * （{@code jdbc:mariadb:} 由 MariaDB 驱动提供），因此直接继承 {@link MysqlCsvLoader}
 * 的语句与转义规则，只把方言名与 URL 前缀换掉。</p>
 *
 * @author CH
 * @since 4.0.0.44
 */
@Spi("mariadb")
public class MariadbCsvLoader extends MysqlCsvLoader {

    @Override
    public String name() {
        return "mariadb";
    }

    @Override
    public boolean supports(String jdbcUrl) {
        return jdbcUrl != null && jdbcUrl.toLowerCase(Locale.ROOT).startsWith("jdbc:mariadb:");
    }
}
