package com.chua.common.support.network.server.filter.rate;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link RateLimitProvider} 门户测试：guava 令牌桶真实限流语义。
 *
 * <p>门户入口 = {@code ServiceProvider.of(RateLimitProvider.class).getExtension("guava")}；
 * 断言落在「注册表、全局限流器首个许可可得而后续被拒、等待后恢复、
 * per-key 隔离、estimateNextAvailableMillis 不早于 1/qps、capacity 回读」上。
 * Guava 平滑限流器首个许可即时可用、第二个需等 1/qps 周期，探针实证口径一致。</p>
 */
class RateLimitProviderTest {

    @Test
    void guavaProviderIsRegistered() {
        Set<String> names = ServiceProvider.of(RateLimitProvider.class).getExtensions();
        assertEquals(Set.of("GUAVA"), names, "注册表必须只有 GUAVA，实际 " + names);
        RateLimitProvider provider = ServiceProvider.of(RateLimitProvider.class).getExtension("guava");
        assertNotNull(provider);
        assertEquals("guava", provider.getName());
        assertNull(ServiceProvider.of(RateLimitProvider.class).getExtension("redis"),
                "文档列出的 redis/sliding-window 未实现，未知类型必须返回 null");
    }

    @Test
    void globalLimiterGrantsFirstThenBlocksUntilRefill() throws Exception {
        RateLimitProvider.RateLimiter limiter =
                ServiceProvider.of(RateLimitProvider.class).getExtension("guava").create(2.0);
        assertEquals(2.0, limiter.getCapacity(), 0.0);
        assertTrue(limiter.tryAcquire("api:/users"), "首个许可必须即时可得");
        assertFalse(limiter.tryAcquire("api:/users"), "第二个许可须等 1/qps=500ms，不得即时通过");
        assertTrue(limiter.estimateNextAvailableMillis("api:/users") >= 500,
                "预估等待不得早于 1/qps（500ms），实际 " + limiter.estimateNextAvailableMillis("api:/users"));
        Thread.sleep(700);
        assertTrue(limiter.tryAcquire("api:/users"), "等待超过一个周期后必须可再次获取");
    }

    @Test
    void perKeyLimiterIsolatesKeys() {
        RateLimitProvider.RateLimiter limiter =
                ServiceProvider.of(RateLimitProvider.class).getExtension("guava").createPerKey(1.0);
        assertEquals(1.0, limiter.getCapacity(), 0.0);
        assertTrue(limiter.tryAcquire("client-a"), "a 的首个许可必须可得");
        assertTrue(limiter.tryAcquire("client-b"), "b 不得被 a 的消耗阻塞（按 key 隔离）");
        assertFalse(limiter.tryAcquire("client-a"), "a 的第二个许可须等 1s");
        assertFalse(limiter.tryAcquire("client-b"), "b 的第二个许可须等 1s");
        assertEquals(1.0, limiter.getCapacity(), 0.0);
        assertTrue(limiter.estimateNextAvailableMillis("client-a") >= 1000,
                "per-key 预估等待不得早于 1/qps（1000ms）");
    }
}
