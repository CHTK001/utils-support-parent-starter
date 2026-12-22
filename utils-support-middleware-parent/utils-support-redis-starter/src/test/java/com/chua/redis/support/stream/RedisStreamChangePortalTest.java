package com.chua.redis.support.stream;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.stream.change.StreamChangeSource;
import com.chua.redis.support.client.RedisUri;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.StreamEntryID;
import redis.clients.jedis.params.XAddParams;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Redis Streams portal tests without requiring a live Redis server. */
class RedisStreamChangePortalTest {

    private static String redisUri() {
        return System.getProperty("stream.probe.redis.url");
    }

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

    @Test
    void realRedisXreadResumesAndReportsTrimmedPosition() throws Exception {
        Assumptions.assumeTrue(redisUri() != null && !redisUri().isBlank(),
                "set -Dstream.probe.redis.url to run real Redis Streams validation");
        String uri = redisUri();
        String stream = streamName("xread");
        StreamEntryID first;
        try (Jedis jedis = RedisUri.of(uri).connect()) {
            first = jedis.xadd(stream, XAddParams.xAddParams(), Map.of("n", "first"));
            jedis.xadd(stream, XAddParams.xAddParams(), Map.of("n", "second"));
        }
        RedisStreamChangeSource source = new RedisStreamChangeSource(uri, stream, null, null);
        source.seedPosition(first.toString());
        CountDownLatch delivered = new CountDownLatch(1);
        AtomicReference<String> id = new AtomicReference<>();
        source.start(event -> {
            id.set(event.id());
            delivered.countDown();
        });
        try {
            assertTrue(delivered.await(5, TimeUnit.SECONDS), "XREAD must deliver the entry after the seeded id");
            long positionDeadline = System.currentTimeMillis() + 5_000;
            while (!id.get().equals(source.currentPosition()) && System.currentTimeMillis() < positionDeadline) {
                Thread.sleep(20);
            }
            assertEquals(id.get(), source.currentPosition(), "position must advance to the delivered id");
            try (Jedis jedis = RedisUri.of(uri).connect()) {
                jedis.xadd(stream, XAddParams.xAddParams(), Map.of("n", "trimmed"));
                jedis.xtrim(stream, 1, true);
                jedis.xadd(stream, XAddParams.xAddParams(), Map.of("n", "retained"));
            }
            String retainedPosition;
            try (Jedis jedis = RedisUri.of(uri).connect()) {
                retainedPosition = jedis.xrange(stream, new StreamEntryID("0-0"), StreamEntryID.MAXIMUM_ID, 1)
                        .get(0).getID().toString();
            }
            source.close();
            RedisStreamChangeSource resumed = new RedisStreamChangeSource(uri, stream, null, "resume-reader");
            resumed.seedPosition(retainedPosition);
            CountDownLatch retained = new CountDownLatch(1);
            resumed.start(event -> {
                if ("retained".equals(event.fields().get("n"))) {
                    retained.countDown();
                }
            });
            try {
                assertTrue(retained.await(5, TimeUnit.SECONDS), "XREAD must continue after a retained stream id");
            } finally {
                resumed.close();
            }
        } finally {
            source.close();
            try (Jedis jedis = RedisUri.of(uri).connect()) {
                jedis.del(stream);
            }
        }
    }

