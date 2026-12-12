package com.chua.datalake.support.subscriber;

import com.chua.common.support.concurrent.offset.OffsetFlow;
import com.sun.net.httpserver.HttpServer;
import com.chua.datalake.support.model.DataEnvelope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link WebhookSubscriber} 门户测试：回放位点必须按事件 seq 置位，而不是按条数 +1。
 *
 * <p>门户口径：调用方只经订阅器 {@code onPush(PushPayload)} 投递（接收端是真实本地
 * HTTP 服务），断言落在「投递后当前位点等于事件 seq、回退 seq 被忽略、无 seq 旧载荷仍按计数推进」。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
class WebhookSubscriberPortalTest {

    private HttpServer server;
    private final List<String> bodies = new CopyOnWriteArrayList<>();

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    private WebhookSubscriber subscriber(String id, OffsetFlow flow) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hook", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            bodies.add(body);
            byte[] resp = "ok".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, resp.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(resp);
            }
        });
        server.setExecutor(new java.util.concurrent.ThreadPoolExecutor(
                0, Integer.MAX_VALUE, 60L, java.util.concurrent.TimeUnit.SECONDS,
                new java.util.concurrent.SynchronousQueue<>()));
        server.start();
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/hook";
        return new WebhookSubscriber(id, flow, url, Set.of(), null, 5000);
    }

    private DataEnvelope envelope(long seq, long timestamp) {
        DataEnvelope envelope = new DataEnvelope();
        envelope.setSeq(seq);
        envelope.setTimestamp(timestamp);
        envelope.setTraceId("trace-" + seq);
        envelope.setParsed(Map.of("seq", seq));
        return envelope;
    }

    @Test
    void replayAdvancesToEventSeqNotByCount() throws Exception {
        OffsetFlow flow = OffsetFlow.create().persistent(false).start();
        WebhookSubscriber subscriber = subscriber("sub-seq", flow);

        subscriber.onPush(PushPayload.of("sub-seq", envelope(42L, 1000L)));
        assertEquals(42L, subscriber.currentOffset(), "投递 seq=42 后位点必须置为 42，而不是计数 1");

        subscriber.onPush(PushPayload.of("sub-seq", envelope(7L, 2000L)));
        assertEquals(42L, subscriber.currentOffset(), "回退 seq 不得把位点拉回去");

        assertEquals(2, bodies.size(), "两条都应真实投递到接收端");
        assertTrue(bodies.get(0).contains("\"offset\":42"), "接收端报文位点必须是事件 seq: " + bodies.get(0));
    }

    @Test
    void legacyPayloadWithoutSeqStillAdvancesByCount() throws Exception {
        OffsetFlow flow = OffsetFlow.create().persistent(false).start();
        WebhookSubscriber subscriber = subscriber("sub-legacy", flow);

        subscriber.onPush(PushPayload.of("sub-legacy", envelope(0L, 3000L)));
        assertEquals(1L, subscriber.currentOffset(), "无 seq 旧载荷保持原 +1 计数语义");
    }
}
