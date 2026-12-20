package com.chua.armeria.support.server;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.network.ProtocolType;
import com.chua.common.support.network.http.HttpHeader;
import com.chua.common.support.network.http.HttpMethod;
import com.chua.common.support.network.server.AbstractServer;
import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.network.server.request.FormFile;
import com.chua.common.support.network.server.request.MultipartParser;
import com.chua.common.support.network.server.request.ServerRequest;
import com.chua.common.support.network.server.response.ServerResponse;
import com.chua.common.support.reflection.ReflectUtils;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.spi.annotations.Spi;
import com.linecorp.armeria.common.HttpResponse;
import com.linecorp.armeria.common.AggregatedHttpResponse;
import com.linecorp.armeria.common.HttpData;
import com.linecorp.armeria.common.MediaType;
import com.linecorp.armeria.common.ResponseHeaders;
import com.linecorp.armeria.common.ResponseHeadersBuilder;
import com.linecorp.armeria.server.Route;
import com.linecorp.armeria.server.ServerBuilder;
import lombok.extern.slf4j.Slf4j;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 基于 Armeria 的 HTTP 服务器实现。
 *
 * <p>继承 {@link AbstractServer}，通过 SPI 以键 {@code armeria-http} 注册。
 * Armeria 是一款高性能异步 HTTP 服务器，相比 JDK http服务端 具备更高的并发能力。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
@Spi({"armeria-http"})
public class ArmeriaHttpServer extends AbstractServer {

    /**
     * Armeria 服务端实例
     */
    private com.linecorp.armeria.server.Server server;

    /**
     * 创建 armeriahttp服务端 实例
     * @param setting setting
     */
    public ArmeriaHttpServer(ServerSetting setting) {
        super(setting);
    }

    /**
     * 支持reactor
    */
    @Override
    public boolean supportsReactor() {
        return true;
    }

    /**
     * 获取协议类型
    */
    @Override
    public ProtocolType getProtocolType() {
        return ProtocolType.HTTP;
    }

    /**
     * 请求处理线程池，使用虚拟线程避免阻塞 事件 循环
     */
    private final java.util.concurrent.ExecutorService requestExecutor =
            java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();

