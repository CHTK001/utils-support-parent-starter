package com.chua.common.support.network.accelerate;

import com.chua.common.support.utils.StringUtils;

import java.net.URI;
import java.util.List;
import java.util.Locale;

/**
 * 前缀/模板型加速器基类。
 *
 * <p>默认只处理 GitHub 系地址（{@code github.com}、{@code *.github.com}、
 * {@code githubusercontent.com}、{@code *.githubusercontent.com}），已是加速地址的输入原样返回，
 * 避免重试时二次包裹。节点地址可用系统属性
 * {@code plugin.network.accelerate.<name>.base} 覆盖，值为前缀或含 {@code {url}} 的模板。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public abstract class AbstractPrefixAccelerator implements UrlAccelerator {

    /**
     * 节点地址系统属性前缀
     */
    public static final String BASE_PROPERTY_PREFIX = "plugin.network.accelerate.";

    /**
     * 模板占位符
     */
    public static final String URL_PLACEHOLDER = "{url}";

    /**
     * 内置加速节点主机名（用于识别「已是加速地址」）
     */
    private static final List<String> ACCELERATOR_HOSTS =
            List.of("gh-proxy.com", "gh-proxy.org", "ghfast.top");

    /**
     * 允许覆盖节点地址的加速器名称（用于识别自定义节点产生的加速地址）
     */
    private static final List<String> CONFIGURABLE_NAMES =
            List.of("gh-proxy", "gh-proxy-org", "ghfast", "custom");

    /**
     * 加速器名称
     */
    private final String name;

    /**
     * 默认节点地址
     */
    private final String defaultBase;

    /**
     * 构造。
     *
     * @param name        加速器名称
     * @param defaultBase 默认节点地址，可为空
     */
    protected AbstractPrefixAccelerator(String name, String defaultBase) {
        this.name = name;
        this.defaultBase = defaultBase == null ? "" : defaultBase;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public String prefix() {
        return normalize(base());
    }

    /**
     * 生效的节点地址：显式配置优先，其次默认值。
     *
     * @return 节点地址或模板
     */
    protected String base() {
        String configured = System.getProperty(BASE_PROPERTY_PREFIX + name + ".base");
        return StringUtils.isNotBlank(configured) ? configured.trim() : defaultBase;
    }

    @Override
    public boolean supports(String url) {
        return isAbsolute(url) && !isAccelerated(url) && isGithub(url);
    }

    @Override
    public String accelerate(String url) {
        if (!supports(url)) {
            return url;
        }
        String base = prefix();
        if (base.isEmpty()) {
            return url;
        }
        return base.contains(URL_PLACEHOLDER) ? base.replace(URL_PLACEHOLDER, url) : base + url;
    }

    /**
     * 规范化节点地址：模板保留原样，前缀补齐结尾斜杠。
     *
     * @param base 节点地址
     * @return 规范化结果，空值返回空串
     */
    public static String normalize(String base) {
        if (StringUtils.isBlank(base)) {
            return "";
        }
        String value = base.trim();
        if (value.contains(URL_PLACEHOLDER) || value.endsWith("/")) {
            return value;
        }
        return value + "/";
    }

    /**
     * 是否为绝对 HTTP(S) 地址。
     *
     * @param url 地址
     * @return true 表示绝对 HTTP(S) 地址
     */
    public static boolean isAbsolute(String url) {
        if (StringUtils.isBlank(url)) {
            return false;
        }
        String lower = url.trim().toLowerCase(Locale.ROOT);
        return lower.startsWith("http://") || lower.startsWith("https://");
    }

    /**
     * 地址主机名（小写，不含端口）。
     *
     * @param url 地址
     * @return 主机名，解析失败返回 null
     */
    public static String host(String url) {
        if (!isAbsolute(url)) {
            return null;
        }
        try {
            String host = URI.create(url.trim()).getHost();
            return host == null ? null : host.toLowerCase(Locale.ROOT);
        } catch (Exception ex) {
            return null;
        }
    }

    /**
     * 是否为 GitHub 系地址。
     *
     * @param url 地址
     * @return true 表示 GitHub 域名
     */
    public static boolean isGithub(String url) {
        String host = host(url);
        if (host == null) {
            return false;
        }
        return "github.com".equals(host) || host.endsWith(".github.com")
                || "githubusercontent.com".equals(host) || host.endsWith(".githubusercontent.com");
    }

    /**
     * 是否已经是加速地址（避免二次包裹）。
     *
     * @param url 地址
     * @return true 表示已指向加速节点
     */
    public static boolean isAccelerated(String url) {
        String host = host(url);
        if (host == null) {
            return false;
        }
        if (ACCELERATOR_HOSTS.contains(host)) {
            return true;
        }
        for (String name : CONFIGURABLE_NAMES) {
            String configured = System.getProperty(BASE_PROPERTY_PREFIX + name + ".base");
            if (StringUtils.isBlank(configured)) {
                continue;
            }
            String prefix = normalize(configured);
            // 模板型无法做前缀比较，跳过（宁可多包一层也不误判原始地址）
            if (prefix.isEmpty() || prefix.contains(URL_PLACEHOLDER)) {
                continue;
            }
            if (url.trim().startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }
}
