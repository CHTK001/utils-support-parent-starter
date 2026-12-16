package com.chua.datasource.support.csv;

import com.chua.common.support.spi.ServiceProvider;

/**
 * 按 JDBC URL 解析 CSV 直灌实现的门户。
 *
 * <p>方言判定不写在上层业务里：这里遍历 SPI 目录，用每个实现的
 * {@link JdbcCsvLoader#supports(String)} 自行声明能力。新增数据库只需要加一个实现类，
 * 调用方（同步/导入）不改代码。URL 为空或没有实现时返回 {@code null}，
 * 由调用方如实报「该目标库暂不支持文件导入」。</p>
 *
 * @author CH
 * @since 4.0.0.44
 */
public final class JdbcCsvLoaders {

    private JdbcCsvLoaders() {
    }

    /**
     * 按 JDBC URL 找实现。
     *
     * @param jdbcUrl 目标库 JDBC URL
     * @return 命中的实现；没有实现返回 null
     */
    public static JdbcCsvLoader find(String jdbcUrl) {
        if (jdbcUrl == null || jdbcUrl.isBlank()) {
            return null;
        }
        ServiceProvider<JdbcCsvLoader> provider = ServiceProvider.of(JdbcCsvLoader.class);
        for (String name : provider.getExtensions()) {
            JdbcCsvLoader loader = provider.getExtension(name);
            if (loader != null && loader.supports(jdbcUrl)) {
                return loader;
            }
        }
        return null;
    }

    /**
     * 按目标连接信息找实现。
     *
     * @param target 目标库连接信息
     * @return 命中的实现；没有实现或连接信息为空返回 null
     */
    public static JdbcCsvLoader find(JdbcCsvTarget target) {
        return target == null ? null : find(target.url());
    }

    /**
     * 该 JDBC URL 是否有 CSV 直灌实现。
     *
     * @param jdbcUrl 目标库 JDBC URL
     * @return true 表示支持
     */
    public static boolean supports(String jdbcUrl) {
        return find(jdbcUrl) != null;
    }
}
