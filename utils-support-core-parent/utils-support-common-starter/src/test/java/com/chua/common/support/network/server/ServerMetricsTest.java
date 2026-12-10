package com.chua.common.support.network.server;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@link ServerMetrics} 延迟分桶边界测试。
 */
class ServerMetricsTest {

    /**
     * 超过 1 ms 的请求不能因纳秒转毫秒截断而落入 1 ms 桶。
     */
    @Test
    void latencyJustAboveOneMillisecondUsesNextBucket() {
        ServerMetrics metrics = new ServerMetrics();

        metrics.recordLatency(1_000_000L);
        metrics.recordLatency(1_000_001L);

        Map<String, Long> histogram = metrics.getLatencyHistogram();
        assertEquals(1L, histogram.get("le_1ms"));
        assertEquals(2L, histogram.get("le_5ms"));
        assertEquals(2L, histogram.get("le_inf"));
    }
}
