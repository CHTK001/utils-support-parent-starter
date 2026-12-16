package com.chua.payment.wallet;

import com.chua.payment.wallet.support.InMemoryWalletIdempotency;
import com.chua.payment.wallet.support.InMemoryWalletStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 钱包动账内核门户测试：全部经 {@link WalletLedger} 公共入口断言业务结论。
 *
 * <p>只替换外部不可控依赖（存储用 {@link InMemoryWalletStore}、幂等用
 * {@link InMemoryWalletIdempotency}），业务规则本身不 mock。</p>
 *
 * @author CH
 * @since 4.0.0
 */
class WalletLedgerTest {

    private static final long MERCHANT = 1L;

    private static final long USER = 999999L;

    private InMemoryWalletStore store;

    private InMemoryWalletIdempotency idempotency;

    private WalletLedger ledger;

    @BeforeEach
    void setUp() {
        store = new InMemoryWalletStore();
        idempotency = new InMemoryWalletIdempotency();
        ledger = new WalletLedger(store, merchantId -> merchantId != 9L, idempotency);
    }

    @Test
    @DisplayName("充值入账：余额增加并写入 IN 流水，前后余额正确")
    void rechargeIncreasesBalanceAndWritesLog() {
        WalletAccountSnapshot after = ledger.change(new WalletLedger.Change(MERCHANT, USER,
                WalletBizTypes.RECHARGE, "RCH001", new BigDecimal("100.00"), true, true, "acc", "充值"));

        assertEquals(new BigDecimal("100.00"), after.availableBalance());
        List<WalletLogEntry> logs = store.logsOf(WalletBizTypes.RECHARGE);
        assertEquals(1, logs.size());
        assertEquals(WalletBizTypes.CHANGE_IN, logs.get(0).changeType());
        assertEquals(new BigDecimal("0.00"), logs.get(0).balanceBefore());
        assertEquals(new BigDecimal("100.00"), logs.get(0).balanceAfter());
    }

    @Test
    @DisplayName("扣到负数被拒：余额不足即报错，余额与流水都不变")
    void deductBeyondBalanceIsRejected() {
        store.seed(MERCHANT, USER, new BigDecimal("5.00"), BigDecimal.ZERO);

        WalletException error = assertThrows(WalletException.class, () -> ledger.change(
                new WalletLedger.Change(MERCHANT, USER, WalletBizTypes.PAY, "PAY001",
                        new BigDecimal("6.00"), false, false, "acc", "支付")));

        assertEquals("钱包余额不足", error.getMessage());
        assertEquals(new BigDecimal("5.00"), ledger.account(MERCHANT, USER).availableBalance());
        assertTrue(store.logsOf(WalletBizTypes.PAY).isEmpty(), "被拒的扣款不应留下流水");
    }

    @Test
    @DisplayName("余额不足被拒后可重试：失败释放幂等键，补足余额后同单号能成功")
    void rejectedChangeCanBeRetried() {
        store.seed(MERCHANT, USER, new BigDecimal("5.00"), BigDecimal.ZERO);
        WalletLedger.Change pay = new WalletLedger.Change(MERCHANT, USER, WalletBizTypes.PAY, "PAY002",
                new BigDecimal("6.00"), false, false, "acc", "支付");
        assertThrows(WalletException.class, () -> ledger.change(pay));

        store.seed(MERCHANT, USER, new BigDecimal("10.00"), BigDecimal.ZERO);
        WalletAccountSnapshot after = ledger.change(pay);

        assertEquals(new BigDecimal("4.00"), after.availableBalance());
        assertEquals(1, store.logsOf(WalletBizTypes.PAY).size());
    }

    @Test
    @DisplayName("同单号只加一次：重复充值返回当前余额，不重复记账")
    void duplicateBizNoIsIdempotent() {
        WalletLedger.Change recharge = new WalletLedger.Change(MERCHANT, USER, WalletBizTypes.RECHARGE,
                "RCH002", new BigDecimal("100.00"), true, true, "acc", "充值");
        ledger.change(recharge);
        WalletAccountSnapshot second = ledger.change(recharge);

        assertEquals(new BigDecimal("100.00"), second.availableBalance());
        assertEquals(1, store.logsOf(WalletBizTypes.RECHARGE).size());
    }

