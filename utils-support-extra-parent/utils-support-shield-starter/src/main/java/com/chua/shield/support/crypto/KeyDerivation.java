package com.chua.shield.support.crypto;

/**
 * 密钥派生：所有条目密钥都由同一把 32 字节主密钥派生，主密钥只存一份，
 * 避免把 N 个类密钥写进 jar。
 *
 * <p>派生输入包含「机器绑定标签」，因此把 jar 拷到另一台机器时，即使绕过了许可证校验，
 * 没有目标机器的标签也派生不出正确条目密钥。</p>
 */
public final class KeyDerivation {

    private static final String ENTRY_DOMAIN = "chua-shield/entry/v1|";
    private static final String KEYBOX_DOMAIN = "chua-shield/keybox/v1|";

    private KeyDerivation() {
    }

    /**
     * 条目密钥：{@code HMAC-SHA256(master, "chua-shield/entry/v1|" + binding + "|" + label)}。
     *
     * @param binding 目标机器指纹标签，或 {@code portable}
     * @param label   形如 {@code class:com/demo/Hello}、{@code resource:conf/app.yml}、{@code strings}
     */
    public static byte[] entryKey(byte[] master, String binding, String label) {
        return CryptoSupport.hmacSha256(master, CryptoSupport.ascii(ENTRY_DOMAIN + binding + "|" + label));
    }

    /**
     * 主密钥包裹密钥：由指纹标签 + 许可证载荷摘要 + 许可证签名 + 盐共同决定。
     *
     * <p>载荷或签名任意一字节变化都会让包裹密钥改变，主密钥随之不可解；
     * 换机器则指纹标签变化，同样不可解。</p>
     */
    public static byte[] wrappingKey(byte[] salt, String binding, byte[] licenseDigest, byte[] signature) {
        return CryptoSupport.sha256(
                CryptoSupport.ascii(KEYBOX_DOMAIN),
                CryptoSupport.ascii(binding),
                CryptoSupport.ascii("|"),
                licenseDigest,
                signature,
                salt);
    }
}
