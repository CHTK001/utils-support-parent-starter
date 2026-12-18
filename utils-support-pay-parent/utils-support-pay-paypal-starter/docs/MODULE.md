模块：utils-support-pay-paypal-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-pay-parent/utils-support-pay-paypal-starter｜构建：pom.xml｜最后更新：2026-12-16

## 1. 模块说明

- 一句话定位：PayPal IJPay 实现，基于 Orders v2 API 创建订单、返回 approve 链接、查单、捕获后对齐状态、退款与退款查询。
- 依赖方向：上游（本模块依赖）`utils-support-pay-starter`、`IJPay-PayPal`；下游为 spring 支付模块（仅经契约）。
- 边界：归本模块的是 PayPal REST 调用与 JSON 组装/解析；不归属的是订单编排与状态机（spring）。
- 装配入口：`META-INF/extensions/com.chua.payment.spi.PaymentChannel`（`paypal=`）。
- 协作契约（与相邻模块）：`PaymentChannelConfig`（appId=Client ID / apiKey=Secret / sandboxMode / extConfig.currency、domain）→ `PaymentResult`。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 创建订单并返回 approve 链接 | 支持 | `pay` 组 `intent=CAPTURE` + purchase_units JSON 调 `PayPalApi#createOrder`，`extractApproveUrl` 取 `rel=approve` 的 href；探针 `PAYPAL/WEB = true impl=PayPalPaymentChannel` |
| 查单（含状态与金额） | 支持 | `query` 调 `PayPalApi#queryOrder`，读 `status`/`value` |
| 退款 | 支持 | `refund` 调 `PayPalApi#refund(config, captureId, body)`；`tradeNo` 必须是 capture id |
| 退款查询 | 支持 | `queryRefund` 调 `PayPalApi#refundQuery(config, refundId)` |
| 关单 | 不支持 | 设计排除：PayPal Orders 无「关单」语义，未捕获订单直接作废，`close` 恒 false |
| 币种 | 支持 | 优先 `extConfig.currency`，其次请求 `currency`，缺省 USD |
| 真实资金闭环 | 未实测 | 缺 PayPal 应用 Client ID/Secret（沙箱可先测），属凭据前置 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| `com.chua.payment.spi.PaymentChannel` | `paypal` | `com.chua.pay.paypal.support.PayPalPaymentChannel` | utils-support-pay-paypal-starter | 支持 | 索引 + 探针 `EXTENSIONS` 含 `PAYPAL`，`PAYPAL/WEB = true`，`IMPL_OK` |

## 4. 任务：已完成

- ~~PayPal SPI 实现（订单创建/查单/退款/退款查询）~~（2026-12-15，证据：`mvn -o install` SUCCESS；探针 16/16、`IMPL_LOADED=7/7`）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 捕获（capture）收口未在本层实现：PayPal 付款完成后需调 `captureOrder` 才真正扣款，当前由 spring 侧「同步第三方状态」路径决定是否补；未补前只能用查单看状态，真实扣款链路未实测。
- 沙箱小额支付未验收（凭据前置）。

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`PayPalPaymentChannel`（`apiConfig` 读取 Client ID/Secret，`sandbox()` 决定环境）。
- 当前有效口径：Client ID 可放 `appId` 或 `extConfig.clientId`；Secret 可放 `apiKey`、`extConfig.secret` 或 `privateKey`。
- 易踩坑：PayPal 金额是**字符串**且必须两位小数；退款接口第二参是 **capture id** 不是 order id，否则上游 404/422；无 `close` 语义别按「关单成功」实现。
- 最近一次大任务结论：新增模块，编译与 SPI 目录通过；capture 收口与资金链路待补。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
