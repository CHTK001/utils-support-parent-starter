package com.chua.redis.support.stream;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.stream.change.StreamChangeSource;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Redis Streams portal tests without requiring a live Redis server. */
class RedisStreamChangePortalTest {

    @Test
    void spiConstructsRedisStreamSourceWithoutConnecting() {
        StreamChangeSource source = ServiceProvider.of(StreamChangeSource.class).getNewExtension(
                "redis-stream", "redis://127.0.0.1:6379/4", "events", null, null);
        assertEquals("redis-stream", source.type());
        assertFalse(source.isRunning());
        assertEquals(null, source.currentPosition());
        source.close();
    }

    @Test
    void seedPositionRequiresARealRedisStreamId() {
        RedisStreamChangeSource source = new RedisStreamChangeSource(
                "redis://127.0.0.1:6379/0", "events", null, "consumer");
        assertThrows(IllegalArgumentException.class, () -> source.seedPosition("$"));
        assertThrows(IllegalArgumentException.class, () -> source.seedPosition("not-an-id"));
        source.seedPosition("1710000000000-3");
        assertEquals(null, source.currentPosition());
        source.close();
    }
}