    /**
     * 执行开始
    */
    @Override
    protected void doStart() {
        rejectStreamEncryption("HTTP 实现请使用 ServerSetting#ssl（certPath/keyPath 已接入 sb.tls）启用 TLS");
        ServerBuilder sb = com.linecorp.armeria.server.Server.builder();

        if (setting.getSsl() != null && setting.getSsl().isEnabled()) {
            ServerSetting.SslConfig ssl = setting.getSsl();
            if (ssl.getCertPath() != null && ssl.getKeyPath() != null) {
                try {
                    sb.tls(
                            new java.io.File(ssl.getCertPath()),
                            new java.io.File(ssl.getKeyPath())
                    );
                } catch (Exception e) {
                    throw new RuntimeException("SSL 配置失败", e);
                }
            }
        }

        sb.http(setting.getPort());
        sb.maxRequestLength(setting.getMaxRequestSize());
        // 压测场景下认证可能耗时较长,提高请求超时避免被提前断开
        sb.requestTimeout(java.time.Duration.ofSeconds(60));

        sb.serviceUnder("/", (ctx, req) ->
            HttpResponse.from(java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                try {
                    var aggReq = req.aggregate().get();
                    ArmeriaServerRequest request = new ArmeriaServerRequest(ctx, aggReq);
                    ArmeriaServerResponse response = new ArmeriaServerResponse(ctx);
                    var stage = handleRequestWithStage(request, response);
                    // 等待响应式链路完成(若走了 reactive 链),再构建响应,避免竞态
                    if (stage != null) {
                        stage.toCompletableFuture().join();
                    }
                    response.endArmeria();
                    return response.buildAggregatedResponse().toHttpResponse();
                } catch (Exception e) {
                    log.warn("请求聚合失败: {}", e.getMessage(), e);
                    return com.linecorp.armeria.common.HttpResponse.of(500);
                }
            }, requestExecutor))
        );

        server = sb.build();
        server.start().join();
        // port=0 时 Armeria 自动分配随机端口，需同步回 setting 供 getPort() 返回正确值
        if (setting.getPort() == 0) {
            setting.setPort(server.activePort().localAddress().getPort());
        }
        log.info("Armeria HttpServer started on port {}", setting.getPort());
    }

    /**
     * 执行停止
    */
    @Override
    protected void doStop() {
        requestExecutor.shutdown();
        if (server != null) {
            server.stop().join();
            log.info("Armeria HttpServer stopped");
        }
    }

    // ======================== Response ========================

    /**
     * Armeria 响应封装，实现 {@link ServerResponse} 接口。
     *
     * <p>内部维护响应状态、头、体，最终由 {@link #buildAggregatedResponse()} 生成
     * Armeria 的 {@link AggregatedHttpResponse} 对象。</p>
     *
     * @author CH
     * @since 4.0.0
     */
    static class ArmeriaServerResponse implements ServerResponse {

        /**
         * Armeria 服务请求上下文
         */
        private final com.linecorp.armeria.server.ServiceRequestContext ctx;

        /**
         * HTTP 状态码，默认 200
         */
        private int status = 200;

        /**
         * 响应体字节数组
         */
        private byte[] body;

        /**
         * 响应头键值对
         */
        private final Map<String, String> headers = new ConcurrentHashMap<>();

        /**
         * 内容-类型 值
         */
        private String contentType;

        /**
         * 是否已提交（禁止修改）
         */
        private boolean committed;

        /**
         * 是否已结束
         */
        private boolean ended;

        /**
         * 响应结果对象（供后续序列化使用）
         */
        private Object result;

        /**
         * Armeria Server Response
         * @param ctx 参数
         * @return 返回值
        */
        ArmeriaServerResponse(com.linecorp.armeria.server.ServiceRequestContext ctx) {
            this.ctx = ctx;
        }

        /**
         * 设置状态
        */
        @Override
        public ServerResponse setStatus(int code) {
            if (!committed) {
                this.status = code;
            }
            return this;
        }

        /**
         * 获取状态
        */
        @Override
        public int getStatus() {
            return status;
        }

        /**
         * 设置头部
        */
        @Override
        public ServerResponse setHeader(String name, String value) {
            if (!committed) {
                headers.put(name, value);
            }
            return this;
        }

        /**
         * 获取头部
        */
        @Override
        public String getHeader(String name) {
            return headers.get(name);
        }

        /**
         * 获取头部
        */
        @Override
        public HttpHeader getHeaders() {
            HttpHeader h = HttpHeader.create();
            headers.forEach(h::add);
            return h;
        }

        /**
         * 设置内容类型
        */
        @Override
        public ServerResponse setContentType(String ct) {
            this.contentType = ct;
            return this;
        }

        /**
         * 获取内容类型
        */
        @Override
        public String getContentType() {
            return contentType;
        }

        /**
         * 设置主体
        */
        @Override
        public ServerResponse setBody(byte[] b) {
            if (!committed) {
                this.body = b;
            }
            return this;
        }

        /**
         * 设置主体
        */
        @Override
        public ServerResponse setBody(String b) {
            if (!committed) {
                this.body = b != null ? b.getBytes(StandardCharsets.UTF_8) : null;
            }
            return this;
        }

        /**
         * 获取主体
        */
        @Override
        public byte[] getBody() {
            return body;
        }

        /**
         * 获取输出流
        */
        @Override
        public OutputStream getOutputStream() {
            return new java.io.ByteArrayOutputStream();
        }

        /**
         * 设置结果
        */
        @Override
        public ServerResponse setResult(Object r) {
            this.result = r;
            return this;
        }

        /**
         * 获取结果
        */
        @Override
        public Object getResult() {
            return result;
        }

        /**
         * 发送Redirect
        */
        @Override
        public ServerResponse sendRedirect(String location) {
            setStatus(302);
            headers.put("Location", location);
            ended = true;
            endArmeria();
            return this;
        }

        /**
         * 发送记录错误
        */
        @Override
        public ServerResponse sendError(int code, String msg) {
            if (ended) {
                return this;
            }
            setStatus(code);
            setBody(msg);
            ended = true;
            endArmeria();
            return this;
        }

        /**
         * 刷新
        */
        @Override
        public void flush() {
        }

        /**
         * 是否Committed
        */
        @Override
        public boolean isCommitted() {
            return committed;
        }

        /**
         * 是否结束
        */
        @Override
        public boolean isEnded() {
            return ended;
        }

        /**
         * 结束
        */
        @Override
        public void end() {
            if (ended) {
                return;
            }
            ended = true;
        }

        /**
         * 重置
        */
        @Override
        public ServerResponse reset() {
            if (!committed) {
                status = 200;
                body = null;
                headers.clear();
                result = null;
                ended = false;
            }
            return this;
        }

        /**
         * 写入Raw
        */
        @Override
        public void writeRaw(byte[] bytes) {
        }

        /**
         * 标记 Armeria 层面的响应为已完成，禁止后续修改。
         */
        void endArmeria() {
            if (committed) {
                return;
            }
            committed = true;
            ended = true;
        }

        /**
         * 构建 Armeria {@link AggregatedHttpResponse}。
         *
         * @return 聚合响应对象
         */
        AggregatedHttpResponse buildAggregatedResponse() {
            ResponseHeadersBuilder hdrs = ResponseHeaders.builder(status);
            headers.forEach((k, v) -> hdrs.add(k, v));
            if (contentType != null) {
                hdrs.contentType(MediaType.parse(contentType));
            }
            byte[] resolvedBody = body != null ? body : resolveResult(result);
            HttpData data = resolvedBody != null ? HttpData.wrap(resolvedBody) : HttpData.empty();
            return AggregatedHttpResponse.of(hdrs.build(), data);
        }

        /**
         * 由 {@code setResult} 设置的结果对象派生出响应体字节（对齐 {@code AbstractServer#convertResult} 语义）：
         * 字符串 → UTF-8 字节、byte[] → 原样、其他 → 转为字符串() 字节。
         * 仅在 {@code body} 未显式设置时生效，避免覆盖 {@code setBody} 结果。
         *
         * @param r 处理器 通过 设置结果 设置的结果对象
         * @return 派生的响应体字节；r 为 空 返回 空
         */
        private static byte[] resolveResult(Object r) {
            if (r == null) {
                return null;
            }
            if (r instanceof String s) {
                return s.getBytes(StandardCharsets.UTF_8);
            }
            if (r instanceof byte[] b) {
                return b;
            }
            if (r instanceof java.nio.file.Path p) {
                try {
                    return java.nio.file.Files.readAllBytes(p);
                } catch (Exception e) {
                    return null;
                }
            }
            return r.toString().getBytes(StandardCharsets.UTF_8);
        }
    }

    // ======================== Request ========================

    /**
     * Armeria 请求封装，实现 {@link ServerRequest} 接口。
     *
     * <p>包装 Armeria 的 {@link com.linecorp.armeria.common.AggregatedHttpRequest}，
     * 提供统一的请求属性、参数、表单、文件上传等访问能力。</p>
     *
     * @author CH
     * @since 4.0.0
     */
    static class ArmeriaServerRequest implements ServerRequest {

        /**
         * Armeria 服务请求上下文
         */
        private final com.linecorp.armeria.server.ServiceRequestContext ctx;
        /**
         * 聚合后的 HTTP 请求
         */
        private final com.linecorp.armeria.common.AggregatedHttpRequest aggReq;

        /**
         * 请求体字节数组
         */
        private byte[] bodyBytes;

        /**
         * 表单字段缓存（null 表示未解析；与 request 同生命周期，不可变副本）
         */
        private Map<String, String> formDataCache;

        /**
         * 上传文件缓存（null 表示未读取；首次读取后不再重复解析）
         */
        private List<FormFile> filesCache;

        /**
         * 请求属性映射（惰性创建：首次写入才分配，与 NIO/JDK 同口径）
         */
        private Map<String, Object> attributes;

        /**
         * 方法缓存（ctx.method().name() 每调用生成字符串再 valueOf 哈希查找；
         * 方法在请求生命周期内不变，解析一次后复用，与 Vert.x 侧同口径）
         */
        private HttpMethod methodCache;

        ArmeriaServerRequest(
                com.linecorp.armeria.server.ServiceRequestContext ctx,
                com.linecorp.armeria.common.AggregatedHttpRequest aggReq) {
            this.ctx = ctx;
            this.aggReq = aggReq;
            if (aggReq.content().isEmpty()) {
                this.bodyBytes = new byte[0];
            } else {
                // HttpData extends Bytes，无 offset 公开 API；array() 可能带额外长度，
                // 必须按 length() 截取，避免聚合缓冲尾部把 multipart 边界污染（实测上传为空）。
                byte[] raw = aggReq.content().array();
                int len = aggReq.content().length();
                this.bodyBytes = new byte[len];
                System.arraycopy(raw, 0, this.bodyBytes, 0, len);
            }
        }

        /**
         * 获取Uri
        */
        @Override
        public String getUri() {
            return ctx.request().uri().toString();
        }

        /**
         * 获取路径
        */
        @Override
        public String getPath() {
            return ctx.path();
        }

        /**
         * 获取方法
        */
        @Override
        public HttpMethod getMethod() {
            HttpMethod cached = methodCache;
            if (cached == null) {
                cached = HttpMethod.valueOf(ctx.method().name());
                methodCache = cached;
            }
            return cached;
        }

        /**
         * 获取头部
        */
        @Override
        public String getHeader(String name) {
            return aggReq.headers().get(name);
        }

        /**
         * 获取头部
        */
        @Override
        public HttpHeader getHeaders() {
            HttpHeader h = HttpHeader.create();
            aggReq.headers().forEach(e -> h.add(e.getKey().toString(), e.getValue()));
            return h;
        }

        /**
         * 获取参数
        */
        @Override
        public Map<String, String> getParams() {
            Map<String, String> result = Wraps.linkedMap();
            ctx.queryParams().forEach((k, v) -> result.put(k, v));
            return result;
        }

        /**
         * 获取参数
        */
        @Override
        public String getParam(String name) {
            return ctx.queryParam(name);
        }

        /**
         * 获取内容类型
        */
        @Override
        public String getContentType() {
            var ct = aggReq.headers().contentType();
            if (ct != null) {
                return ct.toString();
            }
            return "";
        }

        /**
         * 获取内容获取长度
        */
        @Override
        public long getContentLength() {
            if (bodyBytes != null) {
                return bodyBytes.length;
            }
            return 0;
        }

        /**
         * 获取主体
        */
        @Override
        public byte[] getBody() {
            return bodyBytes;
        }

        /**
         * 获取主体字符串
        */
        @Override
        public String getBodyString() {
            if (bodyBytes != null) {
                return new String(bodyBytes, StandardCharsets.UTF_8);
            }
            return "";
        }

        /**
         * 获取输入流
        */
        @Override
        public InputStream getInputStream() {
            return new java.io.ByteArrayInputStream(getBody());
        }

        /**
         * 获取远程地址
        */
        @Override
        public String getRemoteAddress() {
            return ctx.remoteAddress().getAddress().getHostAddress();
        }

        /**
         * 获取远程端口
        */
        @Override
        public int getRemotePort() {
            return ctx.remoteAddress().getPort();
        }

        /**
         * 获取Attributes
        */
        @Override
        public Map<String, Object> getAttributes() {
            Map<String, Object> attrs = attributes;
            if (attrs == null) {
                attrs = new ConcurrentHashMap<>();
                attributes = attrs;
            }
            return attrs;
        }

        /**
         * 获取Attribute
        */
        @Override
        public Object getAttribute(String n) {
            Map<String, Object> attrs = attributes;
            return attrs == null ? null : attrs.get(n);
        }

        /**
         * 设置Attribute
        */
        @Override
        public void setAttribute(String n, Object v) {
            getAttributes().put(n, v);
        }

        /**
         * 获取form数据
        */
        @Override
        public Map<String, String> getFormData() {
            Map<String, String> cached = formDataCache;
            if (cached != null) {
                return cached;
            }
            Map<String, String> resolved = resolveFormData();
            formDataCache = resolved;
            return resolved;
        }

        private Map<String, String> resolveFormData() {
            String ct = getContentType();
            if (ct == null) {
                return Map.of();
            }
            String lower = ct.toLowerCase();
            if (lower.startsWith("application/x-www-form-urlencoded")) {
                String qs = aggReq.content().toStringUtf8();
                if (qs.isEmpty()) {
                    return Map.of();
                }
                Map<String, String> form = Wraps.linkedMap();
                // 索引切分代替 split("&")/split("=",2)（分段语义不变：空段跳过、首个 '=' 前为键、无 '=' 值为空串；
                // 解码异常的段整段跳过，与原 catch 包裹 put 的语义一致）
                int start = 0;
                int len = qs.length();
                while (start <= len) {
                    int amp = qs.indexOf('&', start);
                    int end = amp < 0 ? len : amp;
                    if (end > start) {
                        int eq = qs.indexOf('=', start);
                        String k = (eq < 0 || eq > end) ? qs.substring(start, end) : qs.substring(start, eq);
                        String v = (eq < 0 || eq > end) ? "" : qs.substring(eq + 1, end);
                        try {
                            form.put(
                                    java.net.URLDecoder.decode(k, StandardCharsets.UTF_8.name()),
                                    java.net.URLDecoder.decode(v, StandardCharsets.UTF_8.name()));
                        } catch (Exception e) {
                            // 忽略解码异常（整段跳过，与原实现一致）
                        }
                    }
                    if (amp < 0) {
                        break;
                    }
                    start = amp + 1;
                }
                return Map.copyOf(form);
            }
            if (lower.startsWith("multipart/form-data")) {
                // 只走纯 JDK 解析器（零三方依赖、与 SPI 发现无关）；
                // fileupload 需 Commons FileUpload2 在 classpath，缺类时会让整个请求 500。
                MultipartParser parser = preferredParser();
                if (parser != null) {
                    Map<String, String> parsed = parser.parseFormFields(bodyBytes, ct);
                    return parsed == null ? Map.of() : Map.copyOf(parsed);
                }
            }
            return Map.of();
        }

        /**
         * 获取文件
        */
        @Override
        public List<FormFile> getFiles() {
            List<FormFile> cached = filesCache;
            if (cached != null) {
                return cached;
            }
            List<FormFile> resolved = resolveFiles();
            filesCache = resolved;
            return resolved;
        }

        private List<FormFile> resolveFiles() {
            String ct = getContentType();
            if (ct == null || !startsWithIgnoreCase(ct, "multipart/form-data")) {
                return List.of();
            }
            MultipartParser parser = preferredParser();
            if (parser == null) {
                return List.of();
            }
            List<FormFile> parsed = parser.parse(getBodyStream(), ct);
            return parsed == null ? List.of() : List.copyOf(parsed);
        }

        /**
         * ASCII 大小写不敏感前缀判定（零分配；与 {@code s.toLowerCase().startsWith(prefix)} 等价，prefix 须为小写 ASCII）。
         */
        private static boolean startsWithIgnoreCase(String s, String prefixLower) {
            if (s == null || prefixLower == null || prefixLower.length() > s.length()) {
                return false;
            }
            for (int i = 0; i < prefixLower.length(); i++) {
                char c = s.charAt(i);
                if (c >= 'A' && c <= 'Z') {
                    c = (char) (c + 32);
                }
                if (c != prefixLower.charAt(i)) {
                    return false;
                }
            }
            return true;
        }

        private static MultipartParser preferredParser() {
            MultipartParser parser = null;
            try {
                parser = ServiceProvider.of(MultipartParser.class).getExtension("jdk");
            } catch (Throwable ignored) {
                // SPI 初始化缺类时不拖垮请求，走反射直构回退
            }
            if (parser != null && !isFileUploadParser(parser)) {
                return parser;
            }
            try {
                Class<?> impl = ReflectUtils.loadClass("com.chua.multipart.support.JdkMultipartParser");
                return (MultipartParser) ReflectUtils.newInstance(impl.getDeclaredConstructor());
            } catch (Throwable ignored) {
                return null;
            }
        }

        private static boolean isFileUploadParser(MultipartParser parser) {
            return parser != null && parser.getClass().getName().contains("ApacheMultipartParser");
        }

        private static String parserName(MultipartParser parser) {
            return isFileUploadParser(parser) ? "fileupload" : "jdk";
        }
    }}