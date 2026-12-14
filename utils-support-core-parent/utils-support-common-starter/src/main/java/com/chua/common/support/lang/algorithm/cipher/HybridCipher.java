package com.chua.common.support.lang.algorithm.cipher;

/**
 * 混合公钥加密能力接口 —— KEM 密钥封装 + 对称 AEAD 数据加密的算法族标记。
 *
 * <p>二级接口（按能力分层）：发送方用接收方公钥封装出对称密钥再加密数据，
 * 接收方用私钥开包恢复对称密钥再解密。本接口是标记层：它只声明
 * {@code generateKeyPair} / {@code encap} / {@code recoverKey} /
 * {@code seal} / {@code open} 五个原语的形态归属，<b>不强制</b>每个混合算法
 * 都实现全部原语——以 {@code encrypt/decrypt} 为门面的算法（如 ECIES）
 * 在自己的三级接口上收窄，本接口不为其背书 KEM 原语。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface HybridCipher extends Cipher {

    /**
     * 生成 KEM 密钥对。
     *
     * @return 长度 2 的数组：{@code [0]} 为公钥原始字节，{@code [1]} 为私钥原始字节
     */
    byte[][] generateKeyPair();

    /**
     * KEM 封装（发送方）。
     *
     * @param receiverPublicKey 接收方公钥原始字节
     * @param ikm               可选输入密钥材料，可为 null
     * @return 长度 2 的数组：{@code [0]} 为封装值 enc（随密文传输），{@code [1]} 为对称密钥 ek（供 {@link #seal}）
     */
    byte[][] encap(byte[] receiverPublicKey, byte[] ikm);

    /**
     * KEM 开包（接收方）。
     *
     * @param receiverPrivateKey 接收方私钥原始字节
     * @param enc                封装值 enc，须与 {@link #encap} 产出一致
     * @param ikm                可选输入密钥材料，须与封装时一致，可为 null
     * @return 对称密钥 ek，供 {@link #open} 使用
     */
    byte[] recoverKey(byte[] receiverPrivateKey, byte[] enc, byte[] ikm);

    /**
     * AEAD 加密（密封）。
     *
     * @param ek        对称密钥
     * @param aad       可选附加认证数据，可为 null
     * @param plaintext 待加密明文
     * @return 密文信封（含 nonce 与认证标签，布局由具体算法约定）
     */
    byte[] seal(byte[] ek, byte[] aad, byte[] plaintext);

    /**
     * AEAD 解密（开封）。
     *
     * @param ek         对称密钥
     * @param aad        可选附加认证数据，须与加密时一致，可为 null
     * @param ciphertext 密文信封
     * @return 明文
     */
    byte[] open(byte[] ek, byte[] aad, byte[] ciphertext);
}
