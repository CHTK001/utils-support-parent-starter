package com.chua.common.support.task.idempotent;

import com.chua.common.support.lang.datasource.kv.KvEngine;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link IdempotentProvider} 门户测试：按 SPI 名称选择 memory / default 提供者并验证幂等语义。
 *
 * <p>门户入口 = {@code IdempotentFlow.of(name).provider(type)}；lock 模式已由
 * {@link IdempotentFlowTest} 覆盖，本类补 memory/default 与 KV 的显式依赖边界。</p>
 */
class IdempotentProviderTest {

    private static IdempotentFlow flow(String type) {
        return IdempotentFlow.of("provider-" + type + "-" + System.nanoTime())
                .ttl(Duration.ofMinutes(1))
                .provider(type);
    }

    @Test
    void spiDirectoryExposesProviderNames() {
        ServiceProvider<IdempotentProvider> provider = ServiceProvider.of(IdempotentProvider.class);
        Set<String> keys = provider.getExtensions();
        assertTrue(keys.containsAll(Set.of("MEMORY", "DEFAULT", "LOCK", "KV")),
                "SPI 必须暴露 memory/default/lock/kv，实际 " + keys);
        assertNotNull(provider.getExtension("memory"));
        assertNotNull(provider.getExtension("default"));
        assertNotNull(provider.getExtension("lock"));
    }

    @Test
    void lockProviderNameYieldsRealLockMode() {
        IdempotentProvider provider = ServiceProvider.of(IdempotentProvider.class).getExtension("lock");
        assertNotNull(provider, "lock 提供者必须已注册");
        // 按名选 lock 必须真是锁模式；此前索引指向未配置锁的 Default 实例，getType() 会是 memory
        assertEquals("lock", provider.getType(), "lock 名称必须解析为锁模式，不得静默退化为 memory");
    }

    @Test
    void lockProviderSerializesConcurrentSameKey() throws Exception {
        IdempotentFlow flow = flow("lock");
        AtomicInteger executions = new AtomicInteger();
        int threads = 8;
        java.util.concurrent.ExecutorService pool = new java.util.concurrent.ThreadPoolExecutor(threads, threads,
                0L, java.util.concurrent.TimeUnit.MILLISECONDS,
                new java.util.concurrent.LinkedBlockingQueue<>());
        java.util.concurrent.CountDownLatch ready = new java.util.concurrent.CountDownLatch(threads);
        java.util.List<java.util.concurrent.Future<String>> futures = new java.util.ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                ready.await(10, java.util.concurrent.TimeUnit.SECONDS);
                return flow.execute("same", () -> {
                    executions.incrementAndGet();
                    return "RAN";
                });
            }));
        }
        int ran = 0;
        for (java.util.concurrent.Future<String> f : futures) {
            if ("RAN".equals(f.get(30, java.util.concurrent.TimeUnit.SECONDS))) {
                ran++;
            }
        }
        pool.shutdown();
        assertEquals(1, ran, "锁模式并发同键必须恰一者执行，实际 " + ran);
        assertEquals(1, executions.get());
    }

    @Test
    void memoryProviderPreventsReplay() {
        IdempotentFlow flow = flow("memory");
        AtomicInteger calls = new AtomicInteger();

        assertEquals("OK", flow.execute("k1", () -> {
            calls.incrementAndGet();
            return "OK";
        }));
        assertNull(flow.execute("k1", () -> {
            calls.incrementAndGet();
            return "AGAIN";
        }), "同一 key 第二次必须被幂等拦截");

        assertEquals(1, calls.get());
        assertTrue(flow.isProcessed("k1"));
    }

    @Test
    void defaultProviderPreventsReplay() {
        IdempotentFlow flow = flow("default");
        AtomicInteger calls = new AtomicInteger();

        assertEquals("OK", flow.execute("k2", () -> {
            calls.incrementAndGet();
            return "OK";
        }));
        assertNull(flow.execute("k2", () -> {
            calls.incrementAndGet();
            return "AGAIN";
        }));

        assertEquals(1, calls.get());
        assertTrue(flow.isProcessed("k2"));
    }

    @Test
    void memoryProviderReleasesClaimAfterFailure() {
        IdempotentFlow flow = flow("memory");
        AtomicInteger attempts = new AtomicInteger();

        assertThrows(RuntimeException.class, () -> flow.execute("k3", () -> {
            attempts.incrementAndGet();
            throw new IllegalStateException("boom");
        }));

        assertEquals("RECOVERED", flow.execute("k3", () -> {
            attempts.incrementAndGet();
            return "RECOVERED";
        }), "失败后必须释放抢占，允许重试");
        assertEquals(2, attempts.get());
    }

    @Test
    void kvProviderRequiresKvEngineSpi() {
        // common-starter 不携带 KvEngine 实现：kv 提供者必须显式不可用，
        // 不能静默降级成内存实现（否则多实例幂等会失效）。
        assertTrue(ServiceProvider.of(KvEngine.class).getExtensions().isEmpty(),
                "common 模块内不应有 KvEngine 实现（本用例前提）");
        assertNull(ServiceProvider.of(IdempotentProvider.class).getExtension("kv"),
                "缺少 KvEngine 时 kv 提供者必须为 null");
    }
}
