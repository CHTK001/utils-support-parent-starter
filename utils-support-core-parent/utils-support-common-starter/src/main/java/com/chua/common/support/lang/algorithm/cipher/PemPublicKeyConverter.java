package com.chua.common.support.lang.algorithm.cipher;

import com.chua.common.support.spi.ServiceProvider;

import java.security.PublicKey;
import java.util.Base64;

/**
 * PEM 公钥格式转换二级接口（成对接口之公钥侧）—— DER 编码字节与 PEM 文本互转。
 *
 * <p>与 {@link PemPrivateKeyConverter} 成对：本接口只处理公钥的
 * {@code -----BEGIN PUBLIC KEY-----}（X.509 SubjectPublicKeyInfo）文本形态。
 * 导出时取公钥 DER 编码、每 64 字符折行并加头尾；导入时剥头尾与空白后 Base64 解码，
 * 再按算法导入为 {@link PublicKey} 对象。</p>
 *
 * <p>按算法名经 SPI 取实现：别名为算法名（如 {@code ed25519}、{@code rsa}），
 * 实现类须无参构造并登记到本接口的扩展索引。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface PemPublicKeyConverter {

    /** PEM 头。 */
    String BEGIN = "-----BEGIN PUBLIC KEY-----";

    /** PEM 尾。 */
    String END = "-----END PUBLIC KEY-----";

    /**
     * 公钥编码字节转 PEM 文本（64 字符折行、LF 换行、头尾齐全）。
     *
     * @param encoded 公钥编码字节（X.509 DER）
     * @return PEM 文本
     */
    default String toPublicPem(byte[] encoded) {
        if (encoded == null || encoded.length == 0) {
            throw new IllegalArgumentException("公钥编码不能为空");
        }
        String body = Base64.getMimeEncoder(64, "\n".getBytes(java.nio.charset.StandardCharsets.UTF_8))
                .encodeToString(encoded);
        return BEGIN + "\n" + body + "\n" + END;
    }

    /**
     * 公钥对象转 PEM 文本。
     *
     * @param publicKey 公钥对象
     * @return PEM 文本
     */
    default String toPublicPem(PublicKey publicKey) {
        if (publicKey == null) {
            throw new IllegalArgumentException("公钥不能为空");
        }
        return toPublicPem(publicKey.getEncoded());
    }

    /**
     * PEM 文本转公钥编码字节。
     *
     * @param pem PEM 文本（须含完整头尾）
     * @return 公钥编码字节（X.509 DER）
     */
    default byte[] fromPublicPem(String pem) {
        return PemSupport.decodePem(pem, BEGIN, END, "公钥");
    }

    /**
     * PEM 文本导入为公钥对象。
     *
     * @param pem PEM 文本
     * @return 公钥对象
     */
    default PublicKey importPublicPem(String pem) {
        return PublicKeyImporter.create(algorithm()).importPublicKey(fromPublicPem(pem));
    }

    /**
     * 本接口服务的算法名（如 {@code Ed25519}、{@code RSA}），同时是 SPI 别名来源。
     *
     * @return 算法名
     */
    String algorithm();

    /**
     * 按算法名创建 PEM 公钥转换器。
     *
     * @param algorithm 算法名，如 {@code ed25519}、{@code rsa}
     * @return 转换器实例
     * @throws com.chua.common.support.spi.ExtensionNotFoundException 当算法未注册时抛出
     */
    static PemPublicKeyConverter create(String algorithm) {
        return ServiceProvider.of(PemPublicKeyConverter.class).getNewExtension(algorithm);
    }
}
