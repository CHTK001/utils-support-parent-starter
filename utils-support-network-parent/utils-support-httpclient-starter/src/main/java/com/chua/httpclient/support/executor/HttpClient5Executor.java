package com.chua.httpclient.support.executor;

import com.chua.common.support.network.client.ClientRequest;
import com.chua.common.support.reflection.ReflectUtils;
import com.chua.common.support.network.client.ClientResponse;
import com.chua.common.support.network.client.spi.HttpClientExecutor;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.spi.annotations.ConditionalOnClass;
import org.apache.hc.client5.http.classic.methods.*;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.CloseableHttpResponse;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.apache.hc.core5.util.Timeout;
import lombok.extern.slf4j.Slf4j;

import java.net.URI;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 基于 Apache HTTP客户端5 的 HTTP 客户端执行器
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
@Spi("httpclient5")
@ConditionalOnClass("org.apache.hc.client5.http.classic.methods.HttpGet")
public class HttpClient5Executor implements HttpClientExecutor {

    /**
     * Apache HTTP客户端5 客户端实例
     */
    private volatile CloseableHttpClient client;

    /**
     * Apache HTTP客户端5 流式客户端实例（关闭内容解码，execute 只读响应头）
     */
    private volatile CloseableHttpClient streamingClient;

    /**
     * 创建 HTTP客户端5执行器 实例
    */
    public HttpClient5Executor() {
        this.client = HttpClients.createDefault();
    }

    /**
     * 构建流式友好的客户端：关闭内容解码（gzip 等由调用方按 Content-Encoding 自行处理），
     * 使 execute 只读响应头、不预读响应体。
     *
     * <p>默认 createDefault() 在 execute 阶段就会按 Content-Encoding 解码并校验
     * chunked 终止块：不完整的 chunked 报文会在响应头阶段直接抛
     * ConnectionClosedException，流式调用拿不到头；关闭解码后 execute 只解析头、
     * 实体流原样透传，断流留到读体时抛错，与 JDK 执行器的流式口径一致。</p>
     *
     * @return 可流式读取的客户端
     */
    private CloseableHttpClient streaming() {
        CloseableHttpClient c = this.streamingClient;
        if (c == null) {
            synchronized (this) {
                c = this.streamingClient;
                if (c == null) {
                    c = HttpClients.custom().disableContentCompression().build();
                    this.streamingClient = c;
                }
            }
        }
        return c;
    }

    /**
     * 获取名称
    */
    @Override
    public String getName() {
        return "httpclient5";
    }

