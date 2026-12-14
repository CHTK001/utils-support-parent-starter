package com.chua.ssh.support.client;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;
import org.apache.sshd.client.session.ClientSession;

/**
 * 公钥认证（{@code PUBLIC_KEY}）：从私钥文件加载密钥对并挂到会话上。
 *
 * <p>私钥内容由 {@link SshSessions} 落临时文件后以路径传入；加载不到密钥对时
 * 抛可读异常（不支持的类型 / 口令错误 / 缺 eddsa 依赖），不再让认证以
 * {@code No more authentication methods available} 静默失败。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("public-key")
public class PublicKeyAuthProvider implements SshAuthProvider {

    @Override
    public String name() {
        return "public-key";
    }

    @Override
    public boolean supports(SshAuthContext auth) {
        return auth != null && (SshAuthContext.TYPE_PUBLIC_KEY.equals(auth.normalizedType())
                || (auth.normalizedType().isEmpty()
                && StringUtils.isNotEmpty(auth.privateKeyPath())));
    }

    @Override
    public void apply(ClientSession session, SshAuthContext auth) {
        String path = auth.privateKeyPath();
        if (StringUtils.isEmpty(path)) {
            throw new SshClient.SshClientException("公钥认证缺少私钥文件路径", null);
        }
        var provider = new org.apache.sshd.common.keyprovider.FileKeyPairProvider(
                java.nio.file.Path.of(path));
        int loaded = 0;
        for (java.security.KeyPair kp : provider.loadKeys(session)) {
            session.addPublicKeyIdentity(kp);
            loaded++;
        }
        if (loaded == 0) {
            throw new SshClient.SshClientException("私钥无法加载: " + path
                    + "（不支持的密钥类型、口令错误或缺少 eddsa 依赖）", null);
        }
    }
}
