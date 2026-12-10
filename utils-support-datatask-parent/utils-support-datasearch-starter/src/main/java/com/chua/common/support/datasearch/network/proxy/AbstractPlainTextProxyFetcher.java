package com.chua.common.support.datasearch.network.proxy;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.network.client.HttpClientFactory;
import lombok.extern.slf4j.Slf4j;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 纯文本代理列表抓取器基类：源响应为每行一条 {@code host:port}（可选 {@code protocol://} 前缀）。
 *
 * <p>这一类源（GitHub 托管名单等）格式高度一致，统一在此解析，子类只提供
 * {@link #url()} 与源名称，避免每个源各写一份正则。</p>
 *
 * <p>解析口径：</p>
 * <ul>
 *   <li>逐行读取，跳过空行与 {@code #} 注释；</li>
 *   <li>裸 {@code host:port} 视为 http，{@code protocol://host:port} 保留显式协议；</li>
 *   <li>host 必须为点分 IPv4、端口 1~65535，非法行跳过；</li>
 *   <li>抓取失败返回已收集结果，不抛异常（{@link ProxyFetcher} 契约）。</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
public abstract class AbstractPlainTextProxyFetcher implements ProxyFetcher {

    /**
     * 单行 {@code [protocol://]host:port} 匹配：只接受点分 IPv4 + 合法端口。
     */
    private static final Pattern LINE = Pattern.compile(
            "^(?:([a-zA-Z][a-zA-Z0-9+.-]*)://)?"
                    + "(\\d{1,3}(?:\\.\\d{1,3}){3})"
                    + ":(\\d{1,5})\\s*$");

    /**
     * 源地址。
     *
     * @return 纯文本代理列表 URL
     */
    protected abstract String url();

    @Override
    public List<String> fetchProxies() {
        List<String> proxies = Wraps.list();
        try {
            String body = HttpClientFactory.of(url()).get().getBodyString();
            parseInto(body, proxies);
        } catch (Exception e) {
            log.debug("[datasearch] 抓取 {} 免费代理失败，返回已收集结果: {}", getSourceName(), e.getMessage());
        }
        return proxies;
    }

    /**
     * 解析响应文本并追加到结果（包内可见，便于单测直接验证解析口径）。
     *
     * @param body    响应文本，允许为 null
     * @param proxies 结果容器
     */
    static void parseInto(String body, List<String> proxies) {
        if (body == null || body.isEmpty()) {
            return;
        }
        for (String rawLine : body.split("\\r?\\n")) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            Matcher matcher = LINE.matcher(line);
            if (!matcher.matches()) {
                continue;
            }
            String protocol = matcher.group(1);
            String host = matcher.group(2);
            if (!isValidIpv4(host)) {
                continue;
            }
            int port;
            try {
                port = Integer.parseInt(matcher.group(3));
            } catch (NumberFormatException e) {
                continue;
            }
            if (port <= 0 || port > 65535) {
                continue;
            }
            String address = host + ":" + port;
            proxies.add(protocol == null || protocol.isBlank()
                    ? address
                    : protocol.toLowerCase() + "://" + address);
        }
    }

    /**
     * 校验点分 IPv4：四段且每段 0~255。
     *
     * <p>正则的 {@code \d{1,3}} 会放过 {@code 999.1.1.1} 这类越界段，
     * 必须逐段做数值校验，否则非法地址会被当成可用代理。</p>
     *
     * @param host 主机字符串
     * @return true 表示是合法 IPv4
     */
    private static boolean isValidIpv4(String host) {
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) {
            return false;
        }
        for (String part : parts) {
            if (part.isEmpty() || part.length() > 3) {
                return false;
            }
            int value;
            try {
                value = Integer.parseInt(part);
            } catch (NumberFormatException e) {
                return false;
            }
            if (value < 0 || value > 255) {
                return false;
            }
        }
        return true;
    }
}
