package com.chua.kafka.support.stream;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.stream.change.StreamChangeEvent;
import com.chua.common.support.stream.change.StreamChangeListener;
import com.chua.common.support.stream.change.StreamChangeSource;
import org.apache.kafka.clients.admin.NewTopic;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Kafka StreamChangeSource portal tests; real broker cases gate on -Dstream.probe.kafka.url. */
class KafkaStreamChangePortalTest {

    private static String kafkaUrl() {
        return System.getProperty("stream.probe.kafka.url");
    }

    @Test
    void spiConstructsKafkaStreamSourceWithoutConnecting() {
        StreamChangeSource source = ServiceProvider.of(StreamChangeSource.class).getNewExtension(
                "kafka-stream", "127.0.0.1:9092", "events", null);
        assertEquals("kafka-stream", source.type());
        assertFalse(source.isRunning());
        assertEquals(null, source.currentPosition());
        source.close();
    }

    @Test
    void seedPositionRequiresTopicPartitionOffset() {
        KafkaStreamChangeSource source = new KafkaStreamChangeSource("127.0.0.1:9092", "events", null);
        assertThrows(IllegalArgumentException.class, () -> source.seedPosition("events:0"));
        assertThrows(IllegalArgumentException.class, () -> source.seedPosition("events:a:1"));
        assertThrows(IllegalArgumentException.class, () -> source.seedPosition("no-offset"));
        source.seedPosition("events:0:12");
        assertEquals(null, source.currentPosition());
        source.close();
    }

    @Test
    void seedPositionCannotChangeAfterStart() {
        KafkaStreamChangeSource source = new KafkaStreamChangeSource("127.0.0.1:9092", "events", null);
        source.start(event -> { });
        try {
            assertThrows(IllegalStateException.class, () -> source.seedPosition("events:0:12"));
        } finally {
            source.close();
        }
    }

    @Test
    void closeStopsConsumerAndDropsListener() throws Exception {
        KafkaStreamChangeSource source = new KafkaStreamChangeSource("127.0.0.1:9092", "events", null);
        source.start(event -> { });
        assertTrue(source.isRunning());
        source.close();
        assertFalse(source.isRunning());
        source.close();
    }

    @Test
    void failedDeliveryDoesNotAdvancePosition() throws Exception {
        KafkaStreamChangeSource source = new KafkaStreamChangeSource("127.0.0.1:9092", "events", "g1");
        org.apache.kafka.common.TopicPartition partition =
                new org.apache.kafka.common.TopicPartition("events", 0);
        java.util.Map<org.apache.kafka.common.TopicPartition,
                java.util.List<org.apache.kafka.clients.consumer.ConsumerRecord<String, String>>> batches =
                new java.util.LinkedHashMap<>();
        batches.put(partition, java.util.List.of(
                record(0, "ok"), record(1, "boom"), record(2, "after")));
        java.util.Iterator<org.apache.kafka.clients.consumer.ConsumerRecords<String, String>> polls =
                java.util.List.of(
                        new org.apache.kafka.clients.consumer.ConsumerRecords<>(batches),
                        org.apache.kafka.clients.consumer.ConsumerRecords.<String, String>empty()).iterator();

        java.util.List<String> handled = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicInteger failures = new java.util.concurrent.atomic.AtomicInteger();
        source.startForTest(() -> polls.next(), (partitions, offsets) -> {
            handled.add("commit:" + offsets.get(partition).offset());
            source.close();
        }, event -> {
            handled.add(event.id());
            if ("boom".equals(event.fields().get("value"))) {
                failures.incrementAndGet();
                throw new IllegalStateException("handler failure");
            }
        });

        assertEquals(java.util.List.of("events:0:0", "events:0:1", "events:0:2", "commit:3"),
                handled, "a failed handler must not be followed by a commit of its offset");
        assertEquals(1, failures.get(), "the failing handler must be invoked exactly once");
        assertEquals("events:0:2", source.currentPosition(),
                "the position must reflect the last successfully handled record");
    }

    @Test
    void withoutConsumerGroupOffsetsAreNotCommitted() {
        KafkaStreamChangeSource source = new KafkaStreamChangeSource("127.0.0.1:9092", "events", null);
        org.apache.kafka.common.TopicPartition partition =
                new org.apache.kafka.common.TopicPartition("events", 0);
        java.util.Map<org.apache.kafka.common.TopicPartition,
                java.util.List<org.apache.kafka.clients.consumer.ConsumerRecord<String, String>>> batches =
                new java.util.LinkedHashMap<>();
        batches.put(partition, java.util.List.of(record(0, "ok")));
        java.util.Iterator<org.apache.kafka.clients.consumer.ConsumerRecords<String, String>> polls =
                java.util.List.of(
                        new org.apache.kafka.clients.consumer.ConsumerRecords<>(batches),
                        org.apache.kafka.clients.consumer.ConsumerRecords.<String, String>empty()).iterator();
        java.util.concurrent.atomic.AtomicBoolean committed = new java.util.concurrent.atomic.AtomicBoolean();

        source.startForTest(() -> polls.next(), (partitions, offsets) -> {
            committed.set(true);
            source.close();
        }, event -> source.close());

        assertFalse(committed.get(), "no group means no broker offset commit");
        assertEquals("events:0:0", source.currentPosition());
    }

