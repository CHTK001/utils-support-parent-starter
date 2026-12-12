package com.chua.common.support.concurrent.rate;

import com.chua.common.support.concurrent.rate.provider.GuavaRateLimiterProvider;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link RateLimiterProvider} 门户测试：guava 实现的真实限流语义。
 *
 * <p>门户入口 = {@code new GuavaRateLimiterProvider(name, permitsPerSecond)}
 * （SPI {@code rate} 需带参实例化，与 {@link RateLimitProvider} 是两个不同契约：
 * 本契约按无 key 的单桶限流，{@code RateLimitProvider} 按 key 限流）。
 * 断言落在业务结论上：注册表含 rate、名称与许可速率回读、首个许可即时可得、
 * 第二个即时获取被拒、带超时等待后可得。</p>
 *
 * <p>注：redis/sentinel 两实现在本模块类路径未装配（各自在 redis/sentinel starter），
 * 真实限流需对应中间件，只做注册与可用性口径登记，不伪造通过。</p>
 */
class RateLimiterProviderTest {

    @Test
    void guavaProviderIsRegistered() {
        Set<String> names = ServiceProvider.of(RateLimiterProvider.class).getExtensions();
        assertTrue(names.contains("RATE"), "注册表必须含 RATE（guava 实现），实际 " + names);
        assertNull(ServiceProvider.of(RateLimiterProvider.class).getExtension("default"),
                "须构造参数的实现无参取必须为空（带参口径）");
    }

    @Test
    void nameAndRateAreReadable() {
        RateLimiterProvider provider = new GuavaRateLimiterProvider("api", 10);
        assertEquals("api", provider.getName());
        assertEquals(10, provider.availablePermits(),
                "availablePermits 对 Guava 实现回读配置速率（契约默认 -1）");
    }

    @Test
    void firstPermitImmediateSecondBlockedUntilRefill() {
        RateLimiterProvider provider = new GuavaRateLimiterProvider("slow", 1);
        assertTrue(provider.tryAcquire(), "首个许可必须即时可得");
        assertFalse(provider.tryAcquire(), "1/s 速率下第二个许可须等 1s，不得即时通过");
        assertTrue(provider.tryAcquire(1500, TimeUnit.MILLISECONDS),
                "带 1.5s 超时等待必须获取到许可");
        assertFalse(provider.tryAcquire(), "刚消耗完后即时获取必须被拒");
    }
}
