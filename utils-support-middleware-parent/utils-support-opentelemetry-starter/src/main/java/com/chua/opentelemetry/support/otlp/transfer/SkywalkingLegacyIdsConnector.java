package com.chua.opentelemetry.support.otlp.transfer;

import com.chua.common.support.network.server.transfer.TransferFrame;
import com.chua.common.support.spi.annotations.Spi;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;

import java.util.Base64;

/**
 * SkyWalking 11.0.x 兼容连接器（SPI 名 {@code skywalking-11.0}）。
 * <p>
 * SkyWalking 11.0.0 的 OTLP/HTTP JSON 端点把 {@code traceId}/{@code spanId}/{@code parentSpanId}
 * 当成 base64 解码，而 OTLP/JSON 规范要求十六进制。结果导入的 ID 长度错误，链路与 SDK 记录对不上。
 * 该问题在 11.1.0 修复，因此对 11.0.x 需要把 ID 从十六进制改写为 base64 再发送。
 * </p>
 * <p>
 * 只改 ID 字段，其余报文原样透传；解析失败时整帧原样转发，不破坏报文。
 * </p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("skywalking-11.0")
public class SkywalkingLegacyIdsConnector extends AbstractOtlpTransferConnector {

    /**
     * JSON 解析器（线程安全）
     */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Override
    protected String name() {
        return "skywalking-11.0";
    }

    @Override
    protected TransferFrame transform(TransferFrame frame) {
        if (!convertible(frame)) {
            return frame;
        }
        try {
            JsonNode root = MAPPER.readTree((byte[]) frame.payload());
            for (JsonNode resourceSpan : root.path("resourceSpans")) {
                for (JsonNode scopeSpan : resourceSpan.path("scopeSpans")) {
                    for (JsonNode span : scopeSpan.path("spans")) {
                        rewrite(span, "traceId");
                        rewrite(span, "spanId");
                        rewrite(span, "parentSpanId");
                        for (JsonNode link : span.path("links")) {
                            rewrite(link, "traceId");
                            rewrite(link, "spanId");
                        }
                    }
                }
            }
            return withPayload(frame, MAPPER.writeValueAsBytes(root));
        } catch (Exception e) {
            log.warn("[OTLP] skywalking-11.0 改写 ID 失败，原样转发: {}", e.toString());
            return frame;
        }
    }

    /**
     * 把单个十六进制 ID 字段改写为 base64
     *
     * @param node  节点
     * @param field 字段名
     */
    private static void rewrite(JsonNode node, String field) {
        if (!(node instanceof ObjectNode object) || !object.hasNonNull(field)) {
            return;
        }
        byte[] bytes = hex((object.get(field).asText()));
        if (bytes != null) {
            object.put(field, Base64.getEncoder().encodeToString(bytes));
        }
    }

    /**
     * 十六进制转字节
     *
     * @param hex 十六进制串
     * @return 字节；非法返回 null
     */
    private static byte[] hex(String hex) {
        if (hex == null || hex.isEmpty() || hex.length() % 2 != 0) {
            return null;
        }
        byte[] bytes = new byte[hex.length() / 2];
        for (int i = 0; i < bytes.length; i++) {
            int high = half(hex.charAt(i * 2));
            int low = half(hex.charAt(i * 2 + 1));
            if (high < 0 || low < 0) {
                return null;
            }
            bytes[i] = (byte) ((high << 4) | low);
        }
        return bytes;
    }

    /**
     * 单个十六进制字符的值
     *
     * @param ch 字符
     * @return 0~15；非法返回 -1
     */
    private static int half(char ch) {
        if (ch >= '0' && ch <= '9') {
            return ch - '0';
        }
        if (ch >= 'a' && ch <= 'f') {
            return ch - 'a' + 10;
        }
        if (ch >= 'A' && ch <= 'F') {
            return ch - 'A' + 10;
        }
        return -1;
    }
}
