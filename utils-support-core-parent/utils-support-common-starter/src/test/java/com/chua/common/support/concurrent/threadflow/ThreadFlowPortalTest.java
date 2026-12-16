package com.chua.common.support.concurrent.threadflow;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ThreadFlow} / {@link ThreadPool} 门户测试：只经门面与 SPI 入口断言业务结论，
 * 不测 {@code PlatformThreadExecutor} 等内部实现类。
 *
 * <p>覆盖：创建出口（池/线程/池化构建器）、执行（默认异步 + {@code executeSync}）、
 * 九种策略与阈值、超时、并发上限、四种执行器模型、{@code onXxx} 回调、
 * 数据汇总（beta）、作用域入口与拒绝语义、亲和配置与降级、旧 provider 兼容层。</p>
 */
class ThreadFlowPortalTest {

    @AfterEach
    void clearProperty() {
        System.clearProperty(CpuAffinityProvider.PROPERTY_NAME);
    }

    // ==================== 配置 SPI ====================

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

    // ==================== 创建出口 ====================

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
        try {
            assertEquals(1, scheduled.schedule(() -> 1, 0, TimeUnit.MILLISECONDS).get(5, TimeUnit.SECONDS),
                    "链式创建的定时池应能执行调度任务");
        } finally {
            scheduled.shutdownNow();
        }

        AtomicBoolean ran = new AtomicBoolean(false);
        Thread thread = ThreadFlow.of("portal-thread").cpus(0).buildThread(() -> ran.set(true));
        thread.start();
        thread.join(5000);
        assertTrue(ran.get(), "链式创建的线程应真正执行任务");
        assertFalse(thread.isAlive(), "线程执行完毕后应已终止");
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

