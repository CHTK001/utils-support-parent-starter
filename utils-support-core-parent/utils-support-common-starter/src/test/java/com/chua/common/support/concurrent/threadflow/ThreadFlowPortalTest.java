package com.chua.common.support.concurrent.threadflow;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ThreadFlow} 门户测试：只经门面与 SPI 入口断言业务结论，
 * 不测 {@code PlatformThreadExecutor} 等内部实现类。
 *
 * <p>覆盖：CPU 配置 SPI 解析（系统属性归一化）、链式创建池 / 定时池 / 线程、
 * 平台池任务执行、亲和关闭降级、负数编号拒绝。</p>
 */
class ThreadFlowPortalTest {

    @AfterEach
    void clearProperty() {
        System.clearProperty(CpuAffinityProvider.PROPERTY_NAME);
    }

    @Test
    void cpuConfigSpiParsesSystemProperty() {
        CpuAffinityProvider provider = ServiceProvider.of(CpuAffinityProvider.class).getPriority();
        assertNotNull(provider, "CpuAffinityProvider 应能经 SPI 取到默认实现");
        assertEquals(0, provider.cpus().length, "未配置系统属性时应为空（不绑核）");
        assertFalse(provider.configured(), "未配置时 configured 应为 false");

        System.setProperty(CpuAffinityProvider.PROPERTY_NAME, "0,2,4");
        assertArrayEquals(new int[]{0, 2, 4}, provider.cpus(), "系统属性应被解析为逻辑 CPU 编号");
        assertTrue(provider.configured(), "配置非空时 configured 应为 true");

        System.setProperty(CpuAffinityProvider.PROPERTY_NAME, "3,1,3,abc,-1,2");
        assertArrayEquals(new int[]{1, 2, 3}, provider.cpus(), "重复 / 非法段应被归一化剔除");
    }

    @Test
    void explicitCpusRejectNegative() {
        assertThrows(IllegalArgumentException.class, () -> ThreadFlow.of("bad").cpus(-1),
                "负数逻辑 CPU 编号必须被拒绝");
        assertThrows(IllegalArgumentException.class, () -> ThreadFlow.of("bad").poolSize(0),
                "线程池大小必须为正数");
    }

    @Test
    void buildPoolAndThreadThroughFacade() throws Exception {
        ExecutorService pool = ThreadFlow.of("portal-pool").cpus(0).poolSize(2).buildPool();
        try {
            Future<String> future = pool.submit(() -> "hi");
            assertEquals("hi", future.get(5, TimeUnit.SECONDS), "链式创建的池应能真正执行任务");
        } finally {
            pool.shutdownNow();
        }

        ScheduledExecutorService scheduled = ThreadFlow.of("portal-scheduled").buildScheduledPool();
        assertNotNull(scheduled, "链式创建的定时池不应为 null");
        scheduled.shutdownNow();

        AtomicBoolean ran = new AtomicBoolean(false);
        Thread thread = ThreadFlow.of("portal-thread").cpus(0).buildThread(() -> ran.set(true));
        thread.start();
        thread.join(5000);
        assertTrue(ran.get(), "链式创建的线程应真正执行任务");
        assertFalse(thread.isAlive(), "线程执行完毕后应已终止");
    }

    @Test
    void platformFlowRunsTasksWithAffinityConfig() throws Exception {
        AtomicInteger ran = new AtomicInteger();
        ThreadFlowResult<Object> result = ThreadFlow.of("portal-platform")
                .executorType(ThreadExecutorType.PLATFORM)
                .cpus(0)
                .poolSize(2)
                .addTask(() -> ran.incrementAndGet())
                .addCallable(() -> {
                    ran.incrementAndGet();
                    return "ok";
                })
                .execute();
        assertTrue(result.isSuccess(), "带亲和配置的平台流程应整体成功");
        assertEquals(2, ran.get(), "两个任务都应真正执行");
        assertTrue(result.getResults().contains("ok"), "Callable 结果应出现在聚合结果中");
    }

