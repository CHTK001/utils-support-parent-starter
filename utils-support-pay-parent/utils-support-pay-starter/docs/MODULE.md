模块：utils-support-pay-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-pay-parent/utils-support-pay-starter｜构建：pom.xml｜最后更新：2026-12-16

## 1. 模块说明

- 一句话定位：支付渠道 SPI 契约包——通道配置、支付/退款/预下单请求与结果 record、`PaymentChannels` 门户与钱包默认形状适配器。
- 依赖方向：上游（本模块依赖）`utils-support-common-starter`（`ServiceProvider` 与 `@Spi`）；下游为六个 IJPay 实现 starter 与 spring 支付模块。
- 边界：归本模块的是「契约与门户」；不归属的是任何渠道 HTTP 调用（在六个实现 starter）与订单编排/余额变动（在 spring 支付模块）。
- 装配入口：SPI 索引 `src/main/resources/META-INF/extensions/com.chua.payment.spi.PaymentChannel`（`wallet=com.chua.payment.spi.impl.WalletPaymentChannel`）。
- 协作契约（与相邻模块）：spring 侧构造 `PaymentChannelConfig` 后调 `PaymentChannel#pay/query/close/refund/queryRefund/qrcode`。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 通道配置载体（含 extConfig 解析与 sandbox 判定） | 支持 | `PaymentChannelConfig`（`ext(key,fallback)` / `sandbox()`） |
| 请求/结果 record（支付、预下单、退款） | 支持 | `request/{PaymentRequest,OrderCreateRequest,RefundRequest}`、`result/{PaymentResult,OrderCreateResult,RefundResult}` |
| 扫码契约 | 支持 | `QrCodeResult` + `PaymentChannel#qrcode` 默认方法 |
| 门户按名/按类型取实现，缺失显式失败 | 支持 | `PaymentChannels.get/channelOf/supports/extensions`，未注册抛 `IllegalStateException` |
| 钱包扫码内容生成 | 支持 | `impl/WalletPaymentChannel#qrcode`（生成 `/qrcode/wallet/confirm?orderNo=` 形状，真实令牌由 spring 侧签发） |
| 钱包真实扣款/退款 | 不支持 | 设计排除：余额变动属 spring 钱包业务，本层 `pay/refund` 只回报「需由钱包业务执行」，不伪造到账 |
| 渠道商户资金账户余额查询契约 | 支持 | `PaymentChannel#queryBalance(PaymentChannelConfig)` 默认方法（`supported=false` 缺省）+ `result/ChannelBalance` record（`unsupported(...)` / `failed(...)`）；三分语义：能力未开通 / 查询失败 / 成功带金额 |
| 支付宝商户余额查询 | 支持（真实链路未实测） | `utils-support-pay-alipay-starter` 的 `AlipayPaymentChannel#queryBalance`：缺 `extConfig.balanceAccountType` 直接 unsupported；否则 `AliPayClient.execute(AlipayFundAccountQueryRequest)` 读 available/freeze/total |
| 微信商户余额查询 | 支持（真实链路未实测） | `utils-support-pay-wechat-starter` 的 `WechatPaymentChannel#queryBalance`：v3 走 `WxPayV3Api.executeWithQuery(GET, EcommerceApiEnum.QUERY_MERCHANT_BALANCE, Map.of(), accountType)`（路径 `/v3/merchant/fund/balance/%s`），读 `available_amount`/`pending_amount`（分）；v2 与缺私钥/证书序列号显式 unsupported/failed |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| `com.chua.payment.spi.PaymentChannel` | `wallet` | `com.chua.payment.spi.impl.WalletPaymentChannel` | utils-support-pay-starter | 支持 | `META-INF/extensions/com.chua.payment.spi.PaymentChannel`；探针 `WALLET/BALANCE = true impl=WalletPaymentChannel` |

## 4. 任务：已完成

- ~~契约从 spring 下沉到 utils 并保持 spring 可直接消费~~（2026-12-15，证据：`mvn -o install` SUCCESS；spring `PaymentChannelBridge` 编译通过并部署 19127 health 200）
- ~~钱包形状适配器与扫码契约~~（2026-12-15，证据：`temp/payment-ui-accept/spi-probe-result.txt` 16/16，含 `WALLET/BALANCE`）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 门户单测（`PaymentChannels` 的未知别名、未知类型拒绝）尚未落库：前置条件是按「一能力一个门户测试类」口径补 `PaymentChannelsTest`，未写因本轮以探针代替，不得标已覆盖。

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`PaymentChannel`（契约）、`PaymentChannels`（门户，唯一取用入口）、`PaymentChannelConfig`（唯一配置载体）。
- 当前有效口径：别的模块不得 import 六个实现类的具体类型，只能经 `PaymentChannels` 按别名/类型取；实现类可 `new` 仅限同包与本层探针。
- 易踩坑：`PaymentChannels.channelOf` 先按类型别名取，再遍历 `collect()`；`collect()` 会跳过实例化失败的实现（缺传递依赖时表现为「某渠道 supports=false」而不是异常），排查先看类路径。
- 最近一次大任务结论：契约下沉后 spring 旧契约与 10 个实现已删除，grep 旧包名 = 0。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
