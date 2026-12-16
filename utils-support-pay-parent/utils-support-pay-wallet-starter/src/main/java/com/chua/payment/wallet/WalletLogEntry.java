package com.chua.payment.wallet;

import java.math.BigDecimal;

/**
 * 钱包流水条目（待写入）。
 *
 * <p>字段与 {@code pay_wallet_account_log} 一一对应；{@code balanceBefore}/{@code balanceAfter}
 * 的口径由 {@code bizType} 决定——可用余额类流水记可用余额，{@code WITHDRAW_CONFIRM} 记冻结余额
 * （沿用既有表结构与历史口径，迁移期不改 DDL）。</p>
 *
 * @param merchantId   商户标识
 * @param userId       用户标识
 * @param bizType      业务类型，取值见 {@link WalletBizTypes}
 * @param bizNo        业务单号，业务类型 + 单号构成幂等键
 * @param changeType   变更方向：{@link WalletBizTypes#CHANGE_IN} / {@link WalletBizTypes#CHANGE_OUT}
 * @param changeAmount 变更金额（正数，方向由 {@code changeType} 表达）
 * @param balanceBefore 变更前余额
 * @param balanceAfter  变更后余额
 * @param operator     操作人
 * @param remark       备注
 * @author CH
 * @since 4.0.0
 */
public record WalletLogEntry(long merchantId,
                             long userId,
                             String bizType,
                             String bizNo,
                             String changeType,
                             BigDecimal changeAmount,
                             BigDecimal balanceBefore,
                             BigDecimal balanceAfter,
                             String operator,
                             String remark) {
}
