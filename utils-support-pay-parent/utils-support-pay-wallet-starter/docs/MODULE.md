模块：utils-support-pay-wallet-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-pay-parent/utils-support-pay-wallet-starter｜构建：pom.xml｜最后更新：2026-12-16

## 1. 模块说明

- 一句话定位：钱包动账内核——余额增减/冻结/解冻/到账确认/失败退还的业务规则、金额精度、幂等键与流水口径；持久化与事务由宿主经 SPI 提供。
- 依赖方向：上游（本模块依赖）`utils-support-common-starter`；下游为 spring 支付模块（`spring-api-support-common-payment-starter`）。
- 边界：归本模块的是「动账规则与编排」；不归属的是 `pay_wallet_*` 四表的 DDL、MyBatis 映射、`@Transactional` 边界、商户台账与订单状态机（都在 spring 支付模块）。
- 装配入口：无自动配置、无 SPI 索引——`WalletLedger` 由宿主手工装配（构造参数为三个端口实现）。
- 协作契约（与相邻模块）：宿主实现 `WalletStore`（余额与流水持久化 + `inTransaction`）、`WalletMerchantGate`（商户是否开启钱包）、`WalletIdempotency`（同业务键只生效一次），再构造 `WalletLedger`。
- 纯 Java：本模块 0 处 `org.springframework` 引用（`grep -rn org.springframework src` = 0），符合 utils 层口径。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 可用余额增减（充值/支付/退款/转出/转入/直接提现） | 支持 | `WalletLedger#change` + `WalletStore#addAvailable`（条件更新，扣减不足返回空） |
| 提现冻结（可用→冻结） | 支持 | `WalletLedger#freeze` + `WalletStore#moveAvailableToFrozen` |
| 取消提现（冻结→可用） | 支持 | `WalletLedger#unfreeze` + `WalletStore#moveFrozenToAvailable` |
| 提现到账确认（扣冻结） | 支持 | `WalletLedger#confirmFrozen` + `WalletStore#deductFrozen` |
| 提现失败退还（加回可用） | 支持 | `WalletLedger#refundAfterWithdrawFailed`（幂等命中直接返回，不抛错） |
| 同业务单号幂等 | 支持 | `WalletIdempotency` + 流水兜底 `WalletStore#hasLog`；幂等键 `bizType:merchantId:userId:bizNo` |
| 金额精度两位（HALF_UP） | 支持 | `WalletAccountSnapshot#scale` + 紧凑构造器规整 |
| 账户状态校验（仅可用余额动账与冻结） | 支持 | `requireEnabled`，与既有实现一致（确认/解冻/退还沿用原口径不校验） |
| 商户钱包闸门 | 支持 | `WalletMerchantGate`，未开启抛「商户未启用钱包功能」 |
| 事务边界 | 依赖宿主 | `WalletStore#inTransaction`；本模块不自带事务实现 |
| 跨实例并发控制 | 依赖宿主 | 本模块只依赖条件更新；跨实例串行仍由宿主的账户锁实现（未内建） |
| 分包/多币种 | 不支持 | 设计排除：现有表结构只有单账户单币种，不臆造 |
| 生产级持久化实现 | 不支持 | 设计排除：`InMemoryWalletStore` 仅供测试与无持久化场景，无事务与跨进程控制 |

## 3. SPI 支持矩阵

`WalletStore` / `WalletMerchantGate` / `WalletIdempotency` 是**宿主实现端口**，不登记 `META-INF/extensions` 索引，避免在没有持久层的进程里被 `ServiceProvider` 误取用；由部署壳以 Bean 形式注入 `WalletLedger` 构造参数。

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| 无 SPI 提供（无索引登记） | - | - | - | 支持 | `Get-ChildItem -Recurse src/main/resources/META-INF/extensions` = 0 项 |
| 本模块消费的外部契约：`com.chua.common.support.spi.ServiceProvider` | - | - | utils-support-common-starter | 未使用 | 本模块不按名取实现，仅用 JDK 类型与 `java.util.function` |

