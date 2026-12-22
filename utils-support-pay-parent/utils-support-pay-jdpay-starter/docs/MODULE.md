模块：utils-support-pay-jdpay-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-pay-parent/utils-support-pay-jdpay-starter｜构建：pom.xml｜最后更新：2026-12-22

## 1. 模块说明

- 一句话定位：京东支付 IJPay 实现，覆盖下单（PC/H5/APP）、查单、撤销与退款。
- 依赖方向：上游（本模块依赖）`utils-support-pay-starter`、`IJPay-JDPay`；下游为 spring 支付模块（仅经契约）。
- 边界：归本模块的是京东网关 JSON 协议与签名参数组装；不归属的是订单编排与状态机（spring）。
- 装配入口：`META-INF/extensions/com.chua.payment.spi.PaymentChannel`（`jd=` / `jdpay=`）。
- 协作契约（与相邻模块）：`PaymentChannelConfig`（appId/merchantNo/privateKey/publicKey/apiKey(DES)/extConfig.domain）→ `PaymentResult`。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 下单（PC/H5/APP，按子类型映射 tradeType） | 支持 | `pay` 用 `UniOrderModel.builder()` + `JdPayApi#uniOrder(json)`；探针 `JDPAY/WEB = true impl=JdPayPaymentChannel` |
| 查单 | 支持 | `query` 用 `QueryOrderModel` + `JdPayApi#queryOrder` |
| 撤销（关单语义） | 支持 | `close` 用 `JdPayApi#revoke`（京东无独立关单，撤销即关单） |
| 退款 | 支持 | `refund` 用 `RefundModel` + `JdPayApi#refund` |
| 退款查询 | 降级 | `queryRefund` 复用 `query` 的订单状态，不是独立退款查询接口（京东 IJPay 无 refundQuery） |
| 真实资金闭环 | 未实测 | 缺京东商户号、RSA 密钥对与 DES 密钥，属凭据前置 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| `com.chua.payment.spi.PaymentChannel` | `jd` / `jdpay` | `com.chua.pay.jdpay.support.JdPayPaymentChannel` | utils-support-pay-jdpay-starter | 支持 | 索引 + 探针 `EXTENSIONS` 含 `JD`/`JDPAY`，`JDPAY/WEB = true`，`IMPL_OK` |

## 4. 任务：已完成

- ~~限定文件全文效率复核与默认 Locale 语义保留~~（2026-12-22，证据：JdPayPaymentChannel 全文五维审阅；保留 TRADE_TIME_FORMAT，1 个使用点按当前 FORMAT Locale 调整；`mvn -o -f <本模块>/pom.xml compile -DskipTests -Dmaven.test.skip=true` BUILD SUCCESS、真实 EXIT=0；核心 Java 双 Locale 格式化/解析对照 30 项通过、EXIT=0；编码 BOM/NOT_UTF8/FFFD 均为 0。未测性能 A/B 与真实支付链路。）

- ~~京东支付 SPI 实现~~（2026-12-15，证据：`mvn -o install` SUCCESS；探针 16/16、`IMPL_LOADED=7/7`）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 独立退款查询：京东 IJPay 3.0.0 只提供 `queryOrder/refund/revoke`，无退款查询端点，当前按降级方式复用查单；如需精确退款状态需上游补接口。
- 真实资金链路未验收（凭据前置）。

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`JdPayPaymentChannel`（`toJson` 反射把模型 getter 拼成扁平 JSON）。
- 当前有效口径：`JdPayApi` 的全部方法是 `doPost` + 静态 URL 常量（`UNI_ORDER_URL`/`QUERY_ORDER_URL`/`REFUND_URL`/`REVOKE_URL`），只有 `uniOrder/queryOrder/refund/revoke` 是便捷入口。
- 易踩坑：`RefundModel` 的订单号字段是 `oTradeNum`（原单）+ `tradeNum`（退款单），两者别写反；金额按元字符串。
- 最近一次大任务结论：新增模块，编译与 SPI 目录通过；退款查询为降级实现。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
