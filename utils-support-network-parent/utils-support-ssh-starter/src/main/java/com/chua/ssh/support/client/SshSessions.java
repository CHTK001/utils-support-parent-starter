package com.chua.ssh.support.client;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * SSH 会话工厂（主机台账口径）。
 *
 * <p>把地址/端口/用户名/口令/私钥内容拼成一个已配置（未连接）的
 * {@link SshClient}，并管理私钥临时文件的落盘与清理——私钥内容只落
 * 临时文件、句柄关闭时删除，禁止把私钥明文留在进程外其它路径。</p>
 *
 * <p>本类源码曾在工作区清理中丢失（仅剩已发布 jar 内的字节码），现按
 * jar 内公开面（javap 实测）等价恢复，并新增 {@link #open} 的
 * ssh-agent 重载：认证类型为 {@code SSH_AGENT} 时不再落私钥临时文件，
 * 由连接层经 SPI 的 {@code ssh-agent} 提供者挂载 agent 身份。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
public final class SshSessions {

    /**
     * 默认 SSH 端口
     */
    private static final int DEFAULT_PORT = 22;

    /**
     * 进程级默认连接超时（秒）
     */
    private static volatile int defaultConnectSeconds = 15;
    /**
     * 进程级默认认证/会话超时（秒）
     */
    private static volatile int defaultSessionSeconds = 30;
    /**
     * 进程级默认命令执行/读超时（秒）
     */
    private static volatile long defaultReadSeconds = 60L;

    /**
     * 工具类禁止实例化
     */
    private SshSessions() {
    }

    /**
     * 设置进程级默认超时（{@link SshClients} 的启动/配置变更入口）。
     *
     * @param connectSeconds 连接/握手超时（秒）
     * @param sessionSeconds 认证/会话建立超时（秒）
     * @param readSeconds    命令执行/输出读取超时（秒）
     */
    public static void setDefaults(int connectSeconds, int sessionSeconds, long readSeconds) {
        defaultConnectSeconds = connectSeconds;
        defaultSessionSeconds = sessionSeconds;
        defaultReadSeconds = readSeconds;
    }

    /**
     * 打开已配置（未连接）的客户端句柄（用进程级默认超时）。
     *
     * @param address    主机地址（允许 {@code user@host} 形式，用户前缀会被剥掉）
     * @param port       SSH 端口（空或非法时取 22）
     * @param username   登录用户名
     * @param password   登录口令 / 私钥口令（可空）
     * @param privateKey 私钥内容（可空）；非空时落临时文件，句柄关闭时删除
     * @return 客户端句柄（调用方必须 try-with-resources 持有）
     * @throws IOException 私钥临时文件写入失败时抛出
     */
    public static Handle open(String address, Integer port, String username,
                              String password, String privateKey) throws IOException {
        return open(address, port, username, password, privateKey,
                defaultConnectSeconds, defaultSessionSeconds, defaultReadSeconds, null, null);
    }

    /**
     * 打开已配置（未连接）的客户端句柄，并显式指定各级超时。
     *
     * @param address           主机地址
     * @param port              SSH 端口（空或非法时取 22）
     * @param username          登录用户名
     * @param password          登录口令 / 私钥口令（可空）
     * @param privateKey        私钥内容（可空）
     * @param connectTimeoutSec TCP 连接/握手超时（秒）
     * @param sessionTimeoutSec 认证/会话建立超时（秒）
     * @param execTimeoutSec    单条命令执行/读取超时（秒）
     * @return 客户端句柄
     * @throws IOException 私钥临时文件写入失败时抛出
     */
    public static Handle open(String address, Integer port, String username,
                              String password, String privateKey,
                              int connectTimeoutSec, int sessionTimeoutSec, long execTimeoutSec) throws IOException {
        return open(address, port, username, password, privateKey,
                connectTimeoutSec, sessionTimeoutSec, execTimeoutSec, null, null);
    }

    /**
     * 打开已配置（未连接）的客户端句柄，并显式指定认证类型。
     *
     * <p>{@code authType=SSH_AGENT} 时走 ssh-agent（不落私钥临时文件）；
     * 其余类型保持既有口径（私钥落临时文件、口令同传）。显式类型经
     * {@code SshClient.Builder#authType} 与 {@code #agentSocket} 传入，
     * 连接时由认证 SPI（{@code ServiceProvider.of(SshAuthProvider.class)}）挂载。</p>
     *
     * @param address           主机地址
     * @param port              SSH 端口（空或非法时取 22）
     * @param username          登录用户名
     * @param password          登录口令 / 私钥口令（可空）
     * @param privateKey        私钥内容（可空，agent 认证时忽略）
     * @param connectTimeoutSec TCP 连接/握手超时（秒）
     * @param sessionTimeoutSec 认证/会话建立超时（秒）
     * @param execTimeoutSec    单条命令执行/读取超时（秒）
     * @param authType          认证类型（空按凭据可用性在连接层推断）
     * @param agentSocket       ssh-agent 套接字路径（可空，空则读 {@code SSH_AUTH_SOCK}）
     * @return 客户端句柄
     * @throws IOException 私钥临时文件写入失败时抛出
     */
    public static Handle open(String address, Integer port, String username,
                              String password, String privateKey,
                              int connectTimeoutSec, int sessionTimeoutSec, long execTimeoutSec,
                              String authType, String agentSocket) throws IOException {
        String host = stripUserPrefix(address);
        int usePort = port == null || port <= 0 ? DEFAULT_PORT : port;
        SshClient.Builder builder = SshClient.builder()
                .host(host)
                .port(usePort)
                .username(username)
                .hostKeyPolicy(HostKeyPolicy.INSECURE)
                .connectTimeout(connectTimeoutSec)
                .sessionTimeout(sessionTimeoutSec)
                .execTimeout(execTimeoutSec)
                .authType(authType)
                .agentSocket(agentSocket);
        Path tempKeyPath = null;
        boolean agentAuth = SshAuthContext.TYPE_SSH_AGENT.equalsIgnoreCase(
                authType == null ? "" : authType.trim());
        if (!agentAuth && privateKey != null && !privateKey.isBlank()) {
            tempKeyPath = Files.createTempFile("ssh-session-key-", ".pem");
            Files.writeString(tempKeyPath, privateKey);
            builder.privateKey(tempKeyPath.toString());
            if (notBlank(password)) {
                builder.password(password);
            }
        } else if (password != null) {
            builder.password(password);
        }
        return new Handle(builder.build(), tempKeyPath);
    }

    /**
     * 关闭客户端并清理私钥临时文件（吞 IO 异常，清理失败不掩盖原关闭结果）。
     *
     * @param client      客户端（可空）
     * @param tempKeyPath 私钥临时文件路径（可空）
     */
    public static void close(SshClient client, Path tempKeyPath) {
        try {
            if (client != null) {
                client.close();
            }
        } finally {
            if (tempKeyPath != null) {
                try {
                    Files.deleteIfExists(tempKeyPath);
                } catch (IOException ignored) {
                    // 临时文件清理失败不影响调用方；进程临时目录会自动回收
                }
            }
        }
    }

    /**
     * 剥掉地址里的 {@code user@} 前缀（前缀须含 {@code .} / {@code :} / {@code /}
     * 才认为是主机名的一部分，避免把 {@code user@host} 的完整登录名误留在地址里）。
     *
     * @param address 原地址
     * @return 剥离后的主机名；没剥掉时返回原样
     */
    public static String stripUserPrefix(String address) {
        if (address == null || address.isBlank()) {
            return address;
        }
        int at = address.lastIndexOf('@');
        if (at > 0 && at < address.length() - 1) {
            String afterAt = address.substring(at + 1);
            if (afterAt.contains(".") || afterAt.contains(":") || afterAt.contains("/")) {
                return afterAt;
            }
        }
        return address;
    }

    /**
     * 是否非空白。
     *
     * @param value 待判字符串
     * @return 非空且非空白返回 true
     */
    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    /**
     * SSH 客户端句柄：聚合客户端与临时私钥文件的生命周期。
     *
     * @param client      SSH 客户端
     * @param tempKeyPath 私钥临时文件路径（密码/agent 认证时为空）
     */
    public record Handle(SshClient client, Path tempKeyPath) implements AutoCloseable {

        @Override
        public void close() {
            SshSessions.close(client, tempKeyPath);
        }
    }
}
