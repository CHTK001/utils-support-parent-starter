package com.chua.rocksdb.support.engine;

import com.chua.common.support.lang.datasource.kv.KvEngine;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link KvEngine} 门户测试：rocksdb 实现的真实落盘往返。
 *
 * <p>门户入口 = SPI 按名取实现（{@code rocksdb}，需构造参数的带参口径：
 * 直接 {@code new RocksDbEngine().addDataSource("default", path)} 后以
 * {@link KvEngine} 契约使用，与 {@code RocksDbSeriesEngine} 的内部用法一致）。
 * 断言落在业务结论上：注册表、put/get/contains 真实读回、incr 从 0 累加、
 * 前缀查询命中、delete 后读不到、未知实现回 null。</p>
 *
 * <p>注：单数据源时默认解析走唯一实例（{@code currentDB} 的 size==1 分支），
 * 故测试只注册一个 {@code default} 数据源，不得多数据源混用。</p>
 */
class KvEngineTest {

    @Test
    void rocksdbIsRegistered() {
        Set<String> names = ServiceProvider.of(KvEngine.class).getExtensions();
        assertTrue(names.contains("ROCKSDB"), "注册表必须含 ROCKSDB，实际 " + names);
        RocksDbEngine engine = new RocksDbEngine();
        assertEquals(RocksDbEngine.class, engine.getClass());
        assertNull(ServiceProvider.of(KvEngine.class).getExtension("no-such-kv"),
                "未知实现必须返回 null");
    }

    @Test
    void putGetIncrPrefixDeleteRoundTrip(@TempDir Path dir) throws Exception {
        RocksDbEngine engine = new RocksDbEngine();
        engine.addDataSource("default", dir.toString());
        KvEngine kv = engine;
        kv.put("user:1", "Tom");
        assertEquals("Tom", kv.get("user:1"), "写入必须真实落盘读回");
        assertTrue(kv.containsKey("user:1"));
        assertEquals(1L, kv.incr("count"), "incr 新键必须从 0 加到 1");
        assertEquals(2L, kv.incr("count"), "incr 第二击必须为 2");
        assertEquals("2", kv.get("count"), "incr 后读数必须与返回值一致");
        assertEquals(Map.of("user:1", "Tom"), kv.findAllByPrefix("user:"),
                "前缀查询必须只命中 user: 前缀的键");
        assertTrue(kv.delete("user:1"), "删除已存在的键必须返回 true");
        assertNull(kv.get("user:1"), "删除后读不到");
        assertEquals(false, kv.delete("user:1"), "删除不存在的键必须返回 false");
        engine.close();
    }

    @Test
    void ttlAndCasSemantics(@TempDir Path dir) throws Exception {
        RocksDbEngine engine = new RocksDbEngine();
        engine.addDataSource("default", dir.toString());
        KvEngine kv = engine;
        try {
            assertTrue(kv.supportsTtl());
            assertTrue(kv.supportsCompareAndSet());

            kv.put("nottl", "hello");
            assertEquals(-1L, kv.ttl("nottl"), "永不过期键回 -1");
            assertEquals(-2L, kv.ttl("missing"), "不存在键回 -2");

            kv.put("short", "v", java.time.Duration.ofMillis(80));
            Thread.sleep(160);
            assertNull(kv.get("short"), "过期键读不到");
            assertEquals(-2L, kv.ttl("short"));

            kv.expire("nottl", 3600);
            long remain = kv.ttl("nottl");
            assertTrue(remain > 3500 && remain <= 3600, "expire 后剩余应近 3600，实际 " + remain);

            assertThrows(IllegalArgumentException.class,
                    () -> kv.compareAndSet("cas", null, "v1", null));
            assertTrue(kv.compareAndSet("cas", null, "v1", java.time.Duration.ofHours(1)));
            assertFalse(kv.compareAndSet("cas", null, "v2", java.time.Duration.ofHours(1)));
            assertEquals("v1", kv.get("cas"));
            assertTrue(kv.compareAndSet("cas", "v1", "v2", null));
            assertTrue(kv.ttl("cas") > 3500, "ttl=null 更新应保留过期");
            assertFalse(kv.compareAndSet("cas", "wrong", null, null));
            assertTrue(kv.compareAndSet("cas", "v2", null, null));
            assertNull(kv.get("cas"));

            kv.put("cnt", "10", java.time.Duration.ofHours(1));
            assertEquals(11L, kv.incr("cnt"));
            assertTrue(kv.ttl("cnt") > 3500, "incr 应保留既有 TTL");
        } finally {
            engine.close();
        }
    }
}
