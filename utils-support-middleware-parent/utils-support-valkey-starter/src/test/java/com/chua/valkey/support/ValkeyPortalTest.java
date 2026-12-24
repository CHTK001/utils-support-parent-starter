package com.chua.valkey.support;

import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.kv.KvEngine;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.stream.change.StreamChangeSource;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Valkey 门户测试（无服务端契约部分）：SPI 注册与 Client 构造。
 *
 * <p>门户口径：调用方只经 {@code Engine.create / ServiceProvider.of(KvEngine.class)}
 * 取实现；真实读写在 {@code ValkeyRealProbeTest}（系统属性门控）。</p>
 */
class ValkeyPortalTest {

    @Test
    void spiResolvesValkeyEngineAndKv() {
        Engine engine = Engine.create("valkey");
        assertNotNull(engine, "valkey Engine 必须已注册");
        assertEquals("ValkeyEngine", engine.getClass().getSimpleName());

        KvEngine kv = ServiceProvider.of(KvEngine.class).getExtension("valkey");
        assertNotNull(kv, "valkey KvEngine 必须已注册");
        assertEquals("ValkeyClient", kv.getClass().getSimpleName());

        StreamChangeSource stream = ServiceProvider.of(StreamChangeSource.class).getNewExtension(
                "valkey-stream", "valkey://127.0.0.1:6379/3", "events", null, null);
        assertNotNull(stream, "valkey-stream 必须已注册");
        assertEquals("valkey-stream", stream.type());
        assertFalse(stream.isRunning());
        assertEquals(null, stream.currentPosition());
        stream.close();
    }

    @Test
    void clientRejectsEmptyUrlAndInvalidCasArguments() {
        assertThrows(IllegalArgumentException.class,
                () -> new com.chua.valkey.support.client.ValkeyClient(""),
                "空连接串应在构造期被拒绝");

        com.chua.valkey.support.client.ValkeyClient client =
                new com.chua.valkey.support.client.ValkeyClient("redis://127.0.0.1:6399");
        assertThrows(IllegalArgumentException.class,
                () -> client.compareAndSet(null, null, "v", null),
                "空键 CAS 应在本地校验即拒绝");
        assertThrows(IllegalArgumentException.class,
                () -> client.compareAndSet("k", null, "v", null),
                "条件创建缺过期时长应在本地校验即拒绝");
        client.close();
    }

    @Test
    void engineDeclaresNoSharding() {
        Engine engine = Engine.create("valkey");
        assertNotNull(engine);
        assertFalse(engine.supportsSharding(), "Valkey 引擎未实现分表");
        assertThrowsUnsupported(engine);
    }

    private void assertThrowsUnsupported(Engine engine) {
        try {
            engine.registerShardRule(com.chua.common.support.lang.datasource.engine.ShardRule.daily("x", "ingest_time"));
            throw new AssertionError("未实现分表的引擎必须拒绝注册");
        } catch (UnsupportedOperationException expected) {
            assertTrue(expected.getMessage().contains("不支持"), expected.getMessage());
        }
    }
}
