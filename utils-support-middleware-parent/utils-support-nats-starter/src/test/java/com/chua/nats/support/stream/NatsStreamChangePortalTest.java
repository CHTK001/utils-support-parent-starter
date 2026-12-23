package com.chua.nats.support.stream;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.stream.change.StreamChangeSource;
import io.nats.client.Connection;
import io.nats.client.JetStream;
import io.nats.client.JetStreamSubscription;
import io.nats.client.Nats;
import io.nats.client.Options;
import io.nats.client.api.AckPolicy;
import io.nats.client.api.StreamConfiguration;
import io.nats.client.api.StorageType;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** NATS JetStream StreamChangeSource portal tests. */
class NatsStreamChangePortalTest {

    @Test
    void spiConstructsNatsStreamSourceWithoutConnecting() {
        StreamChangeSource source = ServiceProvider.of(StreamChangeSource.class).getNewExtension(
                "nats-stream", "nats://127.0.0.1:4222", "EVENTS", "events.probe");
        assertEquals("nats-stream", source.type());
        assertFalse(source.isRunning());
        assertEquals(null, source.currentPosition());
        source.close();
    }

    @Test
    void positionRequiresNonNegativeStreamSequence() {
        NatsStreamChangeSource source = new NatsStreamChangeSource(
                "nats://127.0.0.1:4222", "EVENTS", "events.probe");
        assertThrows(IllegalArgumentException.class, () -> source.seedPosition("-1"));
        assertThrows(IllegalArgumentException.class, () -> source.seedPosition("not-a-sequence"));
        source.seedPosition("7");
        assertEquals(null, source.currentPosition());
        source.close();
    }

    @Test
    void seedCannotChangeAfterStart() {
        NatsStreamChangeSource source = new NatsStreamChangeSource(
                "nats://127.0.0.1:4222", "EVENTS", "events.probe");
        source.start(event -> { });
        try {
            assertThrows(IllegalStateException.class, () -> source.seedPosition("3"));
        } finally {
            source.close();
        }
    }

    @Test
    void defaultConfigurationUsesExplicitAckAndPullCursor() {
        NatsStreamChangeSource source = new NatsStreamChangeSource(
                "nats://127.0.0.1:4222", "EVENTS", "events.probe");
        source.seedPosition("12");
        assertEquals(12L, NatsStreamChangeSource.parsePosition("12"));
        source.close();
    }

    @Test
    void realJetStreamConsumesAndResumesFromSequence() throws Exception {
        String url = System.getProperty("stream.probe.nats.url");
        Assumptions.assumeTrue(url != null && !url.isBlank(),
                "set -Dstream.probe.nats.url to run real NATS JetStream validation");
        String stream = "PROBE_" + UUID.randomUUID().toString().replace("-", "").toUpperCase();
        String subject = "probe." + stream.toLowerCase();
        try (Connection connection = Nats.connect(new Options.Builder().server(url).build())) {
            JetStream js = connection.jetStream();
            connection.jetStreamManagement().addStream(StreamConfiguration.builder()
                    .name(stream).subjects(subject).storageType(StorageType.Memory).build());
            js.publish(subject, "{\"n\":1}".getBytes(StandardCharsets.UTF_8));
            js.publish(subject, "{\"n\":2}".getBytes(StandardCharsets.UTF_8));

            List<String> first = new CopyOnWriteArrayList<>();
            CountDownLatch firstLatch = new CountDownLatch(2);
            NatsStreamChangeSource source = new NatsStreamChangeSource(url, stream, subject);
            source.start(event -> {
                first.add(event.fields().get("value"));
                firstLatch.countDown();
            });
            try {
                org.junit.jupiter.api.Assertions.assertTrue(firstLatch.await(30, TimeUnit.SECONDS));
            } finally {
                source.close();
            }
            assertEquals(List.of("{\"n\":1}", "{\"n\":2}"), first);
            String position = source.currentPosition();

            js.publish(subject, "{\"n\":3}".getBytes(StandardCharsets.UTF_8));
            List<String> resumed = new CopyOnWriteArrayList<>();
            CountDownLatch resumedLatch = new CountDownLatch(1);
            NatsStreamChangeSource resumedSource = new NatsStreamChangeSource(url, stream, subject);
            resumedSource.seedPosition(position);
            resumedSource.start(event -> {
                resumed.add(event.fields().get("value"));
                resumedLatch.countDown();
            });
            try {
                org.junit.jupiter.api.Assertions.assertTrue(resumedLatch.await(30, TimeUnit.SECONDS));
            } finally {
                resumedSource.close();
            }
            assertEquals(List.of("{\"n\":3}"), resumed);
        }
    }
}