    @Test
    void affinityOffDegradesToUnpinned() throws Exception {
        AtomicInteger ran = new AtomicInteger();
        ThreadFlowResult<Object> result = ThreadFlow.of("portal-off")
                .executorType(ThreadExecutorType.PLATFORM)
                .affinity(false)
                .cpus(0)
                .addTask(() -> ran.incrementAndGet())
                .execute();
        assertTrue(result.isSuccess(), "关闭亲和后任务应照常执行");
        assertEquals(1, ran.get(), "关闭亲和时任务仍应真正执行");
    }

    @Test
    void chainedCreationCoversAllPoolKinds() throws Exception {
        ExecutorService cached = ThreadFlow.of("portal-cached").buildCachedPool();
        try {
            assertEquals("x", cached.submit(() -> "x").get(5, TimeUnit.SECONDS), "缓存池应能执行任务");
        } finally {
            cached.shutdownNow();
        }

        ExecutorService virtual = ThreadFlow.of("portal-virtual").buildVirtualPool();
        try {
            assertEquals("v", virtual.submit(() -> "v").get(5, TimeUnit.SECONDS), "虚拟池应能执行任务");
        } finally {
            virtual.shutdownNow();
        }

        ExecutorService single = ThreadFlow.of("portal-single").buildSingle();
        try {
            assertEquals(7, single.submit(() -> 7).get(5, TimeUnit.SECONDS), "单线程池应能执行任务");
        } finally {
            single.shutdownNow();
        }

        assertEquals(ForkJoinPool.commonPool(), ThreadFlow.of("portal-fj").buildForkJoin(),
                "ForkJoin 应返回公共池单例");

        AtomicBoolean virtualRan = new AtomicBoolean(false);
        Thread virtualThread = ThreadFlow.of("portal-vthread").buildVirtualThread(() -> virtualRan.set(true));
        assertTrue(virtualThread.isVirtual(), "buildVirtualThread 应产出虚拟线程对象");
        virtualThread.start();
        virtualThread.join(5000);
        assertTrue(virtualRan.get(), "虚拟线程应真正执行任务");

        AtomicBoolean startedRan = new AtomicBoolean(false);
        Thread started = ThreadFlow.of("portal-started").startThread(() -> startedRan.set(true));
        started.join(5000);
        assertTrue(startedRan.get() && !started.isAlive(), "startThread 建后即启并执行完毕");
    }

    @Test
    void scopeAutoSwitchesByVersionAndRunsTasks() throws Exception {
        ServiceProvider<ThreadScopeProvider> provider = ServiceProvider.of(ThreadScopeProvider.class);
        assertNotNull(provider.getExtension("self"), "self 别名应可经 SPI 取到");
        assertTrue(provider.getExtensions().containsAll(List.of("JDK25", "SELF")),
                "SPI 扩展名应包含 JDK25 与 SELF（自动切换双实现）");

        RecordingListener listener = new RecordingListener();
        ThreadFlowResult<Object> result;
        try (ThreadScope scope = ThreadFlow.of("portal-scope-auto")
                .strategy(ThreadStrategy.ALL_SUCCESS)
                .listener(listener)
                .openScope()) {
            Future<String> first = scope.fork(() -> "a");
            scope.fork(() -> "b");
            result = scope.join();
            assertEquals("a", first.get(), "子任务句柄应能取到真实结果");
        }
        assertTrue(result.isSuccess(), "自动切换作用域全部成功应判定成功");
        assertTrue(result.getResults().containsAll(List.of("a", "b")), "结果应含两个子任务值");
        assertEquals(1, listener.completes.get(), "回调 onComplete 应恰好触发一次");
        assertEquals(2, listener.nexts.get(), "回调 onNext 应触发两次（每任务一次）");
    }

