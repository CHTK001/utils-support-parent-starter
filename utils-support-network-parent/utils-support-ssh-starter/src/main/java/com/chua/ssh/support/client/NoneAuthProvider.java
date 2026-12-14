package com.chua.ssh.support.client;

import com.chua.common.support.spi.annotations.Spi;
import lombok.extern.slf4j.Slf4j;
import org.apache.sshd.client.session.ClientSession;

/**
 * 免密认证（{@code NONE}）：未提供口令/私钥时尝试加载默认身份文件走公钥认证。
 *
 * <p>目标主机为 {@code PasswordAuthentication no} 时，纯 {@code none} 认证会被拒绝，
 * 必须依赖 {@code authorized_keys} 里已配置的公钥——本提供者按
 * {@code ~/.ssh/id_ed25519 → id_rsa → id_ecdsa → id_dsa} 顺序找第一个能加载的
 * 文件身份挂上；都找不到则不挂任何身份，由会话层走 {@code none} 尝试并打 WARN。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("none")
public class NoneAuthProvider implements SshAuthProvider {

    /**
     * 默认身份文件（相对用户主目录，按优先级排序）
     */
    private static final String[] DEFAULT_KEYS = {
            ".ssh/id_ed25519", ".ssh/id_rsa", ".ssh/id_ecdsa", ".ssh/id_dsa"
    };

    @Override
    public String name() {
        return "none";
    }

    @Override
    public boolean supports(SshAuthContext auth) {
        return auth != null && SshAuthContext.TYPE_NONE.equals(auth.normalizedType());
    }

    @Override
    public void apply(ClientSession session, SshAuthContext auth) {
        String userHome = System.getProperty("user.home");
        boolean loadedAny = false;
        for (String key : DEFAULT_KEYS) {
            java.nio.file.Path keyPath = java.nio.file.Path.of(userHome, key);
            if (java.nio.file.Files.exists(keyPath)) {
                try {
                    var provider = new org.apache.sshd.common.keyprovider.FileKeyPairProvider(keyPath);
                    for (java.security.KeyPair kp : provider.loadKeys(session)) {
                        session.addPublicKeyIdentity(kp);
                        loadedAny = true;
                        log.info("免密登录：加载默认身份文件 {}", keyPath);
                        break;
                    }
                } catch (Exception e) {
                    // 跳过无法加载的密钥，继续下一个候选
                }
                if (loadedAny) {
                    break;
                }
            }
        }
        if (!loadedAny) {
            log.warn("免密登录：未找到可用的默认 SSH 身份文件（{}），将尝试 none 认证",
                    String.join(", ", DEFAULT_KEYS));
        }
    }
}
