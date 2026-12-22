模块：utils-support-pay-qq-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-pay-parent/utils-support-pay-qq-starter｜构建：pom.xml｜最后更新：2026-12-22

## 1. 模块说明

- 一句话定位：QQ 钱包支付 IJPay 实现，覆盖统一下单、查单、关单、退款与退款查询（网关 XML 报文）。
- 依赖方向：上游（本模块依赖）`utils-support-pay-starter`、`IJPay-QQ`（**不是** `IJPay-QQPay`，后者在 Maven 中央仓不存在）；下游为 spring 支付模块（仅经契约）。
- 边界：归本模块的是 QQ 钱包协议实现；不归属的是订单编排、状态机与回调业务（spring）。
- 装配入口：`META-INF/extensions/com.chua.payment.spi.PaymentChannel`（`qq=` / `qqpay=`）。
- 协作契约（与相邻模块）：`PaymentChannelConfig`（appId/merchantNo/apiKey(支付密钥)/certPath/extConfig.domain）→ `PaymentResult`。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 统一下单（NATIVE/JSAPI/MINI_PROGRAM/APP/H5） | 支持 | `pay` 组参数后调 `QqPayApi#unifiedOrder(params)`，trade_type 按子类型映射（NATIVE/JSAPI/APP/MWEB）；探针 `QQ/NATIVE = true impl=QqPaymentChannel` |
| 查单 | 支持 | `query` 调 `QqPayApi#orderQuery` |
| 关单 | 支持 | `close` 调 `QqPayApi#closeOrder`（判 `return_code=SUCCESS`） |
| 退款 | 支持 | `refund` 调 `QqPayApi#orderRefund(params, certPath, null)`（需要证书时传 `certPath`） |
| 退款查询 | 支持 | `queryRefund` 调 `QqPayApi#refundQuery`，读 `refund_status_0` |
| 红包 / 转账 | 不支持 | 设计排除：本契约只覆盖收单四件套，`createReadPack`/`transfer` 不接入 |
| 真实资金闭环 | 未实测 | 缺 QQ 钱包商户号、AppID 与支付密钥，属凭据前置 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| `com.chua.payment.spi.PaymentChannel` | `qq` / `qqpay` | `com.chua.pay.qq.support.QqPaymentChannel` | utils-support-pay-qq-starter | 支持 | 索引 + 探针 `EXTENSIONS` 含 `QQ`/`QQPAY`，`QQ/NATIVE = true`，`IMPL_OK` |

## 4. 任务：已完成

- ~~限定文件全文效率复核与默认 Locale 语义保留~~（2026-12-22，证据：QqPaymentChannel 全文五维审阅；保留 TRADE_TIME_FORMAT，2 个使用点按当前 FORMAT Locale 调整；`mvn -o -f <本模块>/pom.xml compile -DskipTests -Dmaven.test.skip=true` BUILD SUCCESS、真实 EXIT=0；核心 Java 双 Locale 格式化/解析对照 30 项通过、EXIT=0；编码 BOM/NOT_UTF8/FFFD 均为 0。未测性能 A/B 与真实支付链路。）

- ~~QQ 钱包 SPI 实现与坐标校正~~（2026-12-15，证据：`mvn -o install` SUCCESS；探针 16/16、`IMPL_LOADED=7/7`；坐标经中央仓核实为 `IJPay-QQ`）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 真实资金链路未验收：前置条件为 QQ 钱包商户凭据；红包/转账能力未纳入本契约，如需另行扩展。

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`QqPaymentChannel`（`baseParams` 统一 appid/mch_id/nonce_str/sign_type）。
- 当前有效口径：`QqPayApiConfig` 的支付密钥字段是 `partnerKey`（由 `apiKey` 映射），签名类型 MD5；金额按分。
- 易踩坑：坐标名极易写错成 `IJPay-QQPay`（下载会拿到 554 字节的 404 页面）；`QqPayApi` 全部方法接收 `Map<String,String>` 参数，不接收模型对象。
- 最近一次大任务结论：新增模块，编译与 SPI 目录通过；资金链路待凭据。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
