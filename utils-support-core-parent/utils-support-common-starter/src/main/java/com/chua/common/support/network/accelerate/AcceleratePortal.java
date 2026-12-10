package com.chua.common.support.network.accelerate;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.utils.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 加速门户：请求地址加速的唯一入口。
 *
 * <p>调用方把原始请求地址交给本门户，由所选 {@link UrlAccelerator} 决定是否改写。
 * 内置 {@code gh-proxy}（https://gh-proxy.com/）、{@code gh-proxy-org}（https://gh-proxy.org）、
 * {@code ghfast}（https://ghfast.top/）与 {@code custom}；未配置或无法处理时原样返回。</p>
 *
 * <p>配置（系统属性）：</p>
 * <ul>
 *   <li>{@code plugin.network.accelerate.enabled}：总开关，默认 {@code true}</li>
 *   <li>{@code plugin.network.accelerate.default}：默认加速器名，默认 {@code gh-proxy}</li>
 *   <li>{@code plugin.network.accelerate.<name>.base}：覆盖节点地址（前缀或 {@code {url}} 模板）</li>
 * </ul>
 *
 * <p>改写是幂等的：已是加速地址的输入不会被二次包裹；{@link #candidates(String)}
 * 给出按优先级排列的候选地址（末位为原始地址），供下载重试链使用。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class AcceleratePortal {

    /**
     * 总开关属性
     */
    public static final String ENABLED_PROPERTY = "plugin.network.accelerate.enabled";

    /**
     * 默认加速器属性
     */
    public static final String DEFAULT_PROPERTY = "plugin.network.accelerate.default";

    /**
     * 默认加速器名
     */
    public static final String DEFAULT_ACCELERATOR = "gh-proxy";

    /**
     * 候选顺序（内置优先级）
     */
    private static final List<String> CHAIN =
            List.of("gh-proxy", "gh-proxy-org", "ghfast", "custom");

    private AcceleratePortal() {
    }

    /**
     * 门户是否启用。
     *
     * @return true 表示启用
     */
    public static boolean enabled() {
        String value = System.getProperty(ENABLED_PROPERTY);
        return StringUtils.isBlank(value) || !"false".equalsIgnoreCase(value.trim());
    }

    /**
     * 已注册的加速器名称（小写）。
     *
     * @return 名称列表，未注册返回空列表
     */
    public static List<String> names() {
        ServiceProvider<UrlAccelerator> provider = ServiceProvider.of(UrlAccelerator.class);
        List<String> result = new ArrayList<>();
        for (String key : provider.getExtensions()) {
            UrlAccelerator accelerator = provider.getExtension(key);
            if (accelerator != null && StringUtils.isNotBlank(accelerator.name())
                    && !result.contains(accelerator.name())) {
                result.add(accelerator.name());
            }
        }
        return result;
    }

    /**
     * 按默认加速器改写地址。
     *
     * @param url 原始请求地址
     * @return 加速后的地址；未启用或不支持时原样返回
     */
    public static String accelerate(String url) {
        return accelerate(url, defaultName());
    }

    /**
     * 按指定加速器改写地址。
     *
     * @param url  原始请求地址
     * @param name 加速器名（不区分大小写），未知名称回落默认加速器
     * @return 加速后的地址；未启用或不支持时原样返回
     */
    public static String accelerate(String url, String name) {
        if (!enabled() || StringUtils.isBlank(url)) {
            return url;
        }
        UrlAccelerator accelerator = accelerator(name);
        if (accelerator == null) {
            accelerator = accelerator(defaultName());
        }
        return accelerator == null ? url : accelerator.accelerate(url);
    }

    /**
     * 候选地址：按优先级依次改写，去重后末位追加原始地址。
     *
     * @param url 原始请求地址
     * @return 候选地址列表（至少含原始地址）
     */
    public static List<String> candidates(String url) {
        List<String> result = new ArrayList<>();
        if (!enabled() || StringUtils.isBlank(url)) {
            result.add(url);
            return result;
        }
        String preferred = defaultName();
        List<String> order = new ArrayList<>();
        order.add(preferred);
        for (String name : CHAIN) {
            if (!order.contains(name)) {
                order.add(name);
            }
        }
        for (String name : order) {
            UrlAccelerator accelerator = accelerator(name);
            if (accelerator == null) {
                continue;
            }
            String accelerated = accelerator.accelerate(url);
            if (StringUtils.isNotBlank(accelerated) && !accelerated.equals(url) && !result.contains(accelerated)) {
                result.add(accelerated);
            }
        }
        if (!result.contains(url)) {
            result.add(url);
        }
        return result;
    }

    /**
     * 当前默认加速器名。
     *
     * @return 名称
     */
    public static String defaultName() {
        String configured = System.getProperty(DEFAULT_PROPERTY);
        return StringUtils.isBlank(configured) ? DEFAULT_ACCELERATOR : configured.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * 取加速器实例。
     *
     * @param name 加速器名
     * @return 实例；未注册且非默认加速器时返回 null
     */
    private static UrlAccelerator accelerator(String name) {
        String key = StringUtils.isBlank(name) ? DEFAULT_ACCELERATOR : name.trim();
        UrlAccelerator accelerator = ServiceProvider.of(UrlAccelerator.class).getExtension(key);
        if (accelerator == null && DEFAULT_ACCELERATOR.equalsIgnoreCase(key)) {
            // SPI 索引缺失时的可读降级：默认加速器直接实例化
            accelerator = new GhProxyComAccelerator();
        }
        return accelerator;
    }
}