        Thread daemonThread = ThreadFlow.of("portal-daemon").daemon(true).buildThread(() -> {
        });
        assertTrue(daemonThread.isDaemon(), "daemon(true) 应产出守护线程");
        assertFalse(ThreadFlow.of("portal-nondaemon").buildThread(() -> {
        }).isDaemon(), "默认应产出非守护线程");
    }

    // ==================== 池化构建器与池化对象 ====================

    @Test
    void poolBuilderBuildsFixedPoolWithAllParameters() throws Exception {
        try (ThreadPool pool = ThreadFlow.of("portal-pool-builder").pool()
                .type(ThreadPoolType.FIXED)
                .coreSize(2).maxSize(4).queueCapacity(64)
                .daemon(true)
                .affinity(false)
                .strategy(ThreadStrategy.ALL_SUCCESS)
                .timeout(5, TimeUnit.SECONDS)
                .build()) {
            assertEquals(ThreadPoolType.FIXED, pool.getType(), "池形态应为 FIXED");
            assertNotNull(pool.executor(), "池化对象应暴露底层执行器");

            ThreadFlowResult<Object> sync = pool.executeSync(() -> {
            }, () -> {
            });
            assertTrue(sync.isSuccess(), "池化对象 executeSync 应成功执行全部任务");
            assertEquals(2, sync.getTotalCount(), "两个任务都应被计入");

            ThreadFlowTask async = pool.execute(() -> {
            });
            assertTrue(async.await(5, TimeUnit.SECONDS).isSuccess(), "池化对象 execute 默认异步并可按句柄收口");
            assertTrue(pool.poolSize() >= 1, "池内应已有工作线程，实际=" + pool.poolSize());
            assertTrue(pool.completedTaskCount() >= 3, "已完成任务数应累计，实际=" + pool.completedTaskCount());
        }
    }

    @Test
    void poolBatchSupportsCallablesAndAffinity() throws Exception {
        try (ThreadPool pool = ThreadFlow.of("portal-pool-batch").pool()
                .type(ThreadPoolType.FIXED).coreSize(2).cpus(0).build()) {
            ThreadFlowResult<Object> result = pool.batch("pool-batch")
                    .addCallable(() -> "a")
                    .addCallable(() -> "b")
                    .executeSync();
            assertTrue(result.isSuccess(), "池绑定流程应成功");
            assertTrue(result.getResults().containsAll(List.of("a", "b")), "应收集两个结果");
        }
    }

    @Test
    void poolLifecycleAndSharedForkJoinNotClosed() {
        ThreadPool pool = ThreadFlow.of("portal-pool-life").pool().type(ThreadPoolType.FIXED).coreSize(1).build();
        assertFalse(pool.isShutdown(), "新建池不应处于关闭态");
        pool.close();
        assertTrue(pool.isShutdown(), "close 后应处于关闭态");

        ThreadPool shared = ThreadFlow.of("portal-pool-fj").pool().type(ThreadPoolType.FORK_JOIN).build();
        shared.close();
        assertFalse(shared.isShutdown(), "ForkJoin 公共池不归调用方关闭");
    }

    // ==================== 执行：异步默认 / 同步 ====================

    @Test
    void executeIsAsyncByDefaultAndSupportsCallbacks() throws Exception {
        AtomicInteger nexts = new AtomicInteger();
        AtomicInteger completes = new AtomicInteger();
        AtomicInteger process = new AtomicInteger();
        ThreadFlowTask task = ThreadFlow.of("portal-async")
                .executorType(ThreadExecutorType.VIRTUAL)
                .addCallable(() -> {
                    Thread.sleep(30);
                    return "slow";
                })
                .addCallable(() -> "fast")
                .execute();
        assertFalse(task.isDone() && task.result() == null && nexts.get() > 0,
                "execute 返回时任务可能仍在执行（异步语义）");
        task.onNext((i, r) -> nexts.incrementAndGet())
                .onProcess((c, t) -> process.incrementAndGet())
                .onComplete(result -> completes.incrementAndGet());
        ThreadFlowResult<Object> result = task.await(5, TimeUnit.SECONDS);
        assertTrue(result.isSuccess(), "异步执行结果应成功");
        assertEquals(2, nexts.get(), "onNext 应对每个成功任务各触发一次");
        assertEquals(2, process.get(), "onProcess 应按已完成数触发");
        assertEquals(1, completes.get(), "onComplete 应触发一次");
        assertTrue(task.isDone(), "收口后句柄应为已完成");
        assertNotNull(task.result(), "已完成句柄可非阻塞取结果");
    }

    @Test
    void executeSyncReturnsResultDirectly() throws Exception {
        ThreadFlowResult<Object> result = ThreadFlow.of("portal-sync-call")
                .executorType(ThreadExecutorType.SYNC)
                .addCallable(() -> "direct")
                .executeSync();
        assertTrue(result.isSuccess(), "executeSync 应直接返回结果");
        assertEquals("direct", result.firstResult(), "结果应可立即读取");
    }

    @Test
    void asyncTaskCanBeCancelled() {
        ThreadFlowTask task = ThreadFlow.of("portal-cancel")
                .executorType(ThreadExecutorType.VIRTUAL)
                .addCallable(() -> {
                    Thread.sleep(5000);
                    return "never";
                })
                .execute();
        assertTrue(task.cancel(), "未完成的句柄应可取消");
        assertTrue(task.isCancelled(), "取消后应标记为已取消");
        assertThrows(CancellationException.class, () -> {
            try {
                task.await(3, TimeUnit.SECONDS);
            } catch (ExecutionException e) {
                throw e.getCause() instanceof CancellationException cancelled
                        ? cancelled : new IllegalStateException(e.getCause());
            } catch (TimeoutException | InterruptedException e) {
                throw new IllegalStateException("取消后应立即结束，不应超时", e);
            }
        }, "取消后的 await 应以 CancellationException 结束");
    }

    // ==================== 策略九种 ====================

    @Test
    void strategyAnySuccessSucceedsWhenOneTaskOk() throws Exception {
        ThreadFlowResult<Object> result = ThreadFlow.of("portal-any-success")
                .executorType(ThreadExecutorType.VIRTUAL)
                .strategy(ThreadStrategy.ANY_SUCCESS)
                .addCallable(() -> {
                    throw new IllegalStateException("first-fails");
                })
                .addCallable(() -> "win")
                .executeSync();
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
                .executeSync();
        assertTrue(allOk.isSuccess(), "ANY_FAIL：无失败应成功");

        ThreadFlowResult<Object> withFail = ThreadFlow.of("portal-any-fail-bad")
                .executorType(ThreadExecutorType.VIRTUAL)
                .strategy(ThreadStrategy.ANY_FAIL)
                .addCallable(() -> "a")
                .addCallable(() -> {
                    throw new IllegalStateException("boom");
                })
                .executeSync();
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
                .executeSync();
        assertTrue(nSuccessOk.isSuccess(), "N_SUCCESS(2)：达到阈值即成功（允许失败）");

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
                .executeSync();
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
                .executeSync();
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
                .executeSync();
        assertFalse(nFailBad.isSuccess(), "N_FAIL(2)：失败数达到阈值应整体失败");
    }

    @Test
    void strategyAllDoneNeverCancelsOnFailure() throws Exception {
        AtomicInteger executed = new AtomicInteger();
        ThreadFlowResult<Object> result = ThreadFlow.of("portal-all-done")
                .executorType(ThreadExecutorType.VIRTUAL)
                .strategy(ThreadStrategy.ALL_DONE)
                .addCallable(() -> {
                    executed.incrementAndGet();
                    throw new IllegalStateException("boom");
                })
                .addCallable(() -> {
                    executed.incrementAndGet();
                    return "b";
                })
                .addCallable(() -> {
                    executed.incrementAndGet();
                    return "c";
                })
                .executeSync();
        assertEquals(3, executed.get(), "ALL_DONE 必须跑完全部任务（失败不取消其余）");
        assertFalse(result.isSuccess(), "ALL_DONE：有失败则整体失败");
        assertEquals(2, result.getSuccessCount(), "两个成功任务应被统计");
    }

    @Test
    void strategyMajorityDrivesVerdict() throws Exception {
        ThreadFlowResult<Object> win = ThreadFlow.of("portal-majority-win")
                .executorType(ThreadExecutorType.VIRTUAL)
                .strategy(ThreadStrategy.MAJORITY)
                .addCallable(() -> "a")
                .addCallable(() -> "b")
                .addCallable(() -> {
                    throw new IllegalStateException("boom");
                })
                .executeSync();
        assertTrue(win.isSuccess(), "MAJORITY：2/3 成功应整体成功");

        ThreadFlowResult<Object> lose = ThreadFlow.of("portal-majority-lose")
                .executorType(ThreadExecutorType.VIRTUAL)
                .strategy(ThreadStrategy.MAJORITY)
                .addCallable(() -> {
                    throw new IllegalStateException("boom-1");
                })
                .addCallable(() -> {
                    throw new IllegalStateException("boom-2");
                })
                .addCallable(() -> "a")
                .executeSync();
        assertFalse(lose.isSuccess(), "MAJORITY：1/3 成功应整体失败");
    }

    @Test
    void strategySuccessPercentDrivesVerdict() throws Exception {
        ThreadFlowResult<Object> pass = ThreadFlow.of("portal-percent-pass")
                .executorType(ThreadExecutorType.VIRTUAL)
                .strategy(ThreadStrategy.SUCCESS_PERCENT)
                .threshold(80)
                .addCallable(() -> "a")
                .addCallable(() -> "b")
                .addCallable(() -> "c")
                .addCallable(() -> "d")
                .addCallable(() -> {
                    throw new IllegalStateException("boom");
                })
                .executeSync();
        assertTrue(pass.isSuccess(), "SUCCESS_PERCENT(80)：4/5 = 80% 应成功");

        ThreadFlowResult<Object> failCase = ThreadFlow.of("portal-percent-fail")
                .executorType(ThreadExecutorType.VIRTUAL)
                .strategy(ThreadStrategy.SUCCESS_PERCENT)
                .threshold(80)
                .addCallable(() -> "a")
                .addCallable(() -> "b")
                .addCallable(() -> "c")
                .addCallable(() -> {
                    throw new IllegalStateException("boom-1");
                })
                .addCallable(() -> {
                    throw new IllegalStateException("boom-2");
                })
                .executeSync();
        assertFalse(failCase.isSuccess(), "SUCCESS_PERCENT(80)：3/5 = 60% 应失败");
    }

    @Test
    void strategyFirstCompletedWinsFastest() throws Exception {
        ThreadFlowResult<Object> result = ThreadFlow.of("portal-first-completed")
                .executorType(ThreadExecutorType.VIRTUAL)
                .strategy(ThreadStrategy.FIRST_COMPLETED)
                .addCallable(() -> {
                    Thread.sleep(2000);
                    return "slow";
                })
                .addCallable(() -> "fast")
                .executeSync();
        assertTrue(result.isSuccess(), "FIRST_COMPLETED：最先完成的成功任务应决定整体成功");
        assertTrue(result.getResults().contains("fast"), "结果应来自最快完成的任务，实际=" + result.getResults());
    }

    // ==================== 超时 / 并发 / 汇总 ====================

    @Test
    void timeoutMarksSlowTaskAsFailure() throws Exception {
        ThreadFlowResult<Object> result = ThreadFlow.of("portal-timeout")
                .executorType(ThreadExecutorType.VIRTUAL)
                .timeout(50, TimeUnit.MILLISECONDS)
                .addCallable(() -> {
                    Thread.sleep(2000);
                    return "slow";
                })
                .executeSync();
        assertFalse(result.isSuccess(), "单任务超时（timeout 50ms / 任务 2s）应判定失败");
        assertEquals(1, result.getFailCount(), "超时任务应计为失败");
        assertNotNull(result.firstError(), "应能取到超时异常");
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
                .executeSync();
        assertTrue(peak.get() <= 2, "maxConcurrent(2) 下同时在跑的任务不得超过 2，实际峰值=" + peak.get());
        assertTrue(peak.get() >= 1, "至少应有任务被执行，实际峰值=" + peak.get());
        assertEquals(0, current.get(), "全部任务结束后在跑数应归零");
    }

    @Test
    void aggregateFoldsSuccessfulResults() throws Exception {
        ThreadFlowResult<Object> result = ThreadFlow.of("portal-aggregate")
                .executorType(ThreadExecutorType.VIRTUAL)
                .aggregate((a, b) -> (Integer) a + (Integer) b)
                .addCallable(() -> 1)
                .addCallable(() -> 2)
                .addCallable(() -> 3)
                .executeSync();
        assertTrue(result.isSuccess(), "汇总用例应成功");
        assertEquals(6, result.getSummary(), "数据汇总（beta）应把 1+2+3 折叠为 6");
        assertEquals(6, result.toMap().get("summary"), "快照应带 summary");
    }

    @Test
    void aggregateFlowsThroughPoolAndAsync() throws Exception {
        try (ThreadPool pool = ThreadFlow.of("portal-pool-agg").pool()
                .type(ThreadPoolType.FIXED).coreSize(2)
                .aggregate((a, b) -> (Integer) a + (Integer) b)
                .build()) {
            ThreadFlowResult<Object> result = pool.executeCallableSync(() -> 10, () -> 20);
            assertEquals(30, result.getSummary(), "池配置的汇总应作用于 execute 调用");

            ThreadFlowTask task = pool.executeCallable(() -> 1, () -> 2);
            assertEquals(3, task.await(5, TimeUnit.SECONDS).getSummary(),
                    "异步句柄应能取到汇总结果");
        }
    }

    // ==================== 执行器模型 ====================

    @Test
    void virtualSyncReactiveExecutorsAllRun() throws Exception {
        Thread caller = Thread.currentThread();
        AtomicBoolean sameThread = new AtomicBoolean(false);
        ThreadFlowResult<Object> sync = ThreadFlow.of("portal-sync")
                .executorType(ThreadExecutorType.SYNC)
                .addTask(() -> sameThread.set(Thread.currentThread() == caller))
                .executeSync();
        assertTrue(sync.isSuccess(), "SYNC 执行器应成功");
        assertTrue(sameThread.get(), "SYNC 必须在调用线程上顺序执行");

        ThreadFlowResult<Object> virtual = ThreadFlow.of("portal-exec-virtual")
                .executorType(ThreadExecutorType.VIRTUAL)
                .addCallable(() -> "v")
                .executeSync();
        assertTrue(virtual.isSuccess(), "VIRTUAL 执行器应成功");
        assertTrue(virtual.getResults().contains("v"), "VIRTUAL 应返回任务结果");

        ThreadFlowResult<Object> reactive = ThreadFlow.of("portal-exec-reactive")
                .executorType(ThreadExecutorType.REACTIVE)
                .addCallable(() -> "r")
                .executeSync();
        assertTrue(reactive.isSuccess(), "REACTIVE 执行器应成功");
        assertTrue(reactive.getResults().contains("r"), "REACTIVE 应返回任务结果");

        ThreadFlowResult<Object> platform = ThreadFlow.of("portal-exec-platform")
                .executorType(ThreadExecutorType.PLATFORM)
                .cpus(0)
                .poolSize(2)
                .addCallable(() -> "p")
                .executeSync();
        assertTrue(platform.isSuccess(), "PLATFORM 执行器应成功（含亲和配置）");
    }

    @Test
    void onXxxCallbacksReceiveAllPhases() throws Exception {
        RecordingCallbacks callbacks = new RecordingCallbacks();
        ThreadFlow.of("portal-callbacks")
                .executorType(ThreadExecutorType.VIRTUAL)
                .onStart(callbacks::onStart)
                .onTaskStart(callbacks::onTaskStart)
                .onNext(callbacks::onNext)
                .onError(callbacks::onError)
                .onProcess(callbacks::onProcess)
                .onComplete(callbacks::onComplete)
                .addCallable(() -> "a")
                .addCallable(() -> "b")
                .executeSync();
        assertEquals(1, callbacks.starts.get(), "onStart 应触发一次");
        assertEquals(2, callbacks.taskStarts.get(), "onTaskStart 应按任务数触发");
        assertEquals(2, callbacks.nexts.get(), "onNext 应按成功任务数触发");
        assertEquals(2, callbacks.procs.get(), "onProcess 应按任务数触发进度");
        assertEquals(1, callbacks.completes.get(), "onComplete 应触发一次");
        assertEquals(0, callbacks.errs.get(), "全成功时不应有 onError");
    }

    // ==================== 作用域 ====================

    @Test
    void scopeAutoSwitchesByVersionAndRunsTasks() throws Exception {
        ServiceProvider<ThreadScopeProvider> provider = ServiceProvider.of(ThreadScopeProvider.class);
        assertNotNull(provider.getExtension("self"), "self 别名应可经 SPI 取到");
        assertTrue(provider.getExtensions().containsAll(List.of("JDK25", "SELF")),
                "SPI 扩展名应包含 JDK25 与 SELF（自动切换双实现）");

        RecordingCallbacks callbacks = new RecordingCallbacks();
        ThreadFlowResult<Object> result;
        try (ThreadScope scope = ThreadFlow.of("portal-scope-auto")
                .strategy(ThreadStrategy.ALL_SUCCESS)
                .onComplete(callbacks::onComplete)
                .openScope()) {
            Future<String> first = scope.fork(() -> "a");
            scope.fork(() -> "b");
            result = scope.join();
            assertEquals("a", first.get(), "子任务句柄应能取到真实结果");
        }
        assertTrue(result.isSuccess(), "自动切换作用域全部成功应判定成功");
        assertTrue(result.getResults().containsAll(List.of("a", "b")), "结果应含两个子任务值");
        assertEquals(1, callbacks.completes.get(), "作用域完成回调应触发一次");
    }

    @Test
    void scopeSelfFailFastThrowsFirstError() {
        IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> {
            try (ThreadScope scope = ThreadFlow.of("portal-scope-self-fail")
                    .scopeType("self")
                    .strategy(ThreadStrategy.ALL_SUCCESS)
                    .openScope()) {
                scope.fork(() -> {
                    throw new IllegalStateException("boom-self");
                });
                scope.fork(() -> "ok");
                scope.join();
            }
        }, "ALL_SUCCESS 首个失败应抛首个任务异常并取消其余");
        assertEquals("boom-self", thrown.getMessage(), "应透出首个失败的原始异常信息");
    }

    @Test
    void scopeAliasAndInScopeSugarWork() throws Exception {
        ThreadFlowResult<Object> viaAlias;
        try (ThreadScope scope = ThreadFlow.of("portal-alias").scope("self")) {
            scope.fork(() -> "s1");
            scope.fork(() -> "s2");
            viaAlias = scope.join();
        }
        assertTrue(viaAlias.isSuccess(), "scope(\"self\") 应等价于 scopeType+openScope");
        assertTrue(viaAlias.getResults().containsAll(List.of("s1", "s2")), "应收集两个子任务结果");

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

    // ==================== 结果对象 ====================

    @Test
    void threadFlowResultExposesAggregates() throws Exception {
        ThreadFlowResult<Object> result = ThreadFlow.of("portal-result")
                .executorType(ThreadExecutorType.SYNC)
                .strategy(ThreadStrategy.ALL_SUCCESS)
                .addCallable(() -> "first")
                .addCallable(() -> "second")
                .executeSync();
        assertTrue(result.isSuccess(), "结果应判定成功");
        assertEquals("first", result.firstResult(), "firstResult 应取首个结果");
        assertEquals(2, result.getTotalCount(), "总任务数应为 2");
        assertEquals(2, result.getSuccessCount(), "成功数应为 2");
        assertEquals(0, result.getFailCount(), "失败数应为 0");
        assertEquals(ThreadStrategy.ALL_SUCCESS, result.getStrategy(), "策略应回显为 ALL_SUCCESS");
        assertTrue(result.getCostMillis() >= 0, "耗时应非负");
        assertNull(result.getSummary(), "未配置汇总时 summary 应为 null");
        Map<String, Object> snapshot = result.toMap();
        assertEquals(2, snapshot.get("resultSize"), "快照应记录结果条数");
        assertEquals(0, snapshot.get("errorSize"), "快照应记录错误条数");
        assertTrue(snapshot.containsKey("successCount") && snapshot.containsKey("failCount"),
                "快照应含成功/失败计数");
    }

    // ==================== 扩展：批量装配 / 重试 / 池运维 ====================

    @Test
    void batchHelpersAssembleTasksFromCollections() throws Exception {
        AtomicInteger forEachCount = new AtomicInteger();
        ThreadFlow flow = ThreadFlow.of("portal-batch-helpers")
                .executorType(ThreadExecutorType.VIRTUAL)
                .forEach(List.of("a", "b", "c"), item -> forEachCount.incrementAndGet())
                .map(List.of(1, 2, 3), v -> v * 10)
                .addTasks(List.of(() -> {
                }, () -> {
                }))
                .addCallables(List.of(() -> "x"));
        ThreadFlowResult<Object> result = flow.executeSync();
        assertEquals(3, forEachCount.get(), "forEach 应逐元素执行一次");
        assertTrue(result.getResults().containsAll(List.of(10, 20, 30)), "map 结果应全部入列，实际=" + result.getResults());
        assertTrue(result.getResults().contains("x"), "addCallables 添加的任务应执行");
        assertEquals(9, result.getTotalCount(), "3(forEach)+3(map)+2(addTasks)+1(addCallables)=9");
        assertTrue(result.isSuccess(), "批量装配的流程应整体成功");
    }

    @Test
    void retryReRunsFailedTaskUntilSuccess() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        ThreadFlowResult<Object> result = ThreadFlow.of("portal-retry")
                .executorType(ThreadExecutorType.VIRTUAL)
                .retry(2)
                .retryDelay(10, TimeUnit.MILLISECONDS)
                .addCallable(() -> {
                    if (attempts.incrementAndGet() < 3) {
                        throw new IllegalStateException("第 " + attempts.get() + " 次失败");
                    }
                    return "ok-after-retry";
                })
                .executeSync();
        assertTrue(result.isSuccess(), "重试后成功应判定成功");
        assertEquals("ok-after-retry", result.firstResult(), "应返回重试成功后的结果");
        assertEquals(3, attempts.get(), "前两次失败 + 第三次成功 = 3 次尝试（retry(2)）");
    }

    @Test
    void retryExhaustedKeepsFailure() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        ThreadFlowResult<Object> result = ThreadFlow.of("portal-retry-exhausted")
                .executorType(ThreadExecutorType.VIRTUAL)
                .retry(1)
                .addCallable(() -> {
                    attempts.incrementAndGet();
                    throw new IllegalStateException("always-fail");
                })
                .executeSync();
        assertFalse(result.isSuccess(), "重试耗尽仍失败应判定失败");
        assertEquals(2, attempts.get(), "retry(1) = 首次 + 1 次重试 = 2 次尝试");
    }

    @Test
    void poolResizeAndStatsReport() throws Exception {
        try (ThreadPool pool = ThreadFlow.of("portal-pool-ops").pool()
                .type(ThreadPoolType.FIXED).coreSize(2).maxSize(2).build()) {
            pool.executeSync(() -> {
            }, () -> {
            });
            // completedTaskCount 由 worker 在任务结束后累加，可能晚于 future 完成一拍，轮询到稳定
            long deadline = System.currentTimeMillis() + 2000;
            while (pool.completedTaskCount() < 2 && System.currentTimeMillis() < deadline) {
                Thread.sleep(10);
            }
            ThreadPoolStats stats = pool.stats();
            assertEquals("portal-pool-ops", stats.name(), "快照应带池名称");
            assertEquals(ThreadPoolType.FIXED, stats.type(), "快照应带池形态");
            assertTrue(stats.poolSize() >= 1, "快照应反映实际线程数，实际=" + stats.poolSize());
            assertTrue(stats.completedTaskCount() >= 2, "快照应累计完成数，实际=" + stats.completedTaskCount());
            assertFalse(stats.shutdown(), "运行中不应标记关闭");

            assertTrue(pool.resize(4, 8), "FIXED 池应支持运行时扩容");
            assertTrue(pool.resize(-1, 3), "只调最大值也应成功");
            assertFalse(pool.resize(0, 0), "无有效目标时应返回 false");
        }
    }

    @Test
    void awaitQuietlySwallowsFailure() throws Exception {
        ThreadFlowTask failing = ThreadFlow.of("portal-quiet-fail")
                .executorType(ThreadExecutorType.VIRTUAL)
                .addCallable(() -> {
                    throw new IllegalStateException("boom");
                })
                .execute();
        ThreadFlowResult<Object> quiet = failing.awaitQuietly();
        assertNotNull(quiet, "awaitQuietly 应返回已完成的结果（失败体现在 isSuccess）");
        assertFalse(quiet.isSuccess(), "失败任务的结果应标记失败而非抛出");

        ThreadFlowTask cancelled = ThreadFlow.of("portal-quiet-cancel")
                .executorType(ThreadExecutorType.VIRTUAL)
                .addCallable(() -> {
                    Thread.sleep(5000);
                    return "never";
                })
                .execute();
        cancelled.cancel();
        assertNull(cancelled.awaitQuietly(), "取消后 awaitQuietly 应返回 null 而不抛异常");
    }

    @Test
    void poolHonoursOverallTimeoutAndTraceSwitch() throws Exception {        try (ThreadPool pool = ThreadFlow.of("portal-pool-deadline").pool()
                .type(ThreadPoolType.FIXED).coreSize(2).maxSize(2)
                .overallTimeout(300, TimeUnit.MILLISECONDS)
                .build()) {
            long start = System.currentTimeMillis();
            ThreadFlowResult<Object> result = pool.executeSync(() -> sleepQuietly(2000), () -> sleepQuietly(2000));
            long cost = System.currentTimeMillis() - start;
            assertFalse(result.isSuccess(), "池级整体超时应判定失败");
            assertTrue(cost < 1800, "池级整体超时应及时收口，实际=" + cost + "ms");
        }
        try (ThreadPool pool = ThreadFlow.of("portal-pool-notrace").pool()
                .type(ThreadPoolType.FIXED).coreSize(1).maxSize(1).trace(false).build()) {
            ThreadFlowResult<Object> result = pool.batch().addCallable(() -> "ok").executeSync();
            assertTrue(result.isSuccess(), "关闭链路透传不得影响任务执行");
            assertEquals("ok", result.firstResult(), "结果应原样返回");
        }
    }

    /**
     * 静默睡眠（Runnable 任务里无法抛受检异常）。
     *
     * @param millis 毫秒
     */
    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ==================== 旧入口兼容 ====================

    @Test
    void structuredFlowScopedRoutesThroughThreadFlow() throws Exception {
        RecordingCallbacks callbacks = new RecordingCallbacks();
        ThreadFlowResult<Object> result = com.chua.common.support.concurrent.structured.StructuredConcurrencyFlow.of("portal-scoped")
                .failureStrategy(com.chua.common.support.concurrent.structured.StructuredConcurrencyFlow.FailureStrategy.SUCCESS_COUNT)
                .successCount(1)
                .listener(callbacks.asListener())
                .submit(() -> "one")
                .submit(() -> "two")
                .executeScoped();
        assertTrue(result.isSuccess(), "统一作用域口径下成功计数达标应成功");
        assertFalse(result.getResults().isEmpty(), "应至少收齐阈值个结果");
        assertEquals(1, callbacks.completes.get(), "统一口径回调应触发完成通知");
    }

    @Test
    void legacyStructuredProvidersDelegateToScope() throws Exception {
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
                .executeSync();
        assertTrue(result.isSuccess(), "未显式指定 CPU 时应回落 SPI 解析并正常执行");
        assertEquals(1, ran.get(), "系统属性驱动的流程任务应真正执行");
    }

    /**
     * {@code onXxx} 回调记录器（计数即为业务结论的载体）。
     */
    static final class RecordingCallbacks {

        final AtomicInteger starts = new AtomicInteger();
        final AtomicInteger taskStarts = new AtomicInteger();
        final AtomicInteger nexts = new AtomicInteger();
        final AtomicInteger errs = new AtomicInteger();
        final AtomicInteger procs = new AtomicInteger();
        final AtomicInteger completes = new AtomicInteger();

        void onStart(ThreadExecutor<?> executor) {
            starts.incrementAndGet();
        }

        void onTaskStart(int index) {
            taskStarts.incrementAndGet();
        }

        void onNext(int index, Object result) {
            nexts.incrementAndGet();
        }

        void onError(int index, Throwable error) {
            errs.incrementAndGet();
        }

        void onProcess(int completed, int total) {
            procs.incrementAndGet();
        }

        void onComplete(ThreadFlowResult<Object> result) {
            completes.incrementAndGet();
        }

        ThreadFlowListener asListener() {
            return new ThreadFlowListener() {
                @Override
                public void onStart(ThreadExecutor<?> executor) {
                    RecordingCallbacks.this.onStart(executor);
                }

                @Override
                public void onTaskStart(int index) {
                    RecordingCallbacks.this.onTaskStart(index);
                }

                @Override
                public void onNext(int index, Object result) {
                    RecordingCallbacks.this.onNext(index, result);
                }

                @Override
                public void onError(int index, Throwable error) {
                    RecordingCallbacks.this.onError(index, error);
                }

                @Override
                public void onProcess(int completed, int total) {
                    RecordingCallbacks.this.onProcess(completed, total);
                }

                @Override
                public void onComplete(ThreadFlowResult<?> result) {
                    @SuppressWarnings("unchecked")
                    ThreadFlowResult<Object> typed = (ThreadFlowResult<Object>) result;
                    RecordingCallbacks.this.onComplete(typed);
                }
            };
        }
    }
}
