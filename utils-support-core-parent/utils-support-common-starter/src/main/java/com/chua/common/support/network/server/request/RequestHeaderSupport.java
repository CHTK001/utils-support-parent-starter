package com.chua.common.support.network.server.request;

/**
 * 请求头派生语义的统一实现。
 *
 * <p>HTTP 服务端的每请求热路径会多次需要「这条连接还能否复用」「这是不是一个
 * WebSocket 升级请求」这类由请求头推导出来的结论。此前这些判定分散在
 * {@code NioHttpServer#shouldKeepAlive}、{@code WebSocketProtocol#isUpgradeRequest}
 * 等实现里，各自对 {@code Connection} 头做 split/trim，既有重复分配，也让不同
 * Server 子类的判定口径出现漂移。</p>
 *
 * <p>本类把这些派生语义收敛成协议无关的静态方法，供 {@link ServerRequest} 的默认方法
 * 调用；传输实现（如 {@code NioServerRequest}）可以在解析期一次性算好并覆写默认方法，
 * 从而把「每请求若干次哈希查找 + 字符串扫描」降为一次字段读。所有方法都不修改请求。</p>
 *
 * @author CH
 * @since 4.0.0.55
 */
public final class RequestHeaderSupport {

    /**
     * WebSocket 升级头取值（小写）。
     */
    private static final String VALUE_WEBSOCKET = "websocket";

    /**
     * Connection 头中的 keep-alive token。
     */
    private static final String TOKEN_KEEP_ALIVE = "keep-alive";

    /**
     * Connection 头中的 close token。
     */
    private static final String TOKEN_CLOSE = "close";

    /**
     * Connection 头中的 upgrade token。
     */
    private static final String TOKEN_UPGRADE = "upgrade";

    /**
     * HTTP/1.1 版本字面量。
     */
    private static final String HTTP_11 = "HTTP/1.1";

    /**
     * 工具类，不允许实例化。
     */
    private RequestHeaderSupport() {
    }

    /**
     * 判断请求是否为 WebSocket 升级请求。
     *
     * <p>语义与 RFC 6455 一致：{@code Upgrade: websocket} 且 {@code Connection}
     * 头包含 {@code upgrade} token。头名一律传小写字面量，避免各实现的
     * {@code getHeader} 内部再做一次大小写归一化。</p>
     *
     * @param request 请求，不允许为 null
     * @return true 表示是 WebSocket 升级请求
     */
    public static boolean isWebSocketUpgrade(ServerRequest request) {
        String upgrade = request.getHeader("upgrade");
        if (upgrade == null || !equalsIgnoreCaseTrimmed(upgrade, VALUE_WEBSOCKET)) {
            return false;
        }
        String connection = request.getHeader("connection");
        return connection != null && containsToken(connection, TOKEN_UPGRADE);
    }

    /**
     * 判断客户端是否希望复用当前连接（Keep-Alive）。
     *
     * <p>判定顺序与服务器写回前的行为保持一致：{@code Connection: close} 优先；
     * 显式 {@code keep-alive} 直接复用；出现其它 token（典型是 {@code Upgrade}）
     * 时不允许按 HTTP/1.1 默认值推断为可复用；无 {@code Connection} 头时按版本
     * 默认（HTTP/1.1 复用、HTTP/1.0 不复用）。</p>
     *
     * @param request 请求，不允许为 null
     * @return true 表示可以保持长连接
     */
    public static boolean isKeepAlivePreferred(ServerRequest request) {
        String connection = request.getHeader("connection");
        boolean http11 = HTTP_11.equalsIgnoreCase(request.getHttpVersion());
        if (connection == null) {
            return http11;
        }
        boolean keepAlive = false;
        boolean close = false;
        boolean other = false;
        int len = connection.length();
        int i = 0;
        while (i < len) {
            while (i < len && connection.charAt(i) <= ' ') {
                i++;
            }
            int start = i;
            while (i < len && connection.charAt(i) != ',') {
                i++;
            }
            int end = i;
            while (end > start && connection.charAt(end - 1) <= ' ') {
                end--;
            }
            if (end > start) {
                if (tokenEqualsIgnoreCase(connection, start, end, TOKEN_KEEP_ALIVE)) {
                    keepAlive = true;
                } else if (tokenEqualsIgnoreCase(connection, start, end, TOKEN_CLOSE)) {
                    close = true;
                } else {
                    other = true;
                }
            }
            i++;
        }
        if (close) {
            return false;
        }
        if (keepAlive) {
            return true;
        }
        return !other && http11;
    }

    /**
     * 判断逗号分隔的头值中是否包含指定 token（忽略大小写、忽略首尾空白）。
     *
     * @param value      完整头值
     * @param token      目标 token（小写）
     * @return true 表示包含
     */
    private static boolean containsToken(String value, String token) {
        int len = value.length();
        int i = 0;
        while (i < len) {
            while (i < len && value.charAt(i) <= ' ') {
                i++;
            }
            int start = i;
            while (i < len && value.charAt(i) != ',') {
                i++;
            }
            int end = i;
            while (end > start && value.charAt(end - 1) <= ' ') {
                end--;
            }
            if (end > start && tokenEqualsIgnoreCase(value, start, end, token)) {
                return true;
            }
            i++;
        }
        return false;
    }

    /**
     * 判断头值去空白后是否与目标值忽略大小写相等。
     *
     * @param value 头值
     * @param token 目标值（小写）
     * @return true 表示相等
     */
    private static boolean equalsIgnoreCaseTrimmed(String value, String token) {
        int start = 0;
        int end = value.length();
        while (start < end && value.charAt(start) <= ' ') {
            start++;
        }
        while (end > start && value.charAt(end - 1) <= ' ') {
            end--;
        }
        return tokenEqualsIgnoreCase(value, start, end, token);
    }

    /**
     * 判断 {@code s} 的 {@code [start, end)} 区间与给定 token 是否忽略大小写相等。
     *
     * <p>逐字符采用与 {@link String#equalsIgnoreCase(String)} 完全一致的大小写
     * 折叠口径，行为等价于 {@code s.substring(start, end).equalsIgnoreCase(token)}，
     * 但不产生子串分配。</p>
     *
     * @param s     完整字符串
     * @param start 区间起始（含）
     * @param end   区间结束（不含）
     * @param token 目标 token
     * @return true 表示忽略大小写相等
     */
    private static boolean tokenEqualsIgnoreCase(String s, int start, int end, String token) {
        if (end - start != token.length()) {
            return false;
        }
        for (int i = 0; i < token.length(); i++) {
            char c1 = s.charAt(start + i);
            char c2 = token.charAt(i);
            if (c1 != c2
                    && Character.toUpperCase(c1) != Character.toUpperCase(c2)
                    && Character.toLowerCase(c1) != Character.toLowerCase(c2)) {
                return false;
            }
        }
        return true;
    }
}
