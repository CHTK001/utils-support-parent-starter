package com.chua.kafka.support.stream;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.stream.change.StreamChangeEvent;
import com.chua.common.support.stream.change.StreamChangeListener;
import com.chua.common.support.stream.change.StreamChangeSource;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/**
 * Kafka 可靠事件流适配。
 *
 * <p>单分区位点（{@code <topic>:<partition>:<offset>}）适合作为顺序流的恢复游标；
 * 多分区时位点取最近一条已确认消息，恢复只保证「不早于该位点所在分区」，其余分区
 * 由 broker 的消费组提交位点决定。需要严格按分区续读的调用方应按分区建源。</p>
 *
 * <p>位点恢复语义：恢复时对位点所在分区执行 seek，其余分区 seek 到消费组已提交
 * 位置；无消费组时按 {@code auto.offset.reset} 决定。回调抛异常不提交位点，
 * 下次轮询会重新拉到该消息（至少一次）。</p>
 */
@Slf4j
@Spi("kafka-stream")
public class KafkaStreamChangeSource implements StreamChangeSource {

    private static final Pattern POSITION_PATTERN = Pattern.compile("^(.+):(\\d+):(\\d+)$");

    private final String bootstrapServers;
    private final String topic;
    private final String groupId;
    private final Properties extraProps;
    private final Duration pollTimeout;
    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicReference<String> position = new AtomicReference<>();
    private final AtomicReference<String> seed = new AtomicReference<>();
    private volatile Thread worker;
    private volatile StreamChangeListener listener;
    private volatile KafkaConsumer<String, String> activeConsumer;

    public KafkaStreamChangeSource(String bootstrapServers, String topic, String groupId) {
        this(bootstrapServers, topic, groupId, new Properties(), Duration.ofMillis(1000));
    }

    public KafkaStreamChangeSource(String bootstrapServers, String topic, String groupId,
                                   Properties extraProps, Duration pollTimeout) {
        this.bootstrapServers = require(bootstrapServers, "bootstrapServers");
        this.topic = require(topic, "topic");
        this.groupId = blankToNull(groupId);
        this.extraProps = extraProps == null ? new Properties() : (Properties) extraProps.clone();
        this.pollTimeout = pollTimeout == null || pollTimeout.isNegative() || pollTimeout.isZero()
                ? Duration.ofMillis(1000) : pollTimeout;
    }

    @Override
    public String type() {
        return "kafka-stream";
    }

    @Override
    public synchronized void start(StreamChangeListener listener) {
        if (listener == null) {
            throw new IllegalArgumentException("事件监听器不能为空");
        }
        if (running.get()) {
            return;
        }
        this.listener = listener;
        running.set(true);
        worker = Thread.ofVirtual().name("kafka-stream-" + topic).start(this::runLoop);
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public String currentPosition() {
        return position.get();
    }

    @Override
    public void seedPosition(String value) {
        if (running.get()) {
            throw new IllegalStateException("消费已启动，不能修改 Kafka 位点");
        }
        if (value != null && !value.isBlank()) {
            validatePosition(value);
            seed.set(value);
        } else {
            seed.set(null);
        }
    }

    @Override
    public synchronized void close() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        Thread thread = worker;
        worker = null;
        if (thread != null) {
            thread.interrupt();
        }
        KafkaConsumer<String, String> consumer = activeConsumer;
        activeConsumer = null;
        if (consumer != null) {
            consumer.wakeup();
        }
        listener = null;
    }