    @Test
    void realRedisGroupAcknowledgesAndReclaimsPendingMessage() throws Exception {
        Assumptions.assumeTrue(redisUri() != null && !redisUri().isBlank(),
                "set -Dstream.probe.redis.url to run real Redis Streams validation");
        String uri = redisUri();
        String stream = streamName("group");
        String group = "group-" + UUID.randomUUID();
        String firstId;
        try (Jedis jedis = RedisUri.of(uri).connect()) {
            firstId = jedis.xadd(stream, XAddParams.xAddParams(), Map.of("n", "retry-me")).toString();
        }
        RedisStreamChangeSource first = new RedisStreamChangeSource(uri, stream, group, "consumer-a", 10, 500);
        CountDownLatch failedDelivery = new CountDownLatch(1);
        first.start(event -> {
            failedDelivery.countDown();
            throw new IllegalStateException("leave pending for reclaim probe");
        });
        try {
            assertTrue(failedDelivery.await(5, TimeUnit.SECONDS));
            try (Jedis jedis = RedisUri.of(uri).connect()) {
                assertEquals(1L, jedis.xpending(stream, group).getTotal());
            }
        } finally {
            first.close();
        }
        RedisStreamChangeSource second = new RedisStreamChangeSource(uri, stream, group, "consumer-b", 10, 500);
        CountDownLatch reclaimed = new CountDownLatch(1);
        second.start(event -> {
            if (firstId.equals(event.id())) {
                reclaimed.countDown();
            }
        });
        try {
            assertTrue(reclaimed.await(40, TimeUnit.SECONDS), "XAUTOCLAIM must reclaim stale PEL entry");
            try (Jedis jedis = RedisUri.of(uri).connect()) {
                assertEquals(0L, jedis.xpending(stream, group).getTotal(), "successful retry must ACK the entry");
            }
            assertEquals(firstId, second.currentPosition());
        } finally {
            second.close();
            try (Jedis jedis = RedisUri.of(uri).connect()) {
                jedis.xgroupDestroy(stream, group);
                jedis.del(stream);
            }
        }
    }

    @Test
    void realRedisStartsFromEarliestWhenNoPositionSeeded() throws Exception {
        Assumptions.assumeTrue(redisUri() != null && !redisUri().isBlank(),
                "set -Dstream.probe.redis.url to run real Redis Streams validation");
        String uri = redisUri();

        String plainStream = streamName("noseed-plain");
        try (Jedis jedis = RedisUri.of(uri).connect()) {
            jedis.xadd(plainStream, XAddParams.xAddParams(), Map.of("n", "p1"));
            jedis.xadd(plainStream, XAddParams.xAddParams(), Map.of("n", "p2"));
        }
        RedisStreamChangeSource plain = new RedisStreamChangeSource(uri, plainStream, null, null, 10, 300);
        CountDownLatch plainDelivered = new CountDownLatch(2);
        AtomicReference<String> plainError = new AtomicReference<>();
        plain.start(new com.chua.common.support.stream.change.StreamChangeListener() {
            @Override
            public void onChange(com.chua.common.support.stream.change.StreamChangeEvent event) {
                plainDelivered.countDown();
            }

            @Override
            public void onError(Throwable error) {
                plainError.compareAndSet(null, String.valueOf(error));
            }
        });
        try {
            assertTrue(plainDelivered.await(10, TimeUnit.SECONDS),
                    "XREAD without a seeded position must start at the earliest retained entry, error=" + plainError.get());
            assertEquals(null, plainError.get());
        } finally {
            plain.close();
            try (Jedis jedis = RedisUri.of(uri).connect()) {
                jedis.del(plainStream);
            }
        }

        String groupStream = streamName("noseed-group");
        String group = "group-" + UUID.randomUUID();
        try (Jedis jedis = RedisUri.of(uri).connect()) {
            jedis.xadd(groupStream, XAddParams.xAddParams(), Map.of("n", "g1"));
        }
        RedisStreamChangeSource grouped = new RedisStreamChangeSource(uri, groupStream, group, "consumer-a", 10, 300);
        CountDownLatch groupedDelivered = new CountDownLatch(1);
        AtomicReference<String> groupedError = new AtomicReference<>();
        grouped.start(new com.chua.common.support.stream.change.StreamChangeListener() {
            @Override
            public void onChange(com.chua.common.support.stream.change.StreamChangeEvent event) {
                groupedDelivered.countDown();
            }

            @Override
            public void onError(Throwable error) {
                groupedError.compareAndSet(null, String.valueOf(error));
            }
        });
        try {
            assertTrue(groupedDelivered.await(10, TimeUnit.SECONDS),
                    "XGROUP CREATE without a seeded position must start at 0-0, error=" + groupedError.get());
            assertEquals(null, groupedError.get());
            try (Jedis jedis = RedisUri.of(uri).connect()) {
                assertEquals(0L, jedis.xpending(groupStream, group).getTotal(), "delivered entry must be ACKed");
            }
        } finally {
            grouped.close();
            try (Jedis jedis = RedisUri.of(uri).connect()) {
                jedis.xgroupDestroy(groupStream, group);
                jedis.del(groupStream);
            }
        }
    }

    private static String streamName(String suffix) {
        return "accept:redis-stream:" + suffix + ":" + UUID.randomUUID();
    }
}
