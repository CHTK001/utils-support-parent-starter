package com.chua.common.support.lang.algorithm.cipher;

import java.util.Base64;

/**
 * PEM 文本解码的共享实现 —— 头尾校验、剥头尾与空白、Base64 解码。
 *
 * <p>供 {@link PemPublicKeyConverter} / {@link PemPrivateKeyConverter} 的默认
 * {@code fromPem} 复用；缺头尾、空文或 Base64 非法一律显式抛异常，不做静默回落。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
final class PemSupport {

    private PemSupport() {
    }

    /**
     * 解码 PEM 文本为 DER 字节。
     *
     * @param pem   PEM 文本，须含 {@code begin}/{@code end} 完整头尾
     * @param begin 期望头，如 {@code -----BEGIN PUBLIC KEY-----}
     * @param end   期望尾，如 {@code -----END PUBLIC KEY-----}
     * @param kind  种类文案（公钥/私钥），用于报错信息
     * @return DER 字节
     * @throws IllegalArgumentException 文本缺头尾、空或 Base64 非法时
     */
    static byte[] decodePem(String pem, String begin, String end, String kind) {
        if (pem == null || pem.isBlank()) {
            throw new IllegalArgumentException(kind + " PEM 不能为空");
        }
        int beginAt = pem.indexOf(begin);
        int endAt = pem.indexOf(end);
        if (beginAt < 0 || endAt < 0 || endAt <= beginAt) {
            throw new IllegalArgumentException(kind + " PEM 缺少完整头尾（期望 "
                    + begin + " ～ " + end + "）");
        }
        String body = pem.substring(beginAt + begin.length(), endAt).replaceAll("\\s", "");
        if (body.isEmpty()) {
            throw new IllegalArgumentException(kind + " PEM 内容为空");
        }
        try {
            return Base64.getDecoder().decode(body);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(kind + " PEM Base64 非法：" + e.getMessage(), e);
        }
    }
}
