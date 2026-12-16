package com.chua.datasource.support.url;

import java.util.regex.Pattern;
import com.chua.common.support.utils.StringUtils;

/**
 * JDBC 连接串片段校验工具。
 * <p>
 * 主机名与库名会被直接拼进 {@code jdbc:...//host:port/db?params} 形式的连接串。
 * 若不加校验，调用方可以在其中塞入 {@code ?}、{@code &}、{@code ;}、{@code =} 等分隔符，
 * 从而追加驱动属性（例如 MySQL Connector/J 的 {@code autoDeserialize=true}、
 * {@code queryInterceptors=...}、{@code allowLoadLocalInfile=true}），
 * 把一次普通的连库变成反序列化或本地文件读取入口。这里在边界处一次性拒绝这类输入。
 * </p>
 *
 * @author CH
 * @since 4.0.0.42
 */
public final class JdbcUrl {

    /**
     * 合法主机名：DNS 名称、IPv4，或方括号包裹的 IPv6 字面量
     */
    private static final Pattern HOST_PATTERN =
            Pattern.compile("(?:\\[[0-9A-Fa-f:.]{1,45}]{1}|[A-Za-z0-9](?:[A-Za-z0-9.-]{0,253}[A-Za-z0-9])?)");

    /**
     * 合法库名：单个标识符，允许 {@code _}、{@code $}、{@code -}，或用 {@code .} 限定一层 schema
     */
    private static final Pattern DATABASE_PATTERN =
            Pattern.compile("[A-Za-z_][A-Za-z0-9_$\\-]{0,127}(?:\\.[A-Za-z_][A-Za-z0-9_$\\-]{0,127})?");

    /**
     * 工具类不允许实例化
     */
    private JdbcUrl() {
    }

    /**
     * 校验主机地址。
     *
     * @param host 主机地址，不允许为空
     * @return 原样返回通过校验的主机地址
     * @throws IllegalArgumentException 主机为空或含有连接串分隔符
     */
    public static String checkHost(String host) {
        if (StringUtils.isEmpty(host)) {
            throw new IllegalArgumentException("JDBC host must not be blank");
        }
        if (!HOST_PATTERN.matcher(host).matches()) {
            throw new IllegalArgumentException("Illegal JDBC host: " + host);
        }
        return host;
    }

    /**
     * 校验数据库名。
     *
     * @param database 数据库名，允许为空串（表示不指定库）
     * @return 原样返回通过校验的库名
     * @throws IllegalArgumentException 库名含有连接串分隔符
     */
    public static String checkDatabase(String database) {
        if (database == null) {
            throw new IllegalArgumentException("JDBC database must not be null");
        }
        if (database.isEmpty()) {
            return database;
        }
        if (!DATABASE_PATTERN.matcher(database).matches()) {
            throw new IllegalArgumentException("Illegal JDBC database: " + database);
        }
        return database;
    }

