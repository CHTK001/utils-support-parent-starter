package com.chua.common.support.lang.algorithm.cipher;

import com.chua.common.support.spi.ServiceProvider;

import java.security.PrivateKey;

/**
 * 私钥导出二级接口（成对接口之导出侧）—— 把 {@link PrivateKey} 对象导出为编码字节。
 *
 * <p>与 {@link PrivateKeyImporter} 成对：导出回答「对象如何落成字节」，
 * 导入回答「字节如何还原成对象」。默认实现直接取 {@link PrivateKey#getEncoded()}
 * （PKCS#8 DER），具体算法有种子等原始形态时覆写。</p>
 *
 * <p>按算法名经 SPI 取实现：别名为算法名（如 {@code ed25519}、{@code rsa}），
 * 实现类须无参构造并登记到本接口的扩展索引。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface PrivateKeyExporter {

    /**
     * 导出私钥编码字节。
     *
     * @param privateKey 私钥对象
     * @return 编码字节（默认 PKCS#8 DER）
     */
    default byte[] exportPrivateKey(PrivateKey privateKey) {
        if (privateKey == null) {
            throw new IllegalArgumentException("私钥不能为空");
        }
        return privateKey.getEncoded();
    }

    /**
     * 按算法名创建私钥导出器。
     *
     * @param algorithm 算法名，如 {@code ed25519}、{@code rsa}
     * @return 导出器实例
     * @throws com.chua.common.support.spi.ExtensionNotFoundException 当算法未注册时抛出
     */
    static PrivateKeyExporter create(String algorithm) {
        return ServiceProvider.of(PrivateKeyExporter.class).getNewExtension(algorithm);
    }
}
