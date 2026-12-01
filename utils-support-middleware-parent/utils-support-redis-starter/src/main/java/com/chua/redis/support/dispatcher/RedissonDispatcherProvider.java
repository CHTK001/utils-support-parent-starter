package com.chua.redis.support.dispatcher;

import com.chua.common.support.concurrent.dispatcher.DispatcherConfig;
import com.chua.common.support.concurrent.dispatcher.DispatcherDefinition;
import com.chua.common.support.concurrent.dispatcher.provider.AbstractDispatcherProvider;
import com.chua.common.support.condition.Precondition;
import com.chua.common.support.spi.annotations.Spi;
import lombok.extern.slf4j.Slf4j;
import org.redisson.Redisson;
import org.redisson.api.RTopic;
import org.redisson.api.RedissonClient;
import org.redisson.api.listener.MessageListener;
import org.redisson.config.Config;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static java.util.Objects.requireNonNull;


/**
 * 基于 Redisson RTopic 的 Redis 发布订阅分发器提供者。
 *
 * <p>通过连接配置创建的客户端由本分发器关闭；通过构造器传入的客户端由调用方管理，
 * 分发器关闭时只移除自身注册的监听器，不关闭共享客户端。</p>
 *
 * @author CH
 * @since 4.0.0.42
 * @see <a href="https://redisson.pro/docs/data-and-services/publish-subscribe/">Redisson 发布订阅</a>
 */
@Slf4j
@Spi("redis")
public class RedissonDispatcherProvider extends AbstractDispatcherProvider {

    /**
     * Redisson客户端
    */
    private final RedissonClient redissonClient;
    /**
     * 是否由当前分发器创建并持有客户端。
     */
    private final boolean ownsClient;
    /**
     * topic映射
    */
    private final Map<String, RTopic> topicMap = new ConcurrentHashMap<>();
    /**
     * definition映射
    */
    private final Map<String, List<DispatcherDefinition>> definitionMap = new ConcurrentHashMap<>();
    /**
     * 监听器id映射
    */
    private final Map<String, Integer> listenerIdMap = new ConcurrentHashMap<>();
    /**
     * closed
    */
    private volatile boolean closed = false;

    /**
     * 创建 redissondispatcher提供者 实例
     * @param config 配置
     */
    public RedissonDispatcherProvider(DispatcherConfig config) {
        super(requireNonNull(config, "分发器配置不能为空"));
        var redisUri = config.getUrl() != null ? config.getUrl() : "redis://127.0.0.1:6379";
        var c = new Config();
        c.useSingleServer().setAddress(redisUri);
        this.redissonClient = Redisson.create(c);
        this.ownsClient = true;
        log.info("Redisson 客户端已创建，连接：{}", redisUri);
    }

    /**
     * 创建 redissondispatcher提供者 实例
     * @param config 配置
     * @param redissonClient redisson客户端
     */
    public RedissonDispatcherProvider(DispatcherConfig config, RedissonClient redissonClient) {
        super(requireNonNull(config, "分发器配置不能为空"));
        this.redissonClient = requireNonNull(redissonClient, "Redisson 客户端不能为空");
        this.ownsClient = false;
    }

    /**
     * 发布
    */
    @Override
    public synchronized void publish(String topic, Object body) {
        requireNonNull(topic, "发布主题不能为空");
        ensureOpen();
        var value = body == null ? "" : body.toString();
        var rt = getOrCreateTopic(topic);
        rt.publish(value);
        log.debug("Redis 已发布消息到频道：{}", topic);
    }

    /**
     * 订阅
    */
    @Override
    public synchronized void subscribe(DispatcherDefinition definition) {
        requireNonNull(definition, "订阅定义不能为空");
        ensureOpen();
        for (var topic : definition.getTopics()) {
            definitionMap.computeIfAbsent(topic, t -> new CopyOnWriteArrayList<>()).add(definition);
            if (!listenerIdMap.containsKey(topic) && !closed) {
                var rt = getOrCreateTopic(topic);
                var listenerId = rt.addListener(String.class, new MessageListener<String>() {
                    /**
                     * on消息
                    */
                    @Override
                    public void onMessage(CharSequence channel, String msg) {
                        if (closed) {
                            return;
                        }
                        var definitions = definitionMap.get(topic);
                        if (definitions != null) {
                            for (var def : definitions) {
                                Precondition.tryRun(() -> def.dispatch(msg))
                                        .orElse(e -> log.warn("订阅方法执行异常，主题：{}", topic, e));
                            }
                        }
                    }
                });
                listenerIdMap.put(topic, listenerId);
                log.debug("Redis 已订阅频道：{}", topic);
            }
        }
    }

    /**
     * 取消订阅
    */
    @Override
    public synchronized void unsubscribe(DispatcherDefinition definition) {
        requireNonNull(definition, "订阅定义不能为空");
        if (closed) {
            return;
        }
        for (var topic : definition.getTopics()) {
            var definitions = definitionMap.get(topic);
            if (definitions != null) {
                definitions.remove(definition);
                if (definitions.isEmpty()) {
                    var listenerId = listenerIdMap.remove(topic);
                    if (listenerId != null) {
                        var rt = topicMap.get(topic);
                        if (rt != null) {
                            rt.removeListener(listenerId);
                        }
                    }
                    definitionMap.remove(topic);
                    topicMap.remove(topic);
                }
            }
        }
    }

    /**
     * 关闭
    */
    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        RuntimeException cleanupFailure = null;
        for (var entry : listenerIdMap.entrySet()) {
            var topic = topicMap.get(entry.getKey());
            if (topic != null) {
                try {
                    topic.removeListener(entry.getValue());
                } catch (RuntimeException exception) {
                    if (cleanupFailure == null) {
                        cleanupFailure = new IllegalStateException("移除 Redis 分发器监听器失败", exception);
                    } else {
                        cleanupFailure.addSuppressed(exception);
                    }
                }
            }
        }
        listenerIdMap.clear();
        definitionMap.clear();
        topicMap.clear();
        if (ownsClient) {
            redissonClient.shutdown();
        }
        if (cleanupFailure != null) {
            throw cleanupFailure;
        }
    }

    /**
     * 确认分发器尚未关闭，防止关闭后再次创建监听器。
     *
     * @throws IllegalStateException 分发器已经关闭
     */
    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("Redis 分发器已关闭");
        }
    }

    /**
     * 获取或创建Topic
     *
     * @param topic topic
     * @return 获取或创建topic的结果
     */
    private RTopic getOrCreateTopic(String topic) {
        return topicMap.computeIfAbsent(topic, redissonClient::getTopic);
    }
}
