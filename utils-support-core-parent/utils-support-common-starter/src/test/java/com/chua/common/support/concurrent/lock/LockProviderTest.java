package com.chua.common.support.concurrent.lock;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link LockProvider} / {@link LockFlow} 门户测试：本地锁实现的真实互斥语义。
 *
 * <p>门户入口 = {@code ServiceProvider.of(LockProvider.class).getExtension(name)}
 * 与 {@link LockFlow} 门面（缓存键 {@code name:type:fair} 共享实例）。
 * 断言落在「注册表、同线程重入、跨线程互斥与超时、execute 返回值与异常释放、
 * 拿不到锁时 fallback 与 IllegalStateException、缓存键隔离」上。
 * {@code LockFlow.execute} 底层经 reactor Mono 释放（{@code LockReleaseSupport}），
 * 测试类路径需 reactor-core（模块既有依赖）。</p>
 */
class LockProviderTest {

    @AfterEach
    void clearCache() {
        LockFlow.clear();
    }

    @Test
    void spiCatalogAndSingletonInstances() {
        Set<String> names = ServiceProvider.of(LockProvider.class).getExtensions();
        for (String expected : new String[]{"OBJECT", "SEMAPHORE", "CIRCULAR", "FILESYSTEM"}) {
            assertTrue(names.contains(expected), "注册表必须含 " + expected + "，实际 " + names);
        }
        assertEquals(ServiceProvider.of(LockProvider.class).getExtension("object"),
                ServiceProvider.of(LockProvider.class).getExtension("object"),
                "SPI 实现为单例，两次取应同一实例");
        assertNotNull(ServiceProvider.of(LockProvider.class).getExtension("semaphore"));
        assertNull(ServiceProvider.of(LockProvider.class).getExtension("no-such-lock"),
                "未知类型必须返回 null");
    }

    @Test
    void objectProviderReentrantForSameThread() {
        LockProvider provider = ServiceProvider.of(LockProvider.class).getExtension("object");
        assertEquals("object", provider.getType());
        assertTrue(provider.tryLock(100, TimeUnit.MILLISECONDS), "首次加锁必须成功");
        assertTrue(provider.tryLock(100, TimeUnit.MILLISECONDS), "同线程重入必须成功（ReentrantLock）");
        provider.unlock();
        provider.unlock();
        assertTrue(provider.tryLock(100, TimeUnit.MILLISECONDS), "完全释放后必须可再加锁");
        provider.unlock();
    }

    @Test
    void lockFlowExecuteReturnsValueAndReleasesOnException() throws Exception {
        String value = LockFlow.of("exec-ok").lockType("object").waitTime(1000).execute(() -> "done");
        assertEquals("done", value);
        assertTrue(LockFlow.of("exec-ok").lockType("object").waitTime(1000).tryLock(),
                "execute 正常返回后锁必须已释放");
        LockFlow.of("exec-ok").lockType("object").provider().unlock();

        assertThrows(IllegalArgumentException.class,
                () -> LockFlow.of("exec-fail").lockType("object").waitTime(1000)
                        .execute(() -> { throw new IllegalArgumentException("boom"); }),
                "任务异常必须原样抛出");
        assertTrue(LockFlow.of("exec-fail").lockType("object").waitTime(1000).tryLock(),
                "任务异常后锁必须已释放（finally 释放）");
        LockFlow.of("exec-fail").lockType("object").provider().unlock();
    }

    @Test
    void crossThreadContentionTimesOutAndFallsBack() throws Exception {
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread holder = new Thread(() -> {
            try {
                LockFlow.of("mutex-door").lockType("object").tryLock();
                held.countDown();
                release.await(5, TimeUnit.SECONDS);
                LockFlow.of("mutex-door").lockType("object").provider().unlock();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }, "lock-provider-test-holder");
        holder.start();
        try {
            assertTrue(held.await(5, TimeUnit.SECONDS), "持有线程必须先拿到锁");
            // 等持有线程真正进入临界区（tryLock 返回后 latch 已放，主线程再等一拍）
            Thread.sleep(100);

            assertFalse(LockFlow.of("mutex-door").lockType("object").waitTime(50).tryLock(),
                    "跨线程未释放时 tryLock 必须超时失败");

            String fallback = LockFlow.of("mutex-door").lockType("object").waitTime(50)
                    .fallback(() -> "fallback-val")
                    .execute(() -> "task-val");
            assertEquals("fallback-val", fallback, "拿不到锁必须走 fallback 而不是跑任务");

            IllegalStateException error = assertThrows(IllegalStateException.class,
                    () -> LockFlow.of("mutex-door").lockType("object").waitTime(50).execute(() -> "task-val"),
                    "无 fallback 时拿不到锁必须抛 IllegalStateException");
            assertTrue(String.valueOf(error.getMessage()).contains("mutex-door"),
                    "错误信息必须带锁名，实际 " + error.getMessage());
        } finally {
            release.countDown();
            holder.join(5000);
        }
        assertTrue(LockFlow.of("mutex-door").lockType("object").waitTime(1000).tryLock(),
                "持有线程释放后必须可再加锁");
        LockFlow.of("mutex-door").lockType("object").provider().unlock();
    }

    @Test
    void differentLockNamesDoNotBlockEachOther() {
        assertTrue(LockFlow.of("door-a").lockType("object").tryLock());
        assertTrue(LockFlow.of("door-b").lockType("object").waitTime(100).tryLock(),
                "不同锁名必须互不阻塞");
        LockFlow.of("door-a").lockType("object").provider().unlock();
        LockFlow.of("door-b").lockType("object").provider().unlock();
        // 缓存键隔离：name:type:fair:strict
        assertTrue(LockFlow.list().keySet().stream().anyMatch(k -> k.startsWith("door-a:")));
        AtomicReference<LockProvider> cached = new AtomicReference<>(LockFlow.get("door-a:object:false:false"));
        assertNotNull(cached.get());
    }
}
