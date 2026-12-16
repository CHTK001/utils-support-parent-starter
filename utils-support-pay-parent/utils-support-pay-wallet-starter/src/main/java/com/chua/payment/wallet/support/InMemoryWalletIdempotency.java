package com.chua.payment.wallet.support;

import com.chua.payment.wallet.WalletIdempotency;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内存版钱包幂等：同一业务键只执行一次，执行失败自动释放以便重试。
 *
 * <p>仅供单进程使用；生产必须用 {@code payment:wallet:idempotent} 场景的
 * {@code IdempotentFlow} 实现（跨实例有效）。</p>
 *
 * @author CH
 * @since 4.0.0
 */
public final class InMemoryWalletIdempotency implements WalletIdempotency {

    private final Set<String> executed = ConcurrentHashMap.newKeySet();

    @Override
    public boolean execute(String key, Runnable work) {
        if (!executed.add(key)) {
            return false;
        }
        try {
            work.run();
            return true;
        } catch (RuntimeException e) {
            // 失败必须释放，否则业务无法重试。
            executed.remove(key);
            throw e;
        }
    }

    /**
     * 清理已记录的键（仅用于测试重置）。
     */
    public void clear() {
        executed.clear();
    }
}
