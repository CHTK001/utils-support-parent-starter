package com.chua.elasticsearch.support.meta;

import com.chua.common.support.lang.datasource.meta.SearchEngine;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SearchEngine} 门户测试：Elasticsearch 实现的注册与无客户端失败契约。
 *
 * <p>真实索引管理需要 ES 集群，本用例只验证门户层：SPI 发现、未接入集群时
 * 操作必须以异常显式失败（而不是静默返回空列表骗过调用方）。</p>
 */
class EsSearchEngineTest {

    private static SearchEngine search() {
        return ServiceProvider.of(SearchEngine.class).getNewExtension("elasticsearch", new Object[]{null});
    }

    @Test
    void spiDiscoveryExposesElasticsearchSearchEngine() {
        assertTrue(ServiceProvider.of(SearchEngine.class).getExtensions().contains("ELASTICSEARCH"),
                "SPI 必须暴露 ELASTICSEARCH 扩展名");
        SearchEngine search = search();
        assertNotNull(search, "门户必须能构造 Elasticsearch 实现");
        assertEquals(EsSearchEngineImpl.class, search.getClass());
        assertEquals("elasticsearch", search.type());
    }

    @Test
    void listingWithoutConfiguredClientFailsLoudly() {
        SearchEngine search = search();
        assertNotNull(search);
        RuntimeException failure = assertThrows(RuntimeException.class, search::listIndexes,
                "未接入集群时列举索引必须显式失败");
        assertNotNull(failure.getMessage(), "失败必须带原因，不能静默返回空结果");
    }
}