    /**
     * 校验端口号。端口是整数，不构成注入面，仅做范围保护。
     *
     * @param port 端口号，0 表示使用驱动默认端口
     * @return 原样返回通过校验的端口
     * @throws IllegalArgumentException 端口越界
     */
    public static int checkPort(int port) {
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("Illegal JDBC port: " + port);
        }
        return port;
    }

    /**
     * JDBC 连接串解析结果（协议/host/port/库名与查询参数的原始尾巴）。
     *
     * <p>{@code port} 为 -1 表示 URL 未带端口；{@code database} 可空串。
     * 解析只拆连接串结构，不校验参数合法性，参数区整体保留给驱动。</p>
     *
     * @param protocol 协议名（如 {@code mysql}、{@code postgresql}），小写
     * @param host     主机名 / IPv4 / 方括号 IPv6
     * @param port     端口，未带为 -1
     * @param database 库名（schema），可为空串
     * @param tail     库名之后的 {@code ?...} 参数原样（无则空串）
     */
    public record Parsed(String protocol, String host, int port, String database, String tail) {
    }

    /**
     * 解析 {@code jdbc:<protocol>://[user[:pass]@]host[:port][/database][?tail]} 形态的连接串。
     *
     * <p>拆解协议、主机、端口、库名与参数尾巴，供 CDC 订阅等需要按连接串建连的场景使用；
     * Oracle 的 {@code jdbc:oracle:thin:@host:port:db} 形态同样支持（无 {@code //}）。
     * 形态不符时抛 {@link IllegalArgumentException} 点明哪一段非法，不静默猜测。</p>
     *
     * @param url JDBC 连接串，不可为空
     * @return 解析结果（非 null）
     * @throws IllegalArgumentException 连接串为空或主机段非法时抛出
     */
    public static Parsed parse(String url) {
        if (StringUtils.isBlank(url)) {
            throw new IllegalArgumentException("JDBC url must not be blank");
        }
        String rest = url.trim();
        if (!rest.regionMatches(true, 0, "jdbc:", 0, 5)) {
            throw new IllegalArgumentException("Illegal JDBC url (no jdbc: prefix): " + url);
        }
        rest = rest.substring(5);
        int colon = rest.indexOf(':');
        if (colon <= 0) {
            throw new IllegalArgumentException("Illegal JDBC url (no protocol): " + url);
        }
        String protocol = rest.substring(0, colon).toLowerCase(java.util.Locale.ROOT);
        rest = rest.substring(colon + 1);
        // Oracle thin 形态 jdbc:oracle:thin:@host:port:db —— 去掉子协议段再拆
        if ("oracle".equals(protocol)) {
            int at = rest.indexOf('@');
            if (at >= 0) {
                String sub = rest.substring(0, at);
                if (sub.contains("thin") || sub.contains("oci")) {
                    rest = rest.substring(at + 1);
                    return parseOracleTail(protocol, rest);
                }
            }
        }
        // SQL Server 用分号分隔的属性串：jdbc:sqlserver://host:1433;databaseName=db;encrypt=false
        if ("sqlserver".equals(protocol)) {
            return parseSqlServer(protocol, rest.startsWith("//") ? rest.substring(2) : rest);
        }
        if (rest.startsWith("//")) {
            rest = rest.substring(2);
        }
        // [user[:pass]@] 前缀丢弃，只保留 host 起点
        int at = rest.indexOf('@');
        int slash = rest.indexOf('/');
        if (at >= 0 && (slash < 0 || at < slash)) {
            rest = rest.substring(at + 1);
        }
        String tail = "";
        int q = rest.indexOf('?');
        if (q >= 0) {
            tail = rest.substring(q);
            rest = rest.substring(0, q);
        }
        String database = "";
        int s = rest.indexOf('/');
        String hostPort = s >= 0 ? rest.substring(0, s) : rest;
        if (s >= 0) {
            database = rest.substring(s + 1);
            int s2 = database.indexOf('/');
            if (s2 >= 0) {
                database = database.substring(0, s2);
            }
        }
        if (hostPort.isEmpty()) {
            throw new IllegalArgumentException("Illegal JDBC url (empty host): " + url);
        }
        int port = -1;
        String host = hostPort;
        if (hostPort.startsWith("[")) {
            int close = hostPort.indexOf(']');
            if (close > 0) {
                host = hostPort.substring(0, close + 1);
                String after = hostPort.substring(close + 1);
                if (after.startsWith(":")) {
                    port = parsePort(after.substring(1), url);
                }
            }
        } else {
            int pc = hostPort.lastIndexOf(':');
            if (pc > 0) {
                host = hostPort.substring(0, pc);
                port = parsePort(hostPort.substring(pc + 1), url);
            }
        }
        checkHost(host);
        return new Parsed(protocol, host, port, database, tail);
    }

    /**
     * 解析 SQL Server 的分号属性串。
     *
     * <p>{@code jdbc:sqlserver://host:1433;databaseName=db;encrypt=false} 里主机段以 {@code ;}
     * 结束而不是 {@code /}，库名在 {@code databaseName=}（旧写法 {@code database=}）属性里；
     * 去掉这一段再按 {@code /} 拆会连端口都解析失败（2026-12-16 修）。</p>
     *
     * @param protocol 协议名
     * @param rest     去掉 {@code jdbc:<protocol>://} 之后的剩余串
     * @return 解析结果
     */
    private static Parsed parseSqlServer(String protocol, String rest) {
        String[] parts = rest.split(";");
        String hostPort = parts.length > 0 ? parts[0].trim() : "";
        if (hostPort.isEmpty()) {
            throw new IllegalArgumentException("Illegal JDBC url (empty host): " + rest);
        }
        String database = "";
        StringBuilder tail = new StringBuilder();
        for (int i = 1; i < parts.length; i++) {
            String part = parts[i];
            int eq = part.indexOf('=');
            if (eq > 0) {
                String key = part.substring(0, eq).trim();
                if ("databaseName".equalsIgnoreCase(key) || "database".equalsIgnoreCase(key)) {
                    database = part.substring(eq + 1).trim();
                }
            }
            if (tail.length() > 0) {
                tail.append(';');
            }
            tail.append(part);
        }
        int port = -1;
        String host = hostPort;
        int pc = hostPort.lastIndexOf(':');
        if (pc > 0) {
            host = hostPort.substring(0, pc);
            port = parsePort(hostPort.substring(pc + 1), rest);
        }
        checkHost(host);
        return new Parsed(protocol, host, port, database, tail.toString());
    }

    private static int parsePort(String text, String url) {
        try {
            return Integer.parseInt(text);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Illegal JDBC url (bad port '" + text + "'): " + url, e);
        }
    }

    private static Parsed parseOracleTail(String protocol, String rest) {
        String tail = "";
        int q = rest.indexOf('?');
        if (q >= 0) {
            tail = rest.substring(q);
            rest = rest.substring(0, q);
        }
        // host:port:db —— 最后一段为库名，倒数第二段为端口
        String[] parts = rest.split(":");
        if (parts.length == 3) {
            checkHost(parts[0]);
            return new Parsed(protocol, parts[0], parsePort(parts[1], rest), parts[2], tail);
        }
        if (parts.length == 2) {
            checkHost(parts[0]);
            return new Parsed(protocol, parts[0], parsePort(parts[1], rest), "", tail);
        }
        if (parts.length == 1) {
            checkHost(parts[0]);
            return new Parsed(protocol, parts[0], -1, "", tail);
        }
        throw new IllegalArgumentException("Illegal Oracle JDBC url tail: " + rest);
    }

    /**
     * 拼接 JDBC URL 中的 {@code host[:port]} 片段。
     *
     * <p>{@link #checkPort(int)} 约定 {@code 0} 表示「使用驱动默认端口」。
     * 若把 0 直接拼成 {@code host:0}，驱动会去连 0 端口而不是回退到默认端口，
     * 该约定就失效了。因此端口不大于 0 时只输出主机名，交由驱动补默认端口。</p>
     *
     * @param host 已通过 {@link #checkHost(String)} 校验的主机
     * @param port 端口，{@code 0} 表示驱动默认
     * @return {@code host:port} 或 {@code host}
     */
    public static String hostPort(String host, int port) {
        return port > 0 ? host + ":" + port : host;
    }
}