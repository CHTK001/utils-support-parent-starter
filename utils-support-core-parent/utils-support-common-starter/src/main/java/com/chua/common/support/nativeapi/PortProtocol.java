package com.chua.common.support.nativeapi;

import java.util.Map;

/**
 * 端口惯例应用层协议。
 *
 * <p>只表达“该端口通常承载什么应用协议”，不等于实测服务身份：
 * 同一端口可以被任意应用占用，banner 命中时以实测为准，
 * 无 banner 时只能回落到本枚举的端口推断。表外端口返回 {@link #UNKNOWN}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public enum PortProtocol {

    /** 表外端口或无法推断。 */
    UNKNOWN("unknown"),
    /** FTP（21）。 */
    FTP("ftp"),
    /** SSH（22）。 */
    SSH("ssh"),
    /** Telnet（23）。 */
    TELNET("telnet"),
    /** SMTP（25）。 */
    SMTP("smtp"),
    /** DNS（53）。 */
    DNS("dns"),
    /** HTTP（80）。 */
    HTTP("http"),
    /** POP3（110）。 */
    POP3("pop3"),
    /** IMAP（143）。 */
    IMAP("imap"),
    /** HTTPS（443）。 */
    HTTPS("https"),
    /** SMB（445）。 */
    SMB("smb"),
    /** IMAPS（993）。 */
    IMAPS("imaps"),
    /** POP3S（995）。 */
    POP3S("pop3s"),
    /** MSSQL（1433）。 */
    MSSQL("mssql"),
    /** MySQL（3306）。 */
    MYSQL("mysql"),
    /** RDP（3389）。 */
    RDP("rdp"),
    /** PostgreSQL（5432）。 */
    POSTGRESQL("postgresql"),
    /** Redis（6379）。 */
    REDIS("redis"),
    /** HTTP 代理惯例口（8080）。 */
    HTTP_PROXY("http-proxy"),
    /** HTTPS 备用口（8443）。 */
    HTTPS_ALT("https-alt");

    private static final Map<Integer, PortProtocol> BY_PORT = Map.ofEntries(
            Map.entry(21, FTP),
            Map.entry(22, SSH),
            Map.entry(23, TELNET),
            Map.entry(25, SMTP),
            Map.entry(53, DNS),
            Map.entry(80, HTTP),
            Map.entry(110, POP3),
            Map.entry(143, IMAP),
            Map.entry(443, HTTPS),
            Map.entry(445, SMB),
            Map.entry(993, IMAPS),
            Map.entry(995, POP3S),
            Map.entry(1433, MSSQL),
            Map.entry(3306, MYSQL),
            Map.entry(3389, RDP),
            Map.entry(5432, POSTGRESQL),
            Map.entry(6379, REDIS),
            Map.entry(8080, HTTP_PROXY),
            Map.entry(8443, HTTPS_ALT));

    /** 线上小写名。 */
    private final String wireName;

    /**
     * 构造方法。
     *
     * @param wireName 线上小写名
     */
    PortProtocol(String wireName) {
        this.wireName = wireName;
    }

    /**
     * 线上小写名，与 Rust 侧 {@code get_common_service} 的返回值对齐。
     *
     * @return 小写协议名
     */
    public String wireName() {
        return wireName;
    }

    /**
     * 按端口推断惯例协议。
     *
     * @param port 端口号
     * @return 表内协议，表外返回 {@link #UNKNOWN}
     */
    public static PortProtocol forPort(int port) {
        return BY_PORT.getOrDefault(port, UNKNOWN);
    }

    /**
     * 按线上小写名解析协议。
     *
     * @param name 协议名（大小写不敏感），允许为 {@code null}
     * @return 匹配的协议，未匹配返回 {@link #UNKNOWN}
     */
    public static PortProtocol fromWireName(String name) {
        if (name == null) {
            return UNKNOWN;
        }
        for (PortProtocol value : values()) {
            if (value.wireName.equalsIgnoreCase(name.trim())) {
                return value;
            }
        }
        return UNKNOWN;
    }
}
