package com.chua.ssh.support.client;

/**
 * SSH 认证上下文（运行时凭据，只在内存流转，禁止落库与打日志）。
 *
 * <p>connect 挂载阶段由 {@link SshAuthProvider} 消费，字段与
 * {@code SshClient.Builder} 的密码/私钥口径保持一致：</p>
 * <ul>
 *   <li>{@code authType}——归一化后的认证类型（PASSWORD / PUBLIC_KEY / SSH_AGENT / NONE；空按口令/私钥有无推断，与既有行为一致）；</li>
 *   <li>{@code password}——登录口令（公钥认证时为私钥口令）；</li>
 *   <li>{@code privateKeyPath}——私钥文件路径（临时文件由 {@link SshSessions} 落盘后传入）；</li>
 *   <li>{@code socketPath}——ssh-agent 的 Unix 域套接字路径（空则按 {@code SSH_AUTH_SOCK} 环境变量解析）。</li>
 * </ul>
 *
 * @param authType       认证类型（归一化大写，允许空）
 * @param password       登录口令 / 私钥口令（可空）
 * @param privateKeyPath 私钥文件路径（可空）
 * @param socketPath     ssh-agent 套接字路径（可空，空则读环境变量）
 * @author CH
 * @since 4.0.0.51
 */
public record SshAuthContext(String authType, String password, String privateKeyPath, String socketPath) {

    /** 认证类型：密码 */
    public static final String TYPE_PASSWORD = "PASSWORD";
    /** 认证类型：公钥（私钥文件） */
    public static final String TYPE_PUBLIC_KEY = "PUBLIC_KEY";
    /** 认证类型：ssh-agent */
    public static final String TYPE_SSH_AGENT = "SSH_AGENT";
    /** 认证类型：免密（空口令 / 默认身份文件） */
    public static final String TYPE_NONE = "NONE";

    /**
     * 构建密码认证上下文。
     *
     * @param password 登录口令
     * @return 上下文
     */
    public static SshAuthContext password(String password) {
        return new SshAuthContext(TYPE_PASSWORD, password, null, null);
    }

    /**
     * 构建公钥认证上下文。
     *
     * @param password       私钥口令（可空）
     * @param privateKeyPath 私钥文件路径
     * @return 上下文
     */
    public static SshAuthContext publicKey(String password, String privateKeyPath) {
        return new SshAuthContext(TYPE_PUBLIC_KEY, password, privateKeyPath, null);
    }

    /**
     * 构建 ssh-agent 上下文。
     *
     * @param socketPath agent 套接字路径（可空，空则读 SSH_AUTH_SOCK）
     * @return 上下文
     */
    public static SshAuthContext sshAgent(String socketPath) {
        return new SshAuthContext(TYPE_SSH_AGENT, null, null, socketPath);
    }

    /**
     * 构建免密上下文。
     *
     * @return 上下文
     */
    public static SshAuthContext none() {
        return new SshAuthContext(TYPE_NONE, null, null, null);
    }

    /**
     * 归一化认证类型。
     *
     * @return 大写类型；空类型保持空串
     */
    public String normalizedType() {
        return authType == null ? "" : authType.trim().toUpperCase(java.util.Locale.ROOT);
    }

    /**
     * 是否为 ssh-agent 认证。
     *
     * @return 是 {@code SSH_AGENT} 返回 true
     */
    public boolean isSshAgent() {
        return TYPE_SSH_AGENT.equals(normalizedType());
    }

    /**
     * 复制并改写认证类型（供连接层在类型为空时按凭据有无推断后回填）。
     *
     * @param type 认证类型
     * @return 新上下文
     */
    public SshAuthContext withType(String type) {
        return new SshAuthContext(type, password, privateKeyPath, socketPath);
    }
}
