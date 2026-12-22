package com.chua.redis.support.engine;

import com.chua.common.support.lang.datasource.engine.cdc.CdcEngine;
import com.chua.common.support.lang.datasource.engine.cdc.CdcHandler;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Redis keyspace CDC contract tests: Pub/Sub has no resumable server-side position. */
class RedisCdcPortalTest {

    @Test
    void redisCdcDoesNotClaimResumablePosition() throws Exception {
        CdcEngine engine = ServiceProvider.of(CdcEngine.class).getExtension("redis");
        assertTrue(engine instanceof RedisCdcEngine);
        assertEquals("redis-keyspace", engine.kind());
        assertNull(engine.position());
        CdcHandler handler = event -> { };
        assertThrows(IllegalArgumentException.class,
                () -> engine.subscribe("redis://127.0.0.1:6379/0", null, null,
                        Set.of(), "channel:key", handler));
        assertNull(engine.position());
    }

    @Test
    void capabilityRequiresKeyeventChannelAndGenericCommandEvents() {
        assertTrue(RedisCdcEngine.hasKeyeventChannel("EA"));
        assertFalse(RedisCdcEngine.hasKeyeventChannel("g"));
        assertTrue(RedisCdcEngine.databaseOf("redis://127.0.0.1:6379/4") == 4);
        assertTrue(RedisCdcEngine.databaseOf("valkey://127.0.0.1:6379/2") == 2);
        assertTrue(RedisCdcEngine.hasSupportedMutationCategories("EA"));
        assertTrue(RedisCdcEngine.hasSupportedMutationCategories("Eg$hlszxe"));
        assertFalse(RedisCdcEngine.hasSupportedMutationCategories("Egx"),
                "只启用 string/generic/expired 不覆盖 hash/list/set/zset/key miss/eviction");
        assertFalse(RedisCdcEngine.hasSupportedMutationCategories("E"));
    }

    @Test
    void writeOperationsDoNotClaimInsertWithoutOldState() {
        assertEquals("UPDATE", RedisCdcEngine.operationOf("set"));
        assertEquals("UPDATE", RedisCdcEngine.operationOf("hset"));
        assertEquals("DELETE", RedisCdcEngine.operationOf("del"));
        assertEquals("DELETE", RedisCdcEngine.operationOf("expired"));
    }
}
