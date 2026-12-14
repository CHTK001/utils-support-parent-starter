package com.chua.common.support.network.server.filter;

import com.chua.common.support.network.ProtocolType;
import com.chua.common.support.network.server.filter.rate.RateLimitProvider;
import com.chua.common.support.network.server.request.ServerRequest;
import com.chua.common.support.network.server.response.ServerResponse;
import com.chua.common.support.spi.ServiceProvider;
import lombok.extern.slf4j.Slf4j;

/**
 * 限流过滤器，通过 SPI 加载 {@link RateLimitProvider} 实现。
 *
 * <p>统一入口，具体限流算法由 SPI 实现决定：</p>
 * <ul>
 *   <li>{@code guava} — 令牌桶算法（默认）</li>
 *   <li>{@code sliding-window} — 滑动窗口</li>
 *   <li>{@code redis} — 分布式限流</li>
 * </ul>
 *
 * <p>限流速率统一称 RPS（requests per second）；429 响应体同时给出 {@code rps}（现行）
 * 与 {@code qps}（历史同值）两个字段，两个名字在本层是同一上限的两个写法。</p>
 *
 * <h2>使用方式</h2>
 * <pre>{@code
 * // 全局限流：每秒 100 次，使用 guava 实现
 * RateLimitServerFilter filter = new RateLimitServerFilter("guava", 100);
 *
 * // 按 IP 限流
 * RateLimitServerFilter filter = RateLimitServerFilter.byIp("guava", 10);
 *
 * // 按路径限流
 * RateLimitServerFilter filter = RateLimitServerFilter.byPath("guava", 50, "/api/**");
 * }</pre>
 *
 * @author CH
 * @since 2026/07/18
 */
@Slf4j
public class RateLimitServerFilter implements ServerFilter {

    /**
     * 提供者名称
     */
    private final String providerName;
    /**
     * QPS
     */
    private final double qps;
    /**
     * 密钥策略
     */
    private final KeyStrategy keyStrategy;
    /**
     * 路径prefix
     */
    private final String pathPrefix;
    /**
     * X-RateLimit-Limit 头预计算值（qps 为 final，运行期不变）
     */
    private final String qpsLimitHeader;
    /**
     * 429 响应体预计算值
     */
    private final String tooManyRequestsBody;

    /**
     * limiter
     */
    private volatile RateLimitProvider.RateLimiter limiter;

    /**
     * 限流 key 提取策略
     */
    public enum KeyStrategy {
        /**
         * 全局限流
         */
        GLOBAL,
        /**
         * 按 IP 限流
         */
        BY_IP,
        /**
         * 按路径限流
         */
        BY_PATH
    }

    /**
     * 创建全局限流过滤器。
     *
     * @param providerName SPI 提供者名称（如 "guava"）
     * @param qps          每秒最大请求数
     */
    public RateLimitServerFilter(String providerName, double qps) {
        this(providerName, qps, KeyStrategy.GLOBAL, null);
    }

    /**
     * 创建 RateLimitServerFilter 实例
     * @param providerName providerName
     * @param qps 方法入参 qps
     * @param keyStrategy 键Strategy，不允许为 null
     * @param pathPrefix 路径前缀，不允许为 null
     */
    private RateLimitServerFilter(String providerName, double qps, KeyStrategy keyStrategy, String pathPrefix) {
        this.providerName = providerName;
        this.qps = qps;
        this.keyStrategy = keyStrategy;
        this.pathPrefix = pathPrefix;
        this.qpsLimitHeader = String.valueOf((int) qps);
        this.tooManyRequestsBody = "{\"error\":\"Too Many Requests\",\"rps\":" + (int) qps + ",\"qps\":" + (int) qps + "}";
    }

    /**
     * 按 IP 限流。
     * @param providerName 提供者名称，不允许为 null
     * @param qps 方法入参 qps
     * @return 速率上限过滤 对象
     */
    public static RateLimitServerFilter byIp(String providerName, double qps) {
        return new RateLimitServerFilter(providerName, qps, KeyStrategy.BY_IP, null);
    }

    /**
     * 按路径限流。
     * @param providerName 提供者名称，不允许为 null
     * @param qps 方法入参 qps
     * @param pathPrefix 路径前缀，不允许为 null
     * @return 速率上限过滤 对象
     */
    public static RateLimitServerFilter byPath(String providerName, double qps, String pathPrefix) {
        return new RateLimitServerFilter(providerName, qps, KeyStrategy.BY_PATH, pathPrefix);
    }

    /**
     * 获取Order
     */
    @Override
    public int getOrder() {
        return Integer.MIN_VALUE + 30;
    }

    /**
     * SupportProtocols
     */
    @Override
    public ProtocolType[] supportProtocols() {
        return new ProtocolType[0];
    }

    /**
     * 初始化
     */
    @Override
    public void init(ServerFilterConfig config) throws Exception {
        RateLimitProvider provider = ServiceProvider.of(RateLimitProvider.class).getExtension(providerName);
        if (provider == null) {
            log.warn("RateLimitProvider 未找到: {}, 限流过滤器将被禁用", providerName);
            return;
        }
        this.limiter = keyStrategy == KeyStrategy.GLOBAL
                ? provider.create(qps)
                : provider.createPerKey(qps);
        log.info("RateLimitServerFilter 初始化: provider={}, qps={}, strategy={}", providerName, qps, keyStrategy);
    }

    /**
     * Do过滤
     * @param request request
     * @param response response
     * @param chain chain
     */
    @Override
    public void doFilter(ServerRequest request, ServerResponse response,
                         ServerFilterChain chain) throws Exception {
        if (limiter == null) {
            chain.doFilter(request, response);
            return;
        }

        String key = resolveKey(request);

        if (!limiter.tryAcquire(key)) {
            response.setStatus(429);
            response.setHeader("Retry-After", "1");
            response.setHeader("X-RateLimit-Limit", qpsLimitHeader);
            response.setHeader("X-RateLimit-Remaining", "0");
            response.setBody(tooManyRequestsBody);
            response.end();
            return;
        }

        response.setHeader("X-RateLimit-Limit", qpsLimitHeader);
        response.setHeader("X-RateLimit-Remaining", String.valueOf(limiter.getRemaining(key)));

        chain.doFilter(request, response);
    }

    /**
     * 解析Key
     * @param request 请求，不允许为 null
     * @return 结果字符串
     */
    private String resolveKey(ServerRequest request) {
        return switch (keyStrategy) {
            case GLOBAL -> "__global__";
            case BY_IP -> request.getRemoteAddress();
            case BY_PATH -> pathPrefix != null ? pathPrefix : request.getPath();
            // 补充 default 兜底分支：未预期的取值直接抛出异常
            default -> throw new IllegalStateException("未预期的取值: " + keyStrategy);
        };
    }
}