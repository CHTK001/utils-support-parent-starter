package com.chua.mysql.support.meta;

import com.chua.common.support.lang.datasource.meta.SearchEngine;
import com.chua.common.support.spi.ServiceProvider;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SearchEngine} 门户测试：MySQL 实现的注册与构造契约。
 *
 * <p>MySQL 全文检索需要一个真实数据源（构造器只接收 {@code DataSource}）。
 * 本类只断言门户层可验证的部分：SPI 发现、数据源就位后的类型回传、
 * 以及无数据源时门户不产出半成品实现；真实检索需要 MySQL 服务，未在本用例内验证。</p>
 */
class MysqlSearchEngineTest {

    private static ServiceProvider<SearchEngine> provider() {
        return ServiceProvider.of(SearchEngine.class);
    }

    @Test
    void spiDiscoveryExposesMysqlSearchEngine() {
        assertTrue(provider().getExtensions().contains("MYSQL"),
                "SPI 必须暴露 MYSQL 扩展名，实际 " + provider().getExtensions());
    }

    @Test
    void configuredDataSourceYieldsMysqlEngine() {
        HikariDataSource dataSource = new HikariDataSource();
        dataSource.setJdbcUrl("jdbc:h2:mem:mysql_search_engine_probe;DB_CLOSE_DELAY=-1");
        dataSource.setUsername("sa");
        dataSource.setPassword("");
        try {
            SearchEngine search = provider().getNewExtension("mysql", dataSource);
            assertNotNull(search, "数据源就位时必须能构造 MySQL 搜索引擎");
            assertEquals(MysqlSearchEngineImpl.class, search.getClass());
            assertEquals("mysql", search.type());
        } finally {
            dataSource.close();
        }
    }

    @Test
    void missingDataSourceDoesNotYieldEngine() {
        // 构造器明确拒绝 null 数据源，门户不得返回一个后续必然 NPE 的半成品
        SearchEngine search = provider().getNewExtension("mysql", new Object[]{null});
        assertNull(search, "无数据源时门户不得构造 MySQL 搜索引擎");
    }
}
