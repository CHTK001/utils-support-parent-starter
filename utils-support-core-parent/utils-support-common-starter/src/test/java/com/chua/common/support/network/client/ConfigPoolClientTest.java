package com.chua.common.support.network.client;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ConfigPoolClient} / {@link AbstractConfigPoolClient} 门户测试。
 *
 * <p>门户口径 = 调用方真正使用的入口：{@code pool(n)} 配置 + {@code borrow()} / {@code release()}
 * / {@code guard()} / {@code borrowHealthy()} / {@code close()}。断言落在业务结论上——
 * 借出的实例是否被复用、池上限是否真的生效、关池时连接是否被关闭、并发借还是否泄漏，
 * 而不是「没有抛异常」。</p>
 *
 * <p>被池化的对象是测试内的假客户端（只实现 {@link Client} 的三个生命周期方法，
 * 记录 close 次数），不 mock 产品逻辑，也不依赖网络。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class ConfigPoolClientTest {

    /**
     * 假客户端：记录唯一 ID 与是否已关闭。
     */
    static final class FakeClient implements Client {

        /**
         * 全局递增 ID 分配器。
         */
        private static final AtomicInteger SEQ = new AtomicInteger();

        /**
         * 实例 ID。
         */
        final int id = SEQ.incrementAndGet();

        /**
         * 是否已关闭。
         */
        volatile boolean closed;

        /**
         * 是否伪装成不可用（用于失效剔除用例）。
         */
        volatile boolean broken;

        @Override
        public boolean isConnected() {
            return !closed && !broken;
        }

        @Override
        public void close() {
            closed = true;
        }

        @Override
        public String toString() {
            return "Fake#" + id + (closed ? "(closed)" : "");
        }
    }

    /**
     * 测试用池化客户端：包装器形态。
     */
    static final class FakePool extends AbstractConfigPoolClient<FakeClient> {

        /**
         * 实际创建的实例，按创建顺序。
         */
        final List<FakeClient> created = new CopyOnWriteArrayList<>();

        /**
         * doClose 调用次数。
         */
        final AtomicInteger doCloseCount = new AtomicInteger();

        FakePool(int initialPool) {
            super(() -> {
                FakeClient client = new FakeClient();
                return client;
            });
            if (initialPool >= 0) {
                pool(initialPool);
            }
        }

        @Override
        protected void doClose() {
            doCloseCount.incrementAndGet();
        }
    }

    /**
     * 单例模式：多次借出返回同一实例，release 为空操作。
     */
    @Test
    void singletonModeReturnsSameInstanceAndReleaseIsNoop() {
        FakePool pool = new FakePool(-1);
        assertEquals(1, pool.getPoolSize(), "默认应为单例模式");
        assertFalse(pool.isPooling(), "单例不算池化");

        FakeClient first = pool.borrow();
        FakeClient second = pool.borrow();
        assertSame(first, second, "单例模式必须返回同一实例");

        pool.release(first);
        assertFalse(first.closed, "单例模式 release 不得关闭实例");

        assertSame(first, pool.borrow(), "release 后仍应借到同一实例");
        pool.close();
    }

    /**
     * 池化模式：借出不同实例、归还后可复用，池上限生效。
     */
    @Test
    void pooledModeReusesReturnedInstanceAndHonoursLimit() {
        FakePool pool = new FakePool(2);
        assertTrue(pool.isPooling(), "大小 > 1 应进入池化模式");

        FakeClient a = pool.borrow();
        FakeClient b = pool.borrow();
        assertNotSame(a, b, "并发借出必须拿到不同实例");

        pool.release(a);
        FakeClient c = pool.borrow();
        assertSame(a, c, "归还后的实例必须被复用，而不是每次新建");

        pool.release(b);
        pool.release(c);
        pool.close();
    }

    /**
     * 关闭池化：每次借出都是新实例，且互不相同。
     */
    @Test
    void disabledModeCreatesNewInstanceEachTime() {
        FakePool pool = new FakePool(0);
        assertEquals(0, pool.getPoolSize(), "0 表示关闭池化");
        assertFalse(pool.isPooling());

        FakeClient a = pool.borrow();
        FakeClient b = pool.borrow();
        assertNotSame(a, b, "关闭池化后每次借出都应是新实例");

        pool.release(a);
        assertFalse(a.closed, "关闭池化时 release 为空操作（实例由调用方自行使用）");
        pool.close();
    }

    /**
     * 守卫：正常结束与异常退出都必须归还。
     */
    @Test
    void guardReturnsInstanceEvenOnException() {
        FakePool pool = new FakePool(1);
        // 大小 1 是单例，改成池化 4
        pool.pool(4);

        FakeClient underGuard;
        try (ConfigPoolClient.Guard<FakeClient> guard = pool.guard()) {
            underGuard = guard.get();
            assertNotNull(underGuard, "守卫必须能取出实例");
        }
        assertEquals(0, pool.getActiveCount(), "守卫关闭后应归零借出数");

        try (ConfigPoolClient.Guard<FakeClient> guard = pool.guard()) {
            assertNotNull(guard.get());
            throw new IllegalStateException("模拟业务异常");
        } catch (IllegalStateException expected) {
            // 异常必须原样透出，同时实例已归还
        }
        assertEquals(0, pool.getActiveCount(), "异常退出后也必须归还");
        assertFalse(underGuard.closed, "归还不得关闭池内实例");
        pool.close();
    }

    /**
     * 失效剔除：借到不可用实例时销毁并重借。
     */
    @Test
    void borrowHealthyReplacesBrokenInstance() {
        FakePool pool = new FakePool(2);
        FakeClient first = pool.borrow();
        first.broken = true;
        pool.release(first);

        FakeClient healthy = pool.borrowHealthy();
        assertTrue(healthy.isConnected(), "borrowHealthy 必须返回可用实例");
        assertNotSame(first, healthy, "不可用实例应被剔除而不是继续发出");
        assertTrue(first.closed, "被剔除的实例必须被关闭，避免句柄泄漏");
        pool.release(healthy);
        pool.close();
    }

    /**
     * 关闭：关池销毁空闲实例，并调用一次 doClose（幂等）。
     */
    @Test
    void closeDestroysIdleInstancesAndIsIdempotent() {
        FakePool pool = new FakePool(2);
        FakeClient a = pool.borrow();
        FakeClient b = pool.borrow();
        pool.release(a);
        pool.release(b);

        pool.close();
        assertTrue(a.closed, "关池后空闲实例必须被关闭");
        assertTrue(b.closed, "关池后空闲实例必须被关闭");
        assertEquals(1, pool.doCloseCount.get(), "doClose 只应执行一次");

        pool.close();
        assertEquals(1, pool.doCloseCount.get(), "close 必须幂等，不得重复执行 doClose");

        assertFalse(pool.isConnected(), "关闭后 isConnected 必须为 false");
        assertThrows(IllegalStateException.class, pool::borrow, "关闭后不得再借出");
        assertThrows(IllegalStateException.class, () -> pool.pool(4), "关闭后不得再配置池");
    }

    /**
     * 并发借还：不丢实例、不超池上限、结束后零借出。
     */
    @Test
    void concurrentBorrowReleaseDoesNotLeak() throws Exception {
        int poolSize = 4;
        int threads = 8;
        int rounds = 50;
        FakePool pool = new FakePool(poolSize);

        Set<FakeClient> seen = ConcurrentHashMap.newKeySet();
        AtomicInteger maxActive = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        try {
            for (int t = 0; t < threads; t++) {
                executor.submit(() -> {
                    start.await();
                    for (int i = 0; i < rounds; i++) {
                        FakeClient client = pool.borrow();
                        seen.add(client);
                        maxActive.accumulateAndGet(pool.getActiveCount(), Math::max);
                        try {
                            Thread.sleep(1);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            return Boolean.FALSE;
                        } finally {
                            pool.release(client);
                        }
                    }
                    return Boolean.TRUE;
                });
            }
            start.countDown();
            executor.shutdown();
            assertTrue(executor.awaitTermination(60, TimeUnit.SECONDS), "并发借还必须在上限时间内完成");
        } finally {
            executor.shutdownNow();
        }

        assertEquals(0, pool.getActiveCount(), "全部归还后借出数必须为 0（无泄漏）");
        assertTrue(seen.size() <= poolSize + 1,
                "实例复用应生效：出现过的实例数应接近池上限 " + poolSize + "，实际 " + seen.size());
        assertTrue(maxActive.get() <= poolSize,
                "并发借出数不得超过池上限，实际峰值 " + maxActive.get());
        pool.close();
    }

    /**
     * 自身即实例形态：单例借出返回自身，要求池化必须报错（不能既当池又当池内实例）。
     */
    @Test
    void selfInstanceFormRejectsPooling() {
        SelfClient self = new SelfClient();
        assertSame(self, self.borrow(), "自身即实例形态下单例借出应返回自身");
        assertEquals(1, self.getPoolSize());

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> self.pool(4));
        assertTrue(error.getMessage().contains("不支持池化"),
                "错误信息应说明原因，实际: " + error.getMessage());
        self.close();
    }

    /**
     * 自身即实例形态的客户端（只用于验证构造重载）。
     */
    static final class SelfClient extends AbstractConfigPoolClient<SelfClient> {

        SelfClient() {
            super(Boolean.TRUE);
        }
    }

    /**
     * 池大小切换：从池化切回单例时旧池必须被关闭。
     */
    @Test
    void switchingModeClosesPreviousPool() {
        FakePool pool = new FakePool(4);
        FakeClient borrowed = pool.borrow();
        pool.release(borrowed);

        pool.pool(1);
        assertEquals(1, pool.getPoolSize(), "切换后应为单例模式");
        assertTrue(borrowed.closed, "切换模式时旧池的空闲实例必须被销毁");
        assertFalse(pool.isPooling());
        pool.close();
    }
}
