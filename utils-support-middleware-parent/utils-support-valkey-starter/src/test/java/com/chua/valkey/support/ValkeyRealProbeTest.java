package com.chua.valkey.support;

import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.kv.KvEngine;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.valkey.support.client.ValkeyClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Valkey 真实链路探针（200.200 Docker valkey:8）：同步 KvEngine + Lettuce 响应式 + Engine store/query。
 *
 * <p>启用条件：系统属性 {@code engine.probe.valkey.url} 给出连接串才运行；
 * 无凭据自动跳过、不误报通过。用完清理测试键。</p>
 */
@EnabledIfSystemProperty(named = "engine.probe.valkey.url", matches = ".+")
class ValkeyRealProbeTest {

    private ValkeyClient client() {
        return new ValkeyClient(System.getProperty("engine.probe.valkey.url"));
    }

    @Test
    void kvEngineSyncRoundTrip() {
        try (ValkeyClient kv = client()) {
            kv.delete("probe:k1");
            kv.put("probe:k1", "v1");
            assertEquals("v1", kv.get("probe:k1"));
            assertTrue(kv.containsKey("probe:k1"));
            assertEquals(1L, kv.incr("probe:cnt"));
            assertEquals(2L, kv.incr("probe:cnt"));
            kv.put("probe:k2", "v2", Duration.ofHours(1));
            assertEquals("v2", kv.get("probe:k2"));
            Map<String, String> pref = kv.findAllByPrefix("probe:");
            assertTrue(pref.containsKey("probe:k1"), pref.toString());
            assertTrue(kv.delete("probe:k1"));
            assertFalse(kv.containsKey("probe:k1"));
            kv.delete("probe:k2");
            kv.delete("probe:cnt");
        }
    }

    @Test
    void kvEngineCompareAndSet() {
        // CAS 继承自 RedisClient 的 Lua 脚本（Valkey 服务端同源 EVAL），真链路断言业务结论
        try (ValkeyClient kv = client()) {
            String key = "probe:cas";
            kv.delete(key);
            assertTrue(kv.supportsCompareAndSet());
            assertThrows(IllegalArgumentException.class,
                    () -> kv.compareAndSet(key, null, "v1", null));
            assertTrue(kv.compareAndSet(key, null, "v1", Duration.ofHours(1)));
            assertEquals("v1", kv.get(key));
            assertFalse(kv.compareAndSet(key, null, "v2", Duration.ofHours(1)));
            assertEquals("v1", kv.get(key));
            assertFalse(kv.compareAndSet(key, "wrong", "v2", null));
            assertTrue(kv.compareAndSet(key, "v1", "v2", null));
            assertEquals("v2", kv.get(key));
            long remain = kv.ttl(key);
            assertTrue(remain > 3500 && remain <= 3600,
                    "ttl=null 更新应保留原过期（KEEPTTL），实际 " + remain);
            assertFalse(kv.compareAndSet(key, "wrong", null, null));
            assertTrue(kv.compareAndSet(key, "v2", null, null));
            assertFalse(kv.containsKey(key));
        }
    }

    @Test
    void reactiveRoundTrip() {
        try (ValkeyClient kv = client()) {
            kv.reactiveSet("probe:r1", "rv").block(Duration.ofSeconds(10));
            String v = kv.reactiveGet("probe:r1").block(Duration.ofSeconds(10));
            assertEquals("rv", v);
            kv.delete("probe:r1");
        }
    }

    @Test
    void engineStoreQueryCount() {
        Engine engine = Engine.create("valkey");
        assertNotNull(engine);
        // 经 SPI 便捷方法注册（无口令容器），store 写入 hash，query 走扫描回退
        ((com.chua.redis.support.engine.RedisEngine) engine).addDataSource(
                "default", System.getProperty("engine.probe.valkey.host", "192.168.200.200"),
                Integer.parseInt(System.getProperty("engine.probe.valkey.port", "6381")));
        engine.store("probe_item", java.util.List.of(new Item(1L, "张三"), new Item(2L, "李四")));
        assertEquals(2, engine.query(Item.class).list().size());
        assertEquals(2L, engine.count(engine.query(Item.class)));
    }

    @com.chua.datasource.support.annotation.TableName("probe_item")
    public static class Item {
        private Long id;
        private String name;
        public Item() {}
        public Item(Long id, String name) { this.id = id; this.name = name; }
        public Long getId() { return id; }
        public String getName() { return name; }
    }
}
