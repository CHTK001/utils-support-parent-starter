package com.chua.kafka.support.dispatcher;

import com.chua.common.support.concurrent.dispatcher.DispatchAcknowledgment;
import com.chua.common.support.concurrent.dispatcher.DispatcherConfig;
import com.chua.common.support.concurrent.dispatcher.DispatcherDefinition;
import com.chua.common.support.concurrent.dispatcher.provider.AbstractDispatcherProvider;
import com.chua.common.support.spi.annotations.Spi;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;

import com.google.common.util.concurrent.ThreadFactoryBuilder;

import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Kafka 分发器提供者，基于 Kafka 实现跨进程的发布订阅。
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
@Spi("kafka")
public class KafkaDispatcherProvider extends AbstractDispatcherProvider {

    /**
     * Kafka 生产者
     */
    private KafkaProducer<String, String> producer;

    /**
     * 主题与订阅定义列表的映射
     */
    private final Map<String, List<DispatcherDefinition>> definitionMap = new ConcurrentHashMap<>();

    /**
     * 消费者线程池
     */
    private final ExecutorService executor =
            new ThreadPoolExecutor(0, Integer.MAX_VALUE, 60L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(),
            /**
             * Thread工厂Builder。
             *
             * @return 结果值
             */
            new ThreadFactoryBuilder().setNameFormat("kafka-dispatcher-%d").setDaemon(true).build());

    /**
     * 是否已关闭
     */
    private volatile boolean closed = false;

    /**
     * 创建 kafkadispatcher提供者 实例
     * @param config 配置
     */
    public KafkaDispatcherProvider(DispatcherConfig config) {
        super(config);
    }

    /**
     * 开始
    */
    @Override
    public void start() {
        this.producer = createProducer();
    }

    /**
     * 创建 Kafka 生产者。
     *
     * @return KafkaProducer
     */
    private KafkaProducer<String, String> createProducer() {
        var props = new Properties();
        props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, config.getUrl());
        props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        return new KafkaProducer<>(props);
    }

    /**
     * 发布
    */
    @Override
    public void publish(String topic, Object body) {
        var value = body == null ? "" : body.toString();
        producer.send(new ProducerRecord<>(topic, value));
    }

    /**
     * 订阅
    */
    @Override
    public void subscribe(DispatcherDefinition definition) {
        for (var topic : definition.getTopics()) {
            definitionMap.computeIfAbsent(topic, t -> new CopyOnWriteArrayList<>()).add(definition);
            startConsumer(topic);
        }
    }

    /**
     * 构造当前记录的确认句柄：关闭自动提交时同步提交位点，nack 时回退到当前位点重新消费。
     *
     * @param consumer Kafka 消费者
     * @param record   当前记录
     * @return 确认句柄
     */
    private DispatchAcknowledgment brokerAck(KafkaConsumer<Object, Object> consumer,
                                             ConsumerRecord<Object, Object> record) {
        return new DispatchAcknowledgment() {
            @Override
            public void ack() {
                if (config.isAutoCommitOffset()) {
                    return;
                }
                try {
                    consumer.commitSync(Map.of(
                            new TopicPartition(record.topic(), record.partition()),
                            new OffsetAndMetadata(record.offset() + 1)));
                } catch (Exception e) {
                    log.warn("Kafka 位点提交失败 topic={} offset={}: {}", record.topic(), record.offset(), e.getMessage());
                }
            }

            @Override
            public void nack(boolean requeue) {
                if (!requeue) {
                    return;
                }
                try {
                    consumer.seek(new TopicPartition(record.topic(), record.partition()), record.offset());
                } catch (Exception e) {
                    log.warn("Kafka 位点回退失败 topic={} offset={}: {}", record.topic(), record.offset(), e.getMessage());
                }
            }
        };
    }

    /**
     * 启动 Kafka 消费者监听指定主题。
     *
     * @param topic 主题
     */
    private void startConsumer(String topic) {
        executor.submit(() -> {
            var consumer = createConsumer(topic);
            try {
                while (!closed) {
                    var records = consumer.poll(Duration.ofMillis(1000));
                    for (var record : records) {
                        var definitions = definitionMap.get(topic);
                        if (definitions != null) {
                            for (var def : definitions) {
                                def.dispatchAck(record.value(), brokerAck(consumer, record));
                            }
                        }
                    }
                }
            } catch (Exception e) {
                log.error("Kafka 消费异常，主题：{}", topic, e);
            } finally {
                consumer.close();
            }
        });
    }

    /**
     * 创建 Kafka 消费者。
     *
     * @param topic 主题
     * @return KafkaConsumer
     */
    private KafkaConsumer<Object, Object> createConsumer(String topic) {
        var props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, config.getUrl());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, config.getGroupId() != null ? config.getGroupId() : "default-group");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, config.isAutoCommitOffset());
        var consumer = new KafkaConsumer<>(props);
        consumer.subscribe(Collections.singletonList(topic));
        return consumer;
    }

    /**
     * 取消订阅
    */
    @Override
    public void unsubscribe(DispatcherDefinition definition) {
        for (var topic : definition.getTopics()) {
            var definitions = definitionMap.get(topic);
            if (definitions != null) {
                definitions.remove(definition);
                if (definitions.isEmpty()) {
                    definitionMap.remove(topic);
                }
            }
        }
    }

    /**
     * 关闭
    */
    @Override
    public void close() {
        closed = true;
        producer.close();
        executor.shutdown();
        definitionMap.clear();
    }}