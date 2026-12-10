package com.chua.playwright.support.browser;

import lombok.Builder;
import lombok.Data;

/**
 * Hyperbrowser 云端浏览器会话的初始化配置。
 *
 * <p>只描述「创建会话」这一步需要的参数；页面级参数（视口、UA、超时）仍由
 * {@code BrowserOptions} 表达。默认值按以下顺序读取：</p>
 * <ul>
 *   <li>API Key：系统属性 {@code plugin.browser.hyperbrowser.api-key} → 环境变量
 *       {@code HYPERBROWSER_API_KEY}；</li>
 *   <li>服务地址：系统属性 {@code plugin.browser.hyperbrowser.base-url} → 环境变量
 *       {@code HYPERBROWSER_BASE_URL} → {@link #DEFAULT_BASE_URL}。</li>
 * </ul>
 *
 * <p>用法：</p>
 * <pre>{@code
 * HyperbrowserSetting setting = HyperbrowserSetting.builder()
 *         .apiKey("hb_xxx")
 *         .timeoutMinutes(15)
 *         .useStealth(true)
 *         .build();
 * BrowserEngine engine = ServiceProvider.of(BrowserEngine.class)
 *         .getNewExtension("hyperbrowser", setting);
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.52
 */
@Data
@Builder
public class HyperbrowserSetting {

    /**
     * 默认服务地址
     */
    public static final String DEFAULT_BASE_URL = "https://api.hyperbrowser.ai";

    private static final String API_KEY_PROPERTY = "plugin.browser.hyperbrowser.api-key";
    private static final String API_KEY_ENV = "HYPERBROWSER_API_KEY";
    private static final String BASE_URL_PROPERTY = "plugin.browser.hyperbrowser.base-url";
    private static final String BASE_URL_ENV = "HYPERBROWSER_BASE_URL";

    /**
     * API 密钥，随请求头 {@code x-api-key} 下发，为空时无法创建会话
     */
    @Builder.Default
    private String apiKey = configOr(API_KEY_PROPERTY, API_KEY_ENV, null);

    /**
     * 服务地址，不以斜杠结尾
     */
    @Builder.Default
    private String baseUrl = configOr(BASE_URL_PROPERTY, BASE_URL_ENV, DEFAULT_BASE_URL);

    /**
     * 会话最长存活时间（分钟）
     *
     * <p>创建时固定，服务端取值区间为 0~1440；到时未停止的会话会被自动关闭。
     * 会话按毫秒计费，用完必须停止。</p>
     */
    @Builder.Default
    private int timeoutMinutes = 30;

    /**
     * 是否启用标准反检测
     */
    @Builder.Default
    private boolean useStealth = false;

    /**
     * 是否自动尝试解决验证码（收费计划才可用）
     */
    @Builder.Default
    private boolean solveCaptchas = false;

    /**
     * 是否自动接受站点的 Cookie 提示
     */
    @Builder.Default
    private boolean acceptCookies = false;

    /**
     * 是否拦截广告
     */
    @Builder.Default
    private boolean adblock = false;

    /**
     * 是否拦截追踪器
     */
    @Builder.Default
    private boolean trackers = false;

    /**
     * 会话所在区域，如 {@code us}、{@code europe-west}，为空时由服务端决定
     */
    private String region;

    /**
     * 浏览器内存规格：{@code small}（4 GiB）/ {@code medium}（8 GiB）/ {@code large}（16 GiB），
     * 为空时用 {@code small}
     */
    private String browserMemorySize;

    /**
     * 是否给会话挂服务端代理
     *
     * <p>与 {@code BrowserOptions#getProxy()} 不同：后者是本机代理地址，云端会话无法使用。</p>
     */
    @Builder.Default
    private boolean useProxy = false;

    /**
     * 服务端代理出口国家（ISO 3166-1 两位代码，如 {@code US}），{@code useProxy} 为 true 时生效
     */
    private String proxyCountry;

    /**
     * 管理接口（创建 / 停止会话）的请求超时（秒）
     */
    @Builder.Default
    private int requestTimeoutSeconds = 30;

    /**
     * 创建一份读取环境配置的默认实例
     *
     * @return 新的配置实例
     */
    public static HyperbrowserSetting defaults() {
        return builder().build();
    }

    /**
     * 依次读取系统属性与环境变量，均未配置时返回兜底值。
     *
     * @param sysProp  系统属性名
     * @param envVar   环境变量名
     * @param fallback 兜底值
     * @return 配置值或兜底值
     */
    private static String configOr(String sysProp, String envVar, String fallback) {
        String value = System.getProperty(sysProp);
        if (value == null || value.isBlank()) {
            value = System.getenv(envVar);
        }
        return (value == null || value.isBlank()) ? fallback : value;
    }
}
