package com.chua.redis.support.client;

import com.chua.common.support.lang.datasource.kv.KvEngine;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link RedisClient} 的 {@link KvEngine} CAS 门户测试：
 * 经 KvEngine 契约验证 Lua 脚本比较更新的真实语义（真 Redis 实例）。
 *
 * <p><b>门控口径</b>：CAS 语义依赖真实 Redis 服务端 Lua 执行，假客户端验证不了
 * （脚本是否被服务端接受、KEEPTTL 是否生效都只有真链路能断言），故本用例必须连真实例。
 * 用系统属性 {@code kit.redis.url} 给出连接串才运行（同 ValkeyRealProbeTest 的
 * {@code engine.probe.valkey.url} 口径）；无属性自动跳过并在报告里记「未实测」，
 * 不以 assumption 冒充通过。SPI 注册断言不依赖服务端，常跑。</p>
 */
class RedisClientCasTest {

    /** 给出 {@code -Dkit.redis.url=redis://host:port} 时启用真实链路用例。 */
    @EnabledIfSystemProperty(named = "kit.redis.url", matches = ".+")
    static class CasRealChain {

        static RedisClient client() {
            return new RedisClient(System.getProperty("kit.redis.url"));
        }
    }

    @Test
    void spiResolvesRedisClient() {
        assertNotNull(ServiceProvider.of(KvEngine.class).getExtension("redis"),
                "redis KvEngine 必须已注册（本模块索引）");
    }

    @Test
    @EnabledIfSystemProperty(named = "kit.redis.url", matches = ".+")
    void compareAndSetSemantics() {
        KvEngine kv = CasRealChain.client();
        String key = "cas-test:" + System.nanoTime();
        try {
            assertTrue(kv.supportsCompareAndSet());
            assertTrue(kv.supportsTtl());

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
            assertNull(kv.get(key));
        } finally {
            kv.delete(key);
        }
    }
}
