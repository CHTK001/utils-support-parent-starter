package com.chua.common.support.concurrent.dispatcher;

import com.chua.common.support.concurrent.dispatcher.provider.AbstractDispatcherProvider;
import com.chua.common.support.concurrent.dispatcher.provider.InMemoryDispatcherProvider;
import com.chua.common.support.concurrent.dispatcher.provider.MemoryDispatcherProvider;
import com.chua.common.support.concurrent.dispatcher.provider.WalDispatcherProvider;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link DispatcherProvider} / {@link DispatcherFlow} 门户测试。
 *
 * <p>门户 = {@link DispatcherFlow}（反射扫描 {@code @Subscribe} 自动注册）与
 * {@code ServiceProvider.getNewExtension(name, config)}（三个实现均需
 * {@link DispatcherConfig} 入参，无参 {@code getExtension} 按设计取不到）。
 * 本地内存与 WAL（mmap 落盘）都可离线真实投递。</p>
 */
class DispatcherProviderTest {

    public static class Subscriber {
        public final List<Object> seen = new CopyOnWriteArrayList<>();

        @Subscribe(topic = "orders")
        public void onOrder(String body) {
            seen.add(body);
        }
    }

    private static boolean await(Subscriber s, int count) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (s.seen.size() < count && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        return s.seen.size() >= count;
    }

    private static DispatcherDefinition definition(Subscriber s) throws Exception {
        Method m = Subscriber.class.getMethod("onOrder", String.class);
        return new DispatcherDefinition(s, m, List.of("orders"));
    }

    @Test
    void spiExposesThreeConstructorsAndParameterlessLookupIsEmpty() {
        Set<String> keys = ServiceProvider.of(DispatcherProvider.class).getExtensions();
        assertTrue(keys.contains("MEMORY") && keys.contains("INMEMORY") && keys.contains("WAL"),
                "SPI 应暴露 memory/inmemory/wal，实际 " + keys);
        // 三个实现构造都需 DispatcherConfig：无参取不到属设计口径（有参才命中）
        assertNull(ServiceProvider.of(DispatcherProvider.class).getExtension("memory"),
                "无参 getExtension(memory) 在有参构造下应为 null");
    }

    @Test
    void inmemoryProviderDeliversAndUnsubscribes() throws Exception {
        DispatcherProvider provider = ServiceProvider.of(DispatcherProvider.class)
                .getNewExtension("inmemory", DispatcherConfig.builder().build());
        assertNotNull(provider);
        assertEquals(InMemoryDispatcherProvider.class, provider.getClass());

        Subscriber s = new Subscriber();
        DispatcherDefinition def = definition(s);
        provider.subscribe(def);
        provider.publish("orders", "hello-inmemory");
        assertTrue(await(s, 1), "inmemory 必须真实投递，实际 " + s.seen);
        assertEquals(List.of("hello-inmemory"), s.seen);

        provider.unsubscribe(def);
        provider.publish("orders", "after-unsub");
        Thread.sleep(200);
        assertEquals(List.of("hello-inmemory"), s.seen, "取消订阅后不得再收到消息");

        provider.close();
    }

    @Test
    void memoryProviderDeliversAndUnsubscribes() throws Exception {
        DispatcherProvider provider = ServiceProvider.of(DispatcherProvider.class)
                .getNewExtension("memory", DispatcherConfig.builder().build());
        assertNotNull(provider);
        assertEquals(MemoryDispatcherProvider.class, provider.getClass());

        Subscriber s = new Subscriber();
        DispatcherDefinition def = definition(s);
        provider.subscribe(def);
        provider.publish("orders", "hello-memory");
        assertTrue(await(s, 1), "memory 必须真实投递，实际 " + s.seen);
        assertEquals(List.of("hello-memory"), s.seen);

        provider.unsubscribe(def);
        provider.publish("orders", "after-unsub");
        Thread.sleep(200);
        assertEquals(List.of("hello-memory"), s.seen, "取消订阅后不得再收到消息");

        provider.close();
    }

    @Test
    void walProviderDeliversAndPersistsLog(@TempDir Path dir) throws Exception {
        DispatcherProvider provider = ServiceProvider.of(DispatcherProvider.class)
                .getNewExtension("wal", DispatcherConfig.builder().dataPath(dir.toString()).build());
        assertNotNull(provider);
        assertEquals(WalDispatcherProvider.class, provider.getClass());

        Subscriber s = new Subscriber();
        DispatcherDefinition def = definition(s);
        provider.subscribe(def);
        provider.publish("orders", "hello-wal");
        assertTrue(await(s, 1), "WAL 必须真实投递，实际 " + s.seen);
        assertEquals(List.of("hello-wal"), s.seen);

        Path log = dir.resolve("wal-orders.log");
        assertTrue(Files.exists(log), "WAL 必须把消息落盘为 wal-<topic>.log");
        assertTrue(Files.size(log) > 0, "WAL 文件必须非空");

        provider.unsubscribe(def);
        provider.close();
        // Windows 下 mmap 映射由 close 释放（WalLog.close）；@TempDir 清理在映射释放后才删得动，
        // 这里等文件可删后再让框架收尾，避免 AccessDenied 把断言通过的用例判红。
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            try {
                Files.deleteIfExists(log);
                break;
            } catch (Exception ignored) {
                Thread.sleep(50);
            }
        }
    }

    @Test
    void flowRoutesPublishAndUnregisterStopsDelivery() throws Exception {
        class FlowSubscriber {
            public final List<String> seen = new CopyOnWriteArrayList<>();

            @Subscribe(topic = "orders")
            public void onOrder(String body) {
                seen.add(body);
            }

            @Subscribe(topic = "payments", type = "memory")
            public void onPayment(String body) {
                seen.add("pay:" + body);
            }
        }
        FlowSubscriber s = new FlowSubscriber();
        DispatcherFlow flow = new DispatcherFlow();
        try {
            assertEquals(2, flow.register(s).size(), "两个 @Subscribe 方法都应注册成定义");
            flow.publish("orders", "o1");
            flow.publish("payments", "p1");
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (s.seen.size() < 2 && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            assertTrue(s.seen.size() >= 2, "默认 memory 路由必须投递两条，实际 " + s.seen);

            flow.unregister(s);
            flow.publish("orders", "o2");
            Thread.sleep(200);
            assertFalse(s.seen.contains("o2"), "卸载后不得再收到消息，实际 " + s.seen);
        } finally {
            flow.close();
        }
    }
}
