package com.chua.payment.wallet;

/**
 * 钱包幂等闸门：同一业务键只生效一次。
 *
 * <p>宿主用 {@code payment:wallet:idempotent} 场景的幂等实现（utils {@code IdempotentFlow}）
 * 适配；utils 侧不依赖 Spring 配置，因此以端口形式注入。</p>
 *
 * @author CH
 * @since 4.0.0
 */
@FunctionalInterface
public interface WalletIdempotency {

    /**
     * 按业务键执行一次。
     *
     * @param key  业务键，形如 {@code <bizType>:<merchantId>:<userId>:<bizNo>}
     * @param work 业务体
     * @return 本次真正执行返回 true；该键已处理过返回 false（业务体不执行）
     */
    boolean execute(String key, Runnable work);
}
