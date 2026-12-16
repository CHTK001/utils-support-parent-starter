package com.chua.payment.wallet;

/**
 * 商户钱包能力闸门。
 *
 * <p>「商户是否激活、是否开启钱包」属于商户台账（支付模块的表），utils 不得读取，
 * 因此由宿主实现该端口并在动账前调用。</p>
 *
 * @author CH
 * @since 4.0.0
 */
@FunctionalInterface
public interface WalletMerchantGate {

    /**
     * 商户是否允许钱包动账。
     *
     * @param merchantId 商户标识
     * @return 允许返回 true；未激活或未开启钱包返回 false
     */
    boolean walletEnabled(long merchantId);
}
