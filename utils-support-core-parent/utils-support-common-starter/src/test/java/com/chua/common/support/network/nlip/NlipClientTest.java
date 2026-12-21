package com.chua.common.support.network.nlip;

import com.chua.common.support.lang.json.Json;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link NlipClient} / {@link NlipMessage} 门户测试：本机回环上的真实 NLIP 往返。
 *
 * <p>门户口径 = 调用方真正使用的两个类型：
 * {@link NlipClient#create(String, int)} / {@link NlipClient#send(NlipMessage)} 与
 * {@link NlipMessage} 的报文构造/提取能力。所有断言落在业务结论上——对端收到的报文内容、
 * 会话令牌的自动续传、非 2xx 的可读失败，而不是「没有抛异常」。</p>
 *
 * <p>服务端是测试内手写的 {@code HttpServer}，按 ECMA-431 语义在 {@code POST /nlip}
 * 收一个 NLIP 报文、回一个 NLIP 报文；不依赖外网，也不起任何常驻进程。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class NlipClientTest {

    /**
     * 测试用回环服务端。
     */
    private HttpServer server;

    /**
     * 服务端记录的请求报文，按到达顺序。
     */
    private final List<Map<String, Object>> received = new ArrayList<>();

    /**
     * 下一个响应的状态码，默认 200。
     */
    private int nextStatus = 200;

    /**
     * 下一步响应的附加文本，默认固定值。
     */
    private String replyText = "收到";

    @BeforeEach
    void startLoopback() throws Exception {
        received.clear();
        nextStatus = 200;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/nlip", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            Map<String, Object> request = Json.fromJson(body, LinkedHashMap.class);
            received.add(request);
            if (nextStatus >= 300) {
                byte[] detail = "{\"detail\":\"期望文本，收到结构化内容\"}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(nextStatus, detail.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(detail);
                }
                return;
            }
            NlipMessage reply = NlipMessage.createText(replyText);
            reply.addConversationToken("cid-1");
            byte[] bytes = reply.toJson().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.setExecutor(Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "nlip-test-server");
            thread.setDaemon(true);
            return thread;
        }));
        server.start();
    }

    @AfterEach
    void stopLoopback() {
        if (null != server) {
            server.stop(0);
        }
    }

    /**
     * 端点基址（不含路径）。
     *
     * @return {@code http://127.0.0.1:<port>}
     */
    private String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /**
     * 完整端点（含 {@code /nlip}）。
     *
     * @return {@code http://127.0.0.1:<port>/nlip}
     */
    private String endpoint() {
        return baseUrl() + NlipClient.DEFAULT_PATH;
    }

    /**
     * 回环主机名。
     *
     * @return {@code 127.0.0.1}
     */
    private String host() {
        return "127.0.0.1";
    }

    /**
     * 真实往返：请求文本送达对端，响应文本与令牌被正确解析。
     */
    @Test
    void sendRoundTripsTextAndRemembersConversationToken() {
        try (NlipClient client = NlipClient.create(host(), server.getAddress().getPort())) {
            assertEquals(baseUrl() + "/nlip", client.getEndpoint(), "host+port 必须拼成 /nlip 端点");

            NlipMessage reply = client.send(NlipMessage.createText("你好"));

            assertEquals("收到", reply.extractText(null), "对端返回的文本必须被提取出来");
            assertEquals("cid-1", client.getConversationToken(), "响应里的会话令牌必须被客户端记住");
            assertEquals(1, received.size(), "服务端必须恰好收到一次请求");
            assertEquals("text", received.get(0).get("format"), "报文 format 必须为 text");
            assertEquals("english", received.get(0).get("subformat"), "缺省语言必须是 english");
            assertEquals("你好", received.get(0).get("content"), "中文内容必须原样送达");
            assertFalse(received.get(0).containsKey("label"), "空字段不得出现在线上报文里");
        }
    }

    /**
     * 会话续传：后续报文未自带令牌时，客户端必须补上记住的令牌。
     */
    @Test
    void clientInjectsRememberedConversationToken() {
        try (NlipClient client = NlipClient.create(host(), server.getAddress().getPort())) {
            client.send(NlipMessage.createText("第一轮"));
            client.send(NlipMessage.createText("第二轮"));

            assertEquals(2, received.size());
            Map<String, Object> second = received.get(1);
            Object sub = second.get("submessages");
            assertNotNull(sub, "第二轮必须带上被自动注入的子报文");
            List<?> items = (List<?>) sub;
            assertEquals(1, items.size(), "只应注入一段会话令牌");
            Map<?, ?> token = (Map<?, ?>) items.get(0);
            assertEquals("token", token.get("format"));
            assertEquals("conversation", token.get("subformat"));
            assertEquals("cid-1", token.get("content"), "注入的必须是上一轮记住的令牌");
            assertEquals("第二轮", second.get("content"), "注入令牌不得改写主内容");
        }
    }

    /**
     * 报文自带令牌时不得被本地令牌覆盖。
     */
    @Test
    void explicitConversationTokenWins() {
        try (NlipClient client = NlipClient.create(host(), server.getAddress().getPort())) {
            client.send(NlipMessage.createText("建立会话"));
            NlipMessage message = NlipMessage.createText("换会话");
            message.addConversationToken("cid-2");
            client.send(message);

            Map<?, ?> token = (Map<?, ?>) ((List<?>) received.get(1).get("submessages")).get(0);
            assertEquals("cid-2", token.get("content"), "报文自带的令牌优先，不得被本地令牌替换");
        }
    }

    /**
     * 非 2xx 必须转成带状态码与正文的可读异常，且不得更新本地令牌。
     */
    @Test
    void nonSuccessStatusBecomesReadableException() {
        nextStatus = 400;
        try (NlipClient client = NlipClient.create(endpoint())) {
            NlipException error = assertThrows(NlipException.class,
                    () -> client.send(NlipMessage.createText("你好")));
            assertEquals(400, error.getStatusCode(), "异常必须带上 HTTP 状态码");
            assertTrue(error.getMessage().contains("400"), "异常信息必须包含状态码，实际: " + error.getMessage());
            assertTrue(error.getMessage().contains("期望文本"), "异常信息必须包含对端正文，实际: " + error.getMessage());
            assertNull(client.getConversationToken(), "失败响应不得污染本地会话令牌");
        }
    }

    /**
     * 报文序列化：字段名全小写、空字段被省略。
     */
    @Test
    void messageSerializesToLowercaseWithoutNulls() {
        NlipMessage message = NlipMessage.createText("hi");
        message.addJson(Map.of("k", "v"));
        message.addErrorCode("E42");

        String json = message.toJson();

        assertTrue(json.contains("\"format\":\"text\""), "字段名必须小写，实际: " + json);
        assertTrue(json.contains("\"subformat\":\"english\""), "实际: " + json);
        assertTrue(json.contains("\"submessages\""), "实际: " + json);
        assertFalse(json.contains("messagetype"), "null 的 messagetype 必须省略，实际: " + json);
        assertFalse(json.contains("\"label\""), "null 的 label 必须省略，实际: " + json);
        assertFalse(json.contains("messageType"), "不得输出 Java 驼峰名，实际: " + json);
    }

    /**
     * 解析容忍大小写与未登录字段（规范声明字段名大小写无关）。
     */
    @Test
    void parsesCaseInsensitiveEnvelope() {
        String json = "{\"MessageType\":\"control\",\"Format\":\"text\",\"SubFormat\":\"english\","
                + "\"Content\":\"hello\",\"SubMessages\":[{\"Format\":\"token\","
                + "\"SubFormat\":\"conversation\",\"Content\":\"cid-9\"}],\"Extra\":1}";

        NlipMessage message = NlipMessage.fromJson(json);

        assertEquals("text", message.getFormat(), "Format 必须被识别");
        assertEquals("english", message.getSubformat(), "SubFormat 必须被识别");
        assertEquals("hello", message.getContent());
        assertEquals("control", message.getMessageType(), "MessageType 必须被识别");
        assertTrue(message.isControlMessage(), "control 必须判定为控制报文");
        assertEquals("cid-9", message.extractConversationToken(), "大小写混写的子报文也必须能提取令牌");
    }

    /**
     * 提取语义：format 严格、subformat/label 传 null 即通配，顺序为主内容在前。
     */
    @Test
    void extractSemanticsFollowReferenceImplementation() {
        NlipMessage message = NlipMessage.createText("main");
        message.addText("第二段", "chinese", null);
        message.addText("带标签", "english", "note");
        message.addGeneric("原始值", "custom", null);

        assertEquals("main", message.extractField("TEXT", null, null), "format 比较必须大小写无关");
        assertNull(message.extractField("token", null, null), "format 不匹配必须返回 null");

        List<Object> texts = message.extractFieldList("text", null);
        assertEquals(3, texts.size(), "主内容 + 两段子报文，实际: " + texts);
        assertEquals("main", texts.get(0), "主内容必须排在最前");
        assertEquals("第二段", texts.get(1));
        assertEquals("带标签", texts.get(2));

        assertEquals("main 带标签", message.extractText("english", " "), "english 只命中主内容与带标签片段");
        assertEquals("main|带标签", message.extractText("english", "|"), "分隔符必须可自定义");
        assertEquals("第二段", message.extractText("chinese"), "chinese 只命中中文片段");
        assertNull(message.extractText("japanese"), "无命中必须返回 null");

        assertEquals("带标签", message.findLabeledSubmessage("NOTE").getContent(), "标签比较必须大小写无关");
        assertNull(message.findLabeledSubmessage("nope"));
        assertNull(message.findLabeledSubmessage(null), "label 为 null 时必须返回 null 而不是抛异常");
    }

    /**
     * 错误码与错误描述是两段不同子报文（参考实现同名方法互相覆盖）。
     */
    @Test
    void errorCodeAndTextAreDistinct() {
        NlipMessage message = NlipMessage.createText("x");
        message.addErrorCode("E42");
        message.addErrorText("磁盘已满");

        assertEquals("E42", single(message.extractFieldList("error", "code", null)),
                "错误码必须落在 subformat=code");
        assertEquals("磁盘已满", single(message.extractFieldList("error", "text", null)),
                "错误描述必须落在 subformat=text");
        assertEquals(2, ((List<?>) message.toDict().get("submessages")).size(), "两段都必须保留");
    }

    /**
     * 取列表首项。
     *
     * @param values 列表
     * @return 首项；空列表返回 null
     */
    private static Object single(List<Object> values) {
        return values.isEmpty() ? null : values.get(0);
    }

    /**
     * 令牌写入的分流：会话/鉴权走保留通道且不重复添加。
     */
    @Test
    void tokenRoutingHonoursReservedSubformats() {
        NlipMessage message = NlipMessage.createText("x");
        message.addToken("cid-1", "conversation", null);
        message.addToken("cid-2", "conversation", null);
        message.addAuthenticationToken("secret");
        message.addAuthenticationToken("secret2");
        message.addToken("opaque", "custom", null);

        assertEquals("cid-1", message.extractConversationToken(), "会话令牌只保留第一次写入的值");
        assertEquals("secret", message.extractAuthenticationToken(), "鉴权令牌不重复添加");
        assertEquals("opaque", message.extractToken("custom"), "自定义令牌按自身 subformat 落库");
        assertEquals(3, ((List<?>) message.toDict().get("submessages")).size(),
                "会话 1 + 鉴权 1 + 自定义 1");
    }

    /**
     * 工厂与内容构造的子格式口径。
     */
    @Test
    void factoriesProduceExpectedEnvelope() {
        NlipMessage control = NlipMessage.createControl("stop");
        assertTrue(control.isControlMessage(), "createControl 必须带 messagetype=control");
        assertEquals("text", control.getFormat());

        NlipMessage image = NlipMessage.createImage("base64...", "png", null, null);
        assertEquals("binary", image.getFormat());
        assertEquals("image/png", image.getSubformat(), "二进制子格式必须是 类型/编码");

        NlipMessage json = NlipMessage.createJson(Map.of("a", 1), null, null);
        assertEquals("structured", json.getFormat());
        assertEquals("JSON", json.getSubformat(), "JSON 子格式按规范写作大写");

        NlipMessage gps = NlipMessage.createLocationGps("121.47,31.23", null, null);
        assertEquals("location", gps.getFormat());
        assertEquals("gps", gps.getSubformat());
    }

    /**
     * 构建器校验：空端点与非 HTTP 端点必须立刻拒绝。
     */
    @Test
    void builderRejectsInvalidEndpoint() {
        assertThrows(IllegalArgumentException.class, () -> NlipClient.builder().build(),
                "缺少端点必须报错");
        assertThrows(IllegalArgumentException.class,
                () -> NlipClient.builder().url("ftp://127.0.0.1/nlip").build(),
                "非 http/https 端点必须报错");
        try (NlipClient client = NlipClient.builder().host("127.0.0.1", 8080, "nlip").build()) {
            assertEquals("http://127.0.0.1:8080/nlip",
                    client.getEndpoint(), "自定义路径必须补前导斜杠");
        }
    }

    /**
     * 会话令牌的保留后缀解析。
     */
    @Test
    void reservedSuffixParsing() {
        assertEquals("zh", NlipReserved.suffixOf("conversation-zh", "-"), "会话前缀后的后缀必须被取出");
        assertEquals("", NlipReserved.suffixOf("conversation"), "无后缀时返回空串");
        assertEquals("plain", NlipReserved.suffixOf("plain", "-"), "非保留前缀原样返回");
        assertNull(NlipReserved.suffixOf(null), "入参 null 必须返回 null");
        assertTrue(NlipReserved.isControl("CONTROL"), "控制报文判定必须大小写无关");
        assertFalse(NlipReserved.isControl("controller"), "控制报文按等值判定，不得前缀误判");
        assertTrue(NlipReserved.isConversation("Conversation-B"), "会话前缀判定必须大小写无关");
    }

    /**
     * 格式枚举的解析与规范化。
     */
    @Test
    void formatNormalization() {
        assertEquals(NlipFormat.TEXT, NlipFormat.from("TEXT"));
        assertEquals(NlipFormat.ERROR, NlipFormat.from(" error "), "error 属参考实现扩展取值，必须被识别");
        assertNull(NlipFormat.from("unknown"), "未知取值返回 null");
        assertNull(NlipFormat.from(null));
        assertEquals("token", NlipFormat.normalize("Token"), "命中枚举时规范化为小写");
        assertEquals("weird", NlipFormat.normalize("weird"), "未命中时原样返回");
        assertFalse(NlipFormat.supports("weird"));
    }

    /**
     * 关闭客户端不得影响后续调用（共享 HTTP 执行器不随单个客户端释放）。
     */
    @Test
    void closeDoesNotBreakSharedExecutor() {
        NlipClient first = NlipClient.create(endpoint());
        first.close();

        try (NlipClient second = NlipClient.create(endpoint())) {
            assertEquals("收到", second.sendText("close 之后仍可用"), "close 后新客户端必须照常工作");
        }
    }
}
