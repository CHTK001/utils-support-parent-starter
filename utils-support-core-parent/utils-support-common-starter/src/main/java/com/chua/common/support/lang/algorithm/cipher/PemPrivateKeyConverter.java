package com.chua.common.support.lang.algorithm.cipher;

import com.chua.common.support.spi.ServiceProvider;

import java.security.PrivateKey;
import java.util.Base64;

/**
 * PEM 私钥格式转换二级接口（成对接口之私钥侧）—— DER 编码字节与 PEM 文本互转。
 *
 * <p>与 {@link PemPublicKeyConverter} 成对：本接口只处理私钥的
 * {@code -----BEGIN PRIVATE KEY-----}（PKCS#8 PrivateKeyInfo）文本形态。
 * RSA 传统 {@code -----BEGIN RSA PRIVATE KEY-----}（PKCS#1）形态不在本接口约定内，
 * 需要时由具体算法实现覆写。</p>
 *
 * <p>按算法名经 SPI 取实现：别名为算法名（如 {@code ed25519}、{@code rsa}），
 * 实现类须无参构造并登记到本接口的扩展索引。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface PemPrivateKeyConverter {

    /** PEM 头。 */
    String BEGIN = "-----BEGIN PRIVATE KEY-----";

    /** PEM 尾。 */
    String END = "-----END PRIVATE KEY-----";

    /**
     * 私钥编码字节转 PEM 文本（64 字符折行、LF 换行、头尾齐全）。
     *
     * @param encoded 私钥编码字节（PKCS#8 DER）
     * @return PEM 文本
     */
    default String toPrivatePem(byte[] encoded) {
        if (encoded == null || encoded.length == 0) {
            throw new IllegalArgumentException("私钥编码不能为空");
        }
        String body = Base64.getMimeEncoder(64, "\n".getBytes(java.nio.charset.StandardCharsets.UTF_8))
                .encodeToString(encoded);
        return BEGIN + "\n" + body + "\n" + END;
    }

    /**
     * 私钥对象转 PEM 文本。
     *
     * @param privateKey 私钥对象
     * @return PEM 文本
     */
    default String toPrivatePem(PrivateKey privateKey) {
        if (privateKey == null) {
            throw new IllegalArgumentException("私钥不能为空");
        }
        return toPrivatePem(privateKey.getEncoded());
    }

    /**
     * PEM 文本转私钥编码字节。
     *
     * @param pem PEM 文本（须含完整头尾）
     * @return 私钥编码字节（PKCS#8 DER）
     */
    default byte[] fromPrivatePem(String pem) {
        return PemSupport.decodePem(pem, BEGIN, END, "私钥");
    }

    /**
     * PEM 文本导入为私钥对象。
     *
     * @param pem PEM 文本
     * @return 私钥对象
     */
    default PrivateKey importPrivatePem(String pem) {
        return PrivateKeyImporter.create(algorithm()).importPrivateKey(fromPrivatePem(pem));
    }

    /**
     * 本接口服务的算法名（如 {@code Ed25519}、{@code RSA}），同时是 SPI 别名来源。
     *
     * @return 算法名
     */
    String algorithm();

    /**
     * 按算法名创建 PEM 私钥转换器。
     *
     * @param algorithm 算法名，如 {@code ed25519}、{@code rsa}
     * @return 转换器实例
     * @throws com.chua.common.support.spi.ExtensionNotFoundException 当算法未注册时抛出
     */
    static PemPrivateKeyConverter create(String algorithm) {
        return ServiceProvider.of(PemPrivateKeyConverter.class).getNewExtension(algorithm);
    }
}
