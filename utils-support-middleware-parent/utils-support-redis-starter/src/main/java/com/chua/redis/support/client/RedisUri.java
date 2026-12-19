package com.chua.redis.support.client;

import redis.clients.jedis.DefaultJedisClientConfig;
import redis.clients.jedis.HostAndPort;
import redis.clients.jedis.Jedis;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

/**
 * Redis 连接目标：把 {@code redis://[user[:pass]@]host[:port][/db]} 解析成建连参数。
 *
 * <p>Redis/Valkey 没有 JDBC，管理器（用户 ACL、集群）无法像 JDBC 实现那样靠 {@code DataSource} 注入，
 * 因此统一用「连接串」作为构造参数，由宿主经 {@code getNewExtension(名字, uri)} 传入。
 * 本类是该解析的唯一实现：{@code CdcEngine}、{@code ClusterManager}、{@code UserManager} 共用，
 * 避免各写一份字符串切分。</p>
 *
 * <p>只接受 {@code redis://} / {@code rediss://} / {@code valkey://} 三种前缀；库号取路径段（缺省 0），
 * 账号口令支持 URL 编码（{@code %40} 等），解析后按 UTF-8 解码。</p>
 *
 * @param host     主机
 * @param port     端口（缺省 6379）
 * @param username 账号（ACL 用户，Redis 6+），可为空
 * @param password 口令，可为空
 * @param database 库号（缺省 0）
 * @param tls      是否 TLS（{@code rediss://}）
 * @author CH
 * @since 4.0.0.51
 */
public record RedisUri(String host, int port, String username, String password, int database, boolean tls) {

    /** 默认端口。 */
    public static final int DEFAULT_PORT = 6379;

    /**
     * 紧凑构造器：空值归一 + 端口下限保护。
     */
    public RedisUri {
        host = host == null ? "" : host.trim();
        port = port <= 0 ? DEFAULT_PORT : port;
        username = username == null ? "" : username;
        password = password == null ? "" : password;
        database = Math.max(0, database);
    }

    /**
     * 解析连接串。
     *
     * @param uri {@code redis://...} / {@code rediss://...} / {@code valkey://...}
     * @return 连接参数
     * @throws IllegalArgumentException 连接串为空或形态不合法
     */
    public static RedisUri of(String uri) {
        if (uri == null || uri.isBlank()) {
            throw new IllegalArgumentException("Redis 连接串不能为空（形如 redis://[user:pass@]host:6379/0）");
        }
        String value = uri.trim();
        int scheme = value.indexOf("://");
        if (scheme < 0) {
            throw new IllegalArgumentException("Redis 连接串缺少协议前缀: " + uri);
        }
        String prefix = value.substring(0, scheme).toLowerCase(java.util.Locale.ROOT);
        if (!"redis".equals(prefix) && !"rediss".equals(prefix) && !"valkey".equals(prefix)) {
            throw new IllegalArgumentException("不支持的 Redis 协议前缀: " + prefix);
        }
        URI parsed;
        try {
            parsed = URI.create(value);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Redis 连接串不可解析: " + uri, e);
        }
        String host = parsed.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("Redis 连接串缺少主机: " + uri);
        }
        String userInfo = parsed.getRawUserInfo();
        String username = "";
        String password = "";
        if (userInfo != null && !userInfo.isEmpty()) {
            int colon = userInfo.indexOf(':');
            if (colon < 0) {
                // 只给了一段：Redis 语义是「口令」（Redis 5 及以前只有 requirepass）
                password = decode(userInfo);
            } else {
                username = decode(userInfo.substring(0, colon));
                password = decode(userInfo.substring(colon + 1));
            }
        }
        String path = parsed.getPath();
        int database = 0;
        if (path != null && path.length() > 1) {
            try {
                database = Integer.parseInt(path.substring(1));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Redis 库号必须是整数: " + path.substring(1), e);
            }
        }
        return new RedisUri(host, parsed.getPort(), username, password, database, "rediss".equals(prefix));
    }

    /**
     * URL 解码（{@code +} 不当作空格，密码里可能有 {@code +}）。
     *
     * @param text 原文
     * @return 解码结果
     */
    private static String decode(String text) {
        try {
            return URLDecoder.decode(text.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return text;
        }
    }

    /**
     * 建连（调用方负责关闭）。
     *
     * @return Jedis 连接
     */
    public Jedis connect() {
        DefaultJedisClientConfig.Builder config = DefaultJedisClientConfig.builder()
                .database(database)
                .connectionTimeoutMillis(3000)
                .socketTimeoutMillis(5000)
                .ssl(tls);
        if (!username.isEmpty()) {
            config.user(username);
        }
        if (!password.isEmpty()) {
            config.password(password);
        }
        return new Jedis(new HostAndPort(host, port), config.build());
    }

    /**
     * 脱敏后的描述（用于日志/错误文案，绝不带口令）。
     *
     * @return 描述
     */
    public String describe() {
        return (tls ? "rediss://" : "redis://") + host + ":" + port + "/" + database;
    }
}
