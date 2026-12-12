package com.chua.support.support;

import com.chua.common.support.lang.algorithm.crypto.KeyLogCodec;

/**
 * keylog 密钥对工具门户：一次生成长期公私钥并给出客户端绑定串与指纹。
 *
 * <p>服务端私钥只留在服务端进程内存/受保护载体，绝不下发；
 * 客户端只持公钥 + 指纹钉死，公钥被替换时 {@code Codec.build("keylog", ...)} 直接拒绝。</p>
 */
public final class SupportKeyPairs {

    /**
     * 一对长期密钥及其客户端绑定材料。
     *
     * @param publicKeyHex  服务端公钥十六进制（可公开）
     * @param privateKeyHex 服务端私钥十六进制（只留在服务端）
     * @param fingerprint   公钥指纹十六进制
     * @param clientKey     客户端绑定串：{@code client:<公钥>#<指纹>}
     * @param serverKey     服务端绑定串：{@code server:<私钥>}
     */
    public record KeyPair(String publicKeyHex, String privateKeyHex, String fingerprint, String clientKey, String serverKey) {
    }

    private SupportKeyPairs() {
    }

    /**
     * 生成一对新的长期密钥。
     *
     * @return 密钥对材料
     */
    public static KeyPair generate() {
        String[] pair = KeyLogCodec.generateKeyPair();
        String fingerprint = KeyLogCodec.fingerprint(pair[0]);
        return new KeyPair(pair[0], pair[1], fingerprint,
                "client:" + pair[0] + "#" + fingerprint,
                "server:" + pair[1]);
    }

    /**
     * 由已有公私钥组装绑定材料（部署侧已有密钥时用）。
     *
     * @param publicKeyHex  公钥十六进制
     * @param privateKeyHex 私钥十六进制
     * @return 密钥对材料
     */
    public static KeyPair of(String publicKeyHex, String privateKeyHex) {
        String fingerprint = KeyLogCodec.fingerprint(publicKeyHex);
        return new KeyPair(publicKeyHex, privateKeyHex, fingerprint,
                "client:" + publicKeyHex + "#" + fingerprint,
                "server:" + privateKeyHex);
    }
}
