package com.chua.affinity.support;

import com.chua.common.support.concurrent.threadflow.ThreadAffinityProvider;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * {@link ThreadAffinityProvider} 门户测试：只经 SPI 入口断言业务结论。
 *
 * <p>纯函数部分（编号归一化）在任意平台可测；真正绑核 / 解绑只在平台可用时执行，
 * 不可用时按 assume 跳过（计入 skipped，不伪造通过）。</p>
 */
class OpenHftThreadAffinityPortalTest {

    @Test
    void providerIsReachableThroughSpi() {
        ThreadAffinityProvider provider = ServiceProvider.of(ThreadAffinityProvider.class).getPriority();
        assertNotNull(provider, "ThreadAffinityProvider 应能经 SPI 取到三方实现");
    }

    @Test
    void normalizeDropsInvalidAndDuplicates() {
        int[] normalized = OpenHftThreadAffinityProvider.normalize(new int[]{3, 1, 3, -1, 99}, 4);
        assertArrayEquals(new int[]{1, 3}, normalized, "越界 / 负数 / 重复编号应被剔除并升序");
        assertArrayEquals(new int[0], OpenHftThreadAffinityProvider.normalize(null, 4),
                "null 输入应归一为空集");
        assertArrayEquals(new int[0], OpenHftThreadAffinityProvider.normalize(new int[]{0}, 0),
                "处理器数为 0 时应归一为空集");
    }

    @Test
    void bindAndUnbindOnCurrentThreadWhenAvailable() {
        ThreadAffinityProvider provider = ServiceProvider.of(ThreadAffinityProvider.class).getPriority();
        assertNotNull(provider);
        assumeTrue(provider.available(), "当前平台亲和不可用，跳过真绑核断言");

        boolean bound = provider.bindCurrent(new int[]{0});
        assertTrue(bound, "在本机平台绑到 CPU 0 应成功");
        boolean unbound = provider.unbindCurrent();
        assertTrue(unbound, "解绑应恢复 bind 前掩码并返回 true");
        assertFalse(provider.unbindCurrent(), "重复解绑（无保存掩码）应返回 false");
    }

    @Test
    void emptyAndInvalidCpusNeverBind() {
        ThreadAffinityProvider provider = ServiceProvider.of(ThreadAffinityProvider.class).getPriority();
        assertNotNull(provider);
        assertFalse(provider.bindCurrent(new int[0]), "空编号集合不得绑核");
        assertFalse(provider.bindCurrent(null), "null 编号不得绑核");
        assertFalse(provider.unbindCurrent(), "从未绑核时解绑应返回 false");
    }
}
