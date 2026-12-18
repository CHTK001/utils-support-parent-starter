package com.chua.shield.support.runtime;

/**
 * 运行时密钥提供者：按条目标签解密密文。
 *
 * <p>{@code java} 实现把主密钥解在 JVM 堆内；{@code native} 实现把主密钥留在外部进程
 * （{@code shield-keyholder}），JVM 只转发密文并取回明文，堆内不驻留主密钥。</p>
 */
public interface ShieldKeyProvider extends AutoCloseable {

    /** 提供者名称：{@code java} 或 {@code native}。 */
    String name();

    /**
     * 解密一个条目。
     *
     * @param label  条目标签（{@code class:...}/{@code resource:...}/{@code strings}）
     * @param sealed AES-GCM 密文（nonce||cipher||tag）
     */
    byte[] decrypt(String label, byte[] sealed);

    @Override
    default void close() {
    }
}
