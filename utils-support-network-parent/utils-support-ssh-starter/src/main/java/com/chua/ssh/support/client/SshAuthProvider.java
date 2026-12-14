package com.chua.ssh.support.client;

import org.apache.sshd.client.session.ClientSession;

import java.io.IOException;

/**
 * SSH 认证提供者（SPI 门户契约）。
 *
 * <p>一种认证方式对应一个实现：{@code password} / {@code public-key} /
 * {@code ssh-agent}。连接层只负责按凭据里的认证类型经
 * {@code ServiceProvider.of(SshAuthProvider.class)} 取实现，不硬编码分支；
 * 宿主可再注册同名实现替换默认装配。</p>
 *
 * <p>取用口径：{@code ServiceProvider.of(SshAuthProvider.class).getExtension(name)}
 * 或 {@code getExtension(name)} 大小写不敏感；未命中时连接层报可读错误，
 * 不静默落到密码认证（会把「agent 未装」伪装成密码错误）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface SshAuthProvider {

    /**
     * SPI 名（与 {@code @Spi} 值一致，规范化大写比较）。
     *
     * @return SPI 名
     */
    String name();

    /**
     * 是否适用于当前凭据。
     *
     * @param auth 认证上下文
     * @return 可处理返回 true
     */
    boolean supports(SshAuthContext auth);

    /**
     * 把身份挂到已连接（TCP 已通、尚未认证）的会话上。
     *
     * @param session  客户端会话
     * @param auth     认证上下文
     * @throws IOException   挂载身份失败
     * @throws RuntimeException 凭据不可用（如 agent 无身份、无可用密钥）时抛出可读异常
     */
    void apply(ClientSession session, SshAuthContext auth) throws IOException;

    /**
     * 执行后清理（ssh-agent 的通道句柄等）；默认无操作。
     *
     * @param session 会话（可能已关闭）
     */
    default void close(ClientSession session) {
        // 默认无资源持有
    }
}
