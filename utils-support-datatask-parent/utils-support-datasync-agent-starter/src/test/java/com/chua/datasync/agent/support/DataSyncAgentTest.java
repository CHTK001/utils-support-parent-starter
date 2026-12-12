package com.chua.datasync.agent.support;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link DataSyncAgent} 门户测试：注册目录与带参取用口径。
 *
 * <p>门户入口 = SPI 注册目录核对。三个实现（defaultwebsocket/defaulthttp/
 * metrics）均只有带参构造 {@code (agentId, serverUrl)} /
 * {@code (agentId, metricsService, intervalMs)}、无无参构造，按 SPI 两种
 * 形态口径：无参 {@code getExtension}/无参 {@code getNewExtension} 恒为
 * {@code null} 是带参设计而不是缺陷，门户断言落在「目录可列举」上，
 * 实例生命周期须由宿主带参构造。探针实测注册表含三名、空名与按名无参
 * 取用均为 {@code null}。</p>
 */
class DataSyncAgentTest {

    @Test
    void agentProvidersAreRegistered() {
        Set<String> names = ServiceProvider.of(DataSyncAgent.class).getExtensions();
        assertTrue(names.contains("DEFAULTWEBSOCKET"),
                "注册表必须含 DEFAULTWEBSOCKET，实际 " + names);
        assertTrue(names.contains("DEFAULTHTTP"),
                "注册表必须含 DEFAULTHTTP，实际 " + names);
        assertTrue(names.contains("METRICS"), "注册表必须含 METRICS，实际 " + names);
    }

    @Test
    void noArgLookupIsNullByDesign() {
        // 带参实现无无参构造：无参取用恒 null 是设计，目录可列举才是门户契约。
        Object empty = ServiceProvider.of(DataSyncAgent.class).getNewExtension("");
        assertNull(empty, "多实现无默认+带参构造时空名无参取用必须为 null（带参设计）");
        Object metrics = ServiceProvider.of(DataSyncAgent.class).getNewExtension("metrics");
        assertNull(metrics, "带参实现的无参取用必须为 null（须宿主带参构造）");
        assertNotNull(ServiceProvider.of(DataSyncAgent.class).getExtensions(),
                "注册目录必须可列举");
    }
}
