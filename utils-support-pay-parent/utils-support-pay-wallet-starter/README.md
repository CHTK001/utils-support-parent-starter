# utils-support-pay-wallet-starter

钱包动账内核：余额增减、提现冻结/解冻/到账确认/失败退还的规则与幂等，持久化与事务由宿主经三个端口提供。纯 Java，零 Spring 依赖。

## 安装

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-pay-wallet-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

## 用法

宿主先实现三个端口，再构造内核：

```java
WalletLedger ledger = new WalletLedger(myStore, merchantId -> merchantMapper.isWalletEnabled(merchantId),
        new PaymentIdempotencyAdapter(paymentIdempotentSupport));

// 充值 / 支付 / 退款 / 转账 / 直接提现 —— 统一用 change
ledger.change(new WalletLedger.Change(merchantId, userId, WalletBizTypes.RECHARGE,
        "RCH0001", new BigDecimal("100.00"), true, true, "acc", "充值"));

// 提现三态
ledger.freeze(new WalletLedger.Freeze(merchantId, userId, "WDW0001", new BigDecimal("50.00"), "acc", "招商银行"));
ledger.confirmFrozen(new WalletLedger.Confirm(merchantId, userId, "WDW0001", new BigDecimal("50.00")));
ledger.unfreeze(new WalletLedger.Unfreeze(merchantId, userId, "WDW0001", new BigDecimal("50.00"), "acc", "取消提现"));
// 三方可回放：幂等命中直接返回，不抛错
ledger.refundAfterWithdrawFailed(new WalletLedger.RefundAfterFailed(merchantId, userId, "WDW0001",
        new BigDecimal("50.00")));
```

## 必须由宿主实现的部分

| 端口 | 职责 | 生产口径 |
| --- | --- | --- |
| `WalletStore` | 余额与流水持久化、`inTransaction` | 条件 UPDATE（`available + delta >= 0` / `frozen >= amount`），变更后返回库内最新快照，事务包住「余额 + 流水」 |
| `WalletMerchantGate` | 商户是否激活且开启钱包 | 读商户台账，不要在本模块读表 |
| `WalletIdempotency` | 同业务键只生效一次 | `payment:wallet:idempotent` 场景的 `IdempotentFlow`；失败必须释放键 |

本模块自带 `InMemoryWalletStore` / `InMemoryWalletIdempotency`，只用于测试与无持久化场景（无事务、无跨进程控制）。

## 边界

- 归本模块：动账规则、金额精度、幂等键、流水口径、状态校验。
- 不归本模块：`pay_wallet_*` 四表 DDL、MyBatis 映射、`@Transactional`、商户台账、订单状态机、扫码令牌。
- `WalletStore` / `WalletMerchantGate` / `WalletIdempotency` 不登记 SPI 索引，由宿主以 Bean 注入。

## 测试

```bash
mvn -o test -Dmaven.test.skip=false -DskipTests=false
```

门户测试 `WalletLedgerTest` 15 例：充值入账、扣到负数被拒、被拒后可重试、同单号幂等、冻结、冻结不足被拒、到账确认、取消提现、重复取消被拒、失败退还幂等、金额两位精度、账户停用被拒、商户未开启被拒、参数校验、账户不存在被拒。

返回 [支付分组](../README.md)。
