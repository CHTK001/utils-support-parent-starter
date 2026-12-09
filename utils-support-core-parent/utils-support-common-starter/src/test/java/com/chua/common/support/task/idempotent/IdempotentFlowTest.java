package com.chua.common.support.task.idempotent;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link IdempotentFlow} 门户测试：按名称单例、抢占/重放、失败释放后重试、lock 模式。
 *
 * <p>不针对内部 Provider 建单独测试；内存状态是门户公开可替换的依赖，不 mock 产品逻辑本身。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class IdempotentFlowTest {

    @Test
    void sameNameReturnsSingleton() {
        String name = "flow-singleton-" + System.nanoTime();
        IdempotentFlow first = IdempotentFlow.of(name);
        IdempotentFlow second = IdempotentFlow.of(name);
        assertSame(first, second);
        assertEquals(name, first.name());
    }

    @Test
    void duplicateKeyIsRejectedAndMarkedProcessed() {
        String name = "flow-memory-" + System.nanoTime();
        IdempotentFlow flow = IdempotentFlow.of(name)
                .ttl(Duration.ofMinutes(1))
                .provider(DefaultIdempotentProvider.of(name));
        AtomicInteger calls = new AtomicInteger();

        String first = flow.execute("order-1", () -> {
            calls.incrementAndGet();
            return "OK";
        });
        String second = flow.execute("order-1", () -> {
            calls.incrementAndGet();
            return "DUPLICATE";
        });

        assertEquals("OK", first);
        assertNull(second);
        assertEquals(1, calls.get());
        assertTrue(flow.isProcessed("order-1"));
    }

    @Test
    void failureReleasesClaimForRetry() {
        String name = "flow-retry-" + System.nanoTime();
        IdempotentFlow flow = IdempotentFlow.of(name)
                .ttl(Duration.ofMinutes(1))
                .provider(DefaultIdempotentProvider.of(name));
        AtomicInteger attempts = new AtomicInteger();

        java.lang.RuntimeException failed = assertThrows(java.lang.RuntimeException.class, () ->
                flow.execute("task-1", () -> {
                    attempts.incrementAndGet();
                    throw new IllegalStateException("boom");
                }));
        assertEquals("boom", failed.getCause() == null ? failed.getMessage() : failed.getCause().getMessage());

        String retried = flow.execute("task-1", () -> "RECOVERED-" + attempts.incrementAndGet());
        assertEquals("RECOVERED-2", retried);
        assertEquals(2, attempts.get());
        assertTrue(flow.isProcessed("task-1"));
    }

    @Test
    void lockModeUsesRealLockAndStillPreventsReplay() {
        String name = "flow-lock-" + System.nanoTime();
        IdempotentFlow flow = IdempotentFlow.of(name)
                .ttl(Duration.ofMinutes(1))
                .provider(DefaultIdempotentProvider.of(name).lock("object", 500));
        AtomicInteger calls = new AtomicInteger();

        assertEquals("PAID", flow.execute("pay-1", () -> {
            calls.incrementAndGet();
            return "PAID";
        }));
        assertNull(flow.execute("pay-1", () -> {
            calls.incrementAndGet();
            return "AGAIN";
        }));
        assertEquals(1, calls.get());
        assertTrue(flow.isProcessed("pay-1"));
    }
}
