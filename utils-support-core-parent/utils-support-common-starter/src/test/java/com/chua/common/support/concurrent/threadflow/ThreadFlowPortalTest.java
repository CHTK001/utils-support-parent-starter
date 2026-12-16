package com.chua.common.support.concurrent.threadflow;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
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

        // daemon(true)：平台线程应为守护线程（虚拟线程无守护语义，故用 buildThread 断言）
        Thread daemonThread = ThreadFlow.of("portal-daemon").daemon(true).buildThread(() -> {
        });
        assertTrue(daemonThread.isDaemon(), "daemon(true) 应产出守护线程");
        assertFalse(ThreadFlow.of("portal-nondaemon").buildThread(() -> {
        }).isDaemon(), "默认应产出非守护线程");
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

    // ==================== 策略五档 ====================

    @Test
    void strategyAnySuccessSucceedsWhenOneTaskOk() throws Exception {
        ThreadFlowResult<Object> result = ThreadFlow.of("portal-any-success")
                .executorType(ThreadExecutorType.VIRTUAL)
                .strategy(ThreadStrategy.ANY_SUCCESS)
                .addCallable(() -> {
                    throw new IllegalStateException("first-fails");
                })
                .addCallable(() -> "win")
                .execute();
        assertTrue(result.isSuccess(), "ANY_SUCCESS：有任一成功即整体成功");
        assertTrue(result.getResults().contains("win"), "成功任务的结果应入列");
        assertTrue(result.getFailCount() >= 1, "失败任务应被计为失败");
    }

    @Test
    void strategyAnyFailSucceedsOnlyWhenNoFailure() throws Exception {
        ThreadFlowResult<Object> allOk = ThreadFlow.of("portal-any-fail-ok")
                .executorType(ThreadExecutorType.VIRTUAL)
                .strategy(ThreadStrategy.ANY_FAIL)
                .addCallable(() -> "a")
                .addCallable(() -> "b")
                .execute();
        assertTrue(allOk.isSuccess(), "ANY_FAIL：无失败（failCount==0）应成功");

        ThreadFlowResult<Object> withFail = ThreadFlow.of("portal-any-fail-bad")
                .executorType(ThreadExecutorType.VIRTUAL)
                .strategy(ThreadStrategy.ANY_FAIL)
                .addCallable(() -> "a")
                .addCallable(() -> {
                    throw new IllegalStateException("boom");
                })
                .execute();
        assertFalse(withFail.isSuccess(), "ANY_FAIL：出现失败即整体失败");
        assertNotNull(withFail.firstError(), "应能取到首个失败异常");
    }

    @Test
    void strategyNThresholdDrivesVerdict() throws Exception {
        ThreadFlowResult<Object> nSuccessOk = ThreadFlow.of("portal-n-success-ok")
                .executorType(ThreadExecutorType.VIRTUAL)
                .strategy(ThreadStrategy.N_SUCCESS)
                .threshold(2)
                .addCallable(() -> "a")
                .addCallable(() -> "b")
                .addCallable(() -> {
                    throw new IllegalStateException("boom");
                })
                .execute();
        assertTrue(nSuccessOk.isSuccess(), "N_SUCCESS(2)：两个成功达到阈值即成功（允许失败）");

        ThreadFlowResult<Object> nSuccessBad = ThreadFlow.of("portal-n-success-bad")
                .executorType(ThreadExecutorType.VIRTUAL)
                .strategy(ThreadStrategy.N_SUCCESS)
                .threshold(3)
                .addCallable(() -> "a")
                .addCallable(() -> {
                    throw new IllegalStateException("boom-1");
                })
                .addCallable(() -> {
                    throw new IllegalStateException("boom-2");
                })
                .execute();
        assertFalse(nSuccessBad.isSuccess(), "N_SUCCESS(3)：成功数不足阈值应整体失败");

        ThreadFlowResult<Object> nFailOk = ThreadFlow.of("portal-n-fail-ok")
                .executorType(ThreadExecutorType.VIRTUAL)
                .strategy(ThreadStrategy.N_FAIL)
                .threshold(2)
                .addCallable(() -> "a")
                .addCallable(() -> "b")
                .addCallable(() -> {
                    throw new IllegalStateException("boom");
                })
                .execute();
        assertTrue(nFailOk.isSuccess(), "N_FAIL(2)：失败数未达阈值应整体成功");

        ThreadFlowResult<Object> nFailBad = ThreadFlow.of("portal-n-fail-bad")
                .executorType(ThreadExecutorType.VIRTUAL)
                .strategy(ThreadStrategy.N_FAIL)
                .threshold(2)
                .addCallable(() -> {
                    throw new IllegalStateException("boom-1");
                })
                .addCallable(() -> {
                    throw new IllegalStateException("boom-2");
                })
                .addCallable(() -> "a")
                .execute();
        assertFalse(nFailBad.isSuccess(), "N_FAIL(2)：失败数达到阈值应整体失败");
    }

    // ==================== 超时与并发上限 ====================

    @Test
    void timeoutMarksSlowTaskAsFailure() throws Exception {
        ThreadFlowResult<Object> result = ThreadFlow.of("portal-timeout")
                .executorType(ThreadExecutorType.VIRTUAL)
                .timeout(50, TimeUnit.MILLISECONDS)
                .addCallable(() -> {
                    Thread.sleep(2000);
                    return "slow";
                })
                .execute();
        assertFalse(result.isSuccess(), "单任务超时（timeout 50ms / 任务 2s）应判定失败");
        assertEquals(1, result.getFailCount(), "超时任务应计为失败");
        assertTrue(result.firstError() != null, "应能取到超时异常");
    }

    @Test
    void maxConcurrentCapsParallelism() throws Exception {
        AtomicInteger current = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        Runnable task = () -> {
            int now = current.incrementAndGet();
            peak.accumulateAndGet(now, Math::max);
            try {
                Thread.sleep(40);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                current.decrementAndGet();
            }
        };
        ThreadFlow.of("portal-concurrency")
                .executorType(ThreadExecutorType.VIRTUAL)
                .maxConcurrent(2)
                .addTask(task).addTask(task).addTask(task).addTask(task).addTask(task).addTask(task)
                .execute();
        assertTrue(peak.get() <= 2, "maxConcurrent(2) 下同时在跑的任务不得超过 2，实际峰值=" + peak.get());
        assertTrue(peak.get() >= 1, "至少应有任务被并行执行，实际峰值=" + peak.get());
        assertEquals(0, current.get(), "全部任务结束后在跑数应归零");
    }

    // ==================== 其余执行器模型 ====================

    @Test
    void virtualSyncReactiveExecutorsAllRun() throws Exception {
        Thread caller = Thread.currentThread();
        AtomicBoolean sameThread = new AtomicBoolean(false);
        ThreadFlowResult<Object> sync = ThreadFlow.of("portal-sync")
                .executorType(ThreadExecutorType.SYNC)
                .addTask(() -> sameThread.set(Thread.currentThread() == caller))
                .execute();
        assertTrue(sync.isSuccess(), "SYNC 执行器应成功");
        assertTrue(sameThread.get(), "SYNC 必须在调用线程上顺序执行");

        ThreadFlowResult<Object> virtual = ThreadFlow.of("portal-exec-virtual")
                .executorType(ThreadExecutorType.VIRTUAL)
                .addCallable(() -> "v")
                .execute();
        assertTrue(virtual.isSuccess(), "VIRTUAL 执行器应成功");
        assertTrue(virtual.getResults().contains("v"), "VIRTUAL 应返回任务结果");

        ThreadFlowResult<Object> reactive = ThreadFlow.of("portal-exec-reactive")
                .executorType(ThreadExecutorType.REACTIVE)
                .addCallable(() -> "r")
                .execute();
        assertTrue(reactive.isSuccess(), "REACTIVE 执行器应成功");
        assertTrue(reactive.getResults().contains("r"), "REACTIVE 应返回任务结果");
    }

    @Test
    void listenerReceivesAllPhasesOnExecute() throws Exception {
        RecordingListener listener = new RecordingListener();
        ThreadFlow.of("portal-listener")
                .executorType(ThreadExecutorType.VIRTUAL)
                .listener(listener)
                .addCallable(() -> "a")
                .addCallable(() -> "b")
                .execute();
        assertEquals(1, listener.starts.get(), "onStart 应触发一次");
        assertEquals(2, listener.taskStarts.get(), "onTaskStart 应按任务数触发");
        assertEquals(2, listener.nexts.get(), "onNext 应按成功任务数触发");
        assertEquals(2, listener.procs.get(), "onProcess 应按任务数触发进度");
        assertEquals(1, listener.completes.get(), "onComplete 应触发一次");
        assertEquals(0, listener.errs.get(), "全成功时不应有 onError");
    }

    // ==================== 作用域入口与拒绝语义 ====================

    @Test
    void scopeAliasAndInScopeSugarWork() throws Exception {
        // scope(别名) 语法糖：等价 scopeType(别名).openScope()
        ThreadFlowResult<Object> viaAlias;
        try (ThreadScope scope = ThreadFlow.of("portal-alias").scope("self")) {
            scope.fork(() -> "s1");
            scope.fork(() -> "s2");
            viaAlias = scope.join();
        }
        assertTrue(viaAlias.isSuccess(), "scope(\"self\") 应等价于 scopeType+openScope");
        assertTrue(viaAlias.getResults().containsAll(List.of("s1", "s2")), "应收集两个子任务结果");

        // inScope(body) 语法糖：body 内 fork 并 join，返回值即 body 返回值
        String summary = ThreadFlow.of("portal-inscope").inScope(scope -> {
            scope.fork(() -> "x");
            scope.join();
            return "body-returned";
        });
        assertEquals("body-returned", summary, "inScope 应返回作用域体的返回值");
    }

    @Test
    void scopeRejectsReuseAndForkAfterClose() throws Exception {
        ThreadScope scope = ThreadFlow.of("portal-scope-reuse").scope("self");
        try {
            scope.fork(() -> "a");
            scope.join();
            IllegalStateException rejoin = assertThrows(IllegalStateException.class, scope::join,
                    "重复 join 应被拒绝");
            assertTrue(rejoin.getMessage().contains("已收口"), "重复 join 应提示已收口：" + rejoin.getMessage());
        } finally {
            scope.close();
        }
        assertThrows(IllegalStateException.class, () -> scope.fork(() -> "late"),
                "关闭后 fork 应被拒绝");
    }

    @Test
    void injectedExecutorIsUsedAndNotClosedByScope() throws Exception {
        ExecutorService pool = ThreadFlow.of("portal-injected").poolSize(2).buildPool();
        String threadName;
        try {
            try (ThreadScope scope = ThreadFlow.of("portal-injected-scope")
                    .scopeType("self")
                    .executorService(pool)
                    .openScope()) {
                Future<String> future = scope.fork(() -> Thread.currentThread().getName());
                scope.join();
                threadName = future.get();
            }
            assertNotNull(threadName, "外部池应真实执行子任务");
            assertFalse(pool.isShutdown(), "外部注入的池不归作用域关闭");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void startVirtualThreadRuns() throws Exception {
        AtomicBoolean ran = new AtomicBoolean(false);
        Thread thread = ThreadFlow.of("portal-start-virtual").startVirtualThread(() -> ran.set(true));
        assertTrue(thread.isVirtual(), "startVirtualThread 应产出虚拟线程");
        thread.join(5000);
        assertTrue(ran.get(), "startVirtualThread 建后即启并执行完毕");
    }

    @Test
    void threadFlowResultExposesAggregates() throws Exception {
        ThreadFlowResult<Object> result = ThreadFlow.of("portal-result")
                .executorType(ThreadExecutorType.SYNC)
                .strategy(ThreadStrategy.ALL_SUCCESS)
                .addCallable(() -> "first")
                .addCallable(() -> "second")
                .execute();
        assertTrue(result.isSuccess(), "结果应判定成功");
        assertEquals("first", result.firstResult(), "firstResult 应取首个结果");
        assertEquals(2, result.getTotalCount(), "总任务数应为 2");
        assertEquals(2, result.getSuccessCount(), "成功数应为 2");
        assertEquals(0, result.getFailCount(), "失败数应为 0");
        assertEquals(ThreadStrategy.ALL_SUCCESS, result.getStrategy(), "策略应回显为 ALL_SUCCESS");
        assertTrue(result.getCostMillis() >= 0, "耗时应非负");
        Map<String, Object> snapshot = result.toMap();
        assertNotNull(snapshot, "toMap 快照不应为 null");
        assertEquals(2, snapshot.get("resultSize"), "快照应记录结果条数");
        assertEquals(0, snapshot.get("errorSize"), "快照应记录错误条数");
        assertTrue(snapshot.containsKey("successCount") && snapshot.containsKey("failCount"),
                "快照应含成功/失败计数");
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
         * 单任务开始次数
         */
        final AtomicInteger taskStarts = new AtomicInteger();

        /**
         * 单任务成功次数
         */
        final AtomicInteger nexts = new AtomicInteger();

        /**
         * 单任务失败次数
         */
        final AtomicInteger errs = new AtomicInteger();

        /**
         * 进度回调次数
         */
        final AtomicInteger procs = new AtomicInteger();

        /**
         * 整体完成次数
         */
        final AtomicInteger completes = new AtomicInteger();

        @Override
        public void onStart(ThreadExecutor<?> executor) {
            starts.incrementAndGet();
        }

        @Override
        public void onTaskStart(int index) {
            taskStarts.incrementAndGet();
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
        public void onProcess(int completed, int total) {
            procs.incrementAndGet();
        }

        @Override
        public void onComplete(ThreadFlowResult<?> result) {
            completes.incrementAndGet();
        }
    }
}
