package com.chua.resilience4j.support.circuitbreaker;

import com.chua.common.support.concurrent.circuitbreaker.CircuitBreakerProvider;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link CircuitBreakerProvider} 门户测试：resilience4j 状态机的真实开合。
 *
 * <p>门户入口 = SPI 注册目录核对 + 实现类带参构造
 * {@code (name, failureThreshold, successThreshold, waitDuration)}
 * （{@code @ConditionalOnClass} 门控，类路径有 resilience4j-circuitbreaker 时才注册）。
 * 断言落在业务结论上：注册表含 default、初始为关闭且许可可得、成功记录不打开、
 * 填满滑动窗口（实测 110 次失败）后打开且许可被拒、reset 后恢复关闭。</p>
 *
 * <p>阈值口径：{@code failureThreshold=50} 映射为失败率 50%、滑动窗口 = 阈值×2=100，
 * 未填满 100 次调用前不会打开（探针 60 次未开、110 次已开）。</p>
 */
class CircuitBreakerProviderTest {

    @Test
    void resilience4jProviderIsRegistered() {
        Set<String> names = ServiceProvider.of(CircuitBreakerProvider.class).getExtensions();
        assertTrue(names.contains("DEFAULT"), "注册表必须含 DEFAULT，实际 " + names);
    }

    @Test
    void opensAfterFullWindowOfFailuresAndResets() {
        CircuitBreakerProvider provider =
                new Resilience4jCircuitBreakerProvider("probe-test", 50, 1, 300);
        assertEquals("probe-test", provider.getName());
        assertFalse(provider.isOpen(), "初始必须为关闭状态");
        assertTrue(provider.tryAcquire(), "关闭状态下许可必须可得");
        provider.recordSuccess();
        assertFalse(provider.isOpen(), "单次成功不得打开熔断");

        for (int i = 0; i < 110; i++) {
            if (provider.tryAcquire()) {
                provider.recordFailure();
            }
        }
        assertTrue(provider.isOpen(), "填满窗口的连续失败后必须打开熔断");
        assertFalse(provider.tryAcquire(), "打开状态下许可必须被拒");

        provider.reset();
        assertFalse(provider.isOpen(), "reset 后必须恢复关闭");
        assertTrue(provider.tryAcquire(), "reset 后许可必须可得");
        provider.recordSuccess();
    }
}