    @Test
    @DisplayName("提现冻结：可用余额转入冻结余额，流水按可用余额记")
    void freezeMovesAvailableToFrozen() {
        store.seed(MERCHANT, USER, new BigDecimal("100.00"), BigDecimal.ZERO);

        WalletAccountSnapshot after = ledger.freeze(new WalletLedger.Freeze(MERCHANT, USER, "WDW001",
                new BigDecimal("100.00"), "acc", "提现冻结:招商银行(6225)"));

        assertEquals(new BigDecimal("0.00"), after.availableBalance());
        assertEquals(new BigDecimal("100.00"), after.frozenBalance());
        WalletLogEntry entry = store.logsOf(WalletBizTypes.WITHDRAW).get(0);
        assertEquals(WalletBizTypes.CHANGE_OUT, entry.changeType());
        assertEquals(new BigDecimal("100.00"), entry.balanceBefore());
        assertEquals(new BigDecimal("0.00"), entry.balanceAfter());
    }

    @Test
    @DisplayName("冻结不足追加提现被拒：可用余额不够即报错，余额不变")
    void freezeBeyondAvailableIsRejected() {
        store.seed(MERCHANT, USER, new BigDecimal("10.00"), BigDecimal.ZERO);

        WalletException error = assertThrows(WalletException.class, () -> ledger.freeze(
                new WalletLedger.Freeze(MERCHANT, USER, "WDW002", new BigDecimal("30.00"), "acc", null)));

        assertEquals("钱包余额不足", error.getMessage());
        assertEquals(new BigDecimal("10.00"), ledger.account(MERCHANT, USER).availableBalance());
        assertEquals(new BigDecimal("0.00"), ledger.account(MERCHANT, USER).frozenBalance());
        assertTrue(store.logsOf(WalletBizTypes.WITHDRAW).isEmpty());
    }

    @Test
    @DisplayName("提现到账确认：扣减冻结余额，流水按冻结余额记")
    void confirmWithdrawDeductsFrozen() {
        store.seed(MERCHANT, USER, BigDecimal.ZERO, new BigDecimal("100.00"));

        WalletAccountSnapshot after = ledger.confirmFrozen(new WalletLedger.Confirm(MERCHANT, USER,
                "WDW003", new BigDecimal("40.00")));

        assertEquals(new BigDecimal("60.00"), after.frozenBalance());
        WalletLogEntry entry = store.logsOf(WalletBizTypes.WITHDRAW_CONFIRM).get(0);
        assertEquals(new BigDecimal("100.00"), entry.balanceBefore());
        assertEquals(new BigDecimal("60.00"), entry.balanceAfter());
    }

    @Test
    @DisplayName("取消提现：冻结转回可用，往返后余额归位")
    void cancelWithdrawRestoresAvailable() {
        store.seed(MERCHANT, USER, new BigDecimal("100.00"), BigDecimal.ZERO);
        ledger.freeze(new WalletLedger.Freeze(MERCHANT, USER, "WDW004", new BigDecimal("60.00"), "acc", null));

        WalletAccountSnapshot after = ledger.unfreeze(new WalletLedger.Unfreeze(MERCHANT, USER, "WDW004",
                new BigDecimal("60.00"), "acc", "取消提现"));

        assertEquals(new BigDecimal("100.00"), after.availableBalance());
        assertEquals(new BigDecimal("0.00"), after.frozenBalance());
        WalletLogEntry entry = store.logsOf(WalletBizTypes.WITHDRAW_CANCEL).get(0);
        assertEquals(new BigDecimal("40.00"), entry.balanceBefore());
        assertEquals(new BigDecimal("100.00"), entry.balanceAfter());
    }

    @Test
    @DisplayName("取消提现重复执行被拒：已取消再次取消报错且不加回余额")
    void duplicateCancelIsRejected() {
        store.seed(MERCHANT, USER, BigDecimal.ZERO, new BigDecimal("100.00"));
        WalletLedger.Unfreeze cancel = new WalletLedger.Unfreeze(MERCHANT, USER, "WDW005",
                new BigDecimal("100.00"), "acc", null);
        ledger.unfreeze(cancel);

        WalletException error = assertThrows(WalletException.class, () -> ledger.unfreeze(cancel));

        assertEquals("提现已取消，请勿重复操作", error.getMessage());
        assertEquals(new BigDecimal("100.00"), ledger.account(MERCHANT, USER).availableBalance());
        assertEquals(1, store.logsOf(WalletBizTypes.WITHDRAW_CANCEL).size());
    }