## 4. 任务：已完成

- ~~钱包下沉批次 1：契约与动账内核~~（2026-12-16，证据：新增 `utils-support-pay-wallet-starter`（父 POM 已登记 module），`WalletStore`/`WalletMerchantGate`/`WalletIdempotency` 三端口 + `WalletLedger` 内核 + `InMemoryWalletStore`/`InMemoryWalletIdempotency` 参考实现；`mvn -o compile` BUILD SUCCESS、`mvn -o install` BUILD SUCCESS；门户测试 `WalletLedgerTest` **15/15**（`Tests run: 15, Failures: 0, Errors: 0, Skipped: 0`，@Test 数 15 与 run 数相等）；nocode 检查 `grep org.springframework src` = 0。本批不接 spring 调用，生产行为零变化）

## 5. 任务：进行中

- 无（批次 2 尚未开工，等本批复核通过后开始）。

## 6. 任务：未完成

- 批次 2：spring 适配——新增 `WalletMybatisStore`（实现 `WalletStore`，复用 `WalletAccountMapper`/`WalletAccountLogMapper`，`inTransaction` 委托 `TransactionTemplate`）、`MerchantWalletGate`（读 `merchant` 台账）、`PaymentIdempotentSupport` 适配器；把 `WalletAccountServiceImpl` 的只读方法先切到 `WalletLedger`，写路径保持原实现。前置：本批验收结论。
- 批次 3：写路径逐条切换（充值→支付→退款→转账→提现冻结/取消/到账确认/失败退还），每切一条跑真实链路（余额前后 + 流水类型 + 订单状态三读），最后删旧动账实现与 `coupon_frozen_amount` 读取路径。前置：批次 2 完成 + 19127 可发版窗口。
- 账户级跨实例串行：本批只保留条件更新，未内建账户锁；批次 2 接入时沿用 spring 的 `PaymentLockSupport`，不要在 utils 侧再造一份锁。

## 7. 上下文说明（大任务后必更新）

- 关键类：`WalletLedger`（唯一动账入口，方法 `change/freeze/unfreeze/confirmFrozen/refundAfterWithdrawFailed`）、`WalletStore`（SPI，5 个原子变更 + `hasLog`/`appendLog`/`inTransaction`）、`WalletAccountSnapshot`（金额规整与 `enabled()`）、`WalletBizTypes`（9 个业务类型 + IN/OUT）。
- 当前有效口径：动账方法的参数用 record 承载（`Change`/`Freeze`/`Unfreeze`/`Confirm`/`RefundAfterFailed` 都是 `WalletLedger` 的静态嵌套 record），不要退回多参数方法；流水 `balanceBefore/After` 按 `bizType` 区分口径——可用余额类记可用余额，`WITHDRAW_CONFIRM` 记冻结余额（这是既有表结构的既成事实，批次 3 前不改）。
- 易踩坑：① `WalletStore` 的变更方法必须返回**库内变更后快照**，返回变更前值会让流水的 before/after 算反；② 幂等实现**失败必须释放键**，否则一次余额不足会让同单号永久不可重试（`InMemoryWalletIdempotency` 已按此实现，`WalletLedgerTest#rejectedChangeCanBeRetried` 锁定）；③ 冻结/确认/取消三条链路在幂等命中时**抛错**（与既有 spring 实现一致），只有失败退还命中时静默返回，改口径要同步 spring 的错误文案；④ `InMemoryWalletStore.seed/disable/logsOf` 是测试专用方法，生产实现不要照抄。
- 最近一次大任务结论：2026-12-16 批次 1 落地，utils 首次拥有钱包动账规则；spring 侧行为未变（仍由 `WalletAccountServiceImpl` 执行），迁移进度见 `spring-support-parent-starter/spring-support-pay-starter/docs/WALLET-DOWN-MIGRATION.md` §4。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
