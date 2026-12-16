package com.chua.payment.wallet;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * 钱包存储 SPI：余额与流水的唯一持久化入口。
 *
 * <p>本接口由宿主（支付部署壳）实现，utils 侧只依赖契约。实现必须保证：</p>
 * <ul>
 *   <li><b>原子性</b>：余额变更一律用条件 UPDATE 在库内完成（{@code available + delta >= 0}、
 *       {@code frozen >= amount}），不得读-改-写；条件不满足返回 {@link Optional#empty()}；</li>
 *   <li><b>返回变更后快照</b>：变更方法成功时返回库内最新余额，供内核写流水与返回调用方；</li>
 *   <li><b>事务</b>：{@link #inTransaction(Supplier)} 必须让「余额变更 + 流水写入」同生共死。</li>
 * </ul>
 *
 * <p>表结构与 DDL 仍归支付模块，本接口不拥有任何 DDL。</p>
 *
 * @author CH
 * @since 4.0.0
 */
public interface WalletStore {

    /**
     * 查询账户。
     *
     * @param merchantId 商户标识
     * @param userId     用户标识
     * @return 账户快照；不存在返回空
     */
    Optional<WalletAccountSnapshot> find(long merchantId, long userId);

    /**
     * 获取账户，不存在则创建（并发下必须只创建一条）。
     *
     * @param merchantId 商户标识
     * @param userId     用户标识
     * @return 账户快照
     */
    WalletAccountSnapshot requireOrCreate(long merchantId, long userId);

    /**
     * 原子增减可用余额。
     *
     * @param merchantId 商户标识
     * @param userId     用户标识
     * @param delta      变动额，正为增加、负为扣减
     * @return 变更后快照；扣减时余额不足返回空
     */
    Optional<WalletAccountSnapshot> addAvailable(long merchantId, long userId, BigDecimal delta);

    /**
     * 可用余额转冻结余额（提现冻结）。
     *
     * @param merchantId 商户标识
     * @param userId     用户标识
     * @param amount     金额（正数）
     * @return 变更后快照；可用余额不足返回空
     */
    Optional<WalletAccountSnapshot> moveAvailableToFrozen(long merchantId, long userId, BigDecimal amount);

    /**
     * 冻结余额转回可用余额（取消提现）。
     *
     * @param merchantId 商户标识
     * @param userId     用户标识
     * @param amount     金额（正数）
     * @return 变更后快照；冻结余额不足返回空
     */
    Optional<WalletAccountSnapshot> moveFrozenToAvailable(long merchantId, long userId, BigDecimal amount);

    /**
     * 扣减冻结余额（提现到账确认）。
     *
     * @param merchantId 商户标识
     * @param userId     用户标识
     * @param amount     金额（正数）
     * @return 变更后快照；冻结余额不足返回空
     */
    Optional<WalletAccountSnapshot> deductFrozen(long merchantId, long userId, BigDecimal amount);

    /**
     * 是否已存在指定业务流水（跨实例幂等兜底）。
     *
     * @param merchantId 商户标识
     * @param userId     用户标识
     * @param bizType    业务类型
     * @param bizNo      业务单号
     * @return 存在返回 true
     */
    boolean hasLog(long merchantId, long userId, String bizType, String bizNo);

    /**
     * 追加流水。
     *
     * @param entry 流水条目
     */
    void appendLog(WalletLogEntry entry);

    /**
     * 在事务内执行。
     *
     * @param work 事务体
     * @param <T>  返回类型
     * @return 事务体返回值
     */
    <T> T inTransaction(Supplier<T> work);
}
