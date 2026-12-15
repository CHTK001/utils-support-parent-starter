package com.chua.common.support.task.idempotent;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link MemoryIdempotentProvider} CAS 门户测试：经 {@link IdempotentFlow} 门面
 * 按 SPI 名 {@code memory} 取用，断言并发只一执行与 TTL 过期重抢。
 *
 * <p>每个用例用独立场景名（{@code nanoTime} 后缀），避免同名 Flow 单例串扰。</p>
 */
class MemoryIdempotentCasTest {

    private static IdempotentFlow flow() {
        return IdempotentFlow.of("memory-cas-" + System.nanoTime())
                .ttl(Duration.ofMinutes(1))
                .provider("memory");
    }

    @Test
    void concurrentSameKeyOnlyOneExecutes() throws Exception {
        IdempotentFlow flow = flow();
        AtomicInteger executions = new AtomicInteger();
        int threads = 8;
        ExecutorService pool = new ThreadPoolExecutor(threads, threads, 0L,
                TimeUnit.MILLISECONDS, new java.util.concurrent.LinkedBlockingQueue<>());
        CountDownLatch ready = new CountDownLatch(threads);
        List<Future<String>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                ready.await(10, TimeUnit.SECONDS);
                return flow.execute("same-key", () -> {
                    executions.incrementAndGet();
                    return "RAN";
                });
            }));
        }
        int ran = 0;
        for (Future<String> f : futures) {
            if ("RAN".equals(f.get(30, TimeUnit.SECONDS))) {
                ran++;
            }
        }
        pool.shutdown();
        assertEquals(1, ran, "并发同键必须恰一者执行，实际 " + ran);
        assertEquals(1, executions.get());
        assertTrue(flow.isProcessed("same-key"));
        assertNull(flow.execute("same-key", () -> "AGAIN"), "完成后同键仍被拦截");
    }

    @Test
    void expiredKeyCanBeReacquired() throws Exception {
        IdempotentFlow flow = IdempotentFlow.of("memory-cas-expire-" + System.nanoTime())
                .ttl(Duration.ofMillis(80))
                .provider("memory");

        assertEquals("OK", flow.execute("k", () -> "OK"));
        assertNull(flow.execute("k", () -> "AGAIN"), "TTL 内同键必须拦截");

        Thread.sleep(160);
        assertFalse(flow.isProcessed("k"), "过期后 DONE 不再成立");
        assertEquals("AGAIN", flow.execute("k", () -> "AGAIN"),
                "过期后同键必须可重新抢占执行");
    }

    @Test
    void typeIsMemory() {
        assertEquals("memory", new MemoryIdempotentProvider().getType());
    }
}
