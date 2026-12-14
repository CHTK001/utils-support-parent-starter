package com.chua.common.support.lang.algorithm.cipher;

/**
 * 对称加解密能力接口 —— 加解密共用同一把密钥的算法族标记。
 *
 * <p>二级接口（按能力分层）：一级为 {@link Cipher} 顶级标记，本接口为对称能力层，
 * 三级为具体算法接口（如 {@code AesSymmetricCipher}）。对称算法接口须实现
 * {@link #encrypt(byte[], byte[])} / {@link #decrypt(byte[], byte[])}，
 * 密钥通常为原始字节（16/24/32 字节等），不涉及公私钥派生与 PEM。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface SymmetricCipher extends Cipher {

    /**
     * 对称加密。
     *
     * @param key  密钥字节，长度由具体算法规定，不合法时实现方须显式抛异常
     * @param data 明文
     * @return 密文（实现方自行约定 IV 等附加数据的布局，如头部携带随机 IV）
     */
    byte[] encrypt(byte[] key, byte[] data);

    /**
     * 对称解密。
     *
     * @param key        密钥字节，须与加密时一致
     * @param ciphertext 密文
     * @return 明文
     */
    byte[] decrypt(byte[] key, byte[] ciphertext);

    /**
     * 加密字符串，结果 Base64。
     *
     * @param key  密钥字节
     * @param data 明文字符串
     * @return Base64 密文
     */
    default String encryptToString(byte[] key, String data) {
        return java.util.Base64.getEncoder().encodeToString(
                encrypt(key, data.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    /**
     * 解密 Base64 密文。
     *
     * @param key          密钥字节
     * @param ciphertext64 Base64 密文
     * @return 明文字符串
     */
    default String decryptToString(byte[] key, String ciphertext64) {
        return new String(
                decrypt(key, java.util.Base64.getDecoder().decode(ciphertext64)),
                java.nio.charset.StandardCharsets.UTF_8);
    }
}