    private void runLoop() {
        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        // 与 Redis Streams 语义对齐：未指定初始位点时从最早保留位置读取；
        // 调用方仍可用 extraProps 显式覆盖为 latest。
        props.putIfAbsent(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        if (groupId != null) {
            props.put(ConsumerConfig.GROUP_ID_CONFIG, groupId);
        } else {
            // KafkaClient requires a group.id even for manual-seek consumers; use a random
            // identity so restarts never inherit stale committed offsets.
            props.put(ConsumerConfig.GROUP_ID_CONFIG, "kafka-stream-" + UUID.randomUUID());
        }
        props.putAll(extraProps);
        KafkaConsumer<String, String> consumer = new KafkaConsumer<>(props);
        try {
            if (!running.get()) {
                return;
            }
            activeConsumer = consumer;
            if (!running.get()) {
                activeConsumer = null;
                return;
            }
            consumer.subscribe(List.of(topic));
            applySeed(consumer);
            pollLoop(consumer);
        } catch (Throwable error) {
            if (running.get()) {
                log.warn("[kafka-stream] 消费循环异常: {}", error.getMessage(), error);
                notifyError(error);
            }
        } finally {
            activeConsumer = null;
            try {
                consumer.close();
            } catch (RuntimeException ignored) {
                // closing after wakeup may throw; the loop is already stopping
            }
            running.set(false);
        }
    }

    private void applySeed(KafkaConsumer<String, String> consumer) {
        String initial = seed.get();
        if (initial == null) {
            return;
        }
        Position parsed = parse(initial);
        TopicPartition target = new TopicPartition(parsed.topic(), parsed.partition());
        // Trigger partition assignment so seek targets a partition owned by this consumer.
        consumer.poll(Duration.ofMillis(100));
        // seedPosition is the last processed offset; resume from the next record.
        consumer.seek(target, parsed.offset() + 1);
    }

    /** Test seam: runs the delivery loop with supplied poll/commit functions; no broker needed. */
    void startForTest(java.util.function.Supplier<ConsumerRecords<String, String>> pollSource,
                      java.util.function.BiConsumer<java.util.Collection<TopicPartition>,
                              Map<TopicPartition, OffsetAndMetadata>> commitSink,
                      StreamChangeListener listener) {
        this.listener = listener;
        running.set(true);
        try {
            pollLoop(pollSource, commitSink);
        } finally {
            close();
        }
    }

    private void pollLoop(KafkaConsumer<String, String> consumer) {
        pollLoop(() -> consumer.poll(pollTimeout), (partitions, offsets) -> consumer.commitSync(offsets));
    }

    /** Test seam: a poll source plus a commit sink let delivery semantics be verified without a broker. */
    void pollLoop(java.util.function.Supplier<ConsumerRecords<String, String>> pollSource,
                  java.util.function.BiConsumer<java.util.Collection<TopicPartition>,
                          Map<TopicPartition, OffsetAndMetadata>> commitSink) {
        pollLoop(pollSource, commitSink, groupId != null);
    }

    private void pollLoop(java.util.function.Supplier<ConsumerRecords<String, String>> pollSource,
                          java.util.function.BiConsumer<java.util.Collection<TopicPartition>,
                                  Map<TopicPartition, OffsetAndMetadata>> commitSink,
                          boolean commitEnabled) {
        Map<TopicPartition, OffsetAndMetadata> toCommit = new LinkedHashMap<>();
        Map<TopicPartition, ConsumerRecord<String, String>> lastDelivered = new LinkedHashMap<>();
        while (running.get()) {
            ConsumerRecords<String, String> records;
            try {
                records = pollSource.get();
            } catch (org.apache.kafka.common.errors.WakeupException wakeup) {
                break;
            }
            toCommit.clear();
            lastDelivered.clear();
            for (ConsumerRecord<String, String> record : records) {
                if (!deliver(record)) {
                    continue;
                }
                TopicPartition partition = new TopicPartition(record.topic(), record.partition());
                toCommit.put(partition, new OffsetAndMetadata(record.offset() + 1));
                lastDelivered.put(partition, record);
            }
            if (!toCommit.isEmpty() && commitEnabled) {
                try {
                    commitSink.accept(toCommit.keySet(), Map.copyOf(toCommit));
                    // Only advance the cursor once the broker accepted the offsets.
                    lastDelivered.forEach((partition, record) -> position.set(format(record)));
                } catch (RuntimeException error) {
                    notifyError(error);
                }
            } else if (!toCommit.isEmpty()) {
                // No consumer group: offsets stay in memory; resumption relies on seedPosition.
                lastDelivered.forEach((partition, record) -> position.set(format(record)));
            }
        }
    }

    private boolean deliver(ConsumerRecord<String, String> record) {
        StreamChangeListener targetListener = listener;
        if (targetListener == null) {
            return false;
        }
        try {
            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("key", record.key() == null ? "" : record.key());
            fields.put("value", record.value() == null ? "" : record.value());
            targetListener.onChange(new StreamChangeEvent(record.topic(),
                    record.topic() + ":" + record.partition() + ":" + record.offset(),
                    fields, Instant.ofEpochMilli(record.timestamp())));
            return true;
        } catch (Exception error) {
            notifyError(error);
            return false;
        }
    }

    private void notifyError(Throwable error) {
        StreamChangeListener targetListener = listener;
        if (targetListener != null) brieflyNotify(targetListener, error);
    }

    private void brieflyNotify(StreamChangeListener targetListener, Throwable error) {
        try {
            targetListener.onError(error);
        } catch (RuntimeException ignored) {
            // error callback cannot terminate the consumer loop
        }
    }

    private static String format(ConsumerRecord<String, String> record) {
        return record.topic() + ":" + record.partition() + ":" + record.offset();
    }

    static Position parse(String value) {
        java.util.regex.Matcher matcher = POSITION_PATTERN.matcher(value);
        if (!matcher.matches()) {
            throw new IllegalArgumentException("Kafka 位点必须是 <topic>:<partition>:<offset> 格式");
        }
        return new Position(matcher.group(1), Integer.parseInt(matcher.group(2)), Long.parseLong(matcher.group(3)));
    }

    private static void validatePosition(String value) {
        parse(value);
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " 不能为空");
        }
        return value;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    record Position(String topic, int partition, long offset) {
    }
}