    @Test
    void commitFailureKeepsPositionBehind() {
        KafkaStreamChangeSource source = new KafkaStreamChangeSource("127.0.0.1:9092", "events", "g2");
        org.apache.kafka.common.TopicPartition partition =
                new org.apache.kafka.common.TopicPartition("events", 0);
        java.util.Map<org.apache.kafka.common.TopicPartition,
                java.util.List<org.apache.kafka.clients.consumer.ConsumerRecord<String, String>>> batches =
                new java.util.LinkedHashMap<>();
        batches.put(partition, java.util.List.of(record(0, "ok")));
        java.util.Iterator<org.apache.kafka.clients.consumer.ConsumerRecords<String, String>> polls =
                java.util.List.of(
                        new org.apache.kafka.clients.consumer.ConsumerRecords<>(batches),
                        org.apache.kafka.clients.consumer.ConsumerRecords.<String, String>empty()).iterator();
        java.util.concurrent.atomic.AtomicReference<Throwable> reported =
                new java.util.concurrent.atomic.AtomicReference<>();

        source.startForTest(() -> polls.next(), (partitions, offsets) -> {
            throw new org.apache.kafka.common.errors.RebalanceInProgressException("commit refused");
        }, new StreamChangeListener() {
            @Override
            public void onChange(StreamChangeEvent event) {
            }

            @Override
            public void onError(Throwable error) {
                reported.set(error);
                source.close();
            }
        });

        assertEquals(null, source.currentPosition(),
                "an uncommitted record must not become the resumable position");
        assertTrue(reported.get() instanceof org.apache.kafka.common.errors.RebalanceInProgressException,
                "commit failures must be surfaced to onError");
    }

    private static org.apache.kafka.clients.consumer.ConsumerRecord<String, String> record(
            long offset, String value) {
        return new org.apache.kafka.clients.consumer.ConsumerRecord<>(
                "events", 0, offset, "key-" + offset, value);
    }

    @Test
    void realKafkaConsumesCommitsAndResumesFromPosition() throws Exception {
        Assumptions.assumeTrue(kafkaUrl() != null && !kafkaUrl().isBlank(),
                "set -Dstream.probe.kafka.url to run real Kafka validation");
        String bootstrap = kafkaUrl();
        String topic = "probe-stream-" + UUID.randomUUID();
        try (org.apache.kafka.clients.admin.AdminClient admin = org.apache.kafka.clients.admin.AdminClient.create(
                java.util.Map.of("bootstrap.servers", bootstrap))) {
            admin.createTopics(java.util.List.of(new NewTopic(
                    topic, 1, (short) 1))).all().get(30, TimeUnit.SECONDS);
        }

        org.apache.kafka.clients.producer.KafkaProducer<String, String> producer =
                new org.apache.kafka.clients.producer.KafkaProducer<>(
                        java.util.Map.of(
                                "bootstrap.servers", bootstrap,
                                "key.serializer", "org.apache.kafka.common.serialization.StringSerializer",
                                "value.serializer", "org.apache.kafka.common.serialization.StringSerializer"));
        try {
            producer.send(new org.apache.kafka.clients.producer.ProducerRecord<>(topic, "k1", "{\"n\":1}")).get(30, TimeUnit.SECONDS);
            producer.send(new org.apache.kafka.clients.producer.ProducerRecord<>(topic, "k2", "{\"n\":2}")).get(30, TimeUnit.SECONDS);
        } finally {
            producer.close();
        }

        List<StreamChangeEvent> first = new CopyOnWriteArrayList<>();
        AtomicReference<String> firstPosition = new AtomicReference<>();
        CountDownLatch firstLatch = new CountDownLatch(2);
        KafkaStreamChangeSource source = new KafkaStreamChangeSource(bootstrap, topic, null,
                new Properties(), Duration.ofMillis(200));
        source.start(event -> {
            first.add(event);
            firstPosition.set(event.id());
            firstLatch.countDown();
        });
        try {
            assertTrue(firstLatch.await(30, TimeUnit.SECONDS), "expected first batch events, got " + first);
        } finally {
            source.close();
        }
        assertEquals(2, first.size());
        assertEquals("{\"n\":1}", first.get(0).fields().get("value"));
        assertEquals(topic + ":0:1", firstPosition.get());

        // Resume: seed to the last processed offset, only later records are redelivered.
        producer = new org.apache.kafka.clients.producer.KafkaProducer<>(
                java.util.Map.of(
                        "bootstrap.servers", bootstrap,
                        "key.serializer", "org.apache.kafka.common.serialization.StringSerializer",
                        "value.serializer", "org.apache.kafka.common.serialization.StringSerializer"));
        try {
            producer.send(new org.apache.kafka.clients.producer.ProducerRecord<>(topic, "k3", "{\"n\":3}")).get(30, TimeUnit.SECONDS);
        } finally {
            producer.close();
        }
        List<StreamChangeEvent> second = new CopyOnWriteArrayList<>();
        CountDownLatch secondLatch = new CountDownLatch(1);
        KafkaStreamChangeSource resumed = new KafkaStreamChangeSource(bootstrap, topic, null,
                new Properties(), Duration.ofMillis(200));
        resumed.seedPosition(firstPosition.get());
        resumed.start(event -> {
            second.add(event);
            secondLatch.countDown();
        });
        try {
            assertTrue(secondLatch.await(30, TimeUnit.SECONDS), "expected resumed event, got " + second);
        } finally {
            resumed.close();
        }
        assertEquals(1, second.size());
        assertEquals("{\"n\":3}", second.get(0).fields().get("value"));

        try (org.apache.kafka.clients.admin.AdminClient cleanup = org.apache.kafka.clients.admin.AdminClient.create(
                java.util.Map.of("bootstrap.servers", bootstrap))) {
            cleanup.deleteTopics(java.util.List.of(topic)).all().get(30, TimeUnit.SECONDS);
        }
    }
}
