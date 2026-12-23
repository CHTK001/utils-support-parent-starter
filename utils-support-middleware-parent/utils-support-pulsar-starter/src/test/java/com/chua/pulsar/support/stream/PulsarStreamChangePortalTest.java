package com.chua.pulsar.support.stream;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.stream.change.StreamChangeEvent;
import com.chua.common.support.stream.change.StreamChangeSource;
import org.apache.pulsar.client.api.Message;
import org.apache.pulsar.client.api.MessageId;
import org.apache.pulsar.client.api.Producer;
import org.apache.pulsar.client.api.PulsarClient;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pulsar StreamChangeSource portal tests; real broker cases gate on -Dstream.probe.pulsar.url. */
class PulsarStreamChangePortalTest {

    private static String pulsarUrl() {
        return System.getProperty("stream.probe.pulsar.url");
    }

    @Test
    void spiConstructsPulsarStreamSourceWithoutConnecting() {
        StreamChangeSource source = ServiceProvider.of(StreamChangeSource.class).getNewExtension(
                "pulsar-stream", "pulsar://127.0.0.1:6650", "persistent://public/default/events");
        assertEquals("pulsar-stream", source.type());
        assertFalse(source.isRunning());
        assertEquals(null, source.currentPosition());
        source.close();
    }

    @Test
    void seedPositionRequiresBase64MessageId() {
        PulsarStreamChangeSource source = new PulsarStreamChangeSource(
                "pulsar://127.0.0.1:6650", "persistent://public/default/events");
        assertThrows(IllegalArgumentException.class, () -> source.seedPosition("earliest"));
        assertThrows(IllegalArgumentException.class, () -> source.seedPosition("not-base64!!!"));
        source.seedPosition(PulsarStreamChangeSource.encode(MessageId.earliest));
        assertEquals(null, source.currentPosition());
        source.close();
    }

    @Test
    void seedPositionCannotChangeAfterStart() {
        PulsarStreamChangeSource source = new PulsarStreamChangeSource(
                "pulsar://127.0.0.1:6650", "persistent://public/default/events");
        source.start(event -> { });
        try {
            assertThrows(IllegalStateException.class,
                    () -> source.seedPosition(PulsarStreamChangeSource.encode(MessageId.earliest)));
        } finally {
            source.close();
        }
    }

    @Test
    void failedDeliveryDoesNotAdvancePosition() {
        PulsarStreamChangeSource source = new PulsarStreamChangeSource(
                "pulsar://127.0.0.1:6650", "persistent://public/default/events");
        List<MessageId> ids = List.of(MessageId.earliest, MessageId.latest);
        List<byte[]> payloads = List.of(
                "ok".getBytes(StandardCharsets.UTF_8), "boom".getBytes(StandardCharsets.UTF_8));
        java.util.Iterator<Message<byte[]>> polls = List.of(
                stubMessage(ids.get(0), payloads.get(0)),
                stubMessage(ids.get(1), payloads.get(1))).iterator();

        List<String> handled = new ArrayList<>();
        AtomicInteger failures = new AtomicInteger();
        source.startForTest(() -> polls.hasNext() ? polls.next() : null, event -> {
            handled.add(event.id());
            if ("boom".equals(event.fields().get("value"))) {
                failures.incrementAndGet();
                source.close();
                throw new IllegalStateException("handler failure");
            }
        });

        assertEquals(List.of(PulsarStreamChangeSource.encode(ids.get(0)),
                PulsarStreamChangeSource.encode(ids.get(1))), handled);
        assertEquals(1, failures.get());
        assertEquals(PulsarStreamChangeSource.encode(ids.get(0)), source.currentPosition(),
                "a failed delivery must not advance the cursor");
    }

    @Test
    void successfulDeliveryAdvancesPosition() {
        PulsarStreamChangeSource source = new PulsarStreamChangeSource(
                "pulsar://127.0.0.1:6650", "persistent://public/default/events");
        java.util.Iterator<Message<byte[]>> polls = List.of(
                stubMessage(MessageId.earliest, "ok".getBytes(StandardCharsets.UTF_8))).iterator();
        List<StreamChangeEvent> received = new ArrayList<>();
        source.startForTest(() -> polls.hasNext() ? polls.next() : null, event -> {
            received.add(event);
            source.close();
        });

        assertEquals(1, received.size());
        assertEquals("ok", received.get(0).fields().get("value"));
        assertEquals(PulsarStreamChangeSource.encode(MessageId.earliest), source.currentPosition());
    }

