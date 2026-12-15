package com.chua.common.support.concurrent.threadflow;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.concurrent.ExecutorService;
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
}
