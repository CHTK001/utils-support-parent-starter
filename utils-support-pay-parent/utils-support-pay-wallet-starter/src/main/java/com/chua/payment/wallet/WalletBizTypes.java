package com.chua.payment.wallet;

/**
 * 钱包业务类型与变更方向常量。
 *
 * <p>取值与既有 {@code pay_wallet_account_log} 数据完全一致，迁移期间不得改名，
 * 否则历史流水与对账口径会断。</p>
 *
 * @author CH
 * @since 4.0.0
 */
public final class WalletBizTypes {

    /**
     * 充值。
     */
    public static final String RECHARGE = "RECHARGE";

    /**
     * 支出（订单支付）。
     */
    public static final String PAY = "PAY";

    /**
     * 退款入账。
     */
    public static final String REFUND = "REFUND";

    /**
     * 转出。
     */
    public static final String TRANSFER_OUT = "TRANSFER_OUT";

    /**
     * 转入。
     */
    public static final String TRANSFER_IN = "TRANSFER_IN";

    /**
     * 提现冻结（可用余额 → 冻结余额）。
     */
    public static final String WITHDRAW = "WITHDRAW";

    /**
     * 提现到账确认（扣减冻结余额）。
     */
    public static final String WITHDRAW_CONFIRM = "WITHDRAW_CONFIRM";

    /**
     * 取消提现（冻结余额 → 可用余额）。
     */
    public static final String WITHDRAW_CANCEL = "WITHDRAW_CANCEL";

    /**
     * 提现失败退还（可用余额加回）。
     */
    public static final String WITHDRAW_REFUND = "WITHDRAW_REFUND";

    /**
     * 变更方向：入账。
     */
    public static final String CHANGE_IN = "IN";

    /**
     * 变更方向：出账。
     */
    public static final String CHANGE_OUT = "OUT";

    private WalletBizTypes() {
    }
}
