package com.chua.common.support.concurrent.dispatcher.message;

import com.chua.common.support.concurrent.dispatcher.DispatchAcknowledgment;
import com.chua.common.support.concurrent.dispatcher.DispatcherDefinition;
import com.chua.common.support.concurrent.dispatcher.DispatcherProvider;
import com.chua.common.support.concurrent.threadflow.ThreadExecutorType;
import com.chua.common.support.concurrent.threadflow.ThreadFlow;
import com.chua.common.support.reflection.ReflectUtils;
import lombok.extern.slf4j.Slf4j;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static com.chua.common.support.lang.json.Json.fromJson;
import static com.chua.common.support.lang.json.Json.toJson;

/**
 * 基于 {@link DispatcherProvider} 的消息队列模板。
 * <p>
 * 队列模块只保留「队列语义」（目的地、消息体、延迟投递、确认/拒绝、订阅生命周期），
 * 实际投递交给 utils 已有的分发器契约：{@code memory} / {@code event-bean} /
 * {@code redis-bean} / {@code kafka} / {@code rabbitmq} / {@code mqtt} / {@code nats} …
 * 不再维护第二套 Provider SPI。
 * </p>
 * <p>
 * 订阅侧统一注册一个 {@link DispatcherDefinition}（按目的地分组），消息到达后在模板内
 * 分发给该目的地的全部 {@link MessageHandler}；是否关闭分发器由 {@code ownsProvider} 决定，
 * 宿主注入的 Bean 不由本模板关闭。
 * </p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
public class DispatcherTemplate implements MessageQueueTemplate {

    /**
     * 分发回调方法：参数声明为 Object，DispatcherDefinition 转换时原样透传。
     */
    private static final Method ON_MESSAGE;

    static {
        try {
            ON_MESSAGE = ReflectUtils.getDeclaredMethod(DestinationSubscriber.class, "onMessage", Object.class,
                    DispatchAcknowledgment.class);
        } catch (NoSuchMethodException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private final DispatcherProvider provider;

    private final String type;

    private final boolean ownsProvider;

    private final int delayThreads;

    private final Map<String, DispatcherDefinition> definitions = new ConcurrentHashMap<>();

    private final Map<String, CopyOnWriteArrayList<Subscription>> subscriptions = new ConcurrentHashMap<>();

    private final ExecutorService asyncExecutor = ThreadFlow.of("queue-async")
            .executorType(ThreadExecutorType.VIRTUAL)
            .buildVirtualPool();

    private final ScheduledExecutorService delayScheduler;

    private volatile boolean running = true;

    /**
     * 创建模板。
     *
     * @param provider     分发器实现，不允许为 null
     * @param type         配置的类型名，用于 {@link #getType()}
     * @param ownsProvider 分发器是否由本模板创建（true 时 {@link #close()} 负责关闭它）
     * @param delayThreads 延迟投递线程数，小于 1 按 1 处理
     */
    public DispatcherTemplate(DispatcherProvider provider, String type, boolean ownsProvider, int delayThreads) {
        this.provider = provider;
        this.type = type;
        this.ownsProvider = ownsProvider;
        this.delayThreads = Math.max(1, delayThreads);
        this.delayScheduler = ThreadFlow.of("queue-delay")
                .executorType(ThreadExecutorType.PLATFORM)
                .poolSize(this.delayThreads)
                .buildScheduledPool();
        if (ownsProvider) {
            provider.start();
        }
    }

    @Override
    public SendResult send(String destination, Object payload) {
        return send(destination, payload, null);
    }

    @Override
    public SendResult send(String destination, Object payload, Map<String, Object> headers) {
        if (!running) {
            return SendResult.failure(destination, new IllegalStateException("MessageQueueTemplate is closed"));
        }
        String messageId = UUID.randomUUID().toString();
        try {
            provider.publish(destination, buildMessage(messageId, destination, payload, headers));
            return SendResult.success(messageId, destination);
        } catch (Exception e) {
            log.error("[Queue] 发送失败 destination={}", destination, e);
            return SendResult.failure(destination, e);
        }
    }

    @Override
    public CompletableFuture<SendResult> sendAsync(String destination, Object payload) {
        return sendAsync(destination, payload, null);
    }

    @Override
    public CompletableFuture<SendResult> sendAsync(String destination, Object payload, Map<String, Object> headers) {
        return CompletableFuture.supplyAsync(() -> send(destination, payload, headers), asyncExecutor);
    }

    @Override
    public SendResult sendDelayed(String destination, Object payload, Duration delay) {
        if (!running) {
            return SendResult.failure(destination, new IllegalStateException("MessageQueueTemplate is closed"));
        }
        String messageId = UUID.randomUUID().toString();
        try {
            Message message = buildMessage(messageId, destination, payload, null);
            long millis = delay == null ? 0L : Math.max(0L, delay.toMillis());
            delayScheduler.schedule(() -> {
                try {
                    provider.publish(destination, message);
                } catch (Exception e) {
                    log.error("[Queue] 延迟消息投递失败 destination={}", destination, e);
                }
            }, millis, TimeUnit.MILLISECONDS);
            return SendResult.success(messageId, destination);
        } catch (Exception e) {
            log.error("[Queue] 延迟投递注册失败 destination={}", destination, e);
            return SendResult.failure(destination, e);
        }
    }

    @Override
    public void subscribe(String destination, MessageHandler handler, boolean autoAck) {
        if (!running) {
            throw new IllegalStateException("MessageQueueTemplate is closed");
        }
        subscriptions.computeIfAbsent(destination, key -> new CopyOnWriteArrayList<>())
                .add(new Subscription(handler, autoAck));
        definitions.computeIfAbsent(destination, this::bind);
    }

    @Override
    public void unsubscribe(String destination) {
        DispatcherDefinition definition = definitions.remove(destination);
        subscriptions.remove(destination);
        if (definition == null) {
            return;
        }
        try {
            provider.unsubscribe(definition);
        } catch (Exception e) {
            log.warn("[Queue] 取消订阅失败 destination={}", destination, e);
        }
    }

    @Override
    public String getType() {
        return type;
    }

    @Override
    public boolean isConnected() {
        return running;
    }

    @Override
    public void close() {
        if (!running) {
            return;
        }
        running = false;
        for (String destination : List.copyOf(definitions.keySet())) {
            unsubscribe(destination);
        }
        delayScheduler.shutdownNow();
        asyncExecutor.shutdown();
        if (ownsProvider) {
            try {
                provider.close();
            } catch (Exception e) {
                log.warn("[Queue] 关闭 DispatcherProvider 失败 type={}", type, e);
            }
        }
        log.info("[Queue] 消息队列已关闭 type={}", type);
    }

    /**
     * 把目的地与订阅者登记到分发器。
     *
     * @param destination 目的地
     * @return 已注册的订阅定义
     */
    private DispatcherDefinition bind(String destination) {
        DestinationSubscriber subscriber = new DestinationSubscriber(destination);
        DispatcherDefinition definition = new DispatcherDefinition(subscriber, ON_MESSAGE, List.of(destination));
        provider.subscribe(definition);
        return definition;
    }

    /**
     * 收到分发器投递的消息后，在本模板内分发给该目的地的全部处理器。
     *
     * @param destination 目的地
     * @param body        消息体（本模板发送时为 {@link Message}）
     * @param brokerAck   分发器提供的确认句柄（不支持 broker ack 时为 {@link DispatchAcknowledgment#AUTO}）
     */
    private void dispatch(String destination, Object body, DispatchAcknowledgment brokerAck) {
        CopyOnWriteArrayList<Subscription> list = subscriptions.get(destination);
        DispatchAcknowledgment ack = brokerAck == null ? DispatchAcknowledgment.AUTO : brokerAck;
        if (list == null || list.isEmpty()) {
            ack.ack();
            return;
        }
        Message message = body instanceof Message msg ? msg : messageOf(body);
        // 统一聚合所有处理器（自动 + 手动）的确认结果：任一失败 → 整条消息 nack，全部成功 → ack。
        DeliveryAcknowledgment delivery = new DeliveryAcknowledgment(destination, message, ack, list.size());
        for (Subscription subscription : list) {
            Acknowledgment handlerAck = delivery.child();
            if (subscription.autoAck()) {
                // 自动确认处理器：转发其显式 ack/nack；若方法返回时未确认则按成功自动确认。
                MessageHandler.AutoAcknowledgment auto = new MessageHandler.AutoAcknowledgment(handlerAck);
                try {
                    subscription.handler().handle(message, auto);
                    if (!auto.isAcknowledged()) {
                        auto.acknowledge();
                    }
                } catch (Exception e) {
                    log.error("[Queue] 消费失败 destination={}", destination, e);
                    auto.nack(true);
                }
            } else {
                // 手动确认处理器：完全由业务调用 ack/nack；异常时兜底 nack 重新入队。
                try {
                    subscription.handler().handle(message, handlerAck);
                } catch (Exception e) {
                    log.error("[Queue] 消费失败 destination={}", destination, e);
                    handlerAck.nack(true);
                }
            }
        }
    }

    /**
     * 构造标准消息体。
     *
     * @param messageId   消息标识
     * @param destination 目的地
     * @param payload     负载
     * @param headers     消息头
     * @return 消息体
     */
    private Message buildMessage(String messageId, String destination, Object payload, Map<String, Object> headers) {
        Message message = new Message();
        message.setId(messageId);
        message.setDestination(destination);
        message.setPayload(serializePayload(payload));
        message.setHeaders(headers == null ? new HashMap<>() : new HashMap<>(headers));
        message.setTimestamp(System.currentTimeMillis());
        message.setType(type);
        return message;
    }

    /**
     * 把非消息对象封装为消息体（兼容其它模块直接向同一 Topic 发送裸对象），
     * 以及把跨进程传输后反序列化出来的 Map 还原为 {@link Message}。
     *
     * @param body 负载
     * @return 消息体
     */
    private Message messageOf(Object body) {
        if (body instanceof Map<?, ?> map) {
            try {
                Message parsed = fromJson(toJson(map), Message.class);
                if (parsed != null) {
                    if (parsed.getType() == null) {
                        parsed.setType(type);
                    }
                    return parsed;
                }
            } catch (Exception e) {
                log.debug("[Queue] 消息体还原失败，按裸负载处理: {}", e.getMessage());
            }
        }
        Message message = new Message();
        message.setDestination("");
        message.setPayload(serializePayload(body));
        message.setHeaders(new HashMap<>());
        message.setTimestamp(System.currentTimeMillis());
        message.setType(type);
        return message;
    }

    /**
     * 序列化负载：byte[] 原样透传，字符串按 UTF-8 编码，其余走 JSON。
     *
     * @param payload 负载
     * @return 字节数组
     */
    private byte[] serializePayload(Object payload) {
        if (payload == null) {
            return new byte[0];
        }
        if (payload instanceof byte[] bytes) {
            return bytes;
        }
        if (payload instanceof String text) {
            return text.getBytes(StandardCharsets.UTF_8);
        }
        return toJson(payload).getBytes(StandardCharsets.UTF_8);
    }

    /**
     * 订阅记录：处理器与是否自动确认。
     *
     * @param handler 消息处理器
     * @param autoAck 是否自动确认
     */
    private record Subscription(MessageHandler handler, boolean autoAck) {
    }

    /**
     * 每个目的地一个订阅者对象，DispatcherDefinition 通过它回调回模板。
     */
    private final class DestinationSubscriber {

        private final String destination;

        private DestinationSubscriber(String destination) {
            this.destination = destination;
        }

        /**
         * 分发器回调入口。
         *
         * @param body 消息体
         * @param ack  分发器确认句柄
         */
        public void onMessage(Object body, DispatchAcknowledgment ack) {
            dispatch(destination, body, ack);
        }
    }

    /**
     * 一次投递的统一确认聚合：按订阅者数量计数，全部成功才 ack，任一失败 nack。
     * <p>
     * 支持 broker ack 时把最终结果透传给 {@link DispatchAcknowledgment}；
     * 不支持时（AUTO）在失败且要求重新入队时，用 provider 重新投递当前消息。
     * </p>
     */
    private final class DeliveryAcknowledgment {

        private final String destination;

        private final Message message;

        private final DispatchAcknowledgment brokerAck;

        private final AtomicInteger pending;

        private final AtomicBoolean failed = new AtomicBoolean();

        private final AtomicBoolean requeueRef = new AtomicBoolean(true);

        private final AtomicBoolean settled = new AtomicBoolean();

        private DeliveryAcknowledgment(String destination, Message message,
                                       DispatchAcknowledgment brokerAck, int expected) {
            this.destination = destination;
            this.message = message;
            this.brokerAck = brokerAck;
            this.pending = new AtomicInteger(expected);
        }

        /**
         * 创建一个子确认，供单个处理器使用。
         *
         * @return 子确认
         */
        private Acknowledgment child() {
            return new Acknowledgment() {
                private final AtomicBoolean done = new AtomicBoolean();

                @Override
                public void acknowledge() {
                    if (done.compareAndSet(false, true)) {
                        complete();
                    }
                }

                @Override
                public void nack(boolean requeue) {
                    if (done.compareAndSet(false, true)) {
                        failed.set(true);
                        requeueRef.set(requeue);
                        complete();
                    }
                }

                @Override
                public boolean isAcknowledged() {
                    return done.get();
                }
            };
        }

        /**
         * 单个处理器完成：最后一个到达时触发整条消息的终态结算。
         */
        private void complete() {
            if (pending.decrementAndGet() > 0 || !settled.compareAndSet(false, true)) {
                return;
            }
            if (brokerAck != DispatchAcknowledgment.AUTO) {
                if (failed.get()) {
                    brokerAck.nack(requeueRef.get());
                } else {
                    brokerAck.ack();
                }
                return;
            }
            if (failed.get() && requeueRef.get()) {
                try {
                    provider.publish(destination, message);
                } catch (Exception e) {
                    log.error("[Queue] 重新入队失败 destination={}", destination, e);
                }
            }
        }
    }
}
