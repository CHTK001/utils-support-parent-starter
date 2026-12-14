package com.chua.common.support.lang.algorithm.cipher;

import com.chua.common.support.spi.ServiceProvider;

import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;

/**
 * 私钥导入二级接口（成对接口之导入侧）—— 把编码字节还原为 {@link PrivateKey} 对象。
 *
 * <p>与 {@link PrivateKeyExporter} 成对：导入回答「字节如何还原成对象」，
 * 导出回答「对象如何落成字节」。默认实现按 PKCS#8 DER（{@link PKCS8EncodedKeySpec}）
 * 解析，具体算法有种子等原始形态时覆写。</p>
 *
 * <p>按算法名经 SPI 取实现：别名为算法名（如 {@code ed25519}、{@code rsa}），
 * 实现类须无参构造并登记到本接口的扩展索引。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface PrivateKeyImporter {

    /**
     * 导入私钥编码字节。
     *
     * @param encoded 私钥编码字节（默认 PKCS#8 DER）
     * @return 私钥对象
     */
    default PrivateKey importPrivateKey(byte[] encoded) {
        if (encoded == null || encoded.length == 0) {
            throw new IllegalArgumentException("私钥编码不能为空");
        }
        try {
            return KeyFactory.getInstance(algorithm()).generatePrivate(new PKCS8EncodedKeySpec(encoded));
        } catch (Exception e) {
            throw new IllegalStateException("私钥导入失败（" + algorithm() + "）："
                    + e.getMessage(), e);
        }
    }

    /**
     * 本接口服务的算法名（如 {@code Ed25519}、{@code RSA}），同时是 SPI 别名来源。
     *
     * @return 算法名
     */
    String algorithm();

    /**
     * 按算法名创建私钥导入器。
     *
     * @param algorithm 算法名，如 {@code ed25519}、{@code rsa}
     * @return 导入器实例
     * @throws com.chua.common.support.spi.ExtensionNotFoundException 当算法未注册时抛出
     */
    static PrivateKeyImporter create(String algorithm) {
        return ServiceProvider.of(PrivateKeyImporter.class).getNewExtension(algorithm);
    }
}
