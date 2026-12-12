package com.chua.datalake.support.subscriber;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.realtime.RealTimeChannel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link RealTimeChannel} 门户测试：订阅登记—投递—主题过滤—异常隔离。
 *
 * <p>门户入口 = SPI 按名取 {@code subscriber} 通道后 {@code deliver(envelope)}，
 * 订阅端经进程级 {@link SubscriberRegistry} 登记真实订阅器（测试内匿名实现只
 * 记录收到的载荷，不替身产品逻辑）。断言落在业务结论上：注册表、无订阅者时
 * {@code deliver=false}（Sink 据此记 SINK_FAIL，不得静默丢弃）、空信封拒绝、
 * 全量订阅收全部、主题订阅只收命中、无主题信封只投全量、坏订阅器抛错不影响
 * 其它订阅器且不拖垮投递、注销后恢复无人认领。</p>
 */
class RealTimeChannelTest {

    private SubscriberRegistry registry;
    private List<PushPayload> allReceived;
    private List<PushPayload> themedReceived;

    private static DataEnvelope envelope(String topic, Map<String, Object> parsed) {
        DataEnvelope envelope = new DataEnvelope(new LinkedHashMap<>(parsed));
        envelope.setPipelineId("realtime-test");
        if (topic != null) {
            envelope.setTopics(Set.of(topic));
        }
        return envelope;
    }

    private static Subscriber recording(String id, Set<String> topics, List<PushPayload> sink) {
        return new Subscriber() {
            @Override
            public String subscriberId() {
                return id;
            }

            @Override
            public Set<String> topics() {
                return topics;
            }

            @Override
            public void onPush(PushPayload payload) {
                sink.add(payload);
            }
        };
    }

    @BeforeEach
    void resetRegistry() {
        registry = SubscriberRegistry.getInstance();
        registry.clear();
        allReceived = new CopyOnWriteArrayList<>();
        themedReceived = new CopyOnWriteArrayList<>();
    }

    @AfterEach
    void clearRegistry() {
        registry.clear();
    }

    @Test
    void subscriberChannelIsRegistered() {
        assertTrue(ServiceProvider.of(RealTimeChannel.class).getExtensions().contains("SUBSCRIBER"),
                "注册表必须含 SUBSCRIBER，实际 "
                        + ServiceProvider.of(RealTimeChannel.class).getExtensions());
        RealTimeChannel channel = ServiceProvider.of(RealTimeChannel.class).getExtension("subscriber");
        assertNotNull(channel);
        assertEquals(SubscriberChannel.class, channel.getClass());
        assertEquals("subscriber", channel.name());
    }

    @Test
    void deliverWithoutSubscriberFailsExplicitly() {
        RealTimeChannel channel = ServiceProvider.of(RealTimeChannel.class).getExtension("subscriber");
        assertNotNull(channel);
        assertFalse(channel.deliver(envelope("t1", Map.of("a", 1))),
                "无订阅者时必须返回 false（由 Sink 记 SINK_FAIL），不得谎报已投递");
        assertFalse(channel.deliver(null), "空信封必须返回 false");
    }

    @Test
    void themedAndFullSubscribersReceiveByTopic() {
        registry.register(recording("all-sub", Set.of(), allReceived));
        registry.register(recording("themed-sub", Set.of("t1"), themedReceived));
        RealTimeChannel channel = ServiceProvider.of(RealTimeChannel.class).getExtension("subscriber");
        assertNotNull(channel);
        assertEquals(2, registry.size());
        assertTrue(registry.contains("all-sub"));

        assertTrue(channel.deliver(envelope("t1", Map.of("a", 1))),
                "命中主题的投递必须成功");
        assertEquals(1, allReceived.size(), "全量订阅必须收到 t1 信封");
        assertEquals(1, themedReceived.size(), "主题订阅必须收到 t1 信封");
        assertEquals(Map.of("a", 1), allReceived.get(0).getData());

        allReceived.clear();
        themedReceived.clear();
        assertTrue(channel.deliver(envelope("t2", Map.of("b", 2))));
        assertEquals(1, allReceived.size(), "全量订阅必须收到 t2 信封");
        assertEquals(0, themedReceived.size(), "主题订阅不得收到未声明主题");

        allReceived.clear();
        themedReceived.clear();
        assertTrue(channel.deliver(envelope(null, Map.of("c", 3))));
        assertEquals(1, allReceived.size(), "无主题信封只能被全量订阅命中");
        assertEquals(0, themedReceived.size(), "声明主题的订阅不得收到无主题信封");
    }

    @Test
    void brokenSubscriberDoesNotBlockOthersAndUnregisterRestoresEmpty() {
        Subscriber broken = new Subscriber() {
            @Override
            public String subscriberId() {
                return "broken-sub";
            }

            @Override
            public void onPush(PushPayload payload) {
                throw new RuntimeException("boom-test");
            }
        };
        registry.register(recording("all-sub", Set.of(), allReceived));
        registry.register(broken);
        RealTimeChannel channel = ServiceProvider.of(RealTimeChannel.class).getExtension("subscriber");
        assertNotNull(channel);

        assertTrue(channel.deliver(envelope("t1", Map.of("a", 1))),
                "坏订阅器抛错不得拖垮整次投递");
        assertEquals(1, allReceived.size(), "坏订阅器不得阻断其它订阅器收到数据");

        registry.unregister("all-sub");
        assertFalse(channel.deliver(envelope("t1", Map.of("a", 2))),
                "注销后只剩坏订阅器时必须返回 false");

        registry.unregister("broken-sub");
        assertEquals(0, registry.size());
        assertFalse(channel.deliver(envelope("t1", Map.of("a", 3))),
                "全部注销后必须恢复无人认领");
    }
}
