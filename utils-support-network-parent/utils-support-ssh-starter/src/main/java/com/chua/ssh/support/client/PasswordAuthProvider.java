package com.chua.ssh.support.client;

import com.chua.common.support.spi.annotations.Spi;
import org.apache.sshd.client.session.ClientSession;

/**
 * 密码认证（{@code PASSWORD}）：把口令挂到会话上走密码认证。
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("password")
public class PasswordAuthProvider implements SshAuthProvider {

    @Override
    public String name() {
        return "password";
    }

    @Override
    public boolean supports(SshAuthContext auth) {
        return auth != null && (SshAuthContext.TYPE_PASSWORD.equals(auth.normalizedType())
                || (auth.normalizedType().isEmpty() && auth.password() != null
                && (auth.privateKeyPath() == null || auth.privateKeyPath().isBlank())));
    }

    @Override
    public void apply(ClientSession session, SshAuthContext auth) {
        if (auth.password() == null) {
            throw new SshClient.SshClientException("密码认证缺少登录口令", null);
        }
        session.addPasswordIdentity(auth.password());
    }
}
