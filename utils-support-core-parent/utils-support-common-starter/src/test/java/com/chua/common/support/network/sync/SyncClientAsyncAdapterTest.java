package com.chua.common.support.network.sync;

import com.chua.common.support.network.client.AsyncClient;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SyncClient#asAsync()} 门户测试：既有 sync 客户端直接当 {@link AsyncClient} 用。
 *
 * <p>断言重点：四段生命周期在 sync 语义下是否**如实**映射（发起/完成各自真实，
 * 不是猜的）、数据帧是否经同一套桥接到达回调与流、关闭是否移除桥接监听器避免泄漏。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class SyncClientAsyncAdapterTest {

    /**
     * 最小 SyncClient：记录调用，连接状态由 connect/disconnect 切换。
     */
    static final class FakeSyncClient implements SyncClient {

        /**
         * 已注册的监听器。
         */
        final List<SyncFlowListener> listeners = new CopyOnWriteArrayList<>();

        /**
         * 连接状态。
         */
        final AtomicBoolean connected = new AtomicBoolean(false);

        /**
         * connect 调用次数。
         */
        final AtomicInteger connectCalls = new AtomicInteger();

        /**
         * disconnect 调用次数。
         */
        final AtomicInteger disconnectCalls = new AtomicInteger();

        @Override
        public SyncClient connect() {
            connectCalls.incrementAndGet();
            connected.set(true);
            return this;
        }

        @Override
        public SyncClient disconnect() {
            disconnectCalls.incrementAndGet();
            connected.set(false);
            return this;
        }

        @Override
        public boolean isConnected() {
            return connected.get();
        }

        @Override
        public String getClientId() {
            return "fake";
        }

        @Override
        public void send(String topic, Object message) {
        }

        @Override
        public void subscribe(String topic, SyncMessageHandler handler) {
        }

        @Override
        public void unsubscribe(String topic) {
        }

        @Override
        public void addListener(SyncFlowListener listener) {
            listeners.add(listener);
        }

        @Override
        public void removeListener(SyncFlowListener listener) {
            listeners.remove(listener);
        }

        @Override
        public Map<String, Object> getMetadata() {
            return Map.of();
        }

        @Override
        public void close() {
            disconnect();
        }

        /**
         * 向已注册监听器派发消息，模拟收到数据帧。
         *
         * @param message 帧
         */
        void push(Object message) {
            for (SyncFlowListener listener : listeners) {
                listener.onMessage("topic", message);
            }
        }
    }

    /**
     * 四段回调如实映射：发起→完成各在 connect/disconnect 前后。
     */
    @Test
    void lifecycleMapsBeforeAndAfterDelegateCalls() throws Exception {
        FakeSyncClient delegate = new FakeSyncClient();
        AsyncClient<String> async = delegate.asAsync();
        List<String> trace = new CopyOnWriteArrayList<>();

        async.onStart(() -> trace.add("start:" + delegate.connectCalls.get()))
                .onStarted(() -> trace.add("started:" + delegate.connectCalls.get()))
                .onClose(() -> trace.add("close:" + delegate.disconnectCalls.get()))
                .onClosed(() -> trace.add("closed:" + delegate.disconnectCalls.get()));

        async.connectAsync().block(Duration.ofSeconds(5));
        async.disconnectAsync().block(Duration.ofSeconds(5));

        assertEquals(List.of("start:0", "started:1", "close:0", "closed:1"), trace,
                "onStart 必须在 connect 前、onStarted 在 connect 后（同理 close/closed），实际 " + trace);
        assertTrue(delegate.connectCalls.get() == 1 && delegate.disconnectCalls.get() == 1);
    }

    /**
     * 数据帧经桥接同时到达回调与流。
     */
    @Test
    void messageReachesCallbackAndFlux() throws Exception {
        FakeSyncClient delegate = new FakeSyncClient();
        AsyncClient<String> async = delegate.asAsync();
        List<String> viaCallback = new CopyOnWriteArrayList<>();
        List<String> viaFlux = new CopyOnWriteArrayList<>();
        CountDownLatch latch = new CountDownLatch(2);

        async.onEvent(viaCallback::add);
        Flux<String> events = async.events();
        events.subscribe(frame -> {
            viaFlux.add(frame);
            latch.countDown();
        });

        delegate.push("frame-1");
        delegate.push("frame-2");

        assertTrue(latch.await(5, TimeUnit.SECONDS), "流必须收到两帧");
        assertEquals(List.of("frame-1", "frame-2"), viaCallback);
        assertEquals(List.of("frame-1", "frame-2"), viaFlux);
    }

    /**
     * 关闭时移除桥接监听器，避免 delegate 持有已废弃视图。
     */
    @Test
    void closeRemovesBridgeListener() {
        FakeSyncClient delegate = new FakeSyncClient();
        AsyncClient<String> async = delegate.asAsync();
        assertEquals(1, delegate.listeners.size(), "构造视图时应挂一个桥接监听器");

        async.close();
        assertTrue(delegate.listeners.isEmpty(), "关闭后必须移除桥接监听器，实际残留 " + delegate.listeners.size());
        assertEquals(1, delegate.disconnectCalls.get(), "关闭应断开一次");

        async.close();
        assertEquals(1, delegate.disconnectCalls.get(), "重复关闭幂等");
    }

    /**
     * isConnected 直接反映 delegate 状态。
     */
    @Test
    void isConnectedReflectsDelegate() {
        FakeSyncClient delegate = new FakeSyncClient();
        AsyncClient<String> async = delegate.asAsync();
        assertFalse(async.isConnected());

        delegate.connect();
        assertTrue(async.isConnected(), "delegate 连接后视图必须同步为已连接");
    }

    /**
     * 关闭后不再派发帧。
     */
    @Test
    void closedViewDropsFrames() {
        FakeSyncClient delegate = new FakeSyncClient();
        AsyncClient<String> async = delegate.asAsync();
        List<String> received = new CopyOnWriteArrayList<>();
        async.onEvent(received::add);

        async.close();
        delegate.push("late");

        assertTrue(received.isEmpty(), "关闭后不得再派发，实际 " + received);
    }
}
