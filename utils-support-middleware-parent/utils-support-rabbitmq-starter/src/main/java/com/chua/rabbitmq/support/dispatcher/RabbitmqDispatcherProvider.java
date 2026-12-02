package com.chua.rabbitmq.support.dispatcher;

import com.chua.common.support.concurrent.dispatcher.DispatchAcknowledgment;
import com.chua.common.support.concurrent.dispatcher.DispatcherConfig;
import com.chua.common.support.concurrent.dispatcher.DispatcherDefinition;
import com.chua.common.support.concurrent.dispatcher.provider.AbstractDispatcherProvider;
import com.chua.common.support.condition.Precondition;
import com.chua.common.support.spi.annotations.Spi;
import com.rabbitmq.client.*;
import lombok.extern.slf4j.Slf4j;

import com.google.common.util.concurrent.ThreadFactoryBuilder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * RabbitMQ 分发器提供者，基于 RabbitMQ 实现跨进程的发布订阅。
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
@Spi("rabbitmq")
public class RabbitmqDispatcherProvider extends AbstractDispatcherProvider {

    /**
     * RabbitMQ 连接
     */
    private Connection connection;

    /**
     * RabbitMQ 通道
     */
    private Channel channel;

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
            new ThreadFactoryBuilder().setNameFormat("rabbitmq-dispatcher-%d").setDaemon(true).build());

    /**
     * 是否已关闭
     */
    private volatile boolean closed = false;

    /**
     * 创建 rabbitmqdispatcher提供者 实例
     * @param config 配置
     */
    public RabbitmqDispatcherProvider(DispatcherConfig config) {
        super(config);
    }

    /**
     * 开始
    */
    @Override
    public void start() {
        try {
            var factory = new ConnectionFactory();
            factory.setUri(config.getUrl());
            factory.setConnectionTimeout((int) config.getConnectionTimeoutMillis());
            this.connection = factory.newConnection(executor);
            this.channel = connection.createChannel();
        } catch (Exception e) {
            throw new RuntimeException("创建 RabbitMQ 连接失败", e);
        }
    }

    /**
     * 发布
    */
    @Override
    public void publish(String topic, Object body) {
        try {
            var value = body == null ? "" : body.toString();
            channel.basicPublish(topic, "", null, value.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            log.error("RabbitMQ 发布消息失败，主题：{}", topic, e);
        }
    }

    /**
     * 订阅
    */
    @Override
    public void subscribe(DispatcherDefinition definition) {
        for (var topic : definition.getTopics()) {
            definitionMap.computeIfAbsent(topic, t -> new CopyOnWriteArrayList<>()).add(definition);
            if (!closed) {
                startConsumer(topic);
            }
        }
    }

    /**
     * 启动 RabbitMQ 消费者监听指定交换器。
     *
     * @param topic 交换器名称
     */
    private void startConsumer(String topic) {
        try {
            channel.exchangeDeclare(topic, "fanout", true);
            var queueName = channel.queueDeclare().getQueue();
            channel.queueBind(queueName, topic, "");
            channel.basicConsume(queueName, false, (consumerTag, delivery) -> {
                long deliveryTag = delivery.getEnvelope().getDeliveryTag();
                var body = new String(delivery.getBody(), StandardCharsets.UTF_8);
                var definitions = definitionMap.get(topic);
                if (definitions == null || definitions.isEmpty()) {
                    channel.basicAck(deliveryTag, false);
                    return;
                }
                AtomicInteger pending = new AtomicInteger(definitions.size());
                AtomicBoolean failed = new AtomicBoolean();
                DispatchAcknowledgment shared = new DispatchAcknowledgment() {
                    @Override
                    public void ack() {
                        finish(false);
                    }

                    @Override
                    public void nack(boolean requeue) {
                        failed.set(true);
                        finish(requeue);
                    }

                    private void finish(boolean requeue) {
                        if (pending.decrementAndGet() > 0) {
                            return;
                        }
                        try {
                            if (failed.get()) {
                                channel.basicNack(deliveryTag, false, requeue);
                            } else {
                                channel.basicAck(deliveryTag, false);
                            }
                        } catch (IOException e) {
                            log.warn("RabbitMQ 确认失败 topic={} tag={}: {}", topic, deliveryTag, e.getMessage());
                        }
                    }
                };
                for (var def : definitions) {
                    def.dispatchAck(body, shared);
                }
            }, consumerTag -> {});
        } catch (IOException e) {
            log.error("RabbitMQ 启动消费者失败，主题：{}", topic, e);
        }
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
        Precondition.tryRun(() -> {
            channel.close();
            connection.close();
        }).orElse(e -> log.warn("关闭 RabbitMQ 连接失败", e));
        executor.shutdown();
        definitionMap.clear();
    }
}