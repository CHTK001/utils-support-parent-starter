package com.chua.cloudflare.support;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.exception.AuthenticationException;
import com.chua.common.support.lang.json.Json;
import com.chua.common.support.network.client.ClientRequest;
import com.chua.common.support.network.client.ClientResponse;
import com.chua.common.support.network.client.HttpClient;
import com.chua.common.support.network.client.HttpClientFactory;
import com.chua.common.support.network.client.MultipartBody;
import com.chua.common.support.network.http.HttpHeader;
import com.chua.common.support.network.http.HttpMethod;
import com.chua.common.support.utils.StringUtils;
import com.chua.cloudflare.support.api.CacheApi;
import com.chua.cloudflare.support.api.D1Api;
import com.chua.cloudflare.support.api.DnsApi;
import com.chua.cloudflare.support.api.KvApi;
import com.chua.cloudflare.support.api.PagesApi;
import com.chua.cloudflare.support.api.R2Api;
import com.chua.cloudflare.support.api.TunnelApi;
import com.chua.cloudflare.support.api.UserApi;
import com.chua.cloudflare.support.api.WorkersApi;
import com.chua.cloudflare.support.api.ZoneApi;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Cloudflare API v4 客户端。
 *
 * <p>封装 Cloudflare REST API 公共入口，承载认证头注入、超时控制、重试与错误解析，
 * 并按资源域提供一组门面（{@code zones()} / {@code dns()} / {@code d1()} / {@code kv()} /
 * {@code r2()} / {@code workers()} / {@code pages()} / {@code tunnels()} / {@code user()} /
 * {@code cache()}），覆盖 Cloudflare 主要产品能力。</p>
 *
 * <h2>鉴权</h2>
 * <p>按配置自动选择：API Token（{@code Authorization: Bearer}）优先，其次全局 API Key
 * （{@code X-Auth-Email} + {@code X-Auth-Key}），再次用户服务 Key（{@code X-Auth-User-Service-Key}）。
 * 三种凭据均缺失时构造客户端抛 {@link AuthenticationException}。</p>
 *
 * <h2>错误处理</h2>
 * <p>非 2xx 或响应 {@code success=false} 一律抛 {@link CloudflareApiException}，
 * 携带 HTTP 状态码、Cloudflare {@code errors} 与 {@code messages}，便于按错误码排障。
 * 对 429（限流）与 5xx（上游错误）按 {@code maxRetries} 指数退避重试，4xx 业务错误不重试。</p>
 *
 * <h2>通用调用</h2>
 * <pre>{@code
 * CloudflareConfig config = new CloudflareConfig()
 *         .setToken(System.getenv("CF_TOKEN"))
 *         .setAccountId(System.getenv("CF_ACCOUNT_ID"));
 * CloudflareClient client = new CloudflareClient(config);
 *
 * // 通用调用：返回响应体 {@code result} 字段
 * Object zones = client.get("/zones");
 * // 带查询参数
 * Object zone = client.get("/zones", Map.of("name", "example.com"));
 * // 完整信封（含 errors / messages / result_info）
 * Map<String, Object> envelope = client.callEnvelope(
 *         CloudflareRequest.of(HttpMethod.GET, "/zones"));
 * // 分页结果
 * CloudflarePage page = client.page("/zones");
 * // 按资源域门面
 * client.kv().listNamespaces(null);
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
public class CloudflareClient {

    /**
     * 默认 User-Agent，标识客户端来源。
     */
    private static final String DEFAULT_USER_AGENT = "chua-cloudflare-client/4.0.0";

    /**
     * 配置
     */
    private final CloudflareConfig config;

    /**
     * HTTP 客户端（复用 common-starter 的 HTTP客户端 抽象）
     */
    private final HttpClient httpClient;

    /**
     * 用配置构造客户端。
     *
     * @param config 配置
     */
    public CloudflareClient(CloudflareConfig config) {
        this(config, HttpClientFactory.getClient());
    }

    /**
     * 用配置和自定义 HTTP 客户端构造。
     *
     * @param config     配置
     * @param httpClient HTTP 客户端
     */
    public CloudflareClient(CloudflareConfig config, HttpClient httpClient) {
        if (config == null) {
            throw new IllegalArgumentException("CloudflareConfig must not be null");
        }
        if (!config.isTokenAuth() && !config.isApiKeyAuth()
                && StringUtils.isEmpty(config.getUserServiceKey())) {
            throw new AuthenticationException(
                    "Cloudflare credentials missing: set token, or email+apiKey, or userServiceKey");
        }
        this.config = config;
        this.httpClient = httpClient;
    }

    // ==================== 通用调用 ====================

    /**
     * 执行 Cloudflare API 调用，返回响应 {@code result} 字段。
     *
     * @param method  HTTP 方法
     * @param path    API 路径（不含 baseurl）
     * @param payload 请求体（可空），将被序列化为 JSON
     * @return Cloudflare 响应 {@code result} 字段
     */
    public Object call(HttpMethod method, String path, Object payload) {
        return call(CloudflareRequest.of(method, path, payload));
    }

    /**
     * 执行 Cloudflare API 调用，返回响应 {@code result} 字段。
     *
     * @param request 请求（方法 + 路径 + 查询参数 + 请求体）
     * @return Cloudflare 响应 {@code result} 字段
     */
    public Object call(CloudflareRequest request) {
        ClientResponse response = executeWithRetry(request, null);
        String body = response.getBodyString();
        if (StringUtils.isEmpty(body)) {
            return null;
        }
        return parseResult(body);
    }

    /**
     * 执行 Cloudflare API 调用，返回完整响应信封（含 {@code errors}/{@code messages}），
     * 供调用方自行判断成功或提取分页元数据。
     *
     * @param request 请求
     * @return 完整响应体映射
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> callEnvelope(CloudflareRequest request) {
        ClientResponse response = executeWithRetry(request, null);
        String body = response.getBodyString();
        if (StringUtils.isEmpty(body)) {
            return Map.of("success", true, "result", null);
        }
        Map<String, Object> root = Json.fromJson(body, Map.class);
        return root == null ? Map.of() : root;
    }

    /**
     * 执行请求并返回原始响应（不做 {@code result} 提取），用于 KV 值等返回原始字节的端点。
     *
     * @param method HTTP 方法
     * @param path   API 路径
     * @param params 查询参数（可空）
     * @return 原始 {@link ClientResponse}
     */
    public ClientResponse callRaw(HttpMethod method, String path, Map<String, String> params) {
        return executeWithRetry(CloudflareRequest.of(method, path, params, null), null);
    }

    /**
     * GET 请求并返回原始响应体字符串，用于 KV 值等返回原始字节的端点。
     *
     * @param path   API 路径
     * @param params 查询参数（可空）
     * @return 响应体字符串（UTF-8）
     */
    public String getRaw(String path, Map<String, String> params) {
        return callRaw(HttpMethod.GET, path, params).getBodyString();
    }

    /**
     * multipart/form-data 调用（用于 Worker 脚本上传等场景）。
     *
     * @param request 请求（只用方法、路径与查询参数）
     * @param body    multipart 请求体
     * @return Cloudflare 响应 {@code result} 字段
     */
    public Object callMultipart(CloudflareRequest request, MultipartBody body) {
        ClientRequest clientRequest = ClientRequest.of(
                config.getBaseUrl() + request.path(), request.method());
        clientRequest.setHeaders(multipartHeaders(body));
        if (request.hasParams()) {
            clientRequest.setParams(request.params());
        }
        clientRequest.setBody(body == null ? new byte[0] : body.toBytes());
        clientRequest.setConnectTimeout(config.getTimeoutMs());
        clientRequest.setReadTimeout(config.getTimeoutMs());
        ClientResponse response = executeWithRetry(clientRequest);
        String respBody = response.getBodyString();
        if (StringUtils.isEmpty(respBody)) {
            return null;
        }
        return parseResult(respBody);
    }

    /**
     * 获取 请求。
     *
     * @param path API 路径
     * @return 响应 结果 字段
     */
    public Object get(String path) {
        return call(CloudflareRequest.of(HttpMethod.GET, path));
    }

    /**
     * 获取 请求（带查询参数）。
     *
     * @param path   API 路径
     * @param params 查询参数
     * @return 响应 结果 字段
     */
    public Object get(String path, Map<String, String> params) {
        return call(CloudflareRequest.of(HttpMethod.GET, path, params, null));
    }

    /**
     * POST 请求。
     *
     * @param path    API 路径
     * @param payload 请求体
     * @return 响应 结果 字段
     */
    public Object post(String path, Object payload) {
        return call(CloudflareRequest.of(HttpMethod.POST, path, payload));
    }

    /**
     * POST 请求（带查询参数）。
     *
     * @param path    API 路径
     * @param params  查询参数
     * @param payload 请求体
     * @return 响应 结果 字段
     */
    public Object post(String path, Map<String, String> params, Object payload) {
        return call(CloudflareRequest.of(HttpMethod.POST, path, params, payload));
    }

    /**
     * PUT 请求（全量更新）。
     *
     * @param path    API 路径
     * @param payload 请求体
     * @return 响应 结果 字段
     */
    public Object put(String path, Object payload) {
        return call(CloudflareRequest.of(HttpMethod.PUT, path, payload));
    }

    /**
     * PUT 请求（带查询参数）。
     *
     * @param path    API 路径
     * @param params  查询参数
     * @param payload 请求体
     * @return 响应 结果 字段
     */
    public Object put(String path, Map<String, String> params, Object payload) {
        return call(CloudflareRequest.of(HttpMethod.PUT, path, params, payload));
    }

    /**
     * PATCH 请求（部分更新）。
     *
     * @param path    API 路径
     * @param payload 请求体
     * @return 响应 结果 字段
     */
    public Object patch(String path, Object payload) {
        return call(CloudflareRequest.of(HttpMethod.PATCH, path, payload));
    }

    /**
     * PATCH 请求（带查询参数）。
     *
     * @param path    API 路径
     * @param params  查询参数
     * @param payload 请求体
     * @return 响应 结果 字段
     */
    public Object patch(String path, Map<String, String> params, Object payload) {
        return call(CloudflareRequest.of(HttpMethod.PATCH, path, params, payload));
    }

    /**
     * DELETE 请求。
     *
     * @param path API 路径
     * @return 响应 结果 字段
     */
    public Object delete(String path) {
        return call(CloudflareRequest.of(HttpMethod.DELETE, path));
    }

    /**
     * DELETE 请求（带查询参数）。
     *
     * @param path   API 路径
     * @param params 查询参数
     * @return 响应 结果 字段
     */
    public Object delete(String path, Map<String, String> params) {
        return call(CloudflareRequest.of(HttpMethod.DELETE, path, params, null));
    }

    // ==================== 分页 ====================

    /**
     * 执行列表调用，返回分页结果（含 {@code result} 与 {@code result_info}）。
     *
     * @param path   API 路径
     * @param params 查询参数（可空）
     * @return 分页结果
     */
    public CloudflarePage page(String path, Map<String, String> params) {
        return page(path, params, null);
    }

    /**
     * 执行列表调用，返回分页结果（支持结果数组嵌在 {@code result} 的字段里）。
     *
     * @param path        API 路径
     * @param params      查询参数（可空）
     * @param resultField 结果数组所在字段名；为 null 时 {@code result} 本身即数组
     * @return 分页结果
     */
    public CloudflarePage page(String path, Map<String, String> params, String resultField) {
        Map<String, Object> envelope = callEnvelope(
                CloudflareRequest.of(HttpMethod.GET, path, params, null));
        if (Boolean.FALSE.equals(envelope.get("success"))) {
            throw toException(200, Json.toJson(envelope));
        }
        return CloudflarePage.from(envelope, resultField);
    }

    /**
     * 执行列表调用（无查询参数），返回分页结果。
     *
     * @param path API 路径
     * @return 分页结果
     */
    public CloudflarePage page(String path) {
        return page(path, null);
    }

    /**
     * 自动翻页，聚合全部结果。
     * <p>支持两种分页形态：页码分页（按 {@code total_pages} 推进）与游标分页
     * （按 {@code cursor} 推进，直到游标为空）。聚合结果去重并保持顺序。</p>
     *
     * @param path   API 路径
     * @param params 首次请求的查询参数（可空，可含 {@code page}/{@code per_page}/{@code cursor}）
     * @return 全部结果
     */
    public List<Map<String, Object>> listAll(String path, Map<String, String> params) {
        return listAll(path, params, null);
    }

    /**
     * 自动翻页，聚合全部结果（支持结果数组嵌在 {@code result} 的字段里）。
     *
     * @param path        API 路径
     * @param params      首次请求的查询参数（可空）
     * @param resultField 结果数组所在字段名；为 null 时 {@code result} 本身即数组
     * @return 全部结果
     */
    public List<Map<String, Object>> listAll(String path, Map<String, String> params,
                                             String resultField) {
        var all = new ArrayList<Map<String, Object>>();
        Map<String, String> query = params == null ? Wraps.map() : Wraps.linkedMap(params);
        String cursor = query.get("cursor");
        int guard = 0;
        while (guard++ < 1000) {
            CloudflarePage current = page(path, query, resultField);
            all.addAll(current.items());
            if (!current.hasNext()) {
                break;
            }
            if (StringUtils.isNotEmpty(current.cursor())) {
                cursor = current.cursor();
            }
            Map<String, String> next = Wraps.linkedMap(query);
            next.remove("cursor");
            Long totalPages = current.totalPages();
            Long pageNo = current.page();
            if (totalPages != null && pageNo != null && pageNo < totalPages) {
                next.put("page", String.valueOf(pageNo + 1));
            }
            if (StringUtils.isNotEmpty(cursor)) {
                next.put("cursor", cursor);
            }
            if (next.equals(query)) {
                break;
            }
            query = next;
        }
        return List.copyOf(all);
    }

    /**
     * 自动翻页，聚合全部结果（无查询参数）。
     *
     * @param path API 路径
     * @return 全部结果
     */
    public List<Map<String, Object>> listAll(String path) {
        return listAll(path, null);
    }

    // ==================== 资源域门面 ====================

    /**
     * Zone 域门面。
     *
     * @return Zone 门面
     */
    public ZoneApi zones() {
        return new ZoneApi(this);
    }

    /**
     * DNS 记录域门面。
     *
     * @return DNS 门面
     */
    public DnsApi dns() {
        return new DnsApi(this);
    }

    /**
     * D1 数据库域门面。
     *
     * @return D1 门面
     */
    public D1Api d1() {
        return new D1Api(this);
    }

    /**
     * KV 键值域门面。
     *
     * @return KV 门面
     */
    public KvApi kv() {
        return new KvApi(this);
    }

    /**
     * R2 对象存储域门面。
     *
     * @return R2 门面
     */
    public R2Api r2() {
        return new R2Api(this);
    }

    /**
     * Workers 域门面。
     *
     * @return Workers 门面
     */
    public WorkersApi workers() {
        return new WorkersApi(this);
    }

    /**
     * Pages 域门面。
     *
     * @return Pages 门面
     */
    public PagesApi pages() {
        return new PagesApi(this);
    }

    /**
     * Cloudflare Tunnel 域门面。
     *
     * @return Tunnel 门面
     */
    public TunnelApi tunnels() {
        return new TunnelApi(this);
    }

    /**
     * 用户与 API Token 域门面。
     *
     * @return User 门面
     */
    public UserApi user() {
        return new UserApi(this);
    }

    /**
     * 缓存与 Zone 配置域门面。
     *
     * @return Cache 门面
     */
    public CacheApi cache() {
        return new CacheApi(this);
    }

    // ==================== 内部实现 ====================

    /**
     * 构造 Cloudflare API v4 请求头。
     *
     * <p>认证方式按配置自动选择：API Token → Bearer；全局 API Key → X-Auth-Email + X-Auth-Key；
     * 用户服务 Key → X-Auth-User-Service-Key。统一带 {@code Content-Type} 与 {@code User-Agent}。</p>
     *
     * @return 请求头
     */
    private HttpHeader headers() {
        HttpHeader header = HttpHeader.create();
        if (config.isTokenAuth()) {
            header.add("Authorization", "Bearer " + config.getToken());
        } else if (config.isApiKeyAuth()) {
            header.add("X-Auth-Email", config.getEmail());
            header.add("X-Auth-Key", config.getApiKey());
        } else if (StringUtils.isNotEmpty(config.getUserServiceKey())) {
            header.add("X-Auth-User-Service-Key", config.getUserServiceKey());
        }
        header.add("Content-Type", "application/json");
        header.add("Accept", "application/json");
        header.add("User-Agent", DEFAULT_USER_AGENT);
        return header;
    }

    /**
     * 构造 multipart 请求头（Content-Type 由请求体生成，认证头同普通请求）。
     *
     * @param body multipart 请求体
     * @return 请求头
     */
    private HttpHeader multipartHeaders(MultipartBody body) {
        HttpHeader header = headers();
        if (body != null) {
            header.add("Content-Type", body.getContentType());
        }
        return header;
    }

    /**
     * 按请求构造并执行，失败按配置重试（429 / 5xx / 网络异常）。
     *
     * @param request 请求
     * @param headers 额外请求头（可空）
     * @return 响应
     */
    private ClientResponse executeWithRetry(CloudflareRequest request, HttpHeader headers) {
        ClientRequest clientRequest = ClientRequest.of(
                config.getBaseUrl() + request.path(), request.method());
        clientRequest.setHeaders(headers == null ? headers() : headers);
        if (request.hasParams()) {
            clientRequest.setParams(request.params());
        }
        if (request.payload() != null) {
            clientRequest.setBody(Json.toJson(request.payload()));
        }
        clientRequest.setConnectTimeout(config.getTimeoutMs());
        clientRequest.setReadTimeout(config.getTimeoutMs());
        return executeWithRetry(clientRequest);
    }

    /**
     * 执行已构造的请求并按配置重试。
     *
     * @param request 请求
     * @return 响应
     */
    private ClientResponse executeWithRetry(ClientRequest request) {
        int maxRetries = Math.max(0, config.getMaxRetries());
        int attempt = 0;
        while (true) {
            ClientResponse response;
            try {
                response = httpClient.execute(request);
            } catch (CloudflareApiException e) {
                throw e;
            } catch (RuntimeException e) {
                if (attempt < maxRetries) {
                    long wait = backoffMillis(attempt, null);
                    log.warn("[Cloudflare] 请求 {} 网络异常，{}ms 后重试（第 {} 次）: {}",
                            request.getUrl(), wait, attempt + 1, e.getMessage());
                    sleepQuietly(wait);
                    attempt++;
                    continue;
                }
                throw new CloudflareApiException(e);
            }
            int status = response.getStatusCode();
            if (status >= 200 && status < 300) {
                return response;
            }
            if (isRetryableStatus(status) && attempt < maxRetries) {
                long wait = backoffMillis(attempt, response);
                log.warn("[Cloudflare] 调用 {} {} 返回 {}，{}ms 后重试（第 {} 次）",
                        request.getMethod(), request.getUrl(), status, wait, attempt + 1);
                sleepQuietly(wait);
                attempt++;
                continue;
            }
            throw toException(status, response.getBodyString());
        }
    }

    /**
     * 判断状态码是否可重试（429 限流与 5xx 上游错误）。
     *
     * @param status HTTP 状态码
     * @return true 表示可重试
     */
    private static boolean isRetryableStatus(int status) {
        return status == 429 || status >= 500;
    }

    /**
     * 计算第 n 次重试的退避间隔（指数退避，尊重 {@code Retry-After}）。
     *
     * @param attempt  已尝试次数（从 0 起）
     * @param response 上次响应（可空）
     * @return 等待毫秒数
     */
    private long backoffMillis(int attempt, ClientResponse response) {
        long retryAfter = response == null ? 0 : parseRetryAfter(response);
        if (retryAfter > 0) {
            return retryAfter;
        }
        return Math.min(config.getRetryBackoffMs() * (1L << attempt), 10_000L);
    }

    /**
     * 解析 {@code Retry-After} 响应头（秒数）。
     *
     * @param response 响应
     * @return 秒数，缺失或非法时返回 0
     */
    private static long parseRetryAfter(ClientResponse response) {
        String value = response.getHeader("Retry-After");
        if (StringUtils.isEmpty(value)) {
            return 0;
        }
        try {
            return Math.max(0, Long.parseLong(value.trim()));
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    /**
     * 休眠，忽略中断。
     *
     * @param millis 毫秒
     */
    private static void sleepQuietly(long millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * 把失败响应转换为 {@link CloudflareApiException}。
     *
     * @param status HTTP 状态码
     * @param body   响应体
     * @return 异常
     */
    private static CloudflareApiException toException(int status, String body) {
        List<Map<String, Object>> errors = List.of();
        List<Map<String, Object>> messages = List.of();
        if (StringUtils.isNotEmpty(body)) {
            try {
                Map<String, Object> root = Json.fromJson(body, Map.class);
                if (root != null) {
                    Object err = root.get("errors");
                    if (err instanceof List<?> list) {
                        errors = toMapList(list);
                    }
                    Object msg = root.get("messages");
                    if (msg instanceof List<?> list) {
                        messages = toMapList(list);
                    }
                }
            } catch (RuntimeException ignored) {
                // 响应体非 JSON 时仅用状态码构造异常
            }
        }
        return new CloudflareApiException(status, body, errors, messages);
    }

    /**
     * 把列表节点归一化为映射列表。
     *
     * @param list 原始列表
     * @return 映射列表
     */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> toMapList(List<?> list) {
        var out = new ArrayList<Map<String, Object>>(list.size());
        for (var item : list) {
            if (item instanceof Map<?, ?> map) {
                out.add((Map<String, Object>) map);
            }
        }
        return out;
    }

    /**
     * 解析 Cloudflare API v4 响应，提取 {@code result} 字段。
     *
     * <p>响应格式：{@code {"success":true, "result":...}} 或失败时含 {@code errors}。</p>
     *
     * @param body 响应体 JSON 字符串
     * @return result 字段（对象/映射/列表 等）
     */
    @SuppressWarnings("unchecked")
    private Object parseResult(String body) {
        Map<String, Object> root = Json.fromJson(body, Map.class);
        if (root == null) {
            return null;
        }
        Object success = root.get("success");
        if (Boolean.FALSE.equals(success)) {
            throw toException(200, body);
        }
        return root.get("result");
    }

    /**
     * 获取配置。
     *
     * @return 配置
     */
    public CloudflareConfig getConfig() {
        return config;
    }

    /**
     * 获取底层 HTTP 客户端（供自定义重试或拦截器使用）。
     *
     * @return HTTP 客户端
     */
    public HttpClient getHttpClient() {
        return httpClient;
    }
}
