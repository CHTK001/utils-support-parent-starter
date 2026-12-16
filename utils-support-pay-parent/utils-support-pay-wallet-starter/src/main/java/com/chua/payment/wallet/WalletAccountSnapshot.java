package com.chua.payment.wallet;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.Objects;

/**
 * 钱包账户快照。
 *
 * <p>纯数据载体，由宿主的 {@link WalletStore} 从持久层映射而来；动账内核只读取与比较，
 * 不回写该对象。金额一律规整为两位小数（{@link RoundingMode#HALF_UP}），与既有
 * {@code pay_wallet_account} 列精度一致。</p>
 *
 * @param id               账户标识
 * @param merchantId       商户标识
 * @param userId           用户标识
 * @param availableBalance 可用余额
 * @param frozenBalance    冻结余额
 * @param status           账户状态（{@link #STATUS_ENABLED} 为启用）
 * @param createdAt        创建时间
 * @param updatedAt        更新时间
 * @author CH
 * @since 4.0.0
 */
public record WalletAccountSnapshot(long id,
                                    long merchantId,
                                    long userId,
                                    BigDecimal availableBalance,
                                    BigDecimal frozenBalance,
                                    int status,
                                    LocalDateTime createdAt,
                                    LocalDateTime updatedAt) {

    /**
     * 启用状态值；与 {@code pay_wallet_account.pay_wallet_account_status} 的既有取值一致。
     */
    public static final int STATUS_ENABLED = 1;

    /**
     * 金额精度：两位小数。
     */
    public static final int AMOUNT_SCALE = 2;

    public WalletAccountSnapshot {
        Objects.requireNonNull(availableBalance, "可用余额不能为空");
        Objects.requireNonNull(frozenBalance, "冻结余额不能为空");
        availableBalance = scale(availableBalance);
        frozenBalance = scale(frozenBalance);
    }

    /**
     * 金额规整到两位小数。
     *
     * @param value 金额
     * @return 规整后的金额；null 视为零
     */
    public static BigDecimal scale(BigDecimal value) {
        return value == null ? zero() : value.setScale(AMOUNT_SCALE, RoundingMode.HALF_UP);
    }

    /**
     * 两位小数零值。
     *
     * @return 零值
     */
    public static BigDecimal zero() {
        return BigDecimal.ZERO.setScale(AMOUNT_SCALE, RoundingMode.HALF_UP);
    }

    /**
     * 账户是否启用。
     *
     * @return 启用返回 true
     */
    public boolean enabled() {
        return status == STATUS_ENABLED;
    }
}