    @Test
    @DisplayName("提现失败退还幂等：重复调用只加回一次，不抛错")
    void refundAfterWithdrawFailedIsIdempotent() {
        store.seed(MERCHANT, USER, new BigDecimal("10.00"), BigDecimal.ZERO);
        WalletLedger.RefundAfterFailed refund = new WalletLedger.RefundAfterFailed(MERCHANT, USER,
                "WDW006", new BigDecimal("30.00"));

        BigDecimal first = ledger.refundAfterWithdrawFailed(refund).availableBalance();
        BigDecimal second = ledger.refundAfterWithdrawFailed(refund).availableBalance();

        assertEquals(new BigDecimal("40.00"), first);
        assertEquals(new BigDecimal("40.00"), second, "重复退还不应再加回可用余额");
        assertEquals(1, store.logsOf(WalletBizTypes.WITHDRAW_REFUND).size());
    }

    @Test
    @DisplayName("金额精度两位：多余小数按 HALF_UP 规整后入账")
    void amountIsScaledToTwoDecimals() {
        WalletAccountSnapshot after = ledger.change(new WalletLedger.Change(MERCHANT, USER,
                WalletBizTypes.RECHARGE, "RCH003", new BigDecimal("10.005"), true, true, "acc", null));

        assertEquals(new BigDecimal("10.01"), after.availableBalance());
    }

    @Test
    @DisplayName("账户未启用被拒：停用账户不能动账")
    void disabledAccountIsRejected() {
        store.seed(MERCHANT, USER, new BigDecimal("100.00"), BigDecimal.ZERO);
        store.disable(MERCHANT, USER);

        WalletException error = assertThrows(WalletException.class, () -> ledger.change(
                new WalletLedger.Change(MERCHANT, USER, WalletBizTypes.PAY, "PAY003",
                        new BigDecimal("1.00"), false, false, "acc", null)));

        assertEquals("钱包账户未启用", error.getMessage());
        assertEquals(new BigDecimal("100.00"), ledger.account(MERCHANT, USER).availableBalance());
    }

    @Test
    @DisplayName("商户未启用钱包被拒：闸门判定后不动账")
    void merchantWithoutWalletIsRejected() {
        store.seed(9L, USER, new BigDecimal("100.00"), BigDecimal.ZERO);

        WalletException error = assertThrows(WalletException.class, () -> ledger.change(
                new WalletLedger.Change(9L, USER, WalletBizTypes.RECHARGE, "RCH004",
                        new BigDecimal("1.00"), true, true, "acc", null)));

        assertEquals("商户未启用钱包功能", error.getMessage());
        assertEquals(new BigDecimal("100.00"), ledger.account(9L, USER).availableBalance());
    }

    @Test
    @DisplayName("参数校验：金额必须大于零、单号必填")
    void invalidArgumentsAreRejected() {
        assertEquals("钱包金额必须大于零", assertThrows(WalletException.class, () -> ledger.change(
                new WalletLedger.Change(MERCHANT, USER, WalletBizTypes.RECHARGE, "RCH005",
                        BigDecimal.ZERO, true, true, "acc", null))).getMessage());
        assertEquals("钱包金额必须大于零", assertThrows(WalletException.class, () -> ledger.change(
                new WalletLedger.Change(MERCHANT, USER, WalletBizTypes.RECHARGE, "RCH006",
                        null, true, true, "acc", null))).getMessage());
        assertEquals("钱包业务标识不能为空", assertThrows(WalletException.class, () -> ledger.change(
                new WalletLedger.Change(MERCHANT, USER, WalletBizTypes.RECHARGE, " ",
                        BigDecimal.ONE, true, true, "acc", null))).getMessage());
    }

    @Test
    @DisplayName("账户不存在且不创建：扣款报「钱包账户不存在」")
    void missingAccountIsRejected() {
        WalletException error = assertThrows(WalletException.class, () -> ledger.change(
                new WalletLedger.Change(MERCHANT, 123456L, WalletBizTypes.PAY, "PAY004",
                        BigDecimal.ONE, false, false, "acc", null)));

        assertEquals("钱包账户不存在", error.getMessage());
    }
}
