package com.chua.common.support.network.server.transfer;

import com.chua.common.support.network.client.ClientRequest;
import com.chua.common.support.network.client.ClientResponse;
import com.chua.common.support.network.client.ReactiveHttpClient;
import com.chua.common.support.network.http.HttpHeader;
import com.chua.common.support.network.http.HttpMethod;
import com.chua.common.support.spi.annotations.Spi;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.Map;

/**
 * HTTP 传输连接器。
 *
 * <p>把 {@link TransferFrame.Type#REQUEST} 请求帧经 {@link ReactiveHttpClient} 真实转发到目标端，
 * 并把目标端响应还原为 {@link TransferFrame.Type#RESPONSE} 帧。并发度由构造参数控制，
 * 未显式给出或非法值回落 {@link #DEFAULT_CONCURRENCY}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("http")
public class HttpTransferConnector implements TransferConnector {

    /**
     * 默认并发度
     */
    public static final int DEFAULT_CONCURRENCY = 8;

    /**
     * HTTP 客户端
     */
    private final ReactiveHttpClient client;

    /**
     * 转发并发度
     */
    private final int concurrency;

    /**
     * 默认构造：自建 HTTP 客户端与默认并发度。
     */
    public HttpTransferConnector() {
        this(ReactiveHttpClient.of(), DEFAULT_CONCURRENCY);
    }

    /**
     * 指定客户端与并发度构造。
     *
     * @param client      HTTP 客户端
     * @param concurrency 并发度，小于等于 0 时回落 {@link #DEFAULT_CONCURRENCY}
     */
    public HttpTransferConnector(ReactiveHttpClient client, int concurrency) {
        this.client = client;
        this.concurrency = concurrency > 0 ? concurrency : DEFAULT_CONCURRENCY;
    }

    @Override
    public Flux<TransferFrame> transfer(TransferContext context, Flux<TransferFrame> frames) {
        return frames
                .filter(frame -> frame != null && frame.type() == TransferFrame.Type.REQUEST)
                .flatMap(frame -> forward(context, frame), concurrency);
    }

    @Override
    public TransferCapability capability() {
        // 字节级中继不解析载荷，工具定义与工具调用随原报文透传，因此支持 tool_call。
        return new TransferCapability("http", "http", "http", false, true, true);
    }

    /**
     * 转发单个请求帧，并把响应帧还原。
     *
     * @param context 传输上下文
     * @param frame   请求帧
     * @return 响应帧
     */
    private Mono<TransferFrame> forward(TransferContext context, TransferFrame frame) {
        return client.executeAsync(toRequest(context, frame)).map(this::toFrame);
    }

    /**
     * 把请求帧构造为 HTTP 请求。
     *
     * <p>目标地址：优先 {@code ctx.target + uri} 拼接（两者都非空时），
     * 否则取「非空的 uri」或「非空的 target」。</p>
     *
     * @param context 传输上下文
     * @param frame   请求帧
     * @return HTTP 请求
     */
    private ClientRequest toRequest(TransferContext context, TransferFrame frame) {
        String uri = asString(frame.metadata().get("uri"));
        String target = context.target();
        String url;
        if (target == null) {
            url = uri;
        } else if (uri == null) {
            url = target;
        } else {
            url = target + uri;
        }

        ClientRequest request = ClientRequest.of(url, parseMethod(frame.metadata().get("method")));

        Object payload = frame.payload();
        if (payload instanceof byte[] body && body.length > 0) {
            request.setBody(body);
        }

        String contentType = asString(frame.metadata().get("contentType"));
        if (contentType != null && !contentType.isBlank()) {
            request.header("Content-Type", contentType);
        }

        Object headers = frame.metadata().get("headers");
        if (headers instanceof Map<?, ?> map) {
            map.forEach((name, value) -> request.header(String.valueOf(name), String.valueOf(value)));
        }
        return request;
    }

    /**
     * 把 HTTP 响应还原为响应帧。
     *
     * @param response HTTP 响应
     * @return 响应帧
     */
    private TransferFrame toFrame(ClientResponse response) {
        Map<String, Object> metadata = new java.util.LinkedHashMap<>();
        metadata.put("status", Integer.valueOf(response.getStatusCode()));
        String contentType = headerCaseInsensitive(response.getHeaders(), "Content-Type");
        if (contentType != null) {
            metadata.put("contentType", contentType);
        }
        return new TransferFrame(TransferFrame.Type.RESPONSE, response.getBody(), metadata);
    }

    /**
     * 大小写不敏感地取响应头。
     *
     * @param header 响应头容器
     * @param name   头名
     * @return 头值；缺失返回 null
     */
    private String headerCaseInsensitive(HttpHeader header, String name) {
        if (header == null) {
            return null;
        }
        String value = header.get(name);
        if (value != null) {
            return value;
        }
        for (Map.Entry<String, String> entry : header.toMap().entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name)) {
                return entry.getValue();
            }
        }
        return null;
    }

    /**
     * 解析请求方法。
     *
     * @param value 方法名
     * @return HTTP 方法，缺省 GET
     */
    private HttpMethod parseMethod(Object value) {
        if (value == null) {
            return HttpMethod.GET;
        }
        return HttpMethod.valueOf(String.valueOf(value));
    }

    /**
     * 对象转字符串。
     *
     * @param value 值
     * @return 字符串，null 原样返回
     */
    private String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
