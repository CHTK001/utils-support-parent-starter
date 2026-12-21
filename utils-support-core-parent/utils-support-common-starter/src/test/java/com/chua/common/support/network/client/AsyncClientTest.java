package com.chua.common.support.network.client;

import com.chua.common.support.network.sync.SyncFlowListener;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link AsyncClient} / {@link AbstractAsyncClient} 门户测试。
 *
 * <p>门户口径 = 调用方真正使用的入口：{@code connectAsync()} / {@code disconnectAsync()} /
 * {@code onStart..onClosed} / {@code onEvent} / {@code events()} / {@code close()}，
 * 以及 {@link AsyncClient#listener(SyncFlowListener)} 的适配。
 * 断言落在业务结论上——回调的**顺序**、四段生命周期是否真的区分、帧是否同时到达
 * 回调与流、关闭是否幂等、单回调抛异常是否影响其余，而不是「没有抛异常」。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class AsyncClientTest {

    /**
     * 测试用异步客户端：连接状态由标志位控制，doConnect/doDisconnect 可断言调用次数。
     */
    static final class FakeAsyncClient extends AbstractAsyncClient<String> {

        /**
         * 记录回调发生顺序。
         */
        final List<String> trace = new CopyOnWriteArrayList<>();

        /**
         * doConnect 调用次数。
         */
        final AtomicInteger connectCalls = new AtomicInteger();

        /**
         * doDisconnect 调用次数。
         */
        final AtomicInteger disconnectCalls = new AtomicInteger();

        /**
         * 是否连接成功。
         */
        final AtomicBoolean connected = new AtomicBoolean(false);

        /**
         * doConnect 是否抛异常。
         */
        volatile boolean failConnect;

        FakeAsyncClient() {
            onStart(() -> trace.add("start"));
            onStarted(() -> trace.add("started"));
            onClose(() -> trace.add("close"));
            onClosed(() -> trace.add("closed"));
        }

        @Override
        protected void doConnect() {
            connectCalls.incrementAndGet();
            if (failConnect) {
                throw new IllegalStateException("握手失败");
            }
            connected.set(true);
        }

        @Override
        protected void doDisconnect() {
            disconnectCalls.incrementAndGet();
            connected.set(false);
        }

        @Override
        public boolean isConnected() {
            return connected.get();
        }

        /**
         * 对外暴露 emit 供测试推帧。
         *
         * @param frame 帧
         * @return 是否派发
         */
        boolean push(String frame) {
            return emit(frame);
        }
    }

    /**
     * 四段生命周期顺序：onStart → onStarted，onClose → onClosed。
     */
    @Test
    void lifecycleCallbacksFireInOrder() throws Exception {
        FakeAsyncClient client = new FakeAsyncClient();
        client.connectAsync().block(Duration.ofSeconds(5));

        assertEquals(List.of("start", "started"), client.trace,
                "建连必须先 onStart 再 onStarted，实际 " + client.trace);
        assertTrue(client.isConnected(), "建连完成后状态应为已连接");

        client.disconnectAsync().block(Duration.ofSeconds(5));
        assertEquals(List.of("start", "started", "close", "closed"), client.trace,
                "断开必须先 onClose 再 onClosed，实际 " + client.trace);
        assertFalse(client.isConnected());
    }

    /**
     * 建连失败：onStart 已触发、onStarted 不触发、onError 收到原因。
     */
    @Test
    void connectFailureSkipsStartedAndReportsError() {
        FakeAsyncClient client = new FakeAsyncClient();
        client.failConnect = true;
        List<Throwable> errors = new CopyOnWriteArrayList<>();
        client.onError(errors::add);

        RuntimeException error = assertThrows(RuntimeException.class,
                () -> client.connectAsync().block(Duration.ofSeconds(5)));

        assertTrue(error.getMessage().contains("握手失败") || error.getCause() != null,
                "失败原因必须可读，实际: " + error);
        assertEquals(List.of("start"), client.trace,
                "失败时只能有 onStart，绝不能有 onStarted，实际 " + client.trace);
        assertEquals(1, errors.size(), "onError 必须收到一次");
        assertFalse(client.isConnected());
    }

    /**
     * 数据帧双通道：onEvent 回调与 events() 流都能拿到，且顺序一致。
     */
    @Test
    void eventReachesBothCallbackAndFlux() throws Exception {
        FakeAsyncClient client = new FakeAsyncClient();
        List<String> callbacks = new CopyOnWriteArrayList<>();
        client.onEvent(callbacks::add);

        List<String> streamed = new CopyOnWriteArrayList<>();
        CountDownLatch latch = new CountDownLatch(3);
        client.events().subscribe(frame -> {
            streamed.add(frame);
            latch.countDown();
        });

        client.push("a");
        client.push("b");
        client.push("c");

        assertTrue(latch.await(5, TimeUnit.SECONDS), "流必须收到三帧");
        assertEquals(List.of("a", "b", "c"), callbacks, "回调顺序必须与推送一致");
        assertEquals(List.of("a", "b", "c"), streamed, "流顺序必须与推送一致");
    }

    /**
     * 关闭幂等：重复 close 不重复触发回调。
     */
    @Test
    void closeIsIdempotent() {
        FakeAsyncClient client = new FakeAsyncClient();
        client.connectAsync().block(Duration.ofSeconds(5));

        client.close();
        client.close();
        client.close();

        assertEquals(List.of("start", "started", "close", "closed"), client.trace,
                "重复关闭不得重复触发回调，实际 " + client.trace);
        assertEquals(1, client.disconnectCalls.get(), "doDisconnect 只应执行一次");
        assertTrue(client.isClosed());
    }

    /**
     * 关闭后：不能再连接、帧被丢弃。
     */
    @Test
    void closedClientRejectsConnectAndDropsEvents() {
        FakeAsyncClient client = new FakeAsyncClient();
        client.close();

        assertThrows(IllegalStateException.class,
                () -> client.connectAsync().block(Duration.ofSeconds(5)),
                "关闭后连接必须失败");
        assertFalse(client.push("late"), "关闭后帧必须被丢弃");
    }

    /**
     * 未连接时 disconnectAsync 幂等且不触发任何回调。
     */
    @Test
    void disconnectWhenNotConnectedIsNoop() {
        FakeAsyncClient client = new FakeAsyncClient();
        Boolean result = client.disconnectAsync().block(Duration.ofSeconds(5));

        assertEquals(Boolean.TRUE, result);
        assertTrue(client.trace.isEmpty(), "未连接时不触发回调，实际 " + client.trace);
        assertEquals(0, client.disconnectCalls.get());
    }

    /**
     * 单个回调抛异常不影响其余回调与主流程。
     */
    @Test
    void throwingCallbackDoesNotBreakOthers() throws Exception {
        FakeAsyncClient client = new FakeAsyncClient();
        client.onStarted(() -> {
            throw new IllegalStateException("故意抛错");
        });
        List<String> received = new CopyOnWriteArrayList<>();
        client.onEvent(frame -> {
            throw new IllegalStateException("回调炸了");
        });
        client.onEvent(received::add);

        client.connectAsync().block(Duration.ofSeconds(5));
        assertTrue(client.isConnected(), "回调抛异常不得阻断建连");
        assertEquals(List.of("start", "started"), client.trace,
                "后续回调仍应执行，实际 " + client.trace);

        client.push("x");
        assertEquals(List.of("x"), received, "抛异常的回调不得影响后续回调");
    }

    /**
     * SyncFlowListener 适配：onStart/onMessage/onStop/onError 全部打通。
     */
    @Test
    void syncFlowListenerAdapterMapsAllCallbacks() throws Exception {
        FakeAsyncClient client = new FakeAsyncClient();
        List<String> trace = new CopyOnWriteArrayList<>();
        List<Throwable> errors = new CopyOnWriteArrayList<>();

        SyncFlowListener legacy = new SyncFlowListener() {
            @Override
            public void onStart() {
                trace.add("legacy-start");
            }

            @Override
            public void onStop() {
                trace.add("legacy-stop");
            }

            @Override
            public void onMessage(String topic, Object message) {
                trace.add("legacy-msg:" + message);
            }

            @Override
            public void onError(String topic, Throwable cause) {
                errors.add(cause);
            }
        };

        client.listener(AsyncClient.listener(legacy));
        client.connectAsync().block(Duration.ofSeconds(5));
        client.push("hello");
        client.disconnectAsync().block(Duration.ofSeconds(5));

        assertTrue(trace.contains("legacy-start"), "SyncFlowListener.onStart 必须被触发，实际 " + trace);
        assertTrue(trace.contains("legacy-msg:hello"), "onMessage 必须收到帧，实际 " + trace);
        assertTrue(trace.contains("legacy-stop"), "onStop 必须被触发，实际 " + trace);

        client.emitError(new RuntimeException("boom"));
        assertEquals(1, errors.size(), "onError 必须透传，实际 " + errors);
    }

    /**
     * events() 多次调用返回同一份流：第二个订阅者也拿到全部帧（广播语义）。
     */
    @Test
    void eventsIsMulticastToMultipleSubscribers() throws Exception {
        FakeAsyncClient client = new FakeAsyncClient();
        Flux<String> events = client.events();
        assertNotNull(events);

        List<String> first = new CopyOnWriteArrayList<>();
        List<String> second = new CopyOnWriteArrayList<>();
        CountDownLatch latch = new CountDownLatch(2);
        events.subscribe(frame -> {
            first.add(frame);
            latch.countDown();
        });
        events.subscribe(frame -> {
            second.add(frame);
            latch.countDown();
        });

        client.push("shared");

        assertTrue(latch.await(5, TimeUnit.SECONDS), "两个订阅者都应收到帧");
        assertEquals(List.of("shared"), first);
        assertEquals(List.of("shared"), second, "第二个订阅者同样要拿到帧（广播而非单播）");
    }

    /**
     * 同步 connect/close 走 AsyncClient 的阻塞包装，行为与异步一致。
     */
    @Test
    void syncWrappersMirrorAsyncBehavior() {
        FakeAsyncClient client = new FakeAsyncClient();
        Client returned = client.connect();
        assertEquals(client, returned, "connect() 应返回自身，保持链式与 Client 契约");
        assertTrue(client.isConnected());
        assertEquals(List.of("start", "started"), client.trace);

        client.close();
        assertEquals(List.of("start", "started", "close", "closed"), client.trace);
    }

    /**
     * 重复 connectAsync 不重复建连（在途/已连接都短路）。
     */
    @Test
    void repeatedConnectDoesNotDuplicate() {
        FakeAsyncClient client = new FakeAsyncClient();
        client.connectAsync().block(Duration.ofSeconds(5));
        client.connectAsync().block(Duration.ofSeconds(5));
        client.connectAsync().block(Duration.ofSeconds(5));

        assertEquals(1, client.connectCalls.get(), "已连接时不得重复建连");
        assertEquals(List.of("start", "started"), client.trace,
                "不得重复触发建连回调，实际 " + client.trace);
        client.close();
    }
}
