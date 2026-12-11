package com.chua.elasticsearch.support.sink;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import com.chua.datalake.support.model.DataEnvelope;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link ElasticsearchSink} 门户测试。
 *
 * <p>本机没有 Elasticsearch 集群：客户端用 Mockito 替身（只替换外部数据库），
 * 断言「写一次调用一次 index」与失败返回 false 的契约；<b>真实 ES 集群写入属未实测</b>。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class ElasticsearchSinkTest {

    /**
     * 未配置地址与空数据：返回 false，不谎报成功。
     */
    @Test
    void missingAddressAndEmptyDataReturnFalse() {
        ElasticsearchSink sink = new ElasticsearchSink();
        assertFalse(sink.write(null, Map.of()), "空信封必须返回 false");
        assertFalse(sink.write(new DataEnvelope(Map.of()), Map.of()), "空业务数据必须返回 false");
        assertFalse(sink.write(new DataEnvelope(Map.of("a", 1)), Map.of()), "未配置地址必须返回 false");

        assertEquals("elasticsearch", sink.type());
        assertNull(sink.getDataSource(), "访问型 Sink 不暴露数据源");
    }

    /**
     * 正常写入：必须调用一次 index。
     */
    @Test
    @SuppressWarnings("unchecked")
    void writeCallsIndexOnce() throws java.io.IOException {
        ElasticsearchClient client = mock(ElasticsearchClient.class);
        when(client.index(any(Function.class))).thenReturn(null);

        ElasticsearchSink sink = new ElasticsearchSink(client);
        DataEnvelope envelope = new DataEnvelope(Map.of("host", "node-1", "cpu", 12.5));
        envelope.setPipelineId("metric");
        envelope.setTimestamp(1_767_000_000_000L);

        assertTrue(sink.write(envelope, Map.of()), "注入客户端后写入必须成功");
        verify(client).index(any(Function.class));
    }

    /**
     * 客户端抛异常：返回 false（契约要求不抛给管线）。
     */
    @Test
    @SuppressWarnings("unchecked")
    void clientFailureReturnsFalse() throws java.io.IOException {
        ElasticsearchClient client = mock(ElasticsearchClient.class);
        when(client.index(any(Function.class))).thenThrow(new RuntimeException("cluster down"));

        ElasticsearchSink sink = new ElasticsearchSink(client);
        DataEnvelope envelope = new DataEnvelope(Map.of("a", 1));
        envelope.setPipelineId("metric");
        assertFalse(sink.write(envelope, Map.of()), "index 抛异常必须返回 false");
    }

    /**
     * SPI 索引可达性。
     */
    @Test
    void spiIndexRegistersElasticsearchSink() throws Exception {
        try (var in = ElasticsearchSink.class.getClassLoader()
                .getResourceAsStream("META-INF/extensions/com.chua.datalake.support.spi.sink.DataSink")) {
            assertTrue(in != null, "SPI 索引缺失：elasticsearch sink 将静默不可发现");
            String content = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(content.contains("elasticsearch=com.chua.elasticsearch.support.sink.ElasticsearchSink"),
                    "SPI 索引必须登记 elasticsearch 别名");
        }
    }
}