package com.chua.sonnetdb.support.client;

import com.chua.common.support.utils.StringUtils;

import java.time.Duration;

/**
 * SonnetDB 连接配置（不可变数据载体）。
 *
 * <p>字段口径与服务端一致：{@code username} 非空时使用 HTTP Basic（用户名:密码），
 * 否则使用静态 {@code Bearer} token；两者都为空表示匿名访问，服务端会按未授权处理。</p>
 *
 * <h2>地址形态</h2>
 * <ul>
 *   <li>裸地址：{@code http://127.0.0.1:5080}，数据库由 {@link #database()} 指定；</li>
 *   <li>带库地址：{@code http://127.0.0.1:5080/metrics}，路径首段视为数据库名
 *       （与 SonnetDB 官方 ADO 连接串 {@code sonnetdb+http://host:5080/metrics} 同形）。</li>
 * </ul>
 *
 * @param url            服务端地址；未写协议时补 {@code http://}，末尾斜杠会被去除
 * @param database       目标库名；SQL 数据面按库寻址，管理类调用可留空
 * @param token          静态 Bearer token
 * @param username       HTTP Basic 用户名
 * @param password       HTTP Basic 密码
 * @param connectTimeout 建连超时；null / 非正值回落 5 秒
 * @param requestTimeout 单请求超时；null / 非正值回落 30 秒
 * @author CH
 * @since 4.0.0.51
 */
public record SonnetdbSettings(
        String url,
        String database,
        String token,
        String username,
        String password,
        Duration connectTimeout,
        Duration requestTimeout
) {

    /**
     * 缺省建连超时
     */
    private static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(5);

    /**
     * 缺省单请求超时
     */
    private static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(30);

    /**
     * 规范构造器：地址归一化、空白凭据转 null、超时兜底。
     *
     * @param url            服务端地址
     * @param database       目标库名
     * @param token          Bearer token
     * @param username       Basic 用户名
     * @param password       Basic 密码
     * @param connectTimeout 建连超时
     * @param requestTimeout 单请求超时
     */
    public SonnetdbSettings {
        url = normalizeUrl(url);
        if (StringUtils.isBlank(database)) {
            database = pathDatabase(url);
        } else {
            database = database.trim();
        }
        url = stripPath(url);
        token = StringUtils.isBlank(token) ? null : token.trim();
        username = StringUtils.isBlank(username) ? null : username.trim();
        password = password == null ? null : password;
        connectTimeout = isPositive(connectTimeout) ? connectTimeout : DEFAULT_CONNECT_TIMEOUT;
        requestTimeout = isPositive(requestTimeout) ? requestTimeout : DEFAULT_REQUEST_TIMEOUT;
    }

    /**
     * 以「地址 + 库 + token」构造配置，超时取缺省值。
     *
     * @param url      服务端地址
     * @param database 目标库名
     * @param token    Bearer token（可空）
     * @return 连接配置
     */
    public static SonnetdbSettings of(String url, String database, String token) {
        return new SonnetdbSettings(url, database, token, null, null, null, null);
    }

    /**
     * 以「地址（可带库路径）」构造配置，数据库取路径首段。
     *
     * @param url 地址，如 {@code http://127.0.0.1:5080/metrics}
     * @return 连接配置
     */
    public static SonnetdbSettings of(String url) {
        return new SonnetdbSettings(url, null, null, null, null, null, null);
    }

    /**
     * 是否已配置服务端地址。
     *
     * @return 已配置返回 true
     */
    public boolean isConfigured() {
        return url != null;
    }

    /**
     * 是否使用 HTTP Basic 鉴权（用户名非空）。
     *
     * @return 使用 Basic 返回 true
     */
    public boolean hasBasicAuth() {
        return username != null;
    }

    /**
     * 归一化地址：补协议、去尾斜杠。
     *
     * @param raw 原始地址
     * @return 归一化地址；空白输入返回 null
     */
    public static String normalizeUrl(String raw) {
        if (StringUtils.isBlank(raw)) {
            return null;
        }
        String normalized = raw.trim();
        if (!normalized.startsWith("http://") && !normalized.startsWith("https://")) {
            normalized = "http://" + normalized;
        }
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    /**
     * 取地址中第一个路径段作为数据库名。
     *
     * @param url 已归一化地址
     * @return 数据库名；无路径段返回 null
     */
    public static String pathDatabase(String url) {
        String path = pathOf(url);
        if (path == null) {
            return null;
        }
        for (String segment : path.split("/")) {
            if (!segment.isEmpty()) {
                return segment;
            }
        }
        return null;
    }

    /**
     * 去掉地址中的路径部分，只保留协议与主机端口。
     *
     * @param url 已归一化地址
     * @return 不含路径的地址
     */
    public static String stripPath(String url) {
        if (url == null) {
            return null;
        }
        String path = pathOf(url);
        return path == null ? url : url.substring(0, url.length() - path.length());
    }

    /**
     * 取地址的路径片段（含前导斜杠）。
     *
     * @param url 已归一化地址
     * @return 路径；无路径返回 null
     */
    private static String pathOf(String url) {
        if (url == null) {
            return null;
        }
        int schemeEnd = url.indexOf("://");
        int pathStart = url.indexOf('/', schemeEnd < 0 ? 0 : schemeEnd + 3);
        return pathStart < 0 ? null : url.substring(pathStart);
    }

    /**
     * 超时是否为正且非零。
     *
     * @param duration 超时
     * @return 正超时返回 true
     */
    private static boolean isPositive(Duration duration) {
        return duration != null && !duration.isNegative() && !duration.isZero();
    }
}
