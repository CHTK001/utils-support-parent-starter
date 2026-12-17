package com.chua.common.support.lang.datasource.engine.cipher;

/**
 * 分片存储的段加解密算法契约（SPI）。
 *
 * <p>分段文件表（{@code FileEngine} 的 {@code <源文件>.d/part-*.jsonl}）把每一行与每个段文件名
 * 都按本契约加密，默认实现是 AES-256-GCM。把算法抽成 SPI 的目的是：
 * 需要更高吞吐或与序列化框架联动时（例如 fory 的加密流），外部模块可实现本接口并按名注册，
 * 由 {@code segmentCipher("<名>")} 选用，无需改动引擎与存储层。</p>
 *
 * <p><b>实现约定</b>：</p>
 * <ul>
 *   <li>{@link #encrypt(byte[], byte[])} 必须把 IV / nonce / 认证标签一并封装进返回字节，
 *       使 {@link #decrypt(byte[], byte[])} 只凭密文与同一密钥材料即可还原；</li>
 *   <li>密钥材料是调用方给的任意口令字节（默认实现内部用 SHA-256 派生实际密钥），
 *       实现不得修改或持久化它；</li>
 *   <li>同一明文的两次加密必须得到不同密文（新 IV/nonce），否则等长前缀可被比对；</li>
 *   <li>密钥不匹配或密文被篡改时必须抛异常，<b>不得</b>返回空串或部分明文——
 *       静默降级会把「解不开」伪装成「空表」。</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface SegmentCipher {

    /**
     * SPI 名称（如 {@code aes-gcm}），用于 {@code segmentCipher(name)} 选择实现。
     *
     * @return 名称，不允许为空
     */
    String name();

    /**
     * 加密一段字节。
     *
     * @param plain       明文
     * @param keyMaterial 密钥材料
     * @return 可直接落盘的密文（含 IV/nonce 与认证标签）
     */
    byte[] encrypt(byte[] plain, byte[] keyMaterial);

    /**
     * 解密一段字节。
     *
     * @param sealed      密文（encrypt 的返回值）
     * @param keyMaterial 密钥材料，必须与加密时一致
     * @return 明文
     * @throws IllegalStateException 密钥不匹配或密文被篡改
     */
    byte[] decrypt(byte[] sealed, byte[] keyMaterial);
}