    /**
     * 是否可用
    */
    @Override
    public boolean isAvailable() {
        try {
            ReflectUtils.forName("org.apache.hc.client5.http.classic.methods.HttpGet");
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 转为请求
     *
     * @param request 请求
     * @return 转为请求的结果
     */
    private org.apache.hc.client5.http.classic.methods.HttpUriRequestBase toRequest(ClientRequest request) {
        String method = request.getMethod().name();
        HttpUriRequestBase req = switch (method) {
            case "POST" -> new HttpPost(request.getUrl());
            case "PUT" -> new HttpPut(request.getUrl());
            case "DELETE" -> new HttpDelete(request.getUrl());
            case "HEAD" -> new HttpHead(request.getUrl());
            case "OPTIONS" -> new HttpOptions(request.getUrl());
            case "PATCH" -> new HttpPatch(request.getUrl());
            default -> new HttpUriRequestBase(method, URI.create(request.getUrl()));
        };

        if (request.getHeaders() != null) {
            for (Map.Entry<String, String> e : request.getHeaders().toMap().entrySet()) {
                req.setHeader(e.getKey(), e.getValue());
            }
        }

        // 上游（如 Cloudflare）可能按客户端 advertised 能力回 Content-Encoding: zstd，
        // 而 zstd 解码依赖 zstd-jni 原生库，部分部署环境缺对应 dll 会直接失败。
        // 调用方未显式声明时，默认只协商 gzip / deflate（纯 Java 解码，普遍可用）。
        if (req.getFirstHeader("Accept-Encoding") == null) {
            req.setHeader("Accept-Encoding", "gzip, deflate");
        }

        if (request.getBody() != null) {
            if (request.getBody() instanceof byte[] b) {
                req.setEntity(new ByteArrayEntity(b, ContentType.DEFAULT_BINARY));
            } else {
                req.setEntity(new StringEntity(request.getBody().toString(), ContentType.DEFAULT_TEXT));
            }
        }

        RequestConfig.Builder configBuilder = RequestConfig.custom()
                .setConnectTimeout(Timeout.of(request.getConnectTimeout(), TimeUnit.MILLISECONDS))
                .setResponseTimeout(Timeout.of(request.getReadTimeout(), TimeUnit.MILLISECONDS))
                .setRedirectsEnabled(request.isFollowRedirects());

        // 设置连接保活超时（毫秒转为秒）
        if (request.getKeepAliveTimeout() > 0) {
            configBuilder.setDefaultKeepAlive(request.getKeepAliveTimeout(), TimeUnit.MILLISECONDS);
        }

        // 配置 HTTP 代理
        if (request.getProxyHost() != null && !request.getProxyHost().isEmpty()) {
            configBuilder.setProxy(new HttpHost(request.getProxyHost(), request.getProxyPort()));
        }

        RequestConfig config = configBuilder.build();
        req.setConfig(config);

        return req;
    }

    /**
     * 执行
    */
    @Override
    public ClientResponse execute(ClientRequest request) {
        try {
            if (client == null) {
                this.client = HttpClients.createDefault();
            }
            HttpUriRequestBase req = toRequest(request);
            try (CloseableHttpResponse resp = client.execute(req)) {
                return toClientResponse(resp);
            }
        } catch (Exception e) {
            throw new RuntimeException("HttpClient5执行失败", e);
        }
    }

    /**
     * 以流式方式执行：收到响应头即返回，响应体以流交出。
     *
     * <p>响应体流关闭时关闭上游响应释放连接；发送失败直接抛出。</p>
     *
     * @param request 请求参数
     * @return 含流式响应体的响应对象
     * @throws Exception 连接/读取失败
     */
    @Override
    public ClientResponse executeStreaming(ClientRequest request) throws Exception {
        HttpUriRequestBase req = toRequest(request);
        CloseableHttpResponse resp = streaming().execute(req);
        ClientResponse cr = new ClientResponse();
        cr.setStatusCode(resp.getCode());
        for (org.apache.hc.core5.http.Header h : resp.getHeaders()) {
            cr.getHeaders().add(h.getName(), h.getValue());
        }
        java.io.InputStream stream = resp.getEntity() == null
                ? java.io.InputStream.nullInputStream() : resp.getEntity().getContent();
        cr.setBodyStream(stream, resp);
        return cr;
    }

    /**
     * 转为客户端响应
     * @param resp resp
     * @return 转为客户端响应的结果
     * @throws Exception 异常
    */
    private ClientResponse toClientResponse(CloseableHttpResponse resp) throws Exception {
        ClientResponse cr = new ClientResponse();
        cr.setStatusCode(resp.getCode());
        if (resp.getEntity() != null) {
            cr.setBody(resp.getEntity().getContent().readAllBytes());
        }
        for (org.apache.hc.core5.http.Header h : resp.getHeaders()) {
            cr.getHeaders().add(h.getName(), h.getValue());
        }
        return cr;
    }

    /**
     * 获取订单
    */
    @Override
    public int getOrder() {
        return 1;
    }

    /**
     * 关闭
    */
    @Override
    public void close() {
        if (client != null) {
            try {
                client.close();
            } catch (Exception e) {
                log.debug("[httpclient] 关闭 HTTP 客户端失败，已忽略: {}", e.getMessage());
            }
        }
        if (streamingClient != null) {
            try {
                streamingClient.close();
            } catch (Exception e) {
                log.debug("[httpclient] 关闭流式 HTTP 客户端失败，已忽略: {}", e.getMessage());
            }
        }
    }
}