    @Test
    void realPulsarConsumesAndResumesFromSeed() throws Exception {
        Assumptions.assumeTrue(pulsarUrl() != null && !pulsarUrl().isBlank(),
                "set -Dstream.probe.pulsar.url to run real Pulsar validation");
        String serviceUrl = pulsarUrl();
        String topic = "persistent://public/default/probe-stream-" + UUID.randomUUID();
        try (PulsarClient client = PulsarClient.builder().serviceUrl(serviceUrl).build();
             Producer<byte[]> producer = client.newProducer(org.apache.pulsar.client.api.Schema.BYTES)
                     .topic(topic).create()) {
            producer.send("{\"n\":1}".getBytes(StandardCharsets.UTF_8));
            producer.send("{\"n\":2}".getBytes(StandardCharsets.UTF_8));

            List<StreamChangeEvent> first = new CopyOnWriteArrayList<>();
            java.util.concurrent.atomic.AtomicReference<String> firstPosition = new java.util.concurrent.atomic.AtomicReference<>();
            CountDownLatch firstLatch = new CountDownLatch(2);
            PulsarStreamChangeSource source = new PulsarStreamChangeSource(serviceUrl, topic);
            source.start(event -> {
                first.add(event);
                firstPosition.set(event.id());
                firstLatch.countDown();
            });
            try {
                assertTrue(firstLatch.await(30, TimeUnit.SECONDS), "expected first batch, got " + first);
            } finally {
                source.close();
            }
            assertEquals(2, first.size());
            assertEquals("{\"n\":1}", first.get(0).fields().get("value"));
            String cursor = firstPosition.get();

            producer.send("{\"n\":3}".getBytes(StandardCharsets.UTF_8));
            List<StreamChangeEvent> second = new CopyOnWriteArrayList<>();
            CountDownLatch secondLatch = new CountDownLatch(1);
            PulsarStreamChangeSource resumed = new PulsarStreamChangeSource(serviceUrl, topic);
            resumed.seedPosition(cursor);
            resumed.start(event -> {
                second.add(event);
                secondLatch.countDown();
            });
            try {
                assertTrue(secondLatch.await(30, TimeUnit.SECONDS), "expected resumed event, got " + second);
            } finally {
                resumed.close();
            }
            assertEquals(1, second.size(), "resume from seed must not redeliver earlier messages: " + second);
            assertEquals("{\"n\":3}", second.get(0).fields().get("value"));
        }
    }

    private static Message<byte[]> stubMessage(MessageId id, byte[] data) {
        return new Message<>() {
            @Override public MessageId getMessageId() { return id; }
            @Override public byte[] getData() { return data; }
            @Override public byte[] getValue() { return data; }
            @Override public int size() { return data.length; }
            @Override public boolean hasIndex() { return false; }
            @Override public java.util.Optional<Long> getIndex() { return java.util.Optional.empty(); }
            @Override public long getPublishTime() { return System.currentTimeMillis(); }
            @Override public long getEventTime() { return 0; }
            @Override public long getSequenceId() { return 0; }
            @Override public String getProducerName() { return "stub"; }
            @Override public boolean hasKey() { return false; }
            @Override public String getKey() { return ""; }
            @Override public boolean hasBase64EncodedKey() { return false; }
            @Override public byte[] getKeyBytes() { return new byte[0]; }
            @Override public boolean hasOrderingKey() { return false; }
            @Override public byte[] getOrderingKey() { return new byte[0]; }
            @Override public String getTopicName() { return "persistent://public/default/events"; }
            @Override public java.util.Optional<org.apache.pulsar.common.api.EncryptionContext> getEncryptionCtx() { return java.util.Optional.empty(); }
            @Override public int getRedeliveryCount() { return 0; }
            @Override public byte[] getSchemaVersion() { return new byte[0]; }
            @Override public java.util.Optional<byte[]> getSchemaId() { return java.util.Optional.empty(); }
            @Override public java.util.Map<String, String> getProperties() { return java.util.Map.of(); }
            @Override public boolean hasProperty(String name) { return false; }
            @Override public String getProperty(String name) { return null; }
            @Override public boolean isReplicated() { return false; }
            @Override public String getReplicatedFrom() { return null; }
            @Override public void release() { }
            @Override public boolean hasBrokerPublishTime() { return false; }
            @Override public java.util.Optional<Long> getBrokerPublishTime() { return java.util.Optional.empty(); }
        };
    }
}