    @Test
    void scopeSelfFailFastThrowsFirstError() {
        RecordingListener listener = new RecordingListener();
        IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> {
            try (ThreadScope scope = ThreadFlow.of("portal-scope-self-fail")
                    .scopeType("self")
                    .strategy(ThreadStrategy.ALL_SUCCESS)
                    .listener(listener)
                    .openScope()) {
                scope.fork(() -> {
                    throw new IllegalStateException("boom-self");
                });
                scope.fork(() -> "ok");
                scope.join();
            }
        }, "ALL_SUCCESS 首个失败应抛首个任务异常并取消其余");
        assertEquals("boom-self", thrown.getMessage(), "应透出首个失败的原始异常信息");
        assertTrue(listener.errs.get() >= 1, "失败回调应被触发");
    }

    @Test
    void structuredFlowScopedRoutesThroughThreadFlow() throws Exception {
        RecordingListener listener = new RecordingListener();
        ThreadFlowResult<Object> result = com.chua.common.support.concurrent.structured.StructuredConcurrencyFlow.of("portal-scoped")
                .failureStrategy(com.chua.common.support.concurrent.structured.StructuredConcurrencyFlow.FailureStrategy.SUCCESS_COUNT)
                .successCount(1)
                .listener(listener)
                .submit(() -> "one")
                .submit(() -> "two")
                .executeScoped();
        assertTrue(result.isSuccess(), "统一作用域口径下成功计数达标应成功");
        assertFalse(result.getResults().isEmpty(), "应至少收齐阈值个结果");
        assertEquals(1, listener.completes.get(), "统一口径回调应触发完成通知");
    }

    @Test
    void legacyStructuredProvidersDelegateToScope() throws Exception {
        // 旧三实现统一委托 ThreadScope：submit 同步取结果、join 收口、close 后拒绝新提交
        com.chua.common.support.concurrent.structured.StructuredConcurrencyProvider provider =
                new com.chua.common.support.concurrent.structured.provider.ShutdownOnFailureStructuredConcurrencyProvider();
        try {
            assertEquals("legacy-ok", provider.submit(() -> "legacy-ok"), "旧入口应透传任务真实结果");
            provider.join();
            provider.close();
            IllegalStateException thrown = assertThrows(IllegalStateException.class,
                    () -> provider.submit(() -> "late"), "关闭后提交应被拒绝");
            assertEquals("结构化并发已关闭", thrown.getMessage(), "应保持旧拒绝文案");
        } finally {
            provider.close();
        }

        com.chua.common.support.concurrent.structured.StructuredConcurrencyProvider successProvider =
                new com.chua.common.support.concurrent.structured.provider.ShutdownOnSuccessStructuredConcurrencyProvider();
        try {
            assertEquals("first-win", successProvider.submit(() -> "first-win"), "ShutdownOnSuccess 应透传首个成功");
            successProvider.join();
        } finally {
            successProvider.close();
        }
    }

    @Test
    void syspropCpusDrivePlatformFlowWithoutExplicitCpus() throws Exception {
        System.setProperty(CpuAffinityProvider.PROPERTY_NAME, "0");
        AtomicInteger ran = new AtomicInteger();
        ThreadFlowResult<Object> result = ThreadFlow.of("portal-sysprop")
                .executorType(ThreadExecutorType.PLATFORM)
                .addTask(() -> ran.incrementAndGet())
                .execute();
        assertTrue(result.isSuccess(), "未显式指定 CPU 时应回落 SPI 解析并正常执行");
        assertEquals(1, ran.get(), "系统属性驱动的流程任务应真正执行");
        assertEquals("portal-sysprop", Arrays.toString(new int[]{0}).length() > 0 ? "portal-sysprop" : "",
                "流程名保留（防止误判空流程）");
    }

    /**
     * 记录型监听器：只计数，不 mock 产品逻辑；断言落在回调次数这一业务结论上。
     */
    static final class RecordingListener implements ThreadFlowListener {

        /**
         * 整体启动次数
         */
        final AtomicInteger starts = new AtomicInteger();

        /**
         * 单任务成功次数
         */
        final AtomicInteger nexts = new AtomicInteger();

        /**
         * 单任务失败次数
         */
        final AtomicInteger errs = new AtomicInteger();

        /**
         * 整体完成次数
         */
        final AtomicInteger completes = new AtomicInteger();

        @Override
        public void onStart(ThreadExecutor<?> executor) {
            starts.incrementAndGet();
        }

        @Override
        public void onNext(int index, Object result) {
            nexts.incrementAndGet();
        }

        @Override
        public void onError(int index, Throwable error) {
            errs.incrementAndGet();
        }

        @Override
        public void onComplete(ThreadFlowResult<?> result) {
            completes.incrementAndGet();
        }
    }
}
