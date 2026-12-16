package com.chua.payment.wallet;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * 钱包动账内核：入参校验、金额精度、幂等键、账户状态与流水口径。
 *
 * <p>本类不感知 Spring、事务注解与持久层：余额变更与流水写入交给 {@link WalletStore}，
 * 事务边界由 {@link WalletStore#inTransaction(java.util.function.Supplier)} 提供，
 * 幂等由 {@link WalletIdempotency} 提供，商户钱包能力由 {@link WalletMerchantGate} 提供。</p>
 *
 * <p>流水 {@code balanceBefore}/{@code balanceAfter} 的口径按业务类型区分（沿用既有表结构）：
 * 可用余额类流水记可用余额，{@link WalletBizTypes#WITHDRAW_CONFIRM} 记冻结余额。</p>
 *
 * @author CH
 * @since 4.0.0
 */
public final class WalletLedger {

    private final WalletStore store;

    private final WalletMerchantGate merchantGate;

    private final WalletIdempotency idempotency;

    /**
     * 构造动账内核。
     *
     * @param store        存储实现
     * @param merchantGate 商户钱包能力闸门
     * @param idempotency  幂等实现
     */
    public WalletLedger(WalletStore store, WalletMerchantGate merchantGate, WalletIdempotency idempotency) {
        this.store = Objects.requireNonNull(store, "钱包存储实现不能为空");
        this.merchantGate = Objects.requireNonNull(merchantGate, "商户钱包闸门不能为空");
        this.idempotency = Objects.requireNonNull(idempotency, "钱包幂等实现不能为空");
    }

    /**
     * 查询账户，不存在即报错。
     *
     * @param merchantId 商户标识
     * @param userId     用户标识
     * @return 账户快照
     */
    public WalletAccountSnapshot account(long merchantId, long userId) {
        return store.find(merchantId, userId)
                .orElseThrow(() -> new WalletException("钱包账户不存在"));
    }

    /**
     * 确保账户存在（开户）。
     *
     * @param merchantId 商户标识
     * @param userId     用户标识
     * @return 账户快照
     */
    public WalletAccountSnapshot ensureAccount(long merchantId, long userId) {
        requireMerchant(merchantId);
        return store.requireOrCreate(merchantId, userId);
    }

    /**
     * 通用可用余额动账：充值、支付、退款、转出、转入、直接提现都走这里。
     *
     * <p>同一业务单号只生效一次；扣减用条件更新，余额不足如实报错，不重试、不掩盖。</p>
     *
     * @param change 动账指令
     * @return 变更后账户快照；重复单号返回当前账户快照
     */
    public WalletAccountSnapshot change(Change change) {
        Objects.requireNonNull(change, "动账指令不能为空");
        validate(change.merchantId(), change.userId(), change.bizType(), change.bizNo(), change.amount());
        requireMerchant(change.merchantId());
        Outcome outcome = runOnce(idempotentKey(change.bizType(), change.merchantId(), change.userId(),
                change.bizNo()), () -> applyChange(change));
        return outcome.repeated
                ? store.requireOrCreate(change.merchantId(), change.userId())
                : outcome.account();
    }

    /**
     * 提现冻结：可用余额转冻结余额。
     *
     * @param freeze 冻结指令
     * @return 变更后账户快照
     */
    public WalletAccountSnapshot freeze(Freeze freeze) {
        Objects.requireNonNull(freeze, "提现冻结指令不能为空");
        validate(freeze.merchantId(), freeze.userId(), WalletBizTypes.WITHDRAW, freeze.bizNo(), freeze.amount());
        requireMerchant(freeze.merchantId());
        Outcome outcome = runOnce(idempotentKey(WalletBizTypes.WITHDRAW, freeze.merchantId(), freeze.userId(),
                freeze.bizNo()), () -> applyFreeze(freeze));
        if (outcome.repeated) {
            // 与既有提现链路一致：同一提现单重复提交属并发重复，直接拒绝而不是返回旧余额。
            throw new WalletException("请求正在处理中，请勿重复提交");
        }
        return outcome.account();
    }

    /**
     * 取消提现：冻结余额转回可用余额。
     *
     * @param unfreeze 解冻指令
     * @return 变更后账户快照
     */
    public WalletAccountSnapshot unfreeze(Unfreeze unfreeze) {
        Objects.requireNonNull(unfreeze, "取消提现指令不能为空");
        validate(unfreeze.merchantId(), unfreeze.userId(), WalletBizTypes.WITHDRAW_CANCEL, unfreeze.bizNo(),
                unfreeze.amount());
        Outcome outcome = runOnce(idempotentKey(WalletBizTypes.WITHDRAW_CANCEL, unfreeze.merchantId(),
                unfreeze.userId(), unfreeze.bizNo()), () -> applyUnfreeze(unfreeze));
        if (outcome.repeated) {
            throw new WalletException("提现已取消，请勿重复操作");
        }
        return outcome.account();
    }

    /**
     * 提现到账确认：扣减冻结余额。
     *
     * @param confirm 到账确认指令
     * @return 变更后账户快照
     */
    public WalletAccountSnapshot confirmFrozen(Confirm confirm) {
        Objects.requireNonNull(confirm, "提现到账确认指令不能为空");
        validate(confirm.merchantId(), confirm.userId(), WalletBizTypes.WITHDRAW_CONFIRM, confirm.bizNo(),
                confirm.amount());
        Outcome outcome = runOnce(idempotentKey(WalletBizTypes.WITHDRAW_CONFIRM, confirm.merchantId(),
                confirm.userId(), confirm.bizNo()), () -> applyConfirm(confirm));
        if (outcome.repeated) {
            throw new WalletException("提现已确认到账，请勿重复操作");
        }
        return outcome.account();
    }

    /**
     * 提现失败退还：把已扣的冻结金额加回可用余额。
     *
     * <p>与冻结/确认不同，本操作幂等命中时直接返回当前账户而不报错——三方回调重放属正常语义。</p>
     *
     * @param refund 退还指令
     * @return 变更后账户快照
     */
    public WalletAccountSnapshot refundAfterWithdrawFailed(RefundAfterFailed refund) {
        Objects.requireNonNull(refund, "提现失败退还指令不能为空");
        validate(refund.merchantId(), refund.userId(), WalletBizTypes.WITHDRAW_REFUND, refund.bizNo(),
                refund.amount());
        Outcome outcome = runOnce(idempotentKey(WalletBizTypes.WITHDRAW_REFUND, refund.merchantId(),
                refund.userId(), refund.bizNo()), () -> applyRefundAfterFailed(refund));
        return outcome.repeated ? account(refund.merchantId(), refund.userId()) : outcome.account();
    }

    // ------------------------------------------------------------------ 业务体

    private WalletAccountSnapshot applyChange(Change change) {
        WalletAccountSnapshot account = requireAccount(change.merchantId(), change.userId(),
                change.createIfAbsent());
        requireEnabled(account);
        if (store.hasLog(change.merchantId(), change.userId(), change.bizType(), change.bizNo())) {
            return account;
        }
        BigDecimal amount = WalletAccountSnapshot.scale(change.amount());
        BigDecimal delta = change.increase() ? amount : amount.negate();
        WalletAccountSnapshot after = store.addAvailable(change.merchantId(), change.userId(), delta)
                .orElseThrow(() -> new WalletException("钱包余额不足"));
        BigDecimal afterBalance = after.availableBalance();
        BigDecimal beforeBalance = change.increase() ? afterBalance.subtract(amount) : afterBalance.add(amount);
        store.appendLog(new WalletLogEntry(change.merchantId(), change.userId(), change.bizType(), change.bizNo(),
                change.increase() ? WalletBizTypes.CHANGE_IN : WalletBizTypes.CHANGE_OUT, amount,
                beforeBalance, afterBalance, operatorOf(change.operator()), change.remark()));
        return after;
    }

    private WalletAccountSnapshot applyFreeze(Freeze freeze) {
        WalletAccountSnapshot account = requireAccount(freeze.merchantId(), freeze.userId(), false);
        requireEnabled(account);
        if (store.hasLog(freeze.merchantId(), freeze.userId(), WalletBizTypes.WITHDRAW, freeze.bizNo())) {
            throw new WalletException("该提现单已冻结，请勿重复操作");
        }
        BigDecimal amount = WalletAccountSnapshot.scale(freeze.amount());
        WalletAccountSnapshot after = store.moveAvailableToFrozen(freeze.merchantId(), freeze.userId(), amount)
                .orElseThrow(() -> new WalletException("钱包余额不足"));
        BigDecimal afterBalance = after.availableBalance();
        store.appendLog(new WalletLogEntry(freeze.merchantId(), freeze.userId(), WalletBizTypes.WITHDRAW,
                freeze.bizNo(), WalletBizTypes.CHANGE_OUT, amount, afterBalance.add(amount), afterBalance,
                operatorOf(freeze.operator()), freeze.remark()));
        return after;
    }

    private WalletAccountSnapshot applyUnfreeze(Unfreeze unfreeze) {
        requireAccount(unfreeze.merchantId(), unfreeze.userId(), false);
        if (store.hasLog(unfreeze.merchantId(), unfreeze.userId(), WalletBizTypes.WITHDRAW_CANCEL,
                unfreeze.bizNo())) {
            throw new WalletException("提现已取消，请勿重复操作");
        }
        BigDecimal amount = WalletAccountSnapshot.scale(unfreeze.amount());
        WalletAccountSnapshot after = store.moveFrozenToAvailable(unfreeze.merchantId(), unfreeze.userId(), amount)
                .orElseThrow(() -> new WalletException("冻结余额不足"));
        BigDecimal afterBalance = after.availableBalance();
        store.appendLog(new WalletLogEntry(unfreeze.merchantId(), unfreeze.userId(),
                WalletBizTypes.WITHDRAW_CANCEL, unfreeze.bizNo(), WalletBizTypes.CHANGE_IN, amount,
                afterBalance.subtract(amount), afterBalance, operatorOf(unfreeze.operator()),
                remarkOf(unfreeze.remark(), "取消提现解冻")));
        return after;
    }

    private WalletAccountSnapshot applyConfirm(Confirm confirm) {
        requireAccount(confirm.merchantId(), confirm.userId(), false);
        if (store.hasLog(confirm.merchantId(), confirm.userId(), WalletBizTypes.WITHDRAW_CONFIRM,
                confirm.bizNo())) {
            throw new WalletException("提现已确认到账，请勿重复操作");
        }
        BigDecimal amount = WalletAccountSnapshot.scale(confirm.amount());
        WalletAccountSnapshot after = store.deductFrozen(confirm.merchantId(), confirm.userId(), amount)
                .orElseThrow(() -> new WalletException("冻结余额不足"));
        // 到账确认的 before/after 按冻结余额记（与既有流水口径一致）。
        BigDecimal frozenAfter = after.frozenBalance();
        store.appendLog(new WalletLogEntry(confirm.merchantId(), confirm.userId(),
                WalletBizTypes.WITHDRAW_CONFIRM, confirm.bizNo(), WalletBizTypes.CHANGE_OUT, amount,
                frozenAfter.add(amount), frozenAfter, "system", "提现到账确认"));
        return after;
    }

    private WalletAccountSnapshot applyRefundAfterFailed(RefundAfterFailed refund) {
        requireAccount(refund.merchantId(), refund.userId(), false);
        BigDecimal amount = WalletAccountSnapshot.scale(refund.amount());
        if (store.hasLog(refund.merchantId(), refund.userId(), WalletBizTypes.WITHDRAW_REFUND, refund.bizNo())) {
            return account(refund.merchantId(), refund.userId());
        }
        WalletAccountSnapshot after = store.addAvailable(refund.merchantId(), refund.userId(), amount)
                .orElseThrow(() -> new WalletException("钱包账户更新失败"));
        BigDecimal afterBalance = after.availableBalance();
        store.appendLog(new WalletLogEntry(refund.merchantId(), refund.userId(),
                WalletBizTypes.WITHDRAW_REFUND, refund.bizNo(), WalletBizTypes.CHANGE_IN, amount,
                afterBalance.subtract(amount), afterBalance, "system", "提现到账失败退还"));
        return after;
    }

    // ------------------------------------------------------------------ 公共校验

    private WalletAccountSnapshot requireAccount(long merchantId, long userId, boolean createIfAbsent) {
        return store.find(merchantId, userId)
                .orElseGet(() -> {
                    if (!createIfAbsent) {
                        throw new WalletException("钱包账户不存在");
                    }
                    return store.requireOrCreate(merchantId, userId);
                });
    }

    private void requireEnabled(WalletAccountSnapshot account) {
        if (!account.enabled()) {
            throw new WalletException("钱包账户未启用");
        }
    }

    private void requireMerchant(long merchantId) {
        if (!merchantGate.walletEnabled(merchantId)) {
            throw new WalletException("商户未启用钱包功能");
        }
    }

    /**
     * 参数校验：与既有动账口径一致（单号必填、金额必须大于零）。
     *
     * @param merchantId 商户标识
     * @param userId     用户标识
     * @param bizType    业务类型
     * @param bizNo      业务单号
     * @param amount     金额
     */
    private void validate(long merchantId, long userId, String bizType, String bizNo, BigDecimal amount) {
        if (merchantId <= 0) {
            throw new WalletException("商户ID不能为空");
        }
        if (userId <= 0) {
            throw new WalletException("用户ID不能为空");
        }
        if (bizType == null || bizType.isBlank() || bizNo == null || bizNo.isBlank()) {
            throw new WalletException("钱包业务标识不能为空");
        }
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new WalletException("钱包金额必须大于零");
        }
    }

    /**
     * 幂等键：业务类型 + 商户 + 用户 + 业务单号，与既有 redis 键口径一致。
     *
     * @param bizType    业务类型
     * @param merchantId 商户标识
     * @param userId     用户标识
     * @param bizNo      业务单号
     * @return 幂等键
     */
    static String idempotentKey(String bizType, long merchantId, long userId, String bizNo) {
        return bizType + ":" + merchantId + ":" + userId + ":" + bizNo;
    }

    private static String operatorOf(String operator) {
        return operator == null || operator.isBlank() ? "system" : operator;
    }

    private static String remarkOf(String remark, String fallback) {
        return remark == null || remark.isBlank() ? fallback : remark;
    }

    // ------------------------------------------------------------------ 内部类型

    /**
     * 执行一次并把结果带出闭包。
     *
     * @param key  幂等键
     * @param work 业务体
     * @return 执行结果
     */
    private Outcome runOnce(String key, java.util.function.Supplier<WalletAccountSnapshot> work) {
        Outcome outcome = new Outcome();
        boolean executed = idempotency.execute(key, () -> outcome.account = store.inTransaction(work));
        outcome.repeated = !executed;
        return outcome;
    }

    /**
     * 幂等执行结果：{@code repeated=true} 表示本次未执行。
     */
    private static final class Outcome {

        private WalletAccountSnapshot account;

        private boolean repeated;
    }

    /**
     * 通用可用余额动账指令。
     *
     * @param merchantId    商户标识
     * @param userId        用户标识
     * @param bizType       业务类型，取值见 {@link WalletBizTypes}
     * @param bizNo         业务单号
     * @param amount        金额（正数）
     * @param increase      true 为入账，false 为出账
     * @param createIfAbsent 账户不存在时是否创建
     * @param operator      操作人
     * @param remark        备注
     */
    public record Change(long merchantId,
                         long userId,
                         String bizType,
                         String bizNo,
                         BigDecimal amount,
                         boolean increase,
                         boolean createIfAbsent,
                         String operator,
                         String remark) {
    }

    /**
     * 提现冻结指令。
     *
     * @param merchantId 商户标识
     * @param userId     用户标识
     * @param bizNo      提现单号
     * @param amount     冻结金额
     * @param operator   操作人
     * @param remark     备注（如银行信息）
     */
    public record Freeze(long merchantId,
                         long userId,
                         String bizNo,
                         BigDecimal amount,
                         String operator,
                         String remark) {
    }

    /**
     * 取消提现指令。
     *
     * @param merchantId 商户标识
     * @param userId     用户标识
     * @param bizNo      提现单号
     * @param amount     解冻金额
     * @param operator   操作人
     * @param remark     备注
     */
    public record Unfreeze(long merchantId,
                           long userId,
                           String bizNo,
                           BigDecimal amount,
                           String operator,
                           String remark) {
    }

    /**
     * 提现到账确认指令。
     *
     * @param merchantId 商户标识
     * @param userId     用户标识
     * @param bizNo      提现单号
     * @param amount     到账金额
     */
    public record Confirm(long merchantId,
                          long userId,
                          String bizNo,
                          BigDecimal amount) {
    }

    /**
     * 提现失败退还指令。
     *
     * @param merchantId 商户标识
     * @param userId     用户标识
     * @param bizNo      提现单号
     * @param amount     退还金额
     */
    public record RefundAfterFailed(long merchantId,
                                    long userId,
                                    String bizNo,
                                    BigDecimal amount) {
    }
}
